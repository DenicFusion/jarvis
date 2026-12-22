package com.fx.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var orbHolder: FrameLayout
    private lateinit var brain: Brain
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        brain = Brain(this)
        val c = this
        status = TextView(c).apply {
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            textSize = 15f
            setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 24))
        }
        val title = TextView(c).apply {
            text = "JARVIS"
            setTextColor(Ui.gold)
            textSize = 34f
            letterSpacing = 0.3f
            gravity = Gravity.CENTER
        }
        orbHolder = FrameLayout(c)
        val page = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(c, 24), Ui.dp(c, 48), Ui.dp(c, 24), Ui.dp(c, 32))
            addView(title)
            addView(orbHolder, LinearLayout.LayoutParams(Ui.dp(c, 220), Ui.dp(c, 220)).apply {
                topMargin = Ui.dp(c, 24); gravity = Gravity.CENTER_HORIZONTAL
            })
            addView(status, Ui.params(c, 8))
            addView(Ui.button(c, "Start", primary = true) { start() }, Ui.params(c, 8))
            addView(Ui.button(c, "Stop") {
                stopService(Intent(c, JarvisService::class.java))
                status.text = "Stopped"
            }, Ui.params(c, 10))
            addView(Ui.button(c, "Chat") {
                startActivity(Intent(c, ChatActivity::class.java))
            }, Ui.params(c, 10))
            addView(Ui.button(c, "Settings") {
                startActivity(Intent(c, SettingsActivity::class.java))
            }, Ui.params(c, 10))
        }
        setContentView(ScrollView(c).apply {
            isFillViewport = true
            setBackgroundColor(Color.parseColor(Ui.BACKGROUND))
            addView(page)
        })
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed the orb style or the DFX connection.
        orbHolder.removeAllViews()
        val orb = OrbStyle.saved(this).create(this).apply { demo = true }
        orbHolder.addView(orb, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        status.text = if (brain.ready) "Tap Start, then say \"Hey Jarvis\""
        else "Open Settings to connect DFX"
    }

    private fun start() {
        if (!brain.ready) {
            status.text = "Open Settings to connect DFX first"
            return
        }
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_CALL_LOG)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        val noMic = Manifest.permission.RECORD_AUDIO in missing
        if (missing.isNotEmpty() && (noMic || !asked)) {
            asked = true
            requestPermissions(missing.toTypedArray(), 1)
            status.text = "Allow the permissions, then tap Start again"
            return
        }
        startForegroundService(Intent(this, JarvisService::class.java))
        status.text = "Listening. Say \"Hey Jarvis\""
    }
}
