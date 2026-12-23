package com.fx.jarvis

import org.json.JSONObject

/** One structured thing to do, e.g. type "play_media" with query "Asake". */
class Action(val type: String, val o: JSONObject = JSONObject()) {
    fun s(key: String): String = o.optString(key, "").trim()
    fun i(key: String, default: Int = 0): Int = o.optInt(key, default)
    fun b(key: String, default: Boolean = false): Boolean = o.optBoolean(key, default)
}

class Plan(
    val actions: List<Action> = emptyList(),
    val say: String = "",
    val needsDfx: Boolean = false,
    val clarify: String = "",
)

/**
 * Fast offline understanding of the clear, common commands. It tells apart:
 *   "open Spotify"                    -> only opens it
 *   "play a song by Asake"            -> only plays (in the app he used last)
 *   "open Spotify and play Asake"     -> opens, then plays
 * Anything it does not recognise returns null and goes to the online planner.
 */
object LocalIntent {
    private fun act(type: String, vararg pairs: Pair<String, Any>) = Action(type, JSONObject(mapOf(*pairs)))
    private fun plan(vararg actions: Action) = Plan(actions.toList())
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val words = mapOf("a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0,
        "six" to 6.0, "seven" to 7.0, "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "fifteen" to 15.0, "twenty" to 20.0,
        "thirty" to 30.0, "forty" to 40.0, "forty five" to 45.0, "sixty" to 60.0, "half" to 0.5)

    /** "a song by Asake", "some Burna Boy", "Essence by Wizkid" -> the part to search for. */
    private fun cleanQuery(raw: String): String {
        var q = raw.trim()
        q = q.replace(rx("^(?:me )?(?:a |an |some |any |the )?(?:new |latest |good |nice )?(?:songs?|music|tracks?|tunes?|something|playlist)\\s+(?:by|from|of)\\s+"), "")
        q = q.replace(rx("^(?:some|any)\\s+"), "")
        return q.trim()
    }

    fun parse(input: String): Plan? {
        var t = input.trim().trimEnd('.', '!', '?', ',').replace(Regex("\\s+"), " ")
        t = t.replace(rx("^(?:hey |ok |okay )?(?:jarvis[, ]+)?(?:please |can you |could you |i want you to |i would like you to )+"), "").trim()
        t = t.replace(rx("^jarvis[, ]+"), "").trim()
        if (t.isEmpty()) return null
        val lower = t.lowercase()

        // --- open X and play Y ---
        rx("^(?:open|launch|start) (?:the )?(.+?)(?: app)? (?:and|then|and then) (?:play|search for|put on) (.+)$").find(t)?.let {
            val app = it.groupValues[1].trim()
            var query = it.groupValues[2]
            query = query.replace(rx("\\s+(?:on|in|using|with|from)\\s+${Regex.escape(app)}$"), "")
            return plan(act("open_app", "app" to app), act("play_media", "query" to cleanQuery(query), "app" to app))
        }

        // --- play ---
        rx("^play (.+)$").find(t)?.let {
            var rest = it.groupValues[1].trim()
            var app = ""
            rx("^(.+?)\\s+(?:on|in|using|with|from)\\s+([a-z][a-z0-9 ]{2,24})$").find(rest)?.let { m ->
                rest = m.groupValues[1].trim()
                app = m.groupValues[2].trim()
            }
            val query = cleanQuery(rest)
            if (rx("^(?:a |some |any )?(?:songs?|music|tracks?|something|it|again)?$").matches(query)) {
                return plan(act("media_control", "op" to "resume"))
            }
            return plan(act("play_media", "query" to query, "app" to app))
        }

        // --- calls ---
        if (rx("^(?:redial|call (?:the )?(?:last|previous) number|call back|call again|dial again)$").matches(lower)) return plan(act("redial"))
        rx("^(?:call|phone|ring|dial) (.+)$").find(t)?.let {
            var name = it.groupValues[1].trim()
            var sim = 0
            rx("\\s+(?:on|using|with|via|from|through)\\s+(?:the\\s+)?(?:sim(?: card)?\\s*)?(one|two|1|2|first|second)(?:\\s+sim(?: card)?)?$").find(name)?.let { m ->
                sim = if (m.groupValues[1].lowercase() in setOf("one", "1", "first")) 1 else 2
                name = name.substring(0, m.range.first).trim()
            }
            rx("\\s+(?:on|using|with|via|from|through)\\s+sim\\s*(?:card\\s*)?(one|two|1|2)$").find(name)?.let { m ->
                sim = if (m.groupValues[1].lowercase() in setOf("one", "1")) 1 else 2
                name = name.substring(0, m.range.first).trim()
            }
            if (name.isNotEmpty()) return plan(act("call", "name" to name, "sim" to sim))
        }
        if (rx("^(?:end|cut|drop|finish)(?: the| this)?(?: phone)? ?call$|^hang up(?: the call)?$").matches(lower)) return plan(act("end_call"))
        if (rx("^(?:answer|pick up|accept)(?: the| this)?(?: phone)?(?: call)?$").matches(lower)) return plan(act("answer_call"))
        if (rx("^(?:reject|decline|ignore|cancel)(?: the| this)?(?: incoming)?(?: phone)? ?call$").matches(lower)) return plan(act("reject_call"))

        // --- contacts ---
        if (rx("^(?:open|show|launch) (?:my |the )?contacts(?: app)?$").matches(lower)) return plan(act("open_contacts"))
        rx("^(?:find|search(?: for)?|look up|lookup) (?:a |the )?contact (.+)$").find(t)?.let { return plan(act("find_contact", "name" to it.groupValues[1].trim())) }
        rx("^(?:find|search for|look for) (.+?) in (?:my )?contacts$").find(t)?.let { return plan(act("find_contact", "name" to it.groupValues[1].trim())) }
        rx("^what(?:'s| is) (.+?)(?:'s|s)? (?:phone )?number$").find(t)?.let { return plan(act("contact_info", "name" to it.groupValues[1].trim())) }
        rx("^(?:show|get|give me) (.+?)(?:'s|s)? (?:contact )?(?:info|information|details|number)$").find(t)?.let { return plan(act("contact_info", "name" to it.groupValues[1].trim())) }

        // --- messages ---
        rx("^(?:send (?:a )?)?whatsapp (?:message )?(?:to )?(.+?) (?:saying|that says|and say) (.+)$").find(t)?.let {
            return plan(act("message", "channel" to "whatsapp", "name" to it.groupValues[1].trim(), "text" to it.groupValues[2].trim()))
        }
        rx("^(?:send (?:a )?)?(?:text|sms|message) (?:message )?(?:to )?(.+?) (?:saying|that says|and say) (.+)$").find(t)?.let {
            return plan(act("message", "channel" to "sms", "name" to it.groupValues[1].trim(), "text" to it.groupValues[2].trim()))
        }

        // --- timer ---
        rx("^(?:set |start )?(?:a |an )?timer (?:for |of )?(\\d+(?:\\.\\d+)?|[a-z]+(?: [a-z]+)?)\\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)$").find(t)?.let {
            val n = it.groupValues[1].lowercase().toDoubleOrNull() ?: words[it.groupValues[1].lowercase()]
            if (n != null) {
                val unit = it.groupValues[2].lowercase()
                val seconds = when {
                    unit.startsWith("h") -> n * 3600
                    unit.startsWith("m") -> n * 60
                    else -> n
                }.toInt()
                if (seconds in 1..86400) return plan(act("timer", "seconds" to seconds))
            }
        }

        // --- navigation ---
        rx("^(?:navigate|directions|take me|drive|route)(?: me)?(?: to| home)? ?(.*)$").find(t)?.let {
            val dest = it.groupValues[1].trim()
            if (dest.isNotEmpty()) return plan(act("navigate", "destination" to dest, "mode" to "driving"))
        }
        rx("^how (?:do i|to) get to (.+)$").find(t)?.let { return plan(act("navigate", "destination" to it.groupValues[1].trim(), "mode" to "driving")) }

        // --- switches: wifi, data, bluetooth, dnd... ---
        run {
            val switchWords = "(wi-?fi|wi fi|wireless|bluetooth|mobile data|cellular data|data|internet|do not disturb|don'?t disturb|dnd|airplane(?: mode)?|aeroplane(?: mode)?|flight mode|hotspot|location|gps|nfc|auto-?rotate|auto rotation|rotation|battery saver|power saving(?: mode)?|silent(?: mode)?|vibrate(?: mode)?|vibration(?: mode)?)"
            val m = rx("^(?:please )?(?:turn|switch|put|set|enable|disable|activate|deactivate)\\s+(on|off)?\\s*(?:the |my )?$switchWords(?: mode)?\\s*(on|off)?$").find(t)
            if (m != null) {
                val word = (m.groupValues[1] + m.groupValues[3]).lowercase()
                val verbOff = rx("^(?:please )?(?:disable|deactivate)\\b").containsMatchIn(t)
                val on = when { word.contains("off") -> false; word.contains("on") -> true; verbOff -> false; else -> true }
                val name = m.groupValues[2].lowercase().replace("-", "").replace(" mode", "")
                val target = when {
                    name.startsWith("wi") || name == "wireless" -> "wifi"
                    name == "bluetooth" -> "bluetooth"
                    name.contains("data") || name == "internet" -> "mobile_data"
                    name.contains("disturb") || name == "dnd" -> "dnd"
                    name.startsWith("airplane") || name.startsWith("aeroplane") || name.startsWith("flight") -> "airplane"
                    name == "hotspot" -> "hotspot"
                    name == "location" || name == "gps" -> "location"
                    name == "nfc" -> "nfc"
                    name.contains("rotat") -> "auto_rotate"
                    name.startsWith("battery") || name.startsWith("power") -> "battery_saver"
                    name.startsWith("silent") -> "silent"
                    name.startsWith("vibrat") -> "vibrate"
                    else -> ""
                }
                if (target.isNotEmpty()) return plan(act("toggle", "target" to target, "on" to on))
            }
        }

        // --- settings panels ---
        rx("^(?:open |show )?(wi-?fi|bluetooth|display|brightness|sound|battery|location|airplane|nfc|storage|accessibility|date|language|notification)s?(?: settings)?$").find(t)?.let {
            return plan(act("settings", "target" to it.groupValues[1].lowercase().replace("-", "")))
        }

        // --- notifications, files ---
        if (rx("^(?:read|what(?:'s| are)|check)(?: me)?(?: my| the)? (?:new )?notifications?$").matches(lower)) return plan(act("read_notifications"))
        if (rx("^(?:open )?(?:my )?(?:files|downloads|file manager)$").matches(lower)) return plan(act("open_files"))

        // --- open (last, so the patterns above win) ---
        rx("^(?:open|launch|start) (?:the )?(.+?)(?: app)?$").find(t)?.let {
            val app = it.groupValues[1].trim()
            if (rx("^d\\s?f\\s?x$").matches(app)) return plan(act("open_dfx"))
            if (app.equals("contacts", true)) return plan(act("open_contacts"))
            if (app.isNotEmpty()) return plan(act("open_app", "app" to app))
        }
        return null
    }
}
