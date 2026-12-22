package com.fx.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract

/**
 * Names and terms Jarvis must get right: his businesses, artists, his own words, his contacts and his apps.
 * Used to bias recognition (sent to DFX) and to repair mistakes locally when DFX is unavailable.
 */
object Vocab {
    private val base = listOf(
        "EmzzyTech", "Silvwears", "ShipWell", "Lovique", "DFX", "Jarvis", "Claude", "Claude AI", "Anthropic",
        "ChatGPT", "Gemini", "Spotify", "WhatsApp", "Telegram", "YouTube", "Asake", "Burna Boy", "Wizkid",
        "Davido", "Rema", "Tems", "Ayra Starr", "Ronaldo", "Cristiano Ronaldo",
    )

    /** Common mishearings of his business names; safe to fix without asking. */
    private val aliases = mapOf(
        "mztech" to "EmzzyTech", "emztech" to "EmzzyTech", "emzytech" to "EmzzyTech", "emzzytec" to "EmzzyTech",
        "emzytec" to "EmzzyTech", "mztechnology" to "EmzzyTech", "emsytech" to "EmzzyTech", "embzytech" to "EmzzyTech",
        "silverwears" to "Silvwears", "silvwear" to "Silvwears", "silverwear" to "Silvwears", "silvawears" to "Silvwears",
        "lavic" to "Lovique", "lovic" to "Lovique", "loveick" to "Lovique", "lovike" to "Lovique", "lavique" to "Lovique",
        "shipwel" to "ShipWell", "shipwill" to "ShipWell", "defex" to "DFX", "deffex" to "DFX",
    )

    @Volatile private var learned: List<String> = emptyList()
    @Volatile private var learnedAt = 0L

    private fun norm(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

    fun userWords(context: Context): List<String> =
        context.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getString("vocab_words", "").orEmpty()
            .split('\n', ',').map { it.trim() }.filter { it.length >= 2 }

    fun saveUserWords(context: Context, raw: String) {
        context.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().putString("vocab_words", raw.trim()).apply()
    }

    /** Reads contact and app names in the background so recognition can favour them. */
    fun warm(context: Context) {
        if (System.currentTimeMillis() - learnedAt < 600_000) return
        learnedAt = System.currentTimeMillis()
        val app = context.applicationContext
        Thread {
            val out = LinkedHashSet<String>()
            try {
                if (app.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    app.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                        arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use {
                        while (it.moveToNext() && out.size < 400) {
                            val name = it.getString(0).orEmpty().trim()
                            if (name.length >= 3) {
                                out.add(name)
                                name.split(' ').firstOrNull()?.let { first -> if (first.length >= 3) out.add(first) }
                            }
                        }
                    }
                }
            } catch (_: Exception) { }
            try {
                val pm = app.packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .map { it.loadLabel(pm).toString() }.filter { it.length >= 3 }.take(120).forEach { out.add(it) }
            } catch (_: Exception) { }
            learned = out.toList()
        }.start()
    }

    fun all(context: Context): List<String> = (userWords(context) + base + learned).distinct()

    /** What is sent to DFX to bias recognition: his words first, then the rest, capped. */
    fun forServer(context: Context): List<String> =
        (userWords(context) + base + learned.take(100)).distinct().take(150)

    /** Spelled-out letters ("E M Z Z Y") become one word: when he spells something, the spelling wins. */
    fun collapseSpelled(text: String): String =
        Regex("\\b(?:[A-Za-z][\\s.\\-,]+){2,}[A-Za-z]\\b").replace(text) { m ->
            val letters = m.value.split(Regex("[\\s.\\-,]+")).filter { it.isNotEmpty() }
            if (letters.all { it.length == 1 }) letters.joinToString("") else m.value
        }

    /** Known names heard with different spacing or case get their proper spelling. */
    fun canonicalize(text: String, vocab: List<String>): String {
        val toks = Regex("\\S+|\\s+").findAll(text).map { it.value }.toList()
        val entries = vocab.distinct().filter { norm(it).length >= 3 }.sortedByDescending { it.length }
        val out = StringBuilder()
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            if (t.isBlank()) { out.append(t); i++; continue }
            var matched: String? = null
            var endIdx = i
            var trail = ""
            for (span in 3 downTo 1) {
                var count = 0
                var j = i
                var last = i
                val sb = StringBuilder()
                while (j < toks.size && count < span) {
                    if (!toks[j].isBlank()) { sb.append(toks[j]); count++; last = j }
                    j++
                }
                if (count < span) continue
                val joined = norm(sb.toString())
                val hit = entries.firstOrNull { norm(it) == joined }
                    ?: aliases[joined]?.takeIf { !(span == 1 && joined.length < 4) }
                if (hit != null) {
                    matched = hit
                    endIdx = last
                    trail = Regex("[.,!?]+$").find(toks[last])?.value.orEmpty()
                    break
                }
            }
            if (matched != null) { out.append(matched).append(trail); i = endIdx + 1 } else { out.append(t); i++ }
        }
        return out.toString()
    }

    fun fix(context: Context, text: String): String = canonicalize(collapseSpelled(text), all(context))
}
