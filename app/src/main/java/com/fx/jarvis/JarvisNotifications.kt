package com.fx.jarvis

import android.app.Notification
import android.service.notification.NotificationListenerService

/** Lets Jarvis read his notifications aloud and control the music that is playing. Reads nothing unless he asks. */
class JarvisNotifications : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }

    /** Short lines like "WhatsApp: John: on my way", newest first. */
    fun recent(limit: Int = 6): List<String> {
        val pm = packageManager
        return try {
            activeNotifications.filter { it.packageName != packageName && !it.isOngoing }
                .sortedByDescending { it.postTime }
                .mapNotNull { n ->
                    val extras = n.notification.extras
                    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                    if (title.isEmpty() && text.isEmpty()) return@mapNotNull null
                    val app = try { pm.getApplicationLabel(pm.getApplicationInfo(n.packageName, 0)).toString() } catch (_: Exception) { n.packageName }
                    "$app: " + listOf(title, text).filter { it.isNotEmpty() }.joinToString(": ").take(140)
                }.take(limit)
        } catch (_: Exception) { emptyList() }
    }

    companion object {
        var instance: JarvisNotifications? = null
            private set
    }
}
