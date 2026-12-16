package com.mfa.iris

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class ModelFiles(private val context: Context) {
    companion object {
        val names = linkedMapOf("objects" to "objects_oiv7.onnx", "objectLabels" to "objects_labels.json",
            "face" to "mobilefacenet.tflite", "speech" to "ggml-tiny.bin",
            "depth" to "depth_yolo26n.onnx", "qwen" to "qwen35_0_8b_iris.litertlm",
            "agentWorld" to "agent_world.onnx", "agentVocab" to "agent_world_vocab.bin", "agentVocabNames" to "agent_world_vocab.json")
        /** Models earlier APKs copied here that are no longer used: scene pipeline and TIPSv2 depth. */
        private val RETIRED = listOf("scene_fastsam_s.onnx", "scene_mobilesam_encoder.onnx", "scene_mobilesam_decoder.onnx",
            "depth_tipsv2_b14_336_int8.onnx")
    }
    private val available by lazy { context.assets.list("models")?.toSet() ?: emptySet() }
    private val verified = mutableSetOf<String>()
    private var pruned = false
    private val manifest by lazy { JSONObject(context.assets.open("models/manifest.json").bufferedReader().use { it.readText() }) }
    private val markers by lazy { context.getSharedPreferences("model_files", Context.MODE_PRIVATE) }
    // Changes on every APK install/update, so a new APK always forces a full SHA-256 check.
    @Suppress("DEPRECATION")
    private val installStamp by lazy { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }
    fun status(): Map<String, Boolean> = names.mapValues { available.contains(it.value) && available.contains("manifest.json") }
    @Synchronized fun file(id: String): File {
        val name = names[id] ?: error("Model tidak dikenal.")
        check(available.contains(name)) { "Model $id belum dipasang. Pasang APK lengkap dengan paket model." }
        val folder = File(context.noBackupFilesDir, "models").apply { mkdirs() }
        // Copies of models a newer APK no longer ships only take space. Only these names: the
        // folder also holds the downloaded Gemma, and deleting every unknown file deleted it.
        if (!pruned) {
            pruned = true
            RETIRED.forEach { name -> listOf(File(folder, name), File(folder, "$name.part")).filter { it.exists() }.forEach { it.delete() }; markers.edit().remove(name).apply() }
        }
        val file = File(folder, name)
        if (verified.contains(name) && file.exists()) return file
        val expected = manifest.getJSONObject(id).getString("sha256")
        // A full hash of the larger model files took seconds on every cold start. After one
        // successful check, a marker tied to the hash, APK install time, file size and mtime
        // lets later launches skip it. Any change to the APK or the file re-runs the full check.
        if (file.exists() && markers.getString(name, null) == marker(expected, file)) {
            verified.add(name); return file
        }
        if (!file.exists() || digest(file) != expected) {
            val partial = File(folder, "$name.part")
            context.assets.open("models/$name").use { input -> partial.outputStream().use { input.copyTo(it) } }
            check(digest(partial) == expected) { "Pemeriksaan integritas model $id gagal." }
            check(partial.renameTo(file)) { "Tidak dapat memasang model $id." }
        }
        markers.edit().putString(name, marker(expected, file)).apply()
        verified.add(name)
        return file
    }
    private fun marker(expected: String, file: File) = "$expected:$installStamp:${file.length()}:${file.lastModified()}"
    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream -> val buffer = ByteArray(65536); while (true) { val count = stream.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) } }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
