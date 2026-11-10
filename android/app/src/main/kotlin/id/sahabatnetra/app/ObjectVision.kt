package id.sahabatnetra.app

import android.graphics.RectF
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONArray

data class SeenObject(val label: String, val score: Float, val box: RectF, var meters: Float? = null) {
    fun map(width: Int): Map<String, Any?> = mapOf("label" to label, "confidence" to score.toDouble(), "position" to VisionMath.position(box.centerX() / width), "meters" to meters?.toDouble(), "box" to listOf(box.left.toDouble(), box.top.toDouble(), box.right.toDouble(), box.bottom.toDouble()))
}

/** Runs YOLOv8n OIV7 on a [VisionInput] tensor that depth may read at the same time. */
class ObjectVision(private val models: ModelFiles) : AutoCloseable {
    private val runtime = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null
    private val labels by lazy {
        val array = JSONArray(models.file("objectLabels").readText())
        check(array.length() == ObjectDecoder.CLASSES) { "Label model objek tidak sesuai." }
        List(array.length()) { array.getString(it) }
    }

    /** Loads the session and labels ahead of the first scan; safe to call repeatedly. */
    @Synchronized fun prepare(): OrtSession {
        labels.size
        return session ?: OrtSession.SessionOptions().use { options ->
            // Two threads match the two performance cores on the Redmi test device.
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            runtime.createSession(models.file("objects").absolutePath, options).also { session = it }
        }
    }

    fun detect(input: VisionInput): List<SeenObject> {
        val active = prepare()
        val geometry = input.geometry
        return input.tensor(runtime).use { tensor ->
            active.run(mapOf(active.inputNames.first() to tensor)).use { result ->
                val output = result[0] as OnnxTensor
                check(output.info.shape.contentEquals(longArrayOf(1, 605, 8400))) { "Format model objek tidak sesuai." }
                ObjectDecoder.decode(output.floatBuffer, geometry).map {
                    SeenObject(labels[it.classId], it.score, RectF(it.left, it.top, it.right, it.bottom))
                }
            }
        }
    }

    @Synchronized override fun close() { session?.close(); session = null }
}
