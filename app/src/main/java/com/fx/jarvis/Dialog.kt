package com.fx.jarvis

/** What happened when Jarvis ran something: what to say, what to show, and whether it is waiting for an answer. */
class Outcome(
    val say: String,
    val display: String = say,
    val pending: Pending? = null,
    val keepOpen: Boolean = true,
    val verifyMs: Long = 0,
    val verify: (() -> String?)? = null,
)

/**
 * A question Jarvis asked and is waiting on: which contact, which SIM, "did you mean ...?".
 * The next thing he says is matched against the options (by number, by name, yes/no, or cancel).
 */
class Pending(
    val kind: Kind,
    val prompt: String,
    val options: List<String>,
    val onPick: (Int) -> Outcome,
) {
    enum class Kind { CHOICE, CONFIRM }

    companion object {
        const val CANCEL = -1
        private val numbers = mapOf(
            "one" to 1, "won" to 1, "first" to 1, "1st" to 1, "two" to 2, "second" to 2, "2nd" to 2,
            "three" to 3, "third" to 3, "3rd" to 3, "four" to 4, "fourth" to 4, "five" to 5, "fifth" to 5,
            "six" to 6, "sixth" to 6, "seven" to 7, "seventh" to 7, "eight" to 8, "eighth" to 8,
            "nine" to 9, "ninth" to 9, "ten" to 10, "tenth" to 10,
        )
        private val shortNumbers = mapOf("to" to 2, "too" to 2, "for" to 4)
        private val filler = setOf("the", "one", "call", "please", "that", "with", "number", "option", "sim", "pick", "choose", "select")

        fun confirm(prompt: String, onYes: () -> Outcome) =
            Pending(Kind.CONFIRM, prompt, listOf("Yes", "No")) { onYes() }
    }

    /** Index of the chosen option, CANCEL, or null when it was not understood. */
    fun resolve(spoken: String): Int? {
        val t = spoken.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return null
        if (Regex("\\b(cancel|never ?mind|forget it|stop|abort)\\b").containsMatchIn(t)) return CANCEL
        if (kind == Kind.CONFIRM) {
            if (Regex("^(yes|yeah|yep|yup|sure|ok|okay|go ahead|do it|confirm|correct|that s right|please do)\\b").containsMatchIn(t)) return 0
            if (Regex("^(no|nope|nah|don t|do not)\\b").containsMatchIn(t)) return CANCEL
            return null
        }
        if (t == "no" || t == "none" || t == "none of them") return CANCEL
        val words = t.split(" ")
        if (words.contains("last")) return options.size - 1
        for (w in words) {
            val n = w.toIntOrNull() ?: numbers[w] ?: (if (words.size <= 3) shortNumbers[w] else null)
            if (n != null) return if (n in 1..options.size) n - 1 else null
        }
        val named = words.filter { it.length > 2 && it !in filler }
        if (named.isNotEmpty()) {
            val hits = options.indices.filter { idx ->
                val o = options[idx].lowercase()
                named.all { it in o }
            }
            if (hits.size == 1) return hits[0]
        }
        return null
    }

    fun reask(): Outcome = when (kind) {
        Kind.CONFIRM -> Outcome("Please say yes or no.", pending = this)
        Kind.CHOICE -> Outcome("Sorry, say a number from 1 to ${options.size}, or cancel.", pending = this)
    }
}
