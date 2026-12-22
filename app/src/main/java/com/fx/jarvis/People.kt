package com.fx.jarvis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.ContactsContract.CommonDataKinds.Phone

class Person(val id: Long, val name: String, val numbers: List<Num>, val score: Int) {
    class Num(val number: String, val label: String) {
        val tail: String get() = number.filter { it.isDigit() }.takeLast(4)
        val short: String get() = "$label ending $tail"
    }
}

/** Contact search that finds every plausible match, so Jarvis can ask instead of guessing. */
object People {
    fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun clean(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun lev(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** Names that sound alike ("Jon", "John") share a code. */
    private fun soundex(word: String): String {
        val w = word.filter { it in 'a'..'z' }
        if (w.isEmpty()) return ""
        val codes = "01230120022455012623010202"
        val sb = StringBuilder().append(w[0].uppercaseChar())
        var last = codes[w[0] - 'a']
        for (ch in w.drop(1)) {
            val c = codes[ch - 'a']
            if (c != '0' && c != last) sb.append(c)
            if (ch != 'h' && ch != 'w') last = c
            if (sb.length == 4) break
        }
        return sb.toString().padEnd(4, '0')
    }

    private fun score(rawName: String, wanted: String): Int {
        val name = clean(rawName)
        if (name.isEmpty()) return 0
        if (name == wanted) return 100
        val nt = name.split(" ")
        val wt = wanted.split(" ")
        if (nt.toSet() == wt.toSet()) return 95
        if (wt.all { it in nt }) return 80
        if (name.startsWith(wanted)) return 75
        if (nt.any { t -> wt.any { w -> t.startsWith(w) && w.length >= 3 } }) return 70
        if (name.contains(wanted)) return 60
        if (wt.size == 1 && wanted.length >= 4 && nt.any { lev(it, wanted) <= 1 }) return 55
        if (wt.size == 1 && wanted.length >= 3) {
            val code = soundex(wanted)
            if (code.isNotEmpty() && nt.any { soundex(it) == code }) return 50
        }
        return 0
    }

    fun typeLabel(type: Int, custom: String?): String = when (type) {
        Phone.TYPE_MOBILE -> "mobile"
        Phone.TYPE_WORK, Phone.TYPE_WORK_MOBILE -> "work"
        Phone.TYPE_HOME -> "home"
        Phone.TYPE_CUSTOM -> custom?.lowercase()?.ifBlank { "other" } ?: "other"
        else -> "other"
    }

    private class Acc(val name: String, val nums: MutableList<Person.Num> = mutableListOf())

    /** Best matches first. A single exact match is returned alone; otherwise every close match is returned. */
    fun search(context: Context, name: String): List<Person> {
        val wanted = clean(name)
        if (wanted.isEmpty() || !granted(context, Manifest.permission.READ_CONTACTS)) return emptyList()
        val rows = LinkedHashMap<Long, Acc>()
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val number = c.getString(2).orEmpty().trim()
                if (number.isEmpty()) continue
                val acc = rows.getOrPut(id) { Acc(c.getString(1).orEmpty()) }
                val digits = number.filter { it.isDigit() }.takeLast(9)
                if (acc.nums.none { it.number.filter { d -> d.isDigit() }.takeLast(9) == digits }) {
                    acc.nums.add(Person.Num(number, typeLabel(c.getInt(3), c.getString(4))))
                }
            }
        }
        val scored = rows.map { (id, acc) -> Person(id, acc.name, acc.nums, score(acc.name, wanted)) }.filter { it.score > 0 }
        if (scored.isEmpty()) return emptyList()
        val best = scored.maxOf { it.score }
        val floor = if (best >= 95) 95 else maxOf(50, best - 25)
        return scored.filter { it.score >= floor }.sortedWith(compareByDescending<Person> { it.score }.thenBy { it.name }).take(8)
    }

    /** The last number he dialled: (name or "", number). Needs call log permission. */
    fun lastOutgoing(context: Context): Pair<String, String>? {
        if (!granted(context, Manifest.permission.READ_CALL_LOG)) return null
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME),
            "${CallLog.Calls.TYPE} = ?", arrayOf(CallLog.Calls.OUTGOING_TYPE.toString()),
            "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            if (c.moveToFirst()) {
                val number = c.getString(0).orEmpty()
                if (number.isNotEmpty()) return Pair(c.getString(1).orEmpty(), number)
            }
        }
        return null
    }
}
