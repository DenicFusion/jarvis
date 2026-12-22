package com.fx.jarvis

import android.os.Handler
import android.os.Looper

data class Msg(val fromUser: Boolean, val text: String)

/** What Jarvis remembers about the conversation, so follow-ups like "play Asake" after "open Spotify" just work. */
object Convo {
    val messages = mutableListOf<Msg>()
    var lastApp = ""
    var lastMedia = ""
    var lastContact = ""
    var onChange: (() -> Unit)? = null
    private var lastTouch = 0L
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun add(fromUser: Boolean, text: String) {
        if (text.isBlank()) return
        val now = System.currentTimeMillis()
        // After ten quiet minutes a new conversation starts: old context must not cause wrong assumptions.
        if (now - lastTouch > 600_000) { lastApp = ""; lastMedia = ""; lastContact = "" }
        lastTouch = now
        messages.add(Msg(fromUser, text.trim()))
        while (messages.size > 60) messages.removeAt(0)
        main.post { onChange?.invoke() }
    }

    @Synchronized
    fun recent(n: Int = 6): List<String> =
        messages.takeLast(n).map { (if (it.fromUser) "FX: " else "Jarvis: ") + it.text.take(200) }
}
