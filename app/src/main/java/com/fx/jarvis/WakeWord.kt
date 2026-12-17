package com.fx.jarvis

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/** openWakeWord pipeline: audio -> mel spectrogram -> embedding -> "hey jarvis" score. */
class WakeWord(private val context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private fun load(name: String) = env.createSession(context.assets.open(name).readBytes())
    private val melModel = load("melspectrogram.onnx")
    private val embModel = load("embedding_model.onnx")
    private val wakeModel = load("hey_jarvis_v0.1.onnx")

    private val audio = FloatArray(CHUNK + 480)
    private val mels = ArrayDeque<FloatArray>()
    private val features = ArrayDeque<FloatArray>()

    init { reset() }

    fun reset() {
        audio.fill(0f)
        mels.clear()
        repeat(76) { mels.add(FloatArray(32) { 1f }) }
        features.clear()
    }

    private fun run(model: OrtSession, data: FloatArray, vararg shape: Long): FloatArray =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { input ->
            model.run(mapOf(model.inputNames.first() to input)).use { out ->
                val buffer = (out[0] as OnnxTensor).floatBuffer
                FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }

    /** Takes exactly CHUNK samples (80 ms at 16 kHz) and returns a score from 0 to 1. */
    fun process(chunk: ShortArray): Float {
        System.arraycopy(audio, CHUNK, audio, 0, audio.size - CHUNK)
        for (i in 0 until CHUNK) audio[audio.size - CHUNK + i] = chunk[i].toFloat()

        val mel = run(melModel, audio, 1, audio.size.toLong())
        for (f in 0 until mel.size / 32) {
            mels.add(FloatArray(32) { mel[f * 32 + it] / 10f + 2f })
        }
        while (mels.size > 76) mels.removeFirst()

        val window = FloatArray(76 * 32)
        mels.forEachIndexed { i, row -> row.copyInto(window, i * 32) }
        features.add(run(embModel, window, 1, 76, 32, 1))
        while (features.size > 16) features.removeFirst()
        if (features.size < 16) return 0f

        val input = FloatArray(16 * 96)
        features.forEachIndexed { i, row -> row.copyInto(input, i * 96) }
        return run(wakeModel, input, 1, 16, 96)[0]
    }

    companion object { const val CHUNK = 1280 }
}
