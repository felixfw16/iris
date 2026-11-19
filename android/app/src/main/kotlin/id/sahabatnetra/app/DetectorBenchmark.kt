package id.sahabatnetra.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.BitmapFactory
import java.io.File
import java.nio.FloatBuffer

/**
 * Thesis measurement, started only from adb:
 *   adb shell am start -n id.sahabatnetra.app/.MainActivity --ez benchmark true
 * Times one detector pass (tensor + session.run) of YOLOv8n OIV7 and YOLO-World on bench.jpg in the app's
 * external files folder, for each thread setting, and logs "IRIS Bench ..." lines. Extra ONNX files pushed to
 * that folder (world24.onnx, ...) are timed too, with their text slot count read from the input shape.
 */
object DetectorBenchmark {
    private const val WARMUP = 3
    private const val RUNS = 20
    private const val COOLDOWN_MS = 30_000L

    fun run(context: Context, models: ModelFiles) {
        val folder = context.getExternalFilesDir(null) ?: return
        val photo = File(folder, "bench.jpg").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
            ?: return log("bench.jpg tidak ada di ${folder.path}")
        val runtime = OrtEnvironment.getEnvironment()
        val input = VisionInput().load(photo)
        val files = listOf("yolov8n-oiv7" to models.file("objects"), "world8" to models.file("agentWorld")) +
            (folder.listFiles { f -> f.name.endsWith(".onnx") }?.sortedBy { it.name }?.map { it.nameWithoutExtension to it } ?: emptyList())
        log("start ${photo.width}x${photo.height}, ${Runtime.getRuntime().availableProcessors()} core")
        for ((name, file) in files) for (threads in listOf(2, 4)) {
            runCatching {
                OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(threads); options.setInterOpNumThreads(1)
                    runtime.createSession(file.absolutePath, options).use { session -> time(runtime, session, input, "$name cpu$threads") }
                }
            }.onFailure { log("$name cpu$threads gagal: ${it.message}") }
        }
        // XNNPACK execution provider, the faster CPU path in ONNX Runtime Android.
        for ((name, file) in files) runCatching {
            OrtSession.SessionOptions().use { options ->
                options.addXnnpack(mapOf("intra_op_num_threads" to "4")); options.setIntraOpNumThreads(1)
                runtime.createSession(file.absolutePath, options).use { session -> time(runtime, session, input, "$name xnnpack4") }
            }
        }.onFailure { log("$name xnnpack gagal: ${it.message}") }
        input.close(); photo.recycle()
        log("selesai")
    }

    private fun time(runtime: OrtEnvironment, session: OrtSession, input: VisionInput, label: String) {
        Thread.sleep(COOLDOWN_MS) // the first run heated the tablet and tripled every later time
        val textShape = session.inputInfo["text"]?.info?.let { (it as ai.onnxruntime.TensorInfo).shape }
        val ms = ArrayList<Long>()
        repeat(WARMUP + RUNS) { i ->
            val started = System.nanoTime()
            input.tensor(runtime).use { pixels ->
                val feeds = if (textShape == null) mapOf(session.inputNames.first() to pixels) else {
                    val count = (textShape[1] * textShape[2]).toInt()
                    val text = OnnxTensor.createTensor(runtime, FloatBuffer.wrap(FloatArray(count) { .044f }), textShape)
                    mapOf("image" to pixels, "text" to text)
                }
                try { session.run(feeds).close() } finally { feeds.values.filter { it !== pixels }.forEach { it.close() } }
            }
            if (i >= WARMUP) ms += (System.nanoTime() - started) / 1_000_000
        }
        ms.sort()
        log("$label: median ${ms[ms.size / 2]} ms, min ${ms.first()}, p90 ${ms[(ms.size * 9) / 10]} (n=${ms.size}, slot ${textShape?.get(1) ?: "-"})")
    }

    private fun log(message: String) { android.util.Log.i("IRIS", "Bench $message") }
}
