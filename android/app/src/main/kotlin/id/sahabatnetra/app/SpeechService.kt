package id.sahabatnetra.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.AudioAttributes
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

class SpeechService(private val context: Context, private val models: ModelFiles, private val notify: (String) -> Unit) : AutoCloseable {
    private var tts: TextToSpeech? = null
    @Volatile var ready = false; private set
    private var initialized = false
    private val recording = AtomicBoolean(false)
    private val recordingEpoch = AtomicInteger(0)
    // Set when the hold-to-talk button is released: end the utterance now and transcribe it.
    private val finishing = AtomicBoolean(false)
    private var whisperContext = 0L
    private val main = Handler(Looper.getMainLooper())
    private companion object {
        val BIASING = arrayListOf("pandu saya jalan", "berhenti", "di depan saya", "di depan saya ada apa", "ada apa di depan", "seberapa jauh", "berapa jarak",
            "di mana", "sebelah kiri", "sebelah kanan", "kursi", "meja", "pintu", "lemari", "tangga", "orang", "bacakan tulisan",
            "pindai", "ukur jarak", "jelaskan foto", "ulangi", "berhenti")
    }
    @Volatile private var recognizer: SpeechRecognizer? = null
    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                initialized = true
                refreshVoice()
                // The voice list can still be loading right after init; check again before warning.
                if (!ready) main.postDelayed({ refreshVoice(); if (!ready) notify("Pasang suara offline Bahasa Indonesia pada pengaturan suara Android.") }, 1500)
            } else notify("Mesin pembaca suara belum tersedia.")
        }
    }
    fun refreshVoice() {
        if (!initialized) return
        val voice = tts?.voices?.filter { it.locale.language == "id" && !it.isNetworkConnectionRequired && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }?.maxByOrNull { it.quality }
        ready = voice != null
        if (voice != null) tts?.voice = voice else tts?.language = Locale("id", "ID")
        tts?.setSpeechRate(.9f)
        // The accessibility stream was silent on the Pad 6 (MIUI) without TalkBack running, so
        // walking cues were never heard. Use it only when TalkBack is on; otherwise the media stream.
        val talkBack = (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isTouchExplorationEnabled == true
        tts?.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(if (talkBack) AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    }
    /**
     * A walking cue. Cues used to cut each other off every 0.4 s (QUEUE_FLUSH), so the user only
     * ever heard sentence starts describing the scene of a second ago. Now a normal cue is
     * dropped while speech is still playing; only an [urgent] one (stop, hazard) interrupts.
     * Returns whether it was spoken, so the caller can retry it on the next frame.
     */
    fun speakCue(text: String, urgent: Boolean): Boolean {
        if (!urgent && tts?.isSpeaking == true) return false
        tts?.setSpeechRate(1.15f)
        try { speak(text) } finally { tts?.setSpeechRate(.9f) }
        return true
    }
    fun speak(text: String) {
        // Without an offline Indonesian voice, still speak with the engine's Indonesian default
        // instead of failing silently: a blind user has no other way to get the cue.
        if (!ready) refreshVoice()
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "netra-${System.nanoTime()}")
        if (result != TextToSpeech.SUCCESS) android.util.Log.w("IRIS", "TTS speak failed ($result), ready=$ready: $text")
        check(tts != null && result == TextToSpeech.SUCCESS) { "Suara belum dapat diputar. Hasil tetap tersedia di layar." }
    }
    fun finish() { finishing.set(true); main.post { recognizer?.stopListening() } }
    fun stop() { recordingEpoch.incrementAndGet(); recording.set(false); tts?.stop(); main.post { recognizer?.cancel() } }
    fun listen(isCurrent: () -> Boolean = { true }): String {
        val epoch = recordingEpoch.get()
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Izin mikrofon diperlukan untuk perintah suara." }
        // Whisper tiny often misheard Indonesian on the test tablet ("di depan saya" became
        // "Itu pan saya"). The phone's on-device recognizer is far more accurate and still
        // offline; Whisper stays as the fallback when it is missing or has no Indonesian pack.
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            listenOnDevice(epoch, isCurrent)?.let { return it }
        }
        val model = models.file("speech")
        if (whisperContext == 0L) whisperContext = WhisperNative.init(model.absolutePath)
        check(whisperContext != 0L) { "Model pengenal suara tidak dapat dimuat." }
        val size = maxOf(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { recorder.release(); "Mikrofon tidak dapat dibuka." }
        val samples = FloatArray(16000 * 30); var offset = 0
        val buffer = ShortArray(320)
        val endpoint = VoiceEndpoint()
        recording.set(true); finishing.set(false)
        try {
            if (epoch != recordingEpoch.get() || !isCurrent()) return ""
            recorder.startRecording()
            notify("Mikrofon siap. Silakan bicara; rekaman berhenti otomatis setelah Anda selesai.")
            val deadline = android.os.SystemClock.elapsedRealtime() + 32000
            while (recording.get() && !finishing.get() && isCurrent() && epoch == recordingEpoch.get() && offset < samples.size && android.os.SystemClock.elapsedRealtime() < deadline) {
                val count = recorder.read(buffer, 0, minOf(buffer.size, samples.size - offset))
                check(count > 0) { "Rekaman mikrofon terputus." }
                var energy = 0.0
                for (i in 0 until count) {
                    val sample = buffer[i] / 32768f
                    samples[offset++] = sample
                    energy += sample * sample
                }
                if (endpoint.accept(sqrt(energy / count), count)) break
            }
        } finally {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            recorder.release()
        }
        if (!recording.getAndSet(false) || epoch != recordingEpoch.get() || !isCurrent()) return ""
        if (!endpoint.hasSpeech()) return ""
        notify("Memahami ucapan Anda.")
        val text = WhisperNative.transcribe(whisperContext, samples.copyOfRange(endpoint.startSample(), minOf(offset, endpoint.endSample())))
        return if (epoch == recordingEpoch.get() && isCurrent()) text else ""
    }
    /** Returns the transcript, "" when nothing was heard, or null to fall back to Whisper. */
    private fun listenOnDevice(epoch: Int, isCurrent: () -> Boolean): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // "di depan saya ada apa" was heard as "kehidupan saya ada apa"; bias toward IRIS phrases.
        if (Build.VERSION.SDK_INT >= 33) intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, BIASING)
        val done = CountDownLatch(1)
        var heard: String? = null
        main.post {
            val created = try { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) } catch (_: Exception) { done.countDown(); return@post }
            recognizer = created
            created.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { notify("Mikrofon siap. Silakan bicara; rekaman berhenti otomatis setelah Anda selesai.") }
                override fun onEndOfSpeech() { notify("Memahami ucapan Anda.") }
                override fun onResults(results: Bundle?) {
                    heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty(); finish()
                }
                override fun onError(error: Int) {
                    heard = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT -> ""
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                            // Ask the system to fetch the Indonesian pack for next time; Whisper answers now.
                            if (Build.VERSION.SDK_INT >= 33) runCatching { created.triggerModelDownload(intent) }
                            notify("Paket suara Bahasa Indonesia sedang disiapkan. Sementara memakai pengenal cadangan."); null
                        }
                        else -> null
                    }
                    finish()
                }
                private fun finish() { created.destroy(); if (recognizer === created) recognizer = null; done.countDown() }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            created.startListening(intent)
        }
        // Poll so a stop or a new request cancels the recognizer promptly.
        while (!done.await(200, TimeUnit.MILLISECONDS)) {
            if (epoch != recordingEpoch.get() || !isCurrent()) { main.post { recognizer?.cancel(); recognizer?.destroy(); recognizer = null }; return "" }
        }
        return heard?.let { if (epoch == recordingEpoch.get() && isCurrent()) it else "" }
    }
    override fun close() { stop(); tts?.shutdown(); if (whisperContext != 0L) WhisperNative.free(whisperContext); whisperContext = 0 }
}

object WhisperNative {
    init { System.loadLibrary("netra_whisper") }
    external fun init(path: String): Long
    external fun transcribe(handle: Long, samples: FloatArray): String
    external fun free(handle: Long)
}
