package com.fx.jarvis

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings

/**
 * Plays music. Order of preference:
 *  1. If the app already has a live media session (and notification access is on), ask it to play, with no screen opened.
 *  2. Otherwise start the app's "play from search" so it begins playing (the app may come to the front).
 * It checks afterwards whether sound is really playing and corrects itself out loud if not.
 */
object Media {
    private val known = linkedMapOf(
        "spotify" to "com.spotify.music",
        "youtube music" to "com.google.android.apps.youtube.music",
        "boomplay" to "com.afmobi.boomplayer",
        "audiomack" to "com.audiomack",
        "deezer" to "deezer.android.app",
        "apple music" to "com.apple.android.music",
        "amazon music" to "com.amazon.mp3",
        "vlc" to "org.videolan.vlc",
        "youtube" to "com.google.android.youtube",
    )

    fun isMediaApp(name: String): Boolean {
        val n = name.lowercase()
        return known.keys.any { it in n || n in it } || n == "music"
    }

    private fun installed(context: Context, pkg: String) =
        try { context.packageManager.getLaunchIntentForPackage(pkg) != null } catch (_: Exception) { false }

    /** App label to (label, package). */
    private fun resolve(context: Context, wanted: String): Pair<String, String>? {
        val w = wanted.lowercase().trim()
        if (w.isEmpty()) return null
        known.entries.firstOrNull { (k, p) -> (k == w || k in w || w in k) && installed(context, p) }
            ?.let { return Pair(it.key.replaceFirstChar { c -> c.uppercase() }, it.value) }
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        apps.firstOrNull { it.loadLabel(pm).toString().lowercase().replace(" ", "") == w.replace(" ", "") }
            ?.let { return Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
        return null
    }

    private fun defaultApp(context: Context): Pair<String, String>? {
        if (Convo.lastMedia.isNotEmpty()) resolve(context, Convo.lastMedia)?.let { return it }
        for ((label, pkg) in known) if (installed(context, pkg)) return Pair(label.replaceFirstChar { it.uppercase() }, pkg)
        return null
    }

    private fun audible(context: Context) = context.getSystemService(AudioManager::class.java).isMusicActive

    fun play(context: Context, commands: Commands, query: String, app: String): Outcome {
        val chosen = if (app.isNotBlank()) resolve(context, app) else defaultApp(context)
        if (app.isNotBlank() && chosen == null) return Outcome("I couldn't find an app called $app", keepOpen = false)
        val label = chosen?.first ?: "your music app"
        val pkg = chosen?.second
        if (chosen != null) Convo.lastMedia = chosen.first
        val what = if (query.isBlank()) "music" else query

        // A chain of routes. After each, wait and check whether sound really started before trying the next.
        val sleeps = if (query.isBlank()) 0L else 2500L
        fun heard() = audible(context)

        if (pkg != null && query.isNotBlank()) {
            // 1. A live media session (needs notification access)
            if (viaSession(context, pkg, query)) { Thread.sleep(sleeps); if (heard()) return playing(context, what, label) }
            // 2. The app's own media service
            if (viaBrowser(context, pkg, query)) { Thread.sleep(sleeps); if (heard()) return playing(context, what, label) }
        }

        // 3. Launch the app with a "play from search" request (it comes to the front)
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, query)
        if (pkg != null) intent.setPackage(pkg)
        val canStart = intent.resolveActivity(context.packageManager) != null
        var launched = false
        if (canStart && Settings.canDrawOverlays(context)) {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); launched = true
        } else if (pkg != null) {
            context.packageManager.getLaunchIntentForPackage(pkg)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); launched = true }
        }
        if (!launched) return Outcome("I couldn't find a music app to play that", keepOpen = false)

        if (pkg != null && query.isNotBlank()) {
            // 4. The app is now running: ask its session / media service again, then press play.
            Thread.sleep(3500)
            if (!heard() && viaSession(context, pkg, query)) Thread.sleep(2500)
            if (!heard() && viaBrowser(context, pkg, query)) Thread.sleep(2500)
            if (!heard()) { commands.media(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, ""); Thread.sleep(1500) }
        }
        return Outcome(if (query.isBlank()) "Starting $label" else "Starting $what on $label", keepOpen = false, verifyMs = 3000, verify = {
            if (audible(context)) null
            else "$label opened, but nothing is playing. It may need you to sign in, or your plan may not let apps choose songs."
        })
    }

    private fun playing(context: Context, what: String, label: String) =
        Outcome("Playing $what on $label", keepOpen = false)

    private fun viaSession(context: Context, pkg: String, query: String): Boolean = try {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val session = manager.getActiveSessions(ComponentName(context, JarvisNotifications::class.java)).firstOrNull { it.packageName == pkg }
        if (session != null) { session.transportControls.playFromSearch(query, Bundle()); true } else false
    } catch (_: Exception) { false }

    /** Connects to the app's MediaBrowserService, which also starts the app, and sends playFromSearch. */
    private fun viaBrowser(context: Context, pkg: String, query: String): Boolean {
        val service = try {
            context.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService").setPackage(pkg), 0).firstOrNull()
        } catch (_: Exception) { null } ?: return false
        val latch = CountDownLatch(1)
        var ok = false
        var browser: MediaBrowser? = null
        val main = Handler(Looper.getMainLooper())
        main.post {
            try {
                browser = MediaBrowser(context, ComponentName(pkg, service.serviceInfo.name), object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        try {
                            val controller = MediaController(context, browser!!.sessionToken)
                            controller.transportControls.prepareFromSearch(query, Bundle())
                            controller.transportControls.playFromSearch(query, Bundle())
                            ok = true
                        } catch (_: Exception) { }
                        latch.countDown()
                    }
                    override fun onConnectionFailed() { latch.countDown() }
                    override fun onConnectionSuspended() { latch.countDown() }
                }, null)
                browser?.connect()
            } catch (_: Exception) { latch.countDown() }
        }
        latch.await(6, TimeUnit.SECONDS)
        main.postDelayed({ runCatching { browser?.disconnect() } }, 4000)
        return ok
    }

    /** Whether notification access (needed for background control) is on. */
    fun hasSessionAccess() = JarvisNotifications.instance != null
}
