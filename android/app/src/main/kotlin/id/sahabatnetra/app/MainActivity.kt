package id.sahabatnetra.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : FlutterFragmentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    // TIPSv2 depth runs here (CPU) while Gemma reads the same photo on the GPU.
    private val depthWorker = Executors.newSingleThreadExecutor()
    // Walking mode: the depth loop and the slower Gemma hazard check run side by side.
    private val walker = Executors.newSingleThreadExecutor()
    private val scout = Executors.newSingleThreadExecutor()
    // The 2.6 GB Gemma download must not block the camera features on [worker].
    private val downloader = Executors.newSingleThreadExecutor()
    private val downloading = AtomicBoolean(false)
    @Volatile private var downloadToken = 0
    private val busy = AtomicBoolean(false)
    private var sink: EventChannel.EventSink? = null
    private lateinit var store: SecureStore
    private lateinit var models: ModelFiles
    private lateinit var tips: TipsDepth
    private lateinit var objects: ObjectVision
    private lateinit var ar: ArDepth
    private val beep = ProximityBeep()
    // One letterbox tensor per thread: the guide (worker) and walking (walker) may detect at once.
    private val vision = VisionInput()
    private val walkVision = VisionInput()
    private lateinit var faces: FaceVision
    private lateinit var speech: SpeechService
    private lateinit var gpt: GptService
    private lateinit var gemmaModel: GemmaModel
    private lateinit var gemma: GemmaService
    private lateinit var metrics: Metrics
    private val ocr by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    var cameraView: CameraView? = null
    /** Horizontal field of view of the latest upright frame, set by [CameraView]. */
    @Volatile var fieldOfView = 66f
    private val cameras = ArrayList<CameraView>()
    private val frameLock = Any()
    private var frame: Bitmap? = null
    private var frameAt = 0L
    @Volatile private var walking = false
    @Volatile private var generation = 0
    @Volatile private var foreground = true
    private var cameraPermissionResult: MethodChannel.Result? = null
    private var microphoneResult: MethodChannel.Result? = null
    private var exportResult: MethodChannel.Result? = null
    private var initialized = false

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        store = SecureStore(this); models = ModelFiles(this); metrics = Metrics(this)
        tips = TipsDepth(models); objects = ObjectVision(models); ar = ArDepth(this); faces = FaceVision(models, store)
        tips.scale = getSharedPreferences("calibration", MODE_PRIVATE).getFloat("depthScale", 1f)
        speech = SpeechService(this, models) { message -> emit(mapOf("type" to "status", "message" to message)) }
        gpt = GptService(store)
        gemmaModel = GemmaModel(this)
        gemma = GemmaService(this, gemmaModel) { message -> emit(mapOf("type" to "status", "message" to message)) }
        initialized = true
        // Warm up the depth model so the first walking cue does not pay for session creation.
        // Gemma (2.6 GB) stays lazy to keep RAM free until the first question.
        depthWorker.execute { runCatching { if (models.status()["tips"] == true) tips.prepare() } }
        worker.execute { runCatching { if (models.status()["objects"] == true) objects.prepare() } }
        flutterEngine.platformViewsController.registry.registerViewFactory("id.sahabatnetra/camera", CameraFactory(this))
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, "id.sahabatnetra/events").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) { sink = events }
            override fun onCancel(arguments: Any?) { sink = null }
        })
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "id.sahabatnetra/control").setMethodCallHandler(::handle)
    }
    fun emit(event: Map<String, Any?>) { main.post { if (!isDestroyed) sink?.success(event) } }
    fun attachCamera(view: CameraView) { cameras.add(view); cameraView = view }
    fun detachCamera(view: CameraView) {
        cameras.remove(view)
        if (cameraView === view) { cameraView = cameras.lastOrNull(); clearFrame(); cameraView?.rebind() }
    }
    private fun permission(value: String) = ContextCompat.checkSelfPermission(this, value) == PackageManager.PERMISSION_GRANTED
    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        try {
            when (call.method) {
                "status" -> { speech.refreshVoice(); result.success(mapOf("models" to models.status(), "ttsReady" to speech.ready, "cameraPermission" to permission(Manifest.permission.CAMERA), "hasApiKey" to (store.get("api_key")?.isNotBlank() == true), "gptModel" to (store.get("gpt_model") ?: ""),
                    "gemmaReady" to gemmaModel.ready(), "gemmaBytes" to gemmaModel.downloadedBytes(), "gemmaTotal" to GemmaModel.SIZE, "gemmaDownloading" to downloading.get(), "gemmaBackend" to gemma.backend, "depthScale" to tips.scale.toDouble(), "walking" to walking)) }
                "requestCamera" -> {
                    if (permission(Manifest.permission.CAMERA)) { cameraView?.bind(); result.success(true) }
                    else if (cameraPermissionResult != null) result.error("busy", "Permintaan izin kamera sedang berjalan.", null)
                    else { cameraPermissionResult = result; ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101) }
                }
                "requestMicrophone" -> {
                    if (permission(Manifest.permission.RECORD_AUDIO)) result.success(true)
                    else if (microphoneResult != null) result.error("busy", "Permintaan mikrofon sedang berjalan.", null)
                    else { microphoneResult = result; ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 102) }
                }
                "stop" -> { walking = false; generation = call.argument<Int>("generation") ?: generation + 1; gpt.cancel(); gemma.cancel(); speech.stop(); result.success(null) }
                "finishListening" -> { speech.finish(); result.success(null) }
                "speak" -> { speech.speak(call.argument<String>("text") ?: ""); result.success(null) }
                "speakCue" -> result.success(speech.speakCue(call.argument<String>("text") ?: "", call.argument<Boolean>("urgent") == true))
                "listen" -> {
                    check(permission(Manifest.permission.RECORD_AUDIO)) { "Aktifkan izin mikrofon terlebih dahulu." }
                    val token = generation
                    runTask(result, "speech") { speech.listen { token == generation } }
                }
                "readText" -> runTask(result, "ocr") {
                    val image = snapshot()
                    try {
                        val text = Tasks.await(ocr.process(InputImage.fromBitmap(image, 0)), 15, TimeUnit.SECONDS).text
                        text.take(4000).ifBlank { "Tulisan belum terbaca. Dekatkan kamera, tahan stabil, dan pastikan cahaya cukup." }
                    } finally { image.recycle() }
                }
                "recognizeFamily" -> runTask(result, "family") { val image = snapshot(); try { faces.recognize(image) } finally { image.recycle() } }
                "findSeats" -> runTask(result, "seats") {
                    val image = snapshot()
                    val width = image.width; val height = image.height
                    val items = try {
                        val map = tips.infer(image)
                        detect(image, vision) { _, box -> tips.sample(map, box, width, height) }
                    } finally { image.recycle() }
                    SceneReport.emptySeats(items, fieldOfView.toDouble())
                }
                "calibrateDepth" -> {
                    val meters = call.argument<Double>("meters") ?: 2.0
                    runTask(result, "calibrate") {
                        // Three frames a moment apart; the companion holds the tablet facing a wall.
                        val images = (0 until 3).map { snapshot().also { Thread.sleep(300) } }
                        val factor = try { tips.calibrate(images, meters) } finally { images.forEach { it.recycle() } }
                        tips.scale = factor
                        getSharedPreferences("calibration", MODE_PRIVATE).edit().putFloat("depthScale", factor).apply()
                        android.util.Log.i("IRIS", "Depth calibrated at $meters m: scale $factor")
                        "Kalibrasi selesai. Faktor jarak ${"%.2f".format(factor)}."
                    }
                }
                "describePhoto" -> runTask(result, "gpt") { val image = snapshot(); try { gpt.describe(image, call.argument<Boolean>("online") == true) } finally { image.recycle() } }
                "guide" -> {
                    check(gemmaModel.file.length() == GemmaModel.SIZE) { "Model Gemma belum diunduh. Minta pendamping membuka Pengaturan lalu mengunduh Gemma 4." }
                    val question = call.argument<String>("question")?.trim().orEmpty()
                    val token = generation
                    runTask(result, "gemma") {
                        gemma.answer(question, look = {
                            check(token == generation) { "Permintaan dibatalkan." }
                            emit(mapOf("type" to "status", "generation" to token, "message" to "Melihat dan mengukur. Tahan kamera stabil."))
                            spatialScene(token)
                        }, read = {
                            check(token == generation) { "Permintaan dibatalkan." }
                            emit(mapOf("type" to "status", "generation" to token, "message" to "Membaca tulisan di kamera."))
                            textReading()
                        }) { token == generation }
                    }
                }
                "startWalk" -> {
                    check(permission(Manifest.permission.CAMERA)) { "Izin kamera diperlukan." }
                    check(models.status()["tips"] == true) { "Model kedalaman belum dipasang dalam APK." }
                    generation = call.argument<Int>("generation") ?: generation + 1
                    val token = generation
                    walking = true; result.success(null); haptic(60)
                    walker.execute { walk(token) }
                }
                "downloadGemma" -> {
                    check(downloading.compareAndSet(false, true)) { "Unduhan Gemma sedang berjalan." }
                    val token = ++downloadToken
                    result.success(null)
                    downloader.execute {
                        try {
                            gemmaModel.download({ received, total ->
                                emit(mapOf("type" to "gemmaDownload", "state" to "running", "received" to received, "total" to total))
                            }) { token == downloadToken && !isDestroyed }
                            emit(mapOf("type" to "gemmaDownload", "state" to "done", "received" to GemmaModel.SIZE, "total" to GemmaModel.SIZE))
                        } catch (error: Throwable) {
                            emit(mapOf("type" to "gemmaDownload", "state" to "error", "received" to gemmaModel.downloadedBytes(),
                                "total" to GemmaModel.SIZE, "message" to (error.message ?: "Unduhan Gemma gagal.")))
                        } finally { downloading.set(false) }
                    }
                }
                "cancelGemmaDownload" -> { downloadToken++; result.success(null) }
                "deleteGemma" -> {
                    check(!downloading.get()) { "Hentikan unduhan Gemma terlebih dahulu." }
                    runTask(result, "gemma_delete") { gemma.close(); gemmaModel.delete(); null }
                }
                "saveSettings" -> {
                    val key = call.argument<String>("apiKey") ?: ""; val model = call.argument<String>("model") ?: ""
                    require(model.length <= 150 && !model.contains('\n')) { "Model ID tidak valid." }
                    if (key.isNotBlank()) { require(key.length in 20..1024 && !key.any { it.isWhitespace() }) { "Format API key tidak valid." }; store.put("api_key", key) }
                    store.put("gpt_model", model); result.success(null)
                }
                "deleteApiKey" -> { gpt.cancel(); store.remove("api_key"); result.success(null) }
                "listFamily" -> result.success(faces.list())
                "deleteFamily" -> runTask(result, "family_delete") { faces.delete(call.argument<String>("id") ?: ""); null }
                "enrollFace" -> runTask(result, "family_enroll") { val image = snapshot(); try { faces.enroll(image, call.argument<String>("name")?.trim() ?: "") } finally { image.recycle() } }
                "cancelEnrollment" -> { worker.execute { faces.cancelEnrollment() }; result.success(null) }
                "ttsSettings" -> { startActivity(Intent("com.android.settings.TTS_SETTINGS")); result.success(null) }
                "exportMetrics" -> {
                    check(exportResult == null) { "Ekspor sedang berjalan." }; exportResult = result
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE, "sahabat-netra-metrics.csv"), 103)
                }
                else -> result.notImplemented()
            }
        } catch (error: Exception) { result.error("operation", error.message ?: "Operasi belum dapat dilakukan.", null) }
    }
    private fun runTask(result: MethodChannel.Result, task: String, action: () -> Any?) {
        walking = false; speech.stop()
        if (!busy.compareAndSet(false, true)) { result.error("busy", "Pemrosesan sebelumnya belum selesai. Tunggu sebentar.", null); return }
        val token = generation
        worker.execute {
            val started = System.currentTimeMillis(); var success = false
            try {
                if (token != generation) error("Permintaan dibatalkan.")
                val value = action(); success = true
                main.post { if (token == generation && !isDestroyed) { result.success(value); haptic() } else result.error("cancelled", "Permintaan dibatalkan.", null) }
            } catch (error: Throwable) {
                // The spoken message stays generic; the cause is kept for adb logcat -s IRIS.
                android.util.Log.e("IRIS", "Task $task failed", error)
                val message = when (error) {
                    is OutOfMemoryError -> "Memori perangkat tidak cukup. Tutup aplikasi lain lalu coba lagi."
                    is UnsatisfiedLinkError -> "Pustaka model native tidak tersedia pada APK ini."
                    is IllegalStateException, is IllegalArgumentException -> error.message ?: "Masukan belum sesuai."
                    else -> "Pemrosesan $task gagal. Periksa model dan coba lagi."
                }
                main.post { result.error("processing", message, null) }
            } finally { busy.set(false); runCatching { metrics.record(task, System.currentTimeMillis() - started, success) } }
        }
    }
    /** Latest TIPSv2 depth map from walking mode: when and facing where its photo was taken. */
    private class DepthSnapshot(val map: FloatArray, val width: Int, val height: Int, val capturedAt: Long, val yaw: Double,
                                val tilt: Double, val cue: PathGuide.Cue)
    @Volatile private var latestDepth: DepthSnapshot? = null
    /** Heading in degrees from the game rotation vector; NaN until the sensor reports. */
    @Volatile private var yaw = Double.NaN
    /** Camera elevation in degrees (0 = horizon, -90 = floor) from the same sensor; see [Posture]. */
    @Volatile private var tilt = Double.NaN
    private val headingListener = object : android.hardware.SensorEventListener {
        private val rotation = FloatArray(9); private val angles = FloatArray(3)
        override fun onSensorChanged(event: android.hardware.SensorEvent) {
            android.hardware.SensorManager.getRotationMatrixFromVector(rotation, event.values)
            android.hardware.SensorManager.getOrientation(rotation, angles)
            yaw = Math.toDegrees(angles[0].toDouble())
            tilt = Posture.elevation(rotation)
        }
        override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
    }
    /**
     * A TIPSv2 map takes ~5 s on the tablet, so it always shows an older view. It is still valid
     * while the user faces the same way (within 12 degrees) and the photo is under 7 s old.
     */
    private fun stillValid(depth: DepthSnapshot): Boolean {
        if (System.currentTimeMillis() - depth.capturedAt > 7000) return false
        if (!Posture.sameTilt(depth.tilt, tilt)) return false
        if (yaw.isNaN() || depth.yaw.isNaN()) return true
        val turn = Math.abs(((yaw - depth.yaw + 540) % 360) - 180)
        return turn < 12
    }

    /**
     * Walking mode, a deterministic safety path with no LLM:
     * - ARCore Depth (real-time, floor removed with the camera pose) gives walls and obstacles;
     *   it replaces TIPSv2, which took ~5 s per map. TIPSv2 stays only as the fallback when
     *   ARCore is missing or gives no depth within 8 s.
     * - YOLOv8n on every frame names objects; their distance comes from ARCore depth, otherwise
     *   from the pinhole estimate (box height).
     * - Gemma describes the surroundings every 20 s.
     */
    private fun walk(token: Int) {
        val checking = AtomicBoolean(false)
        val depthBusy = AtomicBoolean(false)
        var failures = 0
        var lastLevel = PathGuide.CLEAR
        val history = ArrayDeque<DoubleArray>()
        // Gemma shares the GPU with the screen: one look around every 20 s keeps the UI smooth.
        var aroundAt = 0L
        var postureHintAt = 0L
        latestDepth = null
        var useAr = ar.supported()
        if (useAr) {
            onMain { cameraView?.release() }
            try {
                ar.start()
                ar.onPreview = { bytes, turn ->
                    if (walking && token == generation) emit(mapOf("type" to "preview", "generation" to token, "jpeg" to bytes, "rotation" to turn))
                }
            } catch (error: Throwable) {
                android.util.Log.w("IRIS", "ARCore unavailable, using TIPSv2", error)
                useAr = false; onMain { cameraView?.bind() }
            }
        }
        var arDepthSeen = false
        val announcer = Announcer()
        val arStarted = System.currentTimeMillis()
        var source = if (useAr) "YOLO + ARCore Depth" else "YOLO + TIPSv2"
        emit(mapOf("type" to "depthSource", "generation" to token, "source" to source))
        while (walking && token == generation) {
            val started = System.currentTimeMillis(); var success = false
            try {
                if (!foreground) { Thread.sleep(300); continue }
                // Stabilisation: facing the floor, the depth band is all floor and the cue flipped
                // between "lurus" and "berhenti". Hold the cue and ask for the phone to be raised.
                val posture = Posture.classify(tilt)
                if (posture == Posture.FLOOR) {
                    val now = System.currentTimeMillis()
                    if (now - postureHintAt > 6000 && walking && token == generation) {
                        postureHintAt = now
                        emit(mapOf("type" to "walk", "generation" to token, "level" to PathGuide.CAUTION, "posture" to "floor",
                            "text" to "HP menghadap lantai. Angkat ke depan dada.", "source" to source))
                        haptic(120)
                    }
                    history.clear() // readings from before the tilt must not decide the next cue
                    announcer.reset() // raised again: describe the view afresh
                    android.util.Log.i("IRIS", "Walk hold: facing floor, tilt=${"%.0f".format(tilt)}")
                    Thread.sleep(300); continue
                }
                var arFrame: ArDepth.Frame? = null
                if (useAr) {
                    arFrame = ar.capture()
                    if (arFrame == null) {
                        // ARCore gives no depth until the phone has moved a little. Never leave the
                        // walker without cues: after 8 s fall back to TIPSv2 on the normal camera.
                        if (!arDepthSeen && System.currentTimeMillis() - arStarted > 8000) {
                            android.util.Log.w("IRIS", "ARCore depth unavailable after 8 s, falling back to TIPSv2")
                            ar.onPreview = null; runCatching { ar.stop() }; onMain { cameraView?.bind() }
                            useAr = false; source = "YOLO + TIPSv2"
                            emit(mapOf("type" to "depthSource", "generation" to token, "source" to source))
                            Thread.sleep(800) // let CameraX deliver a fresh frame
                        } else Thread.sleep(100)
                        continue
                    }
                    arDepthSeen = true
                }
                val arNow = arFrame
                val image = arNow?.image ?: snapshot()
                val width = image.width; val height = image.height
                // A TIPSv2 map is only worth 5 s of CPU when ARCore is off and the camera looks ahead.
                if (arNow == null && posture == Posture.LEVEL && depthBusy.compareAndSet(false, true)) {
                    val copy = image.copy(Bitmap.Config.ARGB_8888, false)
                    val capturedAt = System.currentTimeMillis(); val capturedYaw = yaw; val capturedTilt = tilt
                    depthWorker.execute {
                        try {
                            val map = tips.infer(copy)
                            if (walking && token == generation) latestDepth = DepthSnapshot(map, width, height, capturedAt, capturedYaw, capturedTilt, tips.cue(map))
                        } catch (error: Throwable) { android.util.Log.w("IRIS", "Walking depth failed", error) }
                        finally { copy.recycle(); depthBusy.set(false) }
                    }
                }
                // Tilted down: the depth map's obstacle band is floor; only named objects count.
                val depth = latestDepth?.takeIf { arNow == null && posture == Posture.LEVEL && stillValid(it) && it.width == width && it.height == height }
                val focal = Pinhole.focal(width, fieldOfView.toDouble())
                val items = SceneReport.relevant(detect(image, walkVision) { label, box ->
                    arNow?.let { arSample(it, box, width, height) }
                        ?: depth?.let { tips.sample(it.map, box, width, height) }
                        ?: Pinhole.distance(label, box.top.toDouble(), box.bottom.toDouble(), height, focal)?.toFloat()
                })
                // Sector clearance: TIPSv2 for walls and unknown things (when fresh), tightened by
                // every measured object in that sector; the median of three frames removes flicker.
                // ARCore's obstacle map has the floor removed, so the whole frame may hold obstacles.
                val clearance = arNow?.let { PathGuide.cue(it.obstacles, it.depthWidth, it.depthHeight, .05, .95).meters.copyOf() }
                    ?: depth?.cue?.meters?.copyOf() ?: DoubleArray(5) { PathGuide.FAR }
                for (item in items) item.meters?.let { meters ->
                    val sector = ((item.left + item.right) / 2 * 5).toInt().coerceIn(0, 4)
                    clearance[sector] = minOf(clearance[sector], meters)
                }
                val measured = arNow != null || depth != null || items.any { it.meters != null }
                if (!measured && posture == Posture.TILTED && System.currentTimeMillis() - postureHintAt > 8000 && walking && token == generation) {
                    postureHintAt = System.currentTimeMillis()
                    emit(mapOf("type" to "walk", "generation" to token, "level" to PathGuide.CLEAR, "posture" to "tilted",
                        "text" to "Angkat HP sedikit agar jalan di depan terbaca.", "source" to source))
                }
                if (measured) {
                    history.addLast(clearance); if (history.size > 3) history.removeFirst()
                    val median = DoubleArray(5) { s -> history.map { it[s] }.sorted()[history.size / 2] }
                    var cue = PathGuide.decide(median)
                    // A stop needs two frames in a row: one wrong reading must not halt the walker.
                    if (cue.level == PathGuide.STOP && lastLevel != PathGuide.STOP) {
                        lastLevel = PathGuide.STOP
                        cue = PathGuide.Cue(PathGuide.CAUTION, cue.text.replaceFirst("Berhenti.", "Pelan."), cue.meters)
                    } else lastLevel = cue.level
                    val text = SceneReport.walkCue(cue, items, fieldOfView.toDouble())
                    val level = if (text.startsWith("Awas")) maxOf(cue.level, PathGuide.CAUTION) else cue.level
                    android.util.Log.i("IRIS", "Walk cue $source ${System.currentTimeMillis() - started} ms depth=${arNow != null || depth != null} level=$level " +
                        "sectors=${median.joinToString { "%.1f".format(it) }} items=${items.map { "${it.label}:${it.meters}" }}: $text")
                    if (walking && token == generation) {
                        // Beep every frame (instant). Speech only at announcement points: at the start,
                        // after ~2 m walked or a turn (ARCore pose), or at once when it gets worse.
                        beep.update(level)
                        val key = SceneReport.speech(cue, items)[0]
                        val hazard = if (key.startsWith("awas ")) key.removePrefix("awas ") else ""
                        val announce = announcer.decide(level, hazard, median[2] < PathGuide.FAR, arNow?.x ?: Double.NaN, arNow?.z ?: Double.NaN,
                            arNow?.heading ?: Double.NaN, System.currentTimeMillis())
                        emit(mapOf("type" to "walk", "generation" to token, "level" to level, "text" to text, "source" to source,
                            "announce" to announce, "urgent" to (level == PathGuide.STOP || hazard.isNotEmpty()),
                            "sectors" to median.toList(), "landmarks" to SceneReport.landmarks(items, fieldOfView.toDouble())))
                        if (level == PathGuide.STOP) haptic(250)
                    }
                }
                if (posture == Posture.LEVEL && gemmaModel.ready() && System.currentTimeMillis() - aroundAt > 20000 && checking.compareAndSet(false, true)) {
                    aroundAt = System.currentTimeMillis()
                    val photo = try { jpeg(image) } catch (error: Throwable) { checking.set(false); throw error }
                    val scene = GemmaService.Scene(photo, width, height, fieldOfView,
                        { boxes -> boxes.map { box -> arNow?.let { arSample(it, box, width, height) } ?: depth?.let { tips.sample(it.map, box, width, height) } } },
                        { PathGuide.decide(clearance) })
                    scout.execute {
                        try {
                            val checked = System.currentTimeMillis()
                            val around = gemma.surroundings(scene) { walking && token == generation }
                            android.util.Log.i("IRIS", "Surroundings ${System.currentTimeMillis() - checked} ms: ${around ?: "none"}")
                            if (around != null && walking && token == generation) {
                                emit(mapOf("type" to "hazard", "generation" to token, "text" to around))
                                if (around.startsWith("Awas")) haptic(400)
                            }
                        } catch (error: Throwable) { android.util.Log.w("IRIS", "Surroundings failed", error) }
                        finally { checking.set(false) }
                    }
                }
                image.recycle(); success = true; failures = 0
            } catch (error: Throwable) {
                android.util.Log.e("IRIS", "Walking cue failed", error)
                if (++failures >= 3 && token == generation) {
                    walking = false
                    emit(mapOf("type" to "error", "message" to "Pemanduan jalan berhenti. Kamera atau model belum siap."))
                }
            } finally { runCatching { metrics.record("walk", System.currentTimeMillis() - started, success) } }
            val rest = 400 - (System.currentTimeMillis() - started)
            if (rest > 0) Thread.sleep(rest)
        }
        latestDepth = null
        ar.onPreview = null
        if (useAr) { runCatching { ar.stop() }; onMain { cameraView?.bind() } }
    }
    /** Distance for a box (upright frame pixels) from ARCore depth: median of the box centre 40%. */
    private fun arSample(frame: ArDepth.Frame, box: RectF, width: Int, height: Int): Float? {
        val sx = frame.depthWidth.toFloat() / width; val sy = frame.depthHeight.toFloat() / height
        val left = ((box.left + box.width() * .3f) * sx).toInt().coerceIn(0, frame.depthWidth - 1)
        val right = ((box.right - box.width() * .3f) * sx).toInt().coerceIn(left, frame.depthWidth - 1)
        val top = ((box.top + box.height() * .3f) * sy).toInt().coerceIn(0, frame.depthHeight - 1)
        val bottom = ((box.bottom - box.height() * .3f) * sy).toInt().coerceIn(top, frame.depthHeight - 1)
        val values = ArrayList<Float>()
        for (y in top..bottom) for (x in left..right) frame.depth[y * frame.depthWidth + x].takeIf { it > 0f }?.let { values.add(it) }
        return if (values.isEmpty()) null else VisionMath.reliableDepth(values)
    }
    private fun onMain(action: () -> Unit) {
        val done = java.util.concurrent.CountDownLatch(1)
        main.post { try { action() } finally { done.countDown() } }
        done.await(2, TimeUnit.SECONDS)
    }
    /** YOLOv8n Open Images boxes as normalized scene items, each measured with [sample] (label, box). */
    private fun detect(image: Bitmap, input: VisionInput, sample: (String, RectF) -> Float?): List<SceneReport.Item> {
        input.load(image)
        val width = image.width.toDouble(); val height = image.height.toDouble()
        return objects.detect(input).map {
            SceneReport.Item.of(it.label, it.box.left / width, it.box.top / height, it.box.right / width, it.box.bottom / height,
                sample(it.label, it.box)?.toDouble()?.let { meters -> Math.round(meters * 10) / 10.0 })
        }
    }
    /**
     * One photo for Gemma plus its TIPSv2 depth map. The depth model runs on [depthWorker]
     * (CPU) while Gemma reads the photo on the GPU; measuring waits for it only afterwards.
     * Detector boxes go to Gemma as hints, as in Vision Assist's grounded Q&A path.
     */
    private fun spatialScene(token: Int): GemmaService.Scene {
        check(token == generation) { "Pengukuran dibatalkan." }
        val image = snapshot()
        val width = image.width; val height = image.height
        val photo = try { jpeg(image) } catch (error: Throwable) { image.recycle(); throw error }
        val hints = runCatching { SceneReport.hints(detect(image, vision) { _, _ -> null }, fieldOfView.toDouble()) }.getOrDefault("")
        val pending = depthWorker.submit<FloatArray> {
            val started = System.currentTimeMillis()
            try { tips.infer(image).also { android.util.Log.i("IRIS", "TIPSv2 depth ${System.currentTimeMillis() - started} ms") } }
            finally { image.recycle() }
        }
        return GemmaService.Scene(photo, width, height, fieldOfView,
            { boxes -> val map = await(pending); boxes.map { tips.sample(map, it, width, height) } },
            { tips.cue(await(pending)) }, hints)
    }
    private fun textReading(): GemmaService.Reading {
        val image = snapshot()
        try {
            val text = Tasks.await(ocr.process(InputImage.fromBitmap(image, 0)), 15, TimeUnit.SECONDS).text.take(1600)
            val fallback = if (text.isBlank()) "Tulisan belum terbaca. Dekatkan kamera dan tahan stabil." else "Tulisan yang terbaca: $text"
            return GemmaService.Reading(jpeg(image), text, fallback)
        } finally { image.recycle() }
    }
    /** 512 px: at 768 px Gemma's encoder upscaled to ~2400 patches and prefill took seconds. */
    private fun jpeg(image: Bitmap): ByteArray {
        val scale = minOf(1f, 512f / maxOf(image.width, image.height))
        val resized = if (scale < 1f) Bitmap.createScaledBitmap(image, (image.width * scale).toInt(), (image.height * scale).toInt(), true) else image
        try { return ByteArrayOutputStream().use { resized.compress(Bitmap.CompressFormat.JPEG, 85, it); it.toByteArray() } }
        finally { if (resized !== image) resized.recycle() }
    }
    fun receiveFrame(bitmap: Bitmap, capturedAt: Long) {
        if (!foreground) { bitmap.recycle(); return }
        synchronized(frameLock) { frame?.recycle(); frame = bitmap; frameAt = capturedAt }
    }
    private fun <T> await(future: Future<T>): T =
        try { future.get() } catch (error: ExecutionException) { throw error.cause ?: error }
    private fun snapshot(): Bitmap {
        repeat(30) {
            val current = synchronized(frameLock) {
                if (foreground && System.currentTimeMillis() - frameAt <= 2500) frame?.copy(Bitmap.Config.ARGB_8888, false) else null
            }
            if (current != null) return current
            Thread.sleep(50)
        }
        error("Kamera belum siap. Tunggu sebentar lalu coba lagi.")
    }
    fun clearFrame() { synchronized(frameLock) { frame?.recycle(); frame = null; frameAt = 0 } }
    @Suppress("DEPRECATION") private fun haptic(millis: Long = 35) { (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.vibrate(VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE)) }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) { val allowed = permission(Manifest.permission.CAMERA); if (allowed) cameraView?.bind(); cameraPermissionResult?.success(allowed); cameraPermissionResult = null; emit(mapOf("type" to "ready")) }
        if (requestCode == 102) { microphoneResult?.success(permission(Manifest.permission.RECORD_AUDIO)); microphoneResult = null }
    }
    @Deprecated("Platform API") override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 103) {
            val result = exportResult; exportResult = null
            try { val uri = data?.data; if (resultCode == RESULT_OK && uri != null) { contentResolver.openOutputStream(uri)?.use { it.write(metrics.bytes()) } ?: error("Berkas tidak dapat dibuka."); result?.success("Metrik disimpan.") } else result?.success("Ekspor dibatalkan.") }
            catch (_: Exception) { result?.error("export", "Ekspor gagal.", null) }
        }
    }
    /** The activity handles rotation itself (configChanges), so the camera is rebound here. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!walking) cameraView?.rebind()
    }
    override fun onResume() {
        super.onResume(); foreground = true
        (getSystemService(SENSOR_SERVICE) as? android.hardware.SensorManager)?.let { sensors ->
            sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR)?.let {
                sensors.registerListener(headingListener, it, android.hardware.SensorManager.SENSOR_DELAY_UI)
            }
        }
    }
    override fun onPause() { (getSystemService(SENSOR_SERVICE) as? android.hardware.SensorManager)?.unregisterListener(headingListener); yaw = Double.NaN; tilt = Double.NaN; foreground = false; if (initialized) { walking = false; generation++; speech.stop(); gpt.cancel(); gemma.cancel(); clearFrame() }; super.onPause() }
    override fun onDestroy() {
        if (initialized) {
            walking = false; generation++; downloadToken++; gpt.cancel(); gemma.cancel(); speech.stop()
            depthWorker.shutdown(); walker.shutdown(); scout.shutdown(); downloader.shutdown()
            worker.execute { tips.close(); ar.close(); beep.close(); objects.close(); vision.close(); walkVision.close(); faces.close(); gemma.close(); speech.close(); ocr.close() }; worker.shutdown(); clearFrame()
        }
        super.onDestroy()
    }
}
