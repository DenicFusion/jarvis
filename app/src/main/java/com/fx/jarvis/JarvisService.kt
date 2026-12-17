package com.fx.jarvis

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

class JarvisService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var tts: TextToSpeech
    private lateinit var wakeLock: PowerManager.WakeLock
    private var recognizer: SpeechRecognizer? = null
    private var listener: Thread? = null
    @Volatile private var listening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground("Say \"Hey Jarvis\"")
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listen")
        wakeLock.acquire()
        tts = TextToSpeech(this) {}
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = next(id)
            override fun onDone(id: String?) = next(id)
            private fun next(id: String?) {
                main.post { if (id == ASK) hearCommand() else startWakeListening() }
            }
        })
        startWakeListening()
    }

    private fun startInForeground(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("jarvis", "Jarvis", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "jarvis")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, note)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startWakeListening() {
        if (listening) return
        listening = true
        startInForeground("Say \"Hey Jarvis\"")
        listener = Thread {
            try {
                val wake = WakeWord(this)
                val min = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val mic = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, WakeWord.CHUNK * 8))
                var heard = false
                try {
                    mic.startRecording()
                    val chunk = ShortArray(WakeWord.CHUNK)
                    while (listening && !heard) {
                        var filled = 0
                        while (filled < chunk.size) {
                            val n = mic.read(chunk, filled, chunk.size - filled)
                            check(n > 0) { "Microphone read failed ($n)" }
                            filled += n
                        }
                        heard = wake.process(chunk) > 0.5f
                    }
                } finally {
                    mic.release()
                }
                if (heard && listening) main.post { listening = false; say("Yes?", ASK) }
            } catch (e: Exception) {
                main.post { listening = false; startInForeground("Error: ${e.message}") }
            }
        }.also { it.start() }
    }

    private fun say(text: String, id: String = DONE) {
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            if (id == ASK) hearCommand() else startWakeListening()
        }
    }

    private fun hearCommand() {
        startInForeground("Listening for your command")
        recognizer?.destroy()
        val speech = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                val heard = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                handle(heard?.firstOrNull().orEmpty().lowercase())
            }
            override fun onError(error: Int) = say("I didn't catch that. Error $error.")
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partial: Bundle?) {}
            override fun onEvent(type: Int, params: Bundle?) {}
        })
        speech.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
    }

    private fun handle(command: String) {
        val light = listOf("flashlight", "flash light", "torch").any { it in command }
        val words = command.split(" ")
        when {
            light && "off" in words -> torch(false)
            light && "on" in words -> torch(true)
            else -> say("I heard: $command. I can't do that yet.")
        }
    }

    private fun torch(on: Boolean) {
        try {
            val cameras = getSystemService(CameraManager::class.java)
            val id = cameras.cameraIdList.first {
                cameras.getCameraCharacteristics(it)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            cameras.setTorchMode(id, on)
            say(if (on) "Flashlight on" else "Flashlight off")
        } catch (e: Exception) {
            say("I couldn't use the flashlight")
        }
    }

    override fun onDestroy() {
        listening = false
        listener?.join(500)
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        tts.setOnUtteranceProgressListener(null)
        tts.shutdown()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private companion object {
        const val ASK = "ask"
        const val DONE = "done"
    }
}
