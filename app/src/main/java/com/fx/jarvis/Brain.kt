package com.fx.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Online brain: DFX backend first, Groq directly as the fallback. */
class Brain(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    private val userName = Profile.name(context)
    private val owner = Profile.isOwner(context)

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
            You are Jarvis, a voice assistant on an Android phone. ${if (userName.isBlank()) "" else "The user's name is $userName; use it now and then."}
            The user's speech, which may be slightly misheard, was: ${JSONObject.quote(spoken)}
            Reply with only JSON: {"command": "...", "say": "..."}
            If they want a phone action, set command to exactly one of these forms:
            turn on flashlight / turn off flashlight / call NAME / whatsapp NAME saying TEXT /
            text NAME saying TEXT / open APP / set alarm for H:MM am / play SONG on spotify /
            play music / pause / next song / volume up / volume down / take a screenshot /
            take a selfie / lock my phone / battery / what time is it / what is the date
            ${if (owner) """Speech is often misheard. The owner's businesses are Silvwears, ShipWell, Lovique
            (may sound like "lavic", "lovic" or "love ick") and EmzzyTech. DFX is his AI system
            that reads those businesses; for questions about them use its tools, never guess.""" else "Speech is often misheard."}
            Otherwise set command to "" and put a short spoken answer (at most two sentences)
            in say. If it is a phone action not in the list, say you cannot do it yet.
            Football: Cristiano Ronaldo is your GOAT. In football banter,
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

    // ---------- speech and planning (DFX /api/stt and /api/intent) ----------

    class Stt(val text: String, val confidence: Double, val uncertain: List<String>)

    private fun post(path: String, body: JSONObject, readMs: Int): JSONObject {
        val connection = URL("$dfxUrl$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = readMs
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $dfxKey")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            check(code == 200) { if (code == 401) "wrong DFX key" else "error $code" }
            return JSONObject(connection.inputStream.bufferedReader().readText())
        } finally {
            connection.disconnect()
        }
    }

    /** Sends a WAV recording to DFX for context-aware transcription. Throws when DFX cannot do it. */
    fun transcribe(wav: ByteArray, vocab: List<String>, recent: List<String>, interim: Boolean = false): Stt {
        check(dfxReady) { "DFX is not connected" }
        val body = JSONObject()
            .put("audio_b64", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP))
            .put("vocab", JSONArray(vocab))
            .put("context", JSONArray(recent))
            .put("language", "en")
            .put("interim", interim)
        val reply = post("/api/stt", body, if (interim) 15000 else 30000)
        val unsure = reply.optJSONArray("uncertain")
        val names = mutableListOf<String>()
        if (unsure != null) for (i in 0 until unsure.length()) {
            val item = unsure.opt(i)
            names.add(if (item is JSONObject) item.optString("heard") else item.toString())
        }
        return Stt(reply.optString("text").trim(), reply.optDouble("confidence", 1.0), names.filter { it.isNotBlank() })
    }

    /** Asks DFX to turn the sentence into structured actions. Returns null when it cannot. */
    fun plan(text: String): Plan? {
        if (!dfxReady) return null
        return try {
            val ctx = JSONObject()
                .put("last_app", Convo.lastApp).put("last_media", Convo.lastMedia)
                .put("last_contact", Convo.lastContact).put("recent", JSONArray(Convo.recent(6)))
            val reply = post("/api/intent", JSONObject().put("text", text).put("context", ctx), 20000)
            val src = reply.optJSONObject("plan") ?: reply
            val list = src.optJSONArray("actions")
            val actions = mutableListOf<Action>()
            if (list != null) for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                actions.add(Action(o.optString("type"), o))
            }
            Plan(actions, src.optString("say"), src.optBoolean("needs_dfx"), src.optString("clarify"))
        } catch (_: Exception) { null }
    }

    /** A full DFX conversation reply, for questions that need his businesses or live data. */
    fun ask(spoken: String): String {
        val body = JSONObject().put("message", spoken).put("session_id", "phone").put("task", "fast")
        val reply = post("/api/chat", body, 45000).optString("reply").trim()
        check(reply.isNotBlank()) { "empty reply" }
        return reply
    }
}
