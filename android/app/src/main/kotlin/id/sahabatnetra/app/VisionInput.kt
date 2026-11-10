package id.sahabatnetra.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * One letterboxed RGB/255 NCHW [1,3,640,640] tensor (gray 114 padding) shared by the
 * object and depth models. Both models use the same official Ultralytics preprocessing,
 * so a camera frame is converted once instead of once per model.
 *
 * Buffers are allocated once and reused; the instance is not thread-safe for [load],
 * but the loaded tensor may be read by several ONNX sessions at the same time.
 */
class VisionInput {
    companion object {
        private const val SIZE = ObjectDecoder.SIZE
        private const val AREA = SIZE * SIZE
        private const val PAD = 114f / 255f
        private val SHAPE = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())
    }

    private val data = FloatArray(3 * AREA)
    // Direct buffer: ONNX Runtime reads it without an extra native copy per inference.
    private val buffer: FloatBuffer = ByteBuffer.allocateDirect(3 * AREA * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var scaled: Bitmap? = null
    private var pixels = IntArray(0)

    var geometry: ObjectDecoder.Geometry = ObjectDecoder.letterbox(SIZE, SIZE)
        private set

    fun load(bitmap: Bitmap): VisionInput {
        val g = ObjectDecoder.letterbox(bitmap.width, bitmap.height)
        val target = scaled?.takeIf { it.width == g.width && it.height == g.height && !it.isRecycled }
            ?: Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888).also { scaled?.recycle(); scaled = it }
        // Bilinear resize into a reused bitmap (equivalent to createScaledBitmap(filter = true)).
        Canvas(target).drawBitmap(bitmap, null, Rect(0, 0, g.width, g.height), paint)
        if (pixels.size != g.width * g.height) pixels = IntArray(g.width * g.height)
        target.getPixels(pixels, 0, g.width, 0, 0, g.width, g.height)

        java.util.Arrays.fill(data, PAD)
        var source = 0
        for (row in 0 until g.height) {
            var index = (row + g.top) * SIZE + g.left
            for (column in 0 until g.width) {
                val pixel = pixels[source++]
                data[index] = ((pixel shr 16) and 255) / 255f
                data[AREA + index] = ((pixel shr 8) and 255) / 255f
                data[2 * AREA + index] = (pixel and 255) / 255f
                index++
            }
        }
        buffer.clear()
        buffer.put(data)
        buffer.clear()
        geometry = g
        return this
    }

    /** Wraps the shared buffer; closing the tensor does not free the buffer. */
    fun tensor(runtime: OrtEnvironment): OnnxTensor {
        // duplicate(): each session gets its own position, so parallel readers never race.
        val view = buffer.duplicate()
        view.clear()
        return OnnxTensor.createTensor(runtime, view, SHAPE)
    }

    fun close() { scaled?.recycle(); scaled = null }
}
