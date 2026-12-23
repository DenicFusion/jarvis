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
        if (Profile.name(this).isBlank()) { showGate(); return }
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

    /** First screen on a new install: Jarvis asks who you are. The owner's names also ask for the password. */
    private fun showGate() {
        val c = this
        val name = Ui.field(c, "Your name")
        val password = Ui.field(c, "Password", secret = true)
        val message = Ui.note(c, "Jarvis will call you by this name.")
        password.visibility = android.view.View.GONE
        lateinit var go: android.widget.Button
        go = Ui.button(c, "Continue", primary = true) {
            val typed = name.text.toString().trim()
            when {
                typed.isEmpty() -> message.text = "Please type your name"
                Profile.isOwnerName(typed) && password.visibility != android.view.View.VISIBLE -> {
                    password.visibility = android.view.View.VISIBLE
                    message.text = "Welcome back. Enter your password."
                }
                Profile.isOwnerName(typed) -> {
                    if (Profile.signInOwner(c, typed, password.text.toString())) recreate()
                    else message.text = "Wrong password. Use a different name to continue as a guest."
                }
                else -> { Profile.signInGuest(c, typed); recreate() }
            }
        }
        setContentView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor(Ui.BACKGROUND))
            setPadding(Ui.dp(c, 28), Ui.dp(c, 96), Ui.dp(c, 28), Ui.dp(c, 32))
            addView(TextView(c).apply {
                text = "JARVIS"; setTextColor(Ui.gold); textSize = 34f; letterSpacing = 0.3f; gravity = Gravity.CENTER
            })
            addView(TextView(c).apply {
                text = "What should I call you?"; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
                setPadding(0, Ui.dp(c, 36), 0, Ui.dp(c, 16))
            })
            addView(name, Ui.params(c))
            addView(password, Ui.params(c, 10))
            addView(go, Ui.params(c, 14))
            addView(message, Ui.params(c, 12))
        })
    }

    override fun onResume() {
        super.onResume()
        if (!::orbHolder.isInitialized) return
        // Settings may have changed the orb style or the DFX connection.
        orbHolder.removeAllViews()
        val orb = OrbStyle.saved(this).create(this).apply { demo = true }
        orbHolder.addView(orb, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        status.text = if (brain.ready) "Tap Start, then say \"Hey Jarvis\""
        else if (Profile.isOwner(this)) "Open Settings to connect DFX"
        else "Hi ${Profile.name(this)}. Tap Start, then say \"Hey Jarvis\""
        if (JarvisAccess.instance == null) {
            status.text = status.text.toString() + "\n\nTurn on Allow screen lock in Settings (Accessibility). Without it the orb cannot appear over the lock screen, and Android may switch it off after an update."
        }
    }

    private fun start() {
        if (!brain.ready && Profile.isOwner(this)) {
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
