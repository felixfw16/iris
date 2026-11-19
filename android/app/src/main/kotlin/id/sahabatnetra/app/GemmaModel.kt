package id.sahabatnetra.app

import android.content.Context
import android.os.StatFs
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Gemma 4 E2B (2.59 GB) is too large to ship inside the APK, so it is
 * downloaded once on explicit request, pinned to one Hugging Face revision and checked
 * with SHA-256. After that it runs fully offline.
 */
class GemmaModel(context: Context) {
    companion object {
        const val NAME = "gemma-4-E2B-it.litertlm"
        const val SIZE = 2_588_147_712L
        const val SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
        private const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/" +
            "3d48132a00cf76de57d926de30f5c5c5ed9b8c0d/$NAME"
    }
    private val folder = File(context.noBackupFilesDir, "models")
    private val external = context.getExternalFilesDir(null)
    val file = File(folder, NAME)
    private val partial = File(folder, "$NAME.part")
    private val markers = context.getSharedPreferences("model_files", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true).build()

    /** Cheap check for the UI: no hashing, only the marker written after a full verification. */
    fun ready() = file.length() == SIZE && markers.getString(NAME, null) == marker()
    fun downloadedBytes() = if (ready()) SIZE else partial.length()

    /** Returns the verified model file; hashes once per file change (a few seconds). */
    @Synchronized fun verified(): File {
        if (ready()) return file
        check(file.length() == SIZE) { "Model Gemma belum diunduh. Buka Pengaturan lalu unduh Gemma 4." }
        if (digest(file) != SHA256) { file.delete(); error("Berkas Gemma rusak. Unduh ulang dari Pengaturan.") }
        markers.edit().putString(NAME, marker()).apply()
        return file
    }

    /** Resumable download into a .part file; [progress] gets (received, total). */
    @Synchronized fun download(progress: (Long, Long) -> Unit, isCurrent: () -> Boolean): File {
        if (ready()) return file
        folder.mkdirs()
        if (file.length() == SIZE) return verified()
        if (partial.length() == SIZE) return install()
        // Development shortcut: a copy pushed over USB (adb push ... /sdcard/Android/data/id.sahabatnetra.app/files/)
        // is imported instead of downloading 2.6 GB again; install() still checks its SHA-256.
        val pushed = external?.let { File(it, NAME) }?.takeIf { it.length() == SIZE }
        if (pushed != null) {
            progress(0, SIZE)
            pushed.inputStream().use { source -> FileOutputStream(partial, false).use { source.copyTo(it, 1 shl 20) } }
            pushed.delete()
            progress(SIZE, SIZE)
            return install()
        }
        val have = partial.length().takeIf { it in 1 until SIZE } ?: 0L.also { partial.delete() }
        // Keep 300 MB spare so the phone does not run completely out of storage.
        check(StatFs(folder.path).availableBytes >= SIZE - have + 300L * 1024 * 1024) {
            "Penyimpanan tidak cukup. Gemma 4 memerlukan sekitar 2,9 GB ruang kosong."
        }
        val request = Request.Builder().url(URL).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val call = client.newCall(request)
        try {
            call.execute().use { response ->
                check(response.isSuccessful) { "Unduhan Gemma gagal (HTTP ${response.code}). Coba lagi nanti." }
                // A server that ignores Range sends the whole file again: start from zero.
                val append = have > 0 && response.code == 206
                var received = if (append) have else 0L
                val body = checkNotNull(response.body) { "Unduhan Gemma kosong." }
                FileOutputStream(partial, append).use { sink ->
                    body.byteStream().use { source ->
                        val buffer = ByteArray(1 shl 16)
                        var reported = -1L
                        while (true) {
                            if (!isCurrent()) { call.cancel(); error("Unduhan Gemma dijeda. Tekan unduh lagi untuk melanjutkan.") }
                            val count = source.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                            received += count
                            val step = received * 100 / SIZE
                            if (step != reported) { reported = step; progress(received, SIZE) }
                        }
                    }
                }
            }
        } catch (error: IOException) {
            error("Koneksi terputus. Tekan unduh lagi untuk melanjutkan dari ${partial.length() * 100 / SIZE}%.")
        }
        check(partial.length() == SIZE) { "Unduhan Gemma belum lengkap. Tekan unduh lagi untuk melanjutkan." }
        return install()
    }

    private fun install(): File {
        if (digest(partial) != SHA256) { partial.delete(); error("Pemeriksaan integritas Gemma gagal. Unduh ulang.") }
        check(partial.renameTo(file)) { "Tidak dapat memasang model Gemma." }
        markers.edit().putString(NAME, marker()).apply()
        return file
    }

    fun delete() { file.delete(); partial.delete(); markers.edit().remove(NAME).apply() }

    private fun marker() = "$SHA256:${file.length()}:${file.lastModified()}"
    private fun digest(target: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { stream -> val buffer = ByteArray(1 shl 16); while (true) { val count = stream.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) } }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
