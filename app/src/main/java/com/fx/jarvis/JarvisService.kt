package com.fx.jarvis

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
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
    private val commands by lazy { Commands(this) { bubble.blink() } }
    private val bubble by lazy { Bubble(this) { endConversation() } }
    private var talkUntil = 0L
    private val brain by lazy { Brain(this) }
    private var turn = 0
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
                main.post { proceed(id) }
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
        bubble.hide()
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
                        heard = wake.process(chunk) > 0.35f
                    }
                } finally {
                    mic.release()
                }
                if (heard && listening) main.post { listening = false; keepTalking(); bubble.show("Yes?"); say("Yes?", ASK) }
            } catch (e: Exception) {
                main.post { listening = false; startInForeground("Error: ${e.message}") }
            }
        }.also { it.start() }
    }

    /** After speaking, keep listening until the bubble has been quiet for a while. */
    private fun proceed(id: String?) {
        if (id == ASK || SystemClock.elapsedRealtime() < talkUntil) hearCommand()
        else startWakeListening()
    }

    private fun keepTalking() {
        talkUntil = SystemClock.elapsedRealtime() + FOLLOW_UP_MS
    }

    /** Tapping the bubble closes it and goes back to waiting for "Hey Jarvis". */
    private fun endConversation() {
        talkUntil = 0
        turn++
        recognizer?.destroy()
        recognizer = null
        tts.stop()
        main.removeCallbacks(retry)
        startWakeListening()
    }

    private val retry = Runnable { proceed(DONE) }

    private fun heard(text: String) {
        if (Regex("\\b(stop listening|that's all|that is all|goodbye|bye|never ?mind)\\b",
                RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            talkUntil = 0
            bubble.show("Okay")
            say("Okay")
            return
        }
        val reply = commands.run(text)
        if (!reply.startsWith("I heard") || brain.key.isEmpty()) {
            finishTurn(reply)
            return
        }
        bubble.show("Thinking...")
        val mine = ++turn
        Thread {
            val answer = brain.think(text)
            main.post {
                // The user may have closed the bubble or stopped Jarvis meanwhile.
                if (mine != turn) return@post
                val done = if (answer.command.isBlank()) answer.say else commands.run(answer.command)
                keepTalking()
                finishTurn(done)
            }
        }.start()
    }

    private fun finishTurn(reply: String) {
        // Calls, music and locking must not be followed by an open microphone.
        if (listOf("Calling", "Locking", "Playing", "Next song", "Previous song")
                .any { reply.startsWith(it) }) {
            talkUntil = 0
        } else if (!reply.startsWith("I heard")) {
            keepTalking()
        }
        bubble.show(reply)
        say(reply)
    }

    private fun say(text: String, id: String = DONE) {
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            proceed(id)
        }
    }

    private fun hearCommand() {
        startInForeground("Listening for your command")
        bubble.show("Listening...")
        recognizer?.destroy()
        val speech = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                val words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                heard(words?.firstOrNull().orEmpty())
            }
            override fun onError(error: Int) {
                val quiet = error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                if (quiet) {
                    main.postDelayed(retry, 400)
                } else {
                    talkUntil = 0
                    bubble.show("I didn't catch that")
                    say("I didn't catch that. Error $error.")
                }
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = bubble.level(rmsdB)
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

    override fun onDestroy() {
        turn++
        listening = false
        listener?.join(500)
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        bubble.hide()
        tts.setOnUtteranceProgressListener(null)
        tts.shutdown()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private companion object {
        const val ASK = "ask"
        const val DONE = "done"
        const val FOLLOW_UP_MS = 45_000L
    }
}
