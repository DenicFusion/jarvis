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
 * context-aware transcription. While you talk, a quick draft is sent every ~2.5 s so the words appear live.
 * All callbacks arrive on the main thread.
 */
class SpeechInput(private val context: Context, private val brain: Brain) {
    interface Listener {
        fun onLevel(level: Float)
        fun onProcessing()
        fun onPartial(text: String)
        fun onResult(text: String, uncertain: List<String>)
        fun onQuiet()
        /** DFX could not transcribe: the caller should fall back to the on-phone recogniser. */
        fun onFallback(reason: String)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var finished = false
    @Volatile private var interimBusy = false
    private var lastInterimFrame = 0

    fun cancel() {
        cancelled = true
    }

    private fun bytesOf(frame: ShortArray): ByteArray {
        val bytes = ByteArray(frame.size * 2)
        for (i in frame.indices) { bytes[i * 2] = (frame[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (frame[i].toInt() shr 8).toByte() }
        return bytes
    }

    private fun rmsOf(frame: ShortArray): Double {
        var sum = 0.0
        for (v in frame) sum += v.toDouble() * v
        return sqrt(sum / frame.size)
    }

    /** Sends a quick draft of what has been said so far, so words appear while he is still talking. */
    private fun maybeDraft(pcm: ByteArrayOutputStream, frames: Int, onPartial: (String) -> Unit) {
        if (interimBusy || finished || cancelled || !brain.dfxReady) return
        if (frames - lastInterimFrame < 125) return          // at most one draft every 2.5 s
        lastInterimFrame = frames
        interimBusy = true
        val snapshot = pcm.toByteArray()
        Thread {
            try {
                val t = brain.transcribe(wav(snapshot, 16000), Vocab.forServer(context), Convo.recent(4), interim = true)
                if (t.text.isNotBlank()) main.post { if (!finished && !cancelled) onPartial(t.text) }
            } catch (_: Exception) { /* drafts are optional */ }
            finally { interimBusy = false }
        }.start()
    }

    @SuppressLint("MissingPermission")
    fun start(listener: Listener) {
        cancelled = false; finished = false; lastInterimFrame = 0
        Thread {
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
                val lead = java.util.ArrayDeque<ByteArray>()   // the moment just before speech is kept, never lost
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
                    val rms = rmsOf(frame)
                    main.post { listener.onLevel((rms / 3000.0).toFloat().coerceIn(0f, 1f) * 10f) }
                    // First 300 ms measures the room's background noise.
                    if (calibrated < 15) { noise += rms / 15; calibrated++; continue }
                    val loud = rms > maxOf(noise * 2.0, 260.0)
                    if (loud) { voiced++; silent = 0 } else if (spoke) silent++
                    val bytes = bytesOf(frame)
                    if (!spoke) {
                        lead.addLast(bytes); while (lead.size > 25) lead.removeFirst()   // last 0.5 s
                        if (voiced >= 3) { spoke = true; for (b in lead) pcm.write(b); lead.clear() }
                    } else {
                        pcm.write(bytes)
                        maybeDraft(pcm, frames, listener::onPartial)
                    }
                    if (spoke && silent >= 50) break              // 1 s of quiet after speech
                    if (!spoke && frames > 350) break              // 7 s of nothing
                    if (frames > 900) break                        // 18 s cap
                }
            } finally {
                runCatching { mic.stop() }
                mic.release()
            }
            if (cancelled) return@Thread
            if (!spoke) { finished = true; main.post { listener.onQuiet() }; return@Thread }
            transcribePcm(pcm.toByteArray(), listener)
        }.also { it.start() }
    }

    /** Sends recorded audio to DFX and reports the result. Blocking: call from a worker thread. */
    fun transcribePcm(pcm: ByteArray, listener: Listener) {
        finished = true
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
     * heard as one sentence. Returns null when only the wake phrase was said (nothing followed within 1.5 s).
     */
    fun captureAfterWake(mic: AudioRecord, preroll: ByteArray, onLevel: (Float) -> Unit, onPartial: (String) -> Unit): ByteArray? {
        val rate = 16000
        cancelled = false; finished = false; lastInterimFrame = 0
        val frameBytes = (rate / 50) * 2
        // The quietest quarter of the lead-in tells us how noisy the room is.
        val levels = ArrayList<Double>()
        var off = 0
        val tmp = ShortArray(rate / 50)
        while (off + frameBytes <= preroll.size) {
            for (i in tmp.indices) tmp[i] = ((preroll[off + i * 2 + 1].toInt() shl 8) or (preroll[off + i * 2].toInt() and 0xff)).toShort()
            levels.add(rmsOf(tmp)); off += frameBytes
        }
        val noise = if (levels.isEmpty()) 150.0 else levels.sorted()[levels.size / 4]
        val threshold = maxOf(noise * 2.2, 280.0)

        val pcm = ByteArrayOutputStream()
        pcm.write(preroll)
        val frame = ShortArray(rate / 50)
        var silent = 0
        var voiced = 0
        var frames = 0
        var followed = false
        while (!cancelled && frames < 900) {
            var filled = 0
            while (filled < frame.size) {
                val n = mic.read(frame, filled, frame.size - filled)
                if (n <= 0) { finished = true; return if (followed) pcm.toByteArray() else null }
                filled += n
            }
            frames++
            val rms = rmsOf(frame)
            onLevel((rms / 3000.0).toFloat().coerceIn(0f, 1f) * 10f)
            pcm.write(bytesOf(frame))
            if (rms > threshold) { voiced++; silent = 0 } else silent++
            if (voiced >= 3) followed = true
            if (followed) maybeDraft(pcm, frames, onPartial)
            if (followed && silent >= 50) { finished = true; return pcm.toByteArray() }   // sentence finished
            if (!followed && frames >= 75) { finished = true; return null }               // 1.5 s and nothing: just the wake phrase
        }
        finished = true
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
