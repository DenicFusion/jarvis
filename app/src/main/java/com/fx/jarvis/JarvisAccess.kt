package com.fx.jarvis

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Locks the screen, draws the bubble over the lock screen, and flips Quick Settings switches when asked
 * (Wi-Fi, data, Bluetooth...). It looks at the screen only while it is doing one of those switches.
 */
class JarvisAccess : AccessibilityService() {
    enum class Tap { NOT_FOUND, ALREADY, TAPPED }

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun canReadTiles(): Boolean = serviceInfo?.capabilities?.and(
        android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT) != 0

    private fun roots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        try { windows.mapNotNullTo(list) { it.root } } catch (_: Exception) { }
        rootInActiveWindow?.let { list.add(it) }
        return list
    }

    private fun describe(n: AccessibilityNodeInfo): String {
        val state = if (Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString().orEmpty() else ""
        return listOf(n.text, n.contentDescription, state).joinToString(" ") { it?.toString().orEmpty() }.lowercase()
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 5) { if (cur.isClickable) return cur; cur = cur.parent; hops++ }
        return null
    }

    private fun find(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var best: AccessibilityNodeInfo? = null
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 1500) {
            val n = queue.removeFirst()
            val d = describe(n)
            if (d.isNotBlank() && labels.any { l -> d.contains(l) } && clickable(n) != null) {
                // prefer the tile whose own text is exactly the label
                val own = n.text?.toString()?.lowercase().orEmpty()
                if (labels.any { it == own }) return n
                if (best == null) best = n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return best
    }

    private fun looksOn(n: AccessibilityNodeInfo): Boolean? {
        if (n.isCheckable) return n.isChecked
        val c = clickable(n)
        if (c != null && c.isCheckable) return c.isChecked
        val d = describe(n)
        return when {
            Regex("\\b(off|disabled|not connected)\\b").containsMatchIn(d) -> false
            Regex("\\b(on|enabled|connected)\\b").containsMatchIn(d) -> true
            else -> null
        }
    }

    /** What the screen shows right now, as short text, so a failed switch can be diagnosed. */
    fun dump(): String {
        val seen = LinkedHashSet<String>()
        for (r in roots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(r)
            var guard = 0
            while (queue.isNotEmpty() && guard++ < 800 && seen.size < 40) {
                val n = queue.removeFirst()
                val d = describe(n).trim()
                if (d.isNotEmpty()) seen.add(d.take(40) + if (n.isCheckable) (if (n.isChecked) " [on]" else " [off]") else "")
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
        }
        return seen.joinToString(" | ")
    }

    fun back() { performGlobalAction(GLOBAL_ACTION_BACK) }

    /** Finds a row with this label on the current screen and flips the switch beside it. Blocking. */
    fun tapSwitch(labels: List<String>, want: Boolean): Tap {
        var row: AccessibilityNodeInfo? = null
        for (attempt in 0 until 8) {
            for (r in roots()) {
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(r)
                var guard = 0
                while (queue.isNotEmpty() && guard++ < 1500 && row == null) {
                    val n = queue.removeFirst()
                    val own = n.text?.toString()?.lowercase().orEmpty().ifEmpty { n.contentDescription?.toString()?.lowercase().orEmpty() }
                    if (own.isNotEmpty() && labels.any { own == it || own.startsWith("$it ") || own.startsWith("$it,") }) row = n
                    for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
                }
                if (row != null) break
            }
            if (row != null) break
            Thread.sleep(500)
        }
        val label = row ?: return Tap.NOT_FOUND
        // the switch sits in the same row: climb a few levels and take the first checkable node
        var holder: AccessibilityNodeInfo? = label
        var sw: AccessibilityNodeInfo? = null
        var hops = 0
        while (holder != null && hops < 5 && sw == null) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(holder)
            var guard = 0
            while (queue.isNotEmpty() && guard++ < 60 && sw == null) {
                val n = queue.removeFirst()
                if (n.isCheckable) sw = n
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
            holder = holder.parent; hops++
        }
        val target = sw ?: return Tap.NOT_FOUND
        if (target.isChecked == want) return Tap.ALREADY
        val ok = (if (target.isClickable) target else clickable(target) ?: clickable(label))?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        Thread.sleep(500)
        return if (ok) Tap.TAPPED else Tap.NOT_FOUND
    }

    /** Blocking (sleeps): call from a worker thread. Opens Quick Settings, taps the tile if it is not already right, closes it. */
    fun tapTile(labels: List<String>, want: Boolean): Tap {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        var node: AccessibilityNodeInfo? = null
        for (attempt in 0 until 6) {
            Thread.sleep(500)
            for (r in roots()) { node = find(r, labels); if (node != null) break }
            if (node != null) break
        }
        val tile = node ?: run { performGlobalAction(GLOBAL_ACTION_BACK); return Tap.NOT_FOUND }
        val state = looksOn(tile)
        var result = Tap.ALREADY
        if (state != want) {
            clickable(tile)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            result = Tap.TAPPED
            Thread.sleep(600)
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        Thread.sleep(300)
        performGlobalAction(GLOBAL_ACTION_BACK)
        return result
    }

    companion object {
        var instance: JarvisAccess? = null
            private set
    }
}
