package com.fx.jarvis

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.provider.Settings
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
    private var speechInput: SpeechInput? = null
    private var listener: Thread? = null
    private val commands by lazy { Commands(this) { bubble.blink() } }
    private val actions by lazy { Actions(this, commands) }
    private val bubble by lazy { Bubble(this, { endConversation() }, { onOrbTapped() }, { openChat() }) }
    private val brain by lazy { Brain(this) }
    private var talkUntil = 0L
    private var turn = 0
    private var pending: Pending? = null
    private var pendingMisses = 0
    private var lastSpoken = ""
    private var karaoke = false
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
            override fun onStart(id: String?) { main.post { bubble.setState(OrbState.SPEAKING) } }
            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                main.post { if (karaoke) bubble.speaking(lastSpoken, end) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = next(id)
            override fun onDone(id: String?) = next(id)
            private fun next(id: String?) { main.post { proceed(id) } }
        })
        Vocab.warm(this)
        registerReceiver(screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) })
        startWakeListening()
    }

    private val prefs by lazy { getSharedPreferences("jarvis", Context.MODE_PRIVATE) }
    private val paused: Boolean get() = prefs.getBoolean("paused", false)
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (prefs.getBoolean("listen_screen_off", true) || paused) return
            if (intent?.action == Intent.ACTION_SCREEN_OFF) { listening = false }          // saves battery: wake loop ends
            else if (intent?.action == Intent.ACTION_SCREEN_ON) main.post { startWakeListening() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> { prefs.edit().putBoolean("paused", true).apply(); interrupt(); bubble.hide(); startInForeground("Paused. The microphone is off.") }
            ACTION_RESUME -> { prefs.edit().putBoolean("paused", false).apply(); startWakeListening() }
            ACTION_TEXT -> {
                val typed = intent.getStringExtra("text").orEmpty()
                if (typed.isNotBlank()) {
                    interrupt()
                    keepTalking()
                    handle(typed, emptyList(), typed = true)
                }
            }
            ACTION_LISTEN -> { interrupt(); beginListening() }
        }
        return START_STICKY
    }

    private fun startInForeground(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("jarvis", "Jarvis", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "jarvis")
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(0, if (paused) "Resume listening" else "Pause listening",
                PendingIntent.getService(this, if (paused) 2 else 1,
                    Intent(this, JarvisService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, note)
        }
    }

    // ---------- waiting for "Hey Jarvis" ----------

    @SuppressLint("MissingPermission")
    private fun startWakeListening() {
        if (listening) return
        if (paused) { startInForeground("Paused. The microphone is off."); return }
        listening = true
        pending = null
        bubble.setState(OrbState.IDLE)
        bubble.rest()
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
                var sentence: ByteArray? = null
                val ring = java.util.ArrayDeque<ByteArray>()
                var ringBytes = 0
                val input = SpeechInput(this, brain)
                speechInput = input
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
                        // Keep the last ~2.4 s so the start of the sentence is never clipped.
                        val bytes = ByteArray(chunk.size * 2)
                        for (i in chunk.indices) { bytes[i * 2] = (chunk[i].toInt() and 0xff).toByte(); bytes[i * 2 + 1] = (chunk[i].toInt() shr 8).toByte() }
                        ring.addLast(bytes); ringBytes += bytes.size
                        while (ringBytes > 76800 && ring.size > 1) ringBytes -= ring.removeFirst().size
                        heard = wake.process(chunk) > 0.35f
                    }
                    if (heard && listening) main.post { wakeScreen() }
                    if (heard && listening && brain.dfxReady && !useFallback) {
                        val preroll = java.io.ByteArrayOutputStream().also { out -> ring.forEach { out.write(it) } }.toByteArray()
                        main.post { bubble.show("Listening..."); bubble.setState(OrbState.LISTENING) }
                        sentence = try { input.captureAfterWake(mic, preroll) { lvl -> main.post { bubble.level(lvl) } } } catch (_: Exception) { null }
                    }
                } finally {
                    mic.release()
                }
                if (heard && listening) main.post {
                    listening = false
                    keepTalking()
                    val audio = sentence
                    if (audio != null) {
                        speechInput = input
                        val mine = turn
                        bubble.show("...")
                        bubble.setState(OrbState.THINKING)
                        Thread { input.transcribePcm(audio, sttListener(mine)) }.start()
                    } else beginListening(greet = true)
                }
            } catch (e: Exception) {
                main.post { listening = false; startInForeground("Error: ${e.message}") }
            }
        }.also { it.start() }
    }

    /** Turns the screen on so the orb is visible when Jarvis is woken by voice. */
    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        runCatching {
            getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:screen").acquire(10000)
        }
    }

    /** Stops the wake-word loop and anything in progress so a new turn can start cleanly. */
    private fun interrupt() {
        listening = false
        listener?.join(600)
        turn++
        speechInput?.cancel()
        recognizer?.destroy(); recognizer = null
        tts.stop()
        main.removeCallbacks(retry)
    }

    private fun beginListening(greet: Boolean = false) {
        keepTalking()
        bubble.show(if (greet) "Yes?" else "Listening...")
        if (greet) { val n = Profile.name(this); val yes = if (n.isBlank()) "Yes?" else "Yes, $n?"; say(yes, yes, ASK) } else hearCommand()
    }

    private fun onOrbTapped() {
        interrupt()
        beginListening()
    }

    private fun openChat() {
        startActivity(Intent(this, ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------- conversation loop ----------

    /** After speaking, keep listening until the conversation has been quiet for a while. */
    private fun proceed(id: String?) {
        if (id == ASK || SystemClock.elapsedRealtime() < talkUntil) hearCommand()
        else startWakeListening()
    }

    private fun keepTalking() {
        talkUntil = SystemClock.elapsedRealtime() + FOLLOW_UP_MS
    }

    /** Close button: back to waiting for "Hey Jarvis". */
    private fun endConversation() {
        talkUntil = 0
        pending = null
        interrupt()
        startWakeListening()
    }

    private val retry = Runnable { proceed(DONE) }

    private fun hearCommand() {
        startInForeground("Listening for your command")
        bubble.setState(OrbState.LISTENING)
        if (pending == null) bubble.show("Listening...")
        else bubble.show(pending?.prompt ?: "Listening...")
        if (!brain.dfxReady || useFallback) { hearWithPhone(); return }
        val mine = turn
        val input = SpeechInput(this, brain)
        speechInput = input
        input.start(sttListener(mine))
    }

    private fun sttListener(mine: Int) = object : SpeechInput.Listener {
        override fun onLevel(level: Float) { if (mine == turn) bubble.level(level) }
        override fun onProcessing() { if (mine == turn) bubble.setState(OrbState.THINKING) }
        override fun onResult(text: String, uncertain: List<String>) {
            if (mine != turn) return
            fallbackFails = 0
            handle(text, uncertain)
        }
        override fun onQuiet() { if (mine == turn) main.postDelayed(retry, 300) }
        override fun onFallback(reason: String) {
            if (mine != turn) return
            // DFX could not hear it: use the phone's own recogniser for this turn.
            if (++fallbackFails >= 3) useFallback = true
            hearWithPhone()
        }
    }

    private var useFallback = false
    private var fallbackFails = 0

    /** The phone's own recogniser, used when DFX transcription is not available. */
    private fun hearWithPhone() {
        recognizer?.destroy()
        val speech = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = speech
        val mine = turn
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                if (mine != turn) return
                val words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                handle(words?.firstOrNull().orEmpty(), emptyList())
            }
            override fun onError(error: Int) {
                if (mine != turn) return
                val quiet = error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                if (quiet) main.postDelayed(retry, 400)
                else {
                    talkUntil = 0
                    bubble.setState(OrbState.IDLE)
                    say("I didn't catch that", "I didn't catch that. Error $error.")
                }
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = bubble.level(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { bubble.setState(OrbState.THINKING) }
            override fun onPartialResults(partial: Bundle?) {}
            override fun onEvent(type: Int, params: Bundle?) {}
        })
        speech.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3))
    }

    private val wakePrefix = Regex("^\\s*(?:(?:hey|hay|hi|hello|okay|ok)[ ,]+)?(?:jarvis|jarvas|jarvice|jarviss|travis)\\b[ ,.!:-]*", RegexOption.IGNORE_CASE)

    private val stopWords = Regex("\\b(stop listening|that's all|that is all|goodbye|bye|never ?mind|thank you jarvis)\\b", RegexOption.IGNORE_CASE)

    private fun handle(raw: String, uncertain: List<String>, typed: Boolean = false) {
        val fixed = Vocab.fix(this, raw).trim()
        val text = wakePrefix.replace(fixed, "").trim().trimStart(',', '.', '!', '?', ' ')
        if (text.isBlank()) {
            // Only "Hey Jarvis" was heard: acknowledge and wait for the command.
            if (fixed.isNotBlank() && wakePrefix.containsMatchIn(fixed)) beginListening(greet = true) else main.postDelayed(retry, 300)
            return
        }
        Convo.add(true, text)
        bubble.show("\u201C$text\u201D")

        val open = pending
        if (open != null) {
            val pick = open.resolve(text)
            when {
                pick == Pending.CANCEL -> { pending = null; deliver(Outcome("Okay, cancelled", keepOpen = false)) }
                pick == null -> {
                    if (++pendingMisses >= 3) { pending = null; pendingMisses = 0; deliver(Outcome("Okay, let's leave that", keepOpen = false)) }
                    else deliver(open.reask())
                }
                else -> { pending = null; pendingMisses = 0; runOutcome { open.onPick(pick) } }
            }
            return
        }
        pendingMisses = 0

        if (stopWords.containsMatchIn(text) && text.split(" ").size <= 6) {
            talkUntil = 0
            deliver(Outcome("Okay", keepOpen = false))
            return
        }

        // A name the transcriber was not sure about is confirmed, never swapped silently.
        val unsure = uncertain.firstOrNull { it.length > 2 && text.contains(it, ignoreCase = true) }
        if (unsure != null && !typed) {
            deliver(Outcome("Did you say $unsure?", pending = Pending.confirm("Did you say $unsure?") {
                runPlanFor(text, skipConfirm = true); Outcome("", keepOpen = true)
            }))
            return
        }
        runPlanFor(text)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun runPlanFor(text: String, skipConfirm: Boolean = false) {
        val mine = turn
        bubble.setState(OrbState.THINKING)
        Thread {
            val outcome: Outcome = try { route(text) } catch (e: Exception) {
                Outcome("Sorry, that didn't work: ${e.message ?: "unknown error"}", keepOpen = false)
            }
            main.post { if (mine == turn) deliver(outcome) }
        }.start()
    }

    /** Decides how to handle a sentence: offline patterns, simple legacy commands, DFX planner, then DFX chat. */
    private fun route(text: String): Outcome {
        LocalIntent.parse(text)?.let { return act(it) }
        if (text.split(" ").size <= 8) {
            val legacy = commands.run(text)
            if (!legacy.startsWith("I heard")) return legacyOutcome(legacy)
        }
        if (!brain.ready) return Outcome(if (Profile.isOwner(this)) "Open Settings and connect DFX so I can understand that" else "I can do phone commands, but I need a free Groq key in Settings to answer that", keepOpen = false)
        val plan = brain.plan(text)
        if (plan != null) {
            if (plan.clarify.isNotBlank()) return Outcome(plan.clarify)
            if (plan.actions.isNotEmpty()) {
                val done = act(plan)
                return if (done.say.isBlank() && plan.say.isNotBlank()) Outcome(plan.say) else done
            }
            if (!plan.needsDfx && plan.say.isNotBlank()) return Outcome(plan.say)
        }
        return askBrain(text)
    }

    private fun act(plan: Plan): Outcome {
        val lead = if (plan.say.isNotBlank() && plan.actions.size > 1) plan.say else ""
        val outcome = actions.run(plan)
        return if (lead.isNotBlank() && outcome.pending == null) Outcome(lead + ". " + outcome.say, outcome.display, null, outcome.keepOpen, outcome.verifyMs, outcome.verify) else outcome
    }

    private fun legacyOutcome(reply: String): Outcome {
        val closed = listOf("Calling", "Locking", "Playing", "Next song", "Previous song").any { reply.startsWith(it) }
        return Outcome(reply, keepOpen = !closed)
    }

    private fun askBrain(text: String): Outcome {
        val answer = try { brain.ask(text) } catch (e: Exception) {
            return try {
                val legacy = brain.think(text)
                if (legacy.command.isBlank()) Outcome(legacy.say) else legacyOutcome(commands.run(legacy.command))
            } catch (e2: Exception) { Outcome("My online brain failed: ${e.message}", keepOpen = false) }
        }
        return Outcome(answer)
    }

    /** Runs a picked answer (contact, SIM, yes) off the main thread. */
    private fun runOutcome(block: () -> Outcome) {
        val mine = turn
        bubble.setState(OrbState.ACTING)
        Thread {
            val outcome = try { block() } catch (e: Exception) { Outcome("Sorry, that didn't work", keepOpen = false) }
            main.post { if (mine == turn) deliver(outcome) }
        }.start()
    }

    private fun deliver(outcome: Outcome) {
        if (outcome.say.isBlank() && outcome.pending == null) return
        pending = outcome.pending
        if (outcome.pending != null || outcome.keepOpen) keepTalking() else talkUntil = 0
        Convo.add(false, outcome.display)
        bubble.show(outcome.display)
        if (outcome.display.length > 320 && Settings.canDrawOverlays(this)) openChat()
        bubble.setState(if (outcome.verify != null) OrbState.ACTING else OrbState.SPEAKING)

        val verify = outcome.verify
        if (verify != null && outcome.verifyMs > 0) {
            val mine = turn
            main.postDelayed({
                val problem = verify()
                if (problem != null && mine == turn) {
                    Convo.add(false, problem)
                    bubble.show(problem)
                    say(problem, problem, DONE)
                }
            }, outcome.verifyMs)
        }
        say(outcome.display, outcome.say, if (outcome.pending != null) ASK else DONE)
    }

    private fun say(shown: String, spoken: String, id: String = DONE) {
        lastSpoken = spoken.take(700)
        karaoke = shown == spoken
        if (shown != spoken) bubble.show(shown)
        if (tts.speak(lastSpoken, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            proceed(id)
        }
    }

    override fun onDestroy() {
        turn++
        listening = false
        listener?.join(500)
        main.removeCallbacksAndMessages(null)
        speechInput?.cancel()
        recognizer?.destroy()
        runCatching { unregisterReceiver(screenReceiver) }
        bubble.hide()
        tts.setOnUtteranceProgressListener(null)
        tts.shutdown()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_TEXT = "com.fx.jarvis.TEXT"
        const val ACTION_LISTEN = "com.fx.jarvis.LISTEN"
        const val ACTION_PAUSE = "com.fx.jarvis.PAUSE"
        const val ACTION_RESUME = "com.fx.jarvis.RESUME"
        private const val ASK = "ask"
        private const val DONE = "done"
        private const val FOLLOW_UP_MS = 45_000L
    }
}
