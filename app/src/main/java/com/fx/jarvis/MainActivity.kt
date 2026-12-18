package com.fx.jarvis

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val gold = Color.parseColor("#D4AF37")
    private lateinit var status: TextView
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Tap Start, then say \"Hey Jarvis\""
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            textSize = 16f
            setPadding(0, 32, 0, 64)
        }
        val title = TextView(this).apply {
            text = "JARVIS"
            setTextColor(gold)
            textSize = 40f
            letterSpacing = 0.3f
            gravity = Gravity.CENTER
        }
        val brain = Brain(this)
        val keyBox = EditText(this).apply {
            hint = "Paste Gemini API key here"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val dfxUrlBox = EditText(this).apply {
            hint = "DFX address, e.g. https://dfx-livid.vercel.app"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(brain.dfxUrl)
        }
        val dfxKeyBox = EditText(this).apply {
            hint = if (brain.dfxKey.isEmpty()) "Paste DFX key here" else "DFX key saved (paste to replace)"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val version = TextView(this).apply {
            text = "Version " + packageManager.getPackageInfo(packageName, 0).versionName
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B0B0D"))
            setPadding(64, 64, 64, 64)
            addView(title)
            addView(status)
            addView(button("Start") { start() })
            addView(button("Stop") {
                stopService(Intent(context, JarvisService::class.java))
                status.text = "Stopped"
            })
            addView(button("Allow background running") { allowBackground() })
            addView(dfxUrlBox)
            addView(dfxKeyBox)
            addView(button("Save DFX connection") {
                val url = dfxUrlBox.text.toString().trim()
                val typed = dfxKeyBox.text.toString().trim()
                if (url.isNotEmpty()) brain.dfxUrl = url
                if (typed.isNotEmpty()) { brain.dfxKey = typed; dfxKeyBox.setText("") }
                status.text = if (brain.dfxReady) "DFX connected" else "Enter the DFX address and key"
            })
            addView(keyBox)
            addView(button("Save AI key") {
                val typed = keyBox.text.toString().trim()
                if (typed.isNotEmpty()) {
                    brain.key = typed
                    keyBox.setText("")
                    status.text = "AI brain key saved"
                }
            })
            addView(button("Allow screen lock") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
            addView(button("Allow opening apps") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            })
            addView(version)
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#0B0B0D"))
            addView(page)
        })
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setTextColor(gold)
        setOnClickListener { action() }
    }

    private fun start() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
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

    @SuppressLint("BatteryLife")
    private fun allowBackground() {
        if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            status.text = "Background running is already allowed"
        } else {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")))
        }
    }
}
