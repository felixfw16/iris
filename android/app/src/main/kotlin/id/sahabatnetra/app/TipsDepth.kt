package id.sahabatnetra.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.RectF
import java.nio.FloatBuffer

/**
 * TIPSv2-B/14 DPT metric depth (NYU Depth V2 head, indoor), INT8 weights, for Gemma's boxes.
 * The Gemma Guide article measures objects with this model; YOLO26n-depth placed indoor
 * objects metres too far on the test tablet. Contract (scripts/prepare_tips_depth.py):
 * RGB /255 NCHW [1,3,336,336], direct resize without crop or normalization -> metres [1,1,336,336]. 336 px is ~2x faster than 448 px for walking mode at 7-10% median difference.
 */
class TipsDepth(private val models: ModelFiles) : AutoCloseable {
    companion object { const val SIZE = 336 }
    private val runtime = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null

    @Synchronized fun prepare(): OrtSession = session ?: OrtSession.SessionOptions().use { options ->
        // Runs on the CPU while Gemma uses the GPU, so it may take the performance cores.
        options.setIntraOpNumThreads(4)
        options.setInterOpNumThreads(1)
        runtime.createSession(models.file("tips").absolutePath, options).also { session = it }
    }

    /**
     * Depth scale from [calibrate] (true / predicted metres at a known distance). TIPSv2 was
     * trained on NYU's camera; the tablet's lens and crop shift its metric scale.
     */
    @Volatile var scale = 1f

    /** The centred square of a frame that TIPSv2 sees: (left, top, side) in frame pixels. */
    private fun crop(width: Int, height: Int): Triple<Int, Int, Int> {
        val side = minOf(width, height)
        return Triple((width - side) / 2, (height - side) / 2, side)
    }

    /**
     * Depth in metres for the centred square of [image], SIZE x SIZE. Earlier builds squeezed
     * the 3:4 portrait frame into a square, which distorted the room and the predicted depth.
     */
    @Synchronized fun infer(image: Bitmap): FloatArray {
        val raw = inferRaw(image)
        val factor = scale
        if (factor != 1f) for (i in raw.indices) raw[i] *= factor
        return raw
    }

    @Synchronized private fun inferRaw(image: Bitmap): FloatArray {
        val active = prepare()
        val (left, top, side) = crop(image.width, image.height)
        val square = Bitmap.createBitmap(image, left, top, side, side)
        val scaled = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
        if (square !== image && square !== scaled) square.recycle()
        val pixels = IntArray(SIZE * SIZE)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== image) scaled.recycle()
        val area = SIZE * SIZE
        val data = FloatArray(3 * area)
        for (i in 0 until area) {
            val pixel = pixels[i]
            data[i] = ((pixel shr 16) and 255) / 255f
            data[area + i] = ((pixel shr 8) and 255) / 255f
            data[2 * area + i] = (pixel and 255) / 255f
        }
        return OnnxTensor.createTensor(runtime, FloatBuffer.wrap(data), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            active.run(mapOf(active.inputNames.first() to tensor)).use { result ->
                val output = result[0] as OnnxTensor
                check(output.info.shape.contentEquals(longArrayOf(1, 1, SIZE.toLong(), SIZE.toLong()))) { "Ukuran keluaran TIPSv2 tidak sesuai." }
                FloatArray(area).also { output.floatBuffer.get(it) }
            }
        }
    }

    /**
     * Scale factor for a wall [meters] straight ahead: median of the centre 20% of three
     * unscaled maps. Returns true / predicted, kept within 0.5-2 to reject a bad aim.
     */
    fun calibrate(images: List<Bitmap>, meters: Double): Float {
        val readings = images.mapNotNull { image ->
            val map = inferRaw(image)
            val values = ArrayList<Float>()
            for (y in SIZE * 2 / 5 until SIZE * 3 / 5) for (x in SIZE * 2 / 5 until SIZE * 3 / 5) values.add(map[y * SIZE + x])
            VisionMath.median(values)
        }
        val predicted = VisionMath.median(readings) ?: error("Dinding belum terbaca. Arahkan kamera tegak lurus ke dinding.")
        val factor = (meters / predicted).toFloat()
        check(factor in .5f..2f) { "Hasil kalibrasi tidak wajar (${"%.2f".format(factor)}). Pastikan jarak ke dinding tepat ${meters} meter." }
        return factor
    }

    /** Distance for a box in frame pixels: centre 40% of the box, within the square TIPSv2 sees. */
    fun sample(map: FloatArray, box: RectF, width: Int, height: Int): Float? {
        val (offX, offY, side) = crop(width, height)
        val s = SIZE.toFloat() / side
        val centerX = (box.centerX() - offX) * s; val centerY = (box.centerY() - offY) * s
        if (centerX !in 0f..SIZE.toFloat() || centerY !in 0f..SIZE.toFloat()) return null
        val left = ((box.left + box.width() * .3f - offX) * s).toInt().coerceIn(0, SIZE - 1)
        val right = ((box.right - box.width() * .3f - offX) * s).toInt().coerceIn(left, SIZE - 1)
        val top = ((box.top + box.height() * .3f - offY) * s).toInt().coerceIn(0, SIZE - 1)
        val bottom = ((box.bottom - box.height() * .3f - offY) * s).toInt().coerceIn(top, SIZE - 1)
        val values = ArrayList<Float>()
        for (y in top..bottom) for (x in left..right) values.add(map[y * SIZE + x])
        return VisionMath.reliableDepth(values)
    }

    /** Walking cue (straight, steer, stop) from a map returned by [infer]. */
    fun cue(map: FloatArray): PathGuide.Cue = PathGuide.cue(map, SIZE)

    @Synchronized override fun close() { session?.close(); session = null }
}
