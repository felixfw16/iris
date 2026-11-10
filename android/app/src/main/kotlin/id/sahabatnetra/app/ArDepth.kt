package id.sahabatnetra.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.Image
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.NotYetAvailableException
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * ARCore Depth API as a software stand-in for the iPhone LiDAR used by Vision Assist: metric
 * depth from camera motion at camera frame rate, no neural network (TIPSv2 took ~5 s per map).
 * While it runs ARCore owns the back camera, so CameraX must be released first.
 *
 * ARCore needs a GL texture even when nothing is drawn, so all calls run on one thread that
 * holds an off-screen EGL context.
 */
class ArDepth(private val activity: Activity) : AutoCloseable {
    /**
     * Upright RGB frame plus upright maps, [depthWidth] x [depthHeight], 0 = unknown:
     * [depth] in metres along the view (for objects), [obstacles] as horizontal metres to points
     * between 12 cm and 2 m above the floor (for the walking cue; the floor itself is removed).
     */
    class Frame(val image: Bitmap, val depth: FloatArray, val obstacles: FloatArray, val depthWidth: Int, val depthHeight: Int,
                /** Camera position on the floor plane (metres) and heading (degrees), from the ARCore pose. */
                val x: Double, val z: Double, val heading: Double)

    private val thread = Executors.newSingleThreadScheduledExecutor()
    // Depth from motion needs consecutive camera frames: keep calling update() at ~30 fps,
    // not only when IRIS wants a cue (a 0.5 s gap left depth NotYetAvailable forever on the Pad 6).
    private var pump: ScheduledFuture<*>? = null
    private var session: Session? = null
    private var egl: Triple<EGLDisplay, EGLContext, EGLSurface>? = null
    private var rotation = 90
    private var cameraId = ""
    private var empty = 0
    private var previewAt = 0L
    /** Live preview at ~10 fps: a sensor-orientation JPEG plus the clockwise rotation to show it upright. */
    @Volatile var onPreview: ((ByteArray, Int) -> Unit)? = null

    /** Supported devices only (the Xiaomi Pad 6 is on Google's Depth API list); others keep TIPSv2. */
    fun supported(): Boolean = runCatching {
        ArCoreApk.getInstance().checkAvailability(activity).isSupported
    }.getOrDefault(false)

    fun start(): Unit = run {
        if (session != null) return@run
        check(ArCoreApk.getInstance().requestInstall(activity, true) == ArCoreApk.InstallStatus.INSTALLED) {
            "Layanan Google Play untuk AR belum terpasang. Setujui pemasangannya lalu coba lagi."
        }
        makeContext()
        val created = Session(activity)
        check(created.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) { created.close(); "Perangkat ini tidak mendukung ARCore Depth." }
        created.configure(Config(created).apply {
            depthMode = Config.DepthMode.AUTOMATIC
            focusMode = Config.FocusMode.AUTO
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            lightEstimationMode = Config.LightEstimationMode.DISABLED
            planeFindingMode = Config.PlaneFindingMode.DISABLED
        })
        val texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        created.setCameraTextureName(texture)
        cameraId = created.cameraConfig.cameraId
        rotation = uprightRotation(cameraId)
        created.resume()
        session = created
        empty = 0
        pump = thread.scheduleWithFixedDelay({ runCatching { pumpFrame() } }, 33, 33, TimeUnit.MILLISECONDS)
    }

    /** Latest frame, or null while ARCore is still estimating depth (move the phone a little). */
    fun capture(): Frame? = run {
        val active = checkNotNull(session) { "ARCore belum berjalan." }
        val frame = active.update()
        rotation = uprightRotation(cameraId) // the tablet may have been turned since the last frame
        val image = try { frame.acquireCameraImage() } catch (_: NotYetAvailableException) { waiting("camera image", frame.camera.trackingState); return@run null }
        val bitmap = image.use { upright(decode(it)) }
        val depthImage = try { frame.acquireDepthImage16Bits() } catch (_: NotYetAvailableException) { bitmap.recycle(); waiting("depth", frame.camera.trackingState); return@run null }
        empty = 0
        depthImage.use { depth ->
            val width = depth.width; val height = depth.height
            val raw = readDepth(depth)
            // Intrinsics are for the CPU image; the depth map covers the same view at lower resolution.
            val intrinsics = frame.camera.imageIntrinsics
            val scale = width.toFloat() / intrinsics.imageDimensions[0]
            val focal = intrinsics.focalLength; val principal = intrinsics.principalPoint
            val cameraPose = frame.camera.pose
            val pose = FloatArray(16).also { cameraPose.toMatrix(it, 0) }
            // The camera looks down its -Z axis; its heading on the floor plane is that direction's angle.
            val axis = cameraPose.zAxis
            val heading = Math.toDegrees(Math.atan2(-axis[0].toDouble(), -axis[2].toDouble()))
            val obstacles = FloorFilter.obstacles(raw, width, height, focal[0] * scale, focal[1] * scale,
                principal[0] * scale, principal[1] * scale, pose)
            val (upright, uprightWidth, uprightHeight) = turn(raw, width, height)
            Frame(bitmap, upright, turn(obstacles, width, height).first, uprightWidth, uprightHeight,
                cameraPose.tx().toDouble(), cameraPose.tz().toDouble(), heading)
        }
    }

    /** Keeps ARCore fed with consecutive frames and sends the live preview. */
    private fun pumpFrame() {
        val frame = session?.update() ?: return
        val listener = onPreview ?: return
        val now = System.currentTimeMillis()
        if (now - previewAt < 100) return
        previewAt = now
        val image = try { frame.acquireCameraImage() } catch (_: NotYetAvailableException) { return }
        val bytes = image.use { jpeg(it, 60) }
        listener(bytes, rotation)
    }

    /** Logs every 20th empty frame, e.g. depth waits for camera motion while tracking. */
    private fun waiting(what: String, tracking: Any) {
        if (empty++ % 20 == 0) android.util.Log.i("IRIS", "ARCore waiting for $what (tracking=$tracking, empty=$empty)")
    }

    fun stop(): Unit = run { pump?.cancel(false); pump = null; session?.pause(); session?.close(); session = null }

    override fun close() { runCatching { stop() }; run { releaseContext() }; thread.shutdown() }

    private fun <T> run(action: () -> T): T =
        try { thread.submit(action).get() } catch (error: ExecutionException) { throw error.cause ?: error }

    /** CPU images come in sensor orientation; rotate them like CameraX does for portrait use. */
    private var sensorOrientation: Int? = null
    private fun uprightRotation(cameraId: String): Int {
        val sensor = sensorOrientation ?: (activity.getSystemService(CameraManager::class.java)
            .getCameraCharacteristics(cameraId).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90).also { sensorOrientation = it }
        @Suppress("DEPRECATION") val display = activity.windowManager.defaultDisplay.rotation * 90
        return (sensor - display + 360) % 360
    }

    private fun upright(bitmap: Bitmap): Bitmap {
        if (rotation == 0) return bitmap
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    private fun readDepth(image: Image): FloatArray {
        val plane = image.planes[0]
        val buffer = plane.buffer.order(ByteOrder.nativeOrder())
        val width = image.width; val height = image.height
        val raw = FloatArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            // DEPTH16 on the Pad 6: the top 3 bits are confidence, the low 13 bits are millimetres
            // (reading all 16 bits added multiples of 8.19 m: a 5.5 m wall came out as 13.7 m).
            raw[y * width + x] = (buffer.getShort(y * plane.rowStride + x * plane.pixelStride).toInt() and 0x1FFF) / 1000f
        }
        return raw
    }

    /** Rotates a sensor-orientation map to upright, like [upright] does for the image. */
    private fun turn(raw: FloatArray, width: Int, height: Int): Triple<FloatArray, Int, Int> = when (rotation) {
        90 -> Triple(FloatArray(width * height) { i -> val x = i % height; val y = i / height; raw[(height - 1 - x) * width + y] }, height, width)
        270 -> Triple(FloatArray(width * height) { i -> val x = i % height; val y = i / height; raw[x * width + (width - 1 - y)] }, height, width)
        180 -> Triple(FloatArray(width * height) { i -> raw[width * height - 1 - i] }, width, height)
        else -> Triple(raw, width, height)
    }

    /**
     * YUV_420_888 to JPEG through the platform encoder (native): a per-pixel Kotlin loop took
     * hundreds of milliseconds per 640x480 frame and made walking mode lag.
     */
    private fun jpeg(image: Image, quality: Int): ByteArray {
        val width = image.width; val height = image.height
        val (yPlane, uPlane, vPlane) = Triple(image.planes[0], image.planes[1], image.planes[2])
        val nv21 = ByteArray(width * height * 3 / 2)
        val y = yPlane.buffer.duplicate()
        if (yPlane.rowStride == width) y.get(nv21, 0, width * height)
        else for (row in 0 until height) { y.position(row * yPlane.rowStride); y.get(nv21, row * width, width) }
        val u = uPlane.buffer.duplicate(); val v = vPlane.buffer.duplicate()
        var out = width * height
        for (row in 0 until height / 2) for (col in 0 until width / 2) {
            nv21[out++] = v.get(row * vPlane.rowStride + col * vPlane.pixelStride)
            nv21[out++] = u.get(row * uPlane.rowStride + col * uPlane.pixelStride)
        }
        return ByteArrayOutputStream().use {
            YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), quality, it)
            it.toByteArray()
        }
    }

    private fun decode(image: Image): Bitmap {
        val bytes = jpeg(image, 85)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun makeContext() {
        if (egl != null) return
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0)
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "Konteks grafis ARCore tidak dapat dibuat." }
        egl = Triple(display, context, surface)
    }

    private fun releaseContext() {
        val (display, context, surface) = egl ?: return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, context); EGL14.eglTerminate(display)
        egl = null
    }
}
