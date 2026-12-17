package com.fx.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Online brain: understands free wording and answers questions using Gemini. */
class Brain(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var key: String
        get() = prefs.getString("key", "").orEmpty()
        set(value) { prefs.edit().putString("key", value).apply() }

    data class Answer(val command: String, val say: String)

    /** Blocking network call; run it off the main thread. */
    fun think(spoken: String): Answer {
        val prompt = """
            You are Jarvis, a voice assistant on an Android phone. The user's speech, which may
            be slightly misheard, was: ${JSONObject.quote(spoken)}
            Reply with only JSON: {"command": "...", "say": "..."}
            If they want a phone action, set command to exactly one of these forms:
            turn on flashlight / turn off flashlight / call NAME / whatsapp NAME saying TEXT /
            text NAME saying TEXT / open APP / set alarm for H:MM am / play SONG on spotify /
            play music / pause / next song / volume up / volume down / take a screenshot /
            take a selfie / lock my phone / battery / what time is it / what is the date
            Otherwise set command to "" and put a short spoken answer (at most two sentences)
            in say. If it is a phone action not in the list, say you cannot do it yet.
        """.trimIndent()
        var problem = "no reply"
        // Try with web search for fresh facts first, then without it.
        for (model in listOf("gemini-3.5-flash-lite", "gemini-flash-latest")) {
            for (search in listOf(true, false)) {
                try {
                    return ask(model, prompt, search)
                } catch (e: Exception) {
                    problem = e.message ?: "no reply"
                }
            }
        }
        return Answer("", "My online brain failed: $problem")
    }

    private fun ask(model: String, prompt: String, search: Boolean): Answer {
        val body = JSONObject().put("contents", JSONArray().put(
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val link = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val connection = link.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 15000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("x-goog-api-key", key)
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            check(connection.responseCode == 200) { "error ${connection.responseCode}" }
            val reply = JSONObject(connection.inputStream.bufferedReader().readText())
            val parts = reply.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val text = (0 until parts.length()).joinToString("") {
                parts.getJSONObject(it).optString("text")
            }
            val json = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            return Answer(json.optString("command"), json.optString("say"))
        } finally {
            connection.disconnect()
        }
    }
}
