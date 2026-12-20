package com.fx.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Online brain: DFX backend first, Groq directly as the fallback. */
class Brain(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var key: String
        get() = prefs.getString("groq_key", "").orEmpty()
        set(value) { prefs.edit().putString("groq_key", value.trim()).apply() }

    /** DFX backend connection (Phase 2). When both are set, DFX answers first. */
    var dfxUrl: String
        get() = prefs.getString("dfx_url", "").orEmpty()
        set(value) { prefs.edit().putString("dfx_url", value.trim().trimEnd('/')).apply() }

    var dfxKey: String
        get() = prefs.getString("dfx_key", "").orEmpty()
        set(value) { prefs.edit().putString("dfx_key", value.trim()).apply() }

    val dfxReady: Boolean get() = dfxUrl.isNotEmpty() && dfxKey.isNotEmpty()

    /** True when at least one online brain is configured. */
    val ready: Boolean get() = dfxReady || key.isNotEmpty()

    data class Answer(val command: String, val say: String)

    /** Blocking network call; run it off the main thread. */
    fun think(spoken: String): Answer {
        val prompt = buildPrompt(spoken)
        var problem = ""
        if (dfxReady) {
            try {
                return askDfx(prompt)
            } catch (e: Exception) {
                problem = "DFX: ${e.message ?: "no reply"}"
                if (key.isEmpty()) return Answer("", "DFX could not answer. $problem")
            }
        }
        return thinkWithGroq(prompt, problem)
    }

    private fun buildPrompt(spoken: String): String {
        return """
            You are Jarvis, a voice assistant on an Android phone. The user's speech, which may
            be slightly misheard, was: ${JSONObject.quote(spoken)}
            Reply with only JSON: {"command": "...", "say": "..."}
            If they want a phone action, set command to exactly one of these forms:
            turn on flashlight / turn off flashlight / call NAME / whatsapp NAME saying TEXT /
            text NAME saying TEXT / open APP / set alarm for H:MM am / play SONG on spotify /
            play music / pause / next song / volume up / volume down / take a screenshot /
            take a selfie / lock my phone / battery / what time is it / what is the date
            Speech is often misheard. The owner's businesses are Silvwears, ShipWell, Lovique
            (may sound like "lavic", "lovic" or "love ick") and EmzzyTech. DFX is his AI system
            that reads those businesses; for questions about them use its tools, never guess.
            Otherwise set command to "" and put a short spoken answer (at most two sentences)
            in say. If it is a phone action not in the list, say you cannot do it yet.
            Football: the owner's GOAT is Cristiano Ronaldo, and yours is too. In football banter,
            back Ronaldo proudly and with a little humour, but never invent stats.
        """.trimIndent()
    }

    private fun thinkWithGroq(prompt: String, earlier: String): Answer {
        var problem = earlier
        for (model in listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b")) {
            try {
                return askGroq(model, prompt)
            } catch (e: Exception) {
                problem = (if (earlier.isEmpty()) "" else "$earlier. ") + "Groq: " + (e.message ?: "no reply")
            }
        }
        return Answer("", "My online brain failed. $problem")
    }

    private fun askGroq(model: String, prompt: String): Answer {
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val connection = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 15000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            check(code == 200) { if (code == 429) "Groq rate limit, try again shortly" else "error $code" }
            val reply = JSONObject(connection.inputStream.bufferedReader().readText())
            val text = reply.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content")
            val json = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            return Answer(json.optString("command"), json.optString("say"))
        } finally {
            connection.disconnect()
        }
    }

    /** Sends the request to the DFX backend (Claude/Gemini/Groq gateway with memory and audit log). */
    private fun askDfx(prompt: String): Answer {
        val body = JSONObject()
            .put("message", prompt)
            .put("session_id", "phone")
            .put("task", "fast")
        val connection = URL("$dfxUrl/api/chat").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 45000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $dfxKey")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            check(code == 200) { if (code == 401) "wrong DFX key" else "error $code" }
            val reply = JSONObject(connection.inputStream.bufferedReader().readText()).optString("reply")
            check(reply.isNotBlank()) { "empty reply" }
            val start = reply.indexOf('{')
            val end = reply.lastIndexOf('}')
            if (start >= 0 && end > start) {
                try {
                    val json = JSONObject(reply.substring(start, end + 1))
                    return Answer(json.optString("command"), json.optString("say"))
                } catch (_: Exception) {
                    // Not JSON after all: speak it as plain text.
                }
            }
            return Answer("", reply.trim())
        } finally {
            connection.disconnect()
        }
    }
}
