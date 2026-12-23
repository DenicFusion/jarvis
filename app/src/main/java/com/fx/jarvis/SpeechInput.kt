package com.fx.jarvis

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Records one spoken command (16 kHz, with voice-activity detection) and sends it to DFX for
 * context-aware transcription. All callbacks arrive on the main thread.
 */
class SpeechInput(private val context: Context, private val brain: Brain) {
    interface Listener {
        fun onLevel(level: Float)
        fun onProcessing()
        fun onResult(text: String, uncertain: List<String>)
        fun onQuiet()
        /** DFX could not transcribe: the caller should fall back to the on-phone recogniser. */
        fun onFallback(reason: String)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    private var worker: Thread? = null

    fun cancel() {
        cancelled = true
    }

    @SuppressLint("MissingPermission")
    fun start(listener: Listener) {
        cancelled = false
        worker = Thread {
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val mic = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
            } catch (e: Exception) {
                main.post { listener.onFallback("microphone: ${e.message}") }
                return@Thread
            }
            val pcm = ByteArrayOutputStream()
            var spoke = false
            try {
                if (mic.state != AudioRecord.STATE_INITIALIZED) {
                    main.post { listener.onFallback("microphone busy") }
                    return@Thread
                }
                mic.startRecording()
                val frame = ShortArray(rate / 50) // 20 ms
                var noise = 0.0
                var calibrated = 0
                var silent = 0
                var voiced = 0
                var frames = 0
                while (!cancelled) {
                    var filled = 0
                    while (filled < frame.size) {
                        val n = mic.read(frame, filled, frame.size - filled)
                        if (n <= 0) { main.post { listener.onFallback("microphone read failed") }; return@Thread }
                        filled += n
                    }
                    frames++
                    var sum = 0.0
                    for (v in frame) sum += v.toDouble() * v
                    val rms = sqrt(sum / frame.size)
                    main.post { listener.onLevel((rms / 3000.0).toFloat().coerceIn(0f, 1f) * 10f) }
                    // First 300 ms measures the room's background noise.
                    if (calibrated < 15) { noise += rms / 15; calibrated++; continue }
                    val loud = rms > maxOf(noise * 2.6, 420.0)
                    if (loud) { voiced++; silent = 0 } else if (spoke) silent++
                    if (voiced >= 4) spoke = true
                    if (spoke || frames < 40) {
                        val bytes = ByteArray(frame.size * 2)
                        for (i in frame.indices) { bytes[i * 2] = (frame[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (frame[i].toInt() shr 8).toByte() }
                        pcm.write(bytes)
                    }
                    if (spoke && silent >= 45) break              // 900 ms of quiet after speech
                    if (!spoke && frames > 350) break              // 7 s of nothing
                    if (frames > 700) break                        // 14 s cap
                }
            } finally {
                runCatching { mic.stop() }
                mic.release()
            }
            if (cancelled) return@Thread
            if (!spoke) { main.post { listener.onQuiet() }; return@Thread }
            transcribePcm(pcm.toByteArray(), listener)
        }.also { it.start() }
    }

    /** Sends recorded audio to DFX and reports the result. Blocking: call from a worker thread. */
    fun transcribePcm(pcm: ByteArray, listener: Listener) {
        main.post { listener.onProcessing() }
        try {
            val stt = brain.transcribe(wav(pcm, 16000), Vocab.forServer(context), Convo.recent(4))
            if (cancelled) return
            if (stt.text.isBlank()) main.post { listener.onQuiet() }
            else main.post { listener.onResult(stt.text, stt.uncertain) }
        } catch (e: Exception) {
            if (!cancelled) main.post { listener.onFallback(e.message ?: "no reply") }
        }
    }

    /**
     * One-sentence handoff. The wake loop already has the microphone open and the last two seconds of audio
     * (which contain "Hey Jarvis"). Keep recording from the same microphone so "Hey Jarvis, call John" is
     * heard as one sentence. Returns null when only the wake phrase was said (nothing followed within 1.2 s).
     */
    fun captureAfterWake(mic: AudioRecord, preroll: ByteArray, onLevel: (Float) -> Unit): ByteArray? {
        val rate = 16000
        val pcm = ByteArrayOutputStream()
        pcm.write(preroll)
        val frame = ShortArray(rate / 50)
        var silent = 0
        var voiced = 0
        var frames = 0
        var followed = false
        while (!cancelled && frames < 700) {
            var filled = 0
            while (filled < frame.size) {
                val n = mic.read(frame, filled, frame.size - filled)
                if (n <= 0) return if (followed) pcm.toByteArray() else null
                filled += n
            }
            frames++
            var sum = 0.0
            for (v in frame) sum += v.toDouble() * v
            val rms = sqrt(sum / frame.size)
            onLevel((rms / 3000.0).toFloat().coerceIn(0f, 1f) * 10f)
            val bytes = ByteArray(frame.size * 2)
            for (i in frame.indices) { bytes[i * 2] = (frame[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (frame[i].toInt() shr 8).toByte() }
            pcm.write(bytes)
            if (rms > 500) { voiced++; silent = 0 } else silent++
            if (voiced >= 4) followed = true
            if (followed && silent >= 45) return pcm.toByteArray()   // sentence finished
            if (!followed && frames >= 60) return null               // 1.2 s and nothing: just the wake phrase
        }
        return if (followed) pcm.toByteArray() else null
    }

    private fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun int(v: Int) { for (i in 0..3) out.write((v shr (8 * i)) and 0xff) }
        fun short(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
        out.write("RIFF".toByteArray()); int(36 + pcm.size)
        out.write("WAVEfmt ".toByteArray()); int(16); short(1); short(1); int(rate); int(rate * 2); short(2); short(16)
        out.write("data".toByteArray()); int(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }
}
