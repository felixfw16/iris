package id.sahabatnetra.app

import android.media.AudioManager
import android.media.ToneGenerator

/**
 * Instant distance feedback while walking, like a parking sensor: speech takes about a second
 * to say anything, a beep takes 60 ms and never queues. Silent while the way ahead is clear,
 * slow beeps for "pelan", fast double beeps for "berhenti".
 */
class ProximityBeep : AutoCloseable {
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull()
    private var lastAt = 0L

    /** Called on every walking frame (~0.4 s) with the cue level. */
    fun update(level: Int) {
        val now = System.currentTimeMillis()
        when (level) {
            PathGuide.STOP -> { tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 120); lastAt = now }
            PathGuide.CAUTION -> if (now - lastAt >= 800) { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 60); lastAt = now }
        }
    }

    override fun close() { tone?.release() }
}
