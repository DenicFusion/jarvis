package com.fx.jarvis

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One clean place for every setting. Everything saves instantly and is remembered. */
class SettingsActivity : Activity() {
    private lateinit var brain: Brain
    private lateinit var preview: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        brain = Brain(this)
        val c = this

        val page = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(c, 20), Ui.dp(c, 28), Ui.dp(c, 20), Ui.dp(c, 40))
        }

        page.addView(TextView(c).apply {
            text = "‹  Settings"
            setTextColor(Color.WHITE)
            textSize = 26f
            setPadding(0, 0, 0, Ui.dp(c, 18))
            setOnClickListener { finish() }
        })

        val owner = Profile.isOwner(c)
        page.addView(accountCard(), Ui.params(c))
        if (owner) page.addView(dfxCard(), Ui.params(c, 14))
        page.addView(orbCard(), Ui.params(c, 14))
        page.addView(brainCard(owner), Ui.params(c, 14))
        page.addView(listeningCard(), Ui.params(c, 14))
        page.addView(wordsCard(), Ui.params(c, 14))
        page.addView(permissionsCard(), Ui.params(c, 14))

        page.addView(TextView(c).apply {
            text = "Version " + packageManager.getPackageInfo(packageName, 0).versionName
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(c, 18), 0, 0)
        })

        setContentView(ScrollView(c).apply {
            setBackgroundColor(Color.parseColor(Ui.BACKGROUND))
            isFillViewport = true
            addView(page)
        })
    }

    // ---------- DFX connection: typed once, remembered, tested on demand ----------
    private fun dfxCard(): LinearLayout {
        val c = this
        val card = Ui.card(c)
        val status = TextView(c).apply {
            textSize = 14f
            setPadding(0, 0, 0, Ui.dp(c, 10))
        }
        val url = Ui.field(c, "DFX address", uri = true).apply {
            setText(brain.dfxUrl.ifEmpty { "https://dfx-livid.vercel.app" })
        }
        val key = Ui.field(c, if (brain.dfxKey.isEmpty()) "DFX key" else "Key saved. Paste to replace.", secret = true)

        fun refreshStatus() {
            if (brain.dfxReady) {
                status.text = "Saved on this phone"
                status.setTextColor(Color.LTGRAY)
            } else {
                status.text = "Not connected yet"
                status.setTextColor(Ui.bad)
            }
        }
        refreshStatus()

        card.addView(Ui.heading(c, "DFX connection"))
        card.addView(status)
        card.addView(url, Ui.params(c))
        card.addView(key, Ui.params(c, 8))
        card.addView(Ui.button(c, "Save and test", primary = true) {
            val typedUrl = url.text.toString().trim()
            val typedKey = key.text.toString().trim()
            if (typedUrl.isNotEmpty()) brain.dfxUrl = typedUrl
            if (typedKey.isNotEmpty()) {
                brain.dfxKey = typedKey
                key.setText("")
                key.hint = "Key saved. Paste to replace."
            }
            if (!brain.dfxReady) {
                status.text = "Enter the address and key"
                status.setTextColor(Ui.bad)
            } else {
                test(status)
            }
        }, Ui.params(c, 12))
        card.addView(Ui.button(c, "Open DFX web settings") {
            if (brain.dfxUrl.isEmpty()) {
                status.text = "Save the DFX address first"
                status.setTextColor(Ui.bad)
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(brain.dfxUrl + "/settings")))
            }
        }, Ui.params(c, 8))
        card.addView(Ui.note(c, "AI keys, websites and models are added in the web settings. They are stored there, not in Vercel."),
            Ui.params(c, 10))
        return card
    }

    private fun test(out: TextView) {
        out.text = "Testing..."
        out.setTextColor(Color.LTGRAY)
        Thread {
            val result: Pair<String, Boolean> = try {
                val link = URL(brain.dfxUrl + "/api/health").openConnection() as HttpURLConnection
                link.connectTimeout = 8000
                link.readTimeout = 15000
                link.setRequestProperty("Authorization", "Bearer " + brain.dfxKey)
                val code = link.responseCode
                if (code == 401) {
                    Pair("Wrong DFX key", false)
                } else if (code != 200) {
                    Pair("DFX answered with error $code", false)
                } else {
                    val json = JSONObject(link.inputStream.bufferedReader().readText())
                    val models = json.optJSONArray("models_online")
                    val count = models?.length() ?: 0
                    val names = (0 until count).joinToString(", ") { models!!.getJSONObject(it).optString("provider") }
                    Pair("Connected. " + json.optString("status") + (if (count > 0) ": $names" else ": no AI keys yet"), true)
                }
            } catch (e: Exception) {
                Pair("Cannot reach DFX: " + (e.message ?: "network error"), false)
            }
            runOnUiThread {
                out.text = result.first
                out.setTextColor(if (result.second) Ui.good else Ui.bad)
            }
        }.start()
    }

    // ---------- Orb style ----------
    private fun orbCard(): LinearLayout {
        val c = this
        val card = Ui.card(c)
        preview = FrameLayout(c)
        showPreview(OrbStyle.saved(c))

        val chips = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val chipViews = mutableListOf<Pair<OrbStyle, TextView>>()
        fun paintChips(selected: OrbStyle) {
            for ((style, view) in chipViews) {
                val on = style == selected
                view.setTextColor(if (on) Color.BLACK else Color.WHITE)
                view.background = GradientDrawable().apply {
                    cornerRadius = Ui.dp(c, 18).toFloat()
                    setColor(if (on) style.accent else Color.parseColor("#1F1F26"))
                }
            }
        }
        for (style in OrbStyle.values()) {
            val chip = TextView(c).apply {
                text = style.label
                textSize = 14f
                setPadding(Ui.dp(c, 16), Ui.dp(c, 9), Ui.dp(c, 16), Ui.dp(c, 9))
                setOnClickListener {
                    OrbStyle.save(c, style)
                    showPreview(style)
                    paintChips(style)
                }
            }
            chipViews.add(Pair(style, chip))
            chips.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { rightMargin = Ui.dp(c, 8) })
        }
        paintChips(OrbStyle.saved(c))

        card.addView(Ui.heading(c, "Popup style"))
        card.addView(preview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 190)))
        card.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, Ui.params(c, 10))
        return card
    }

    private fun showPreview(style: OrbStyle) {
        preview.removeAllViews()
        preview.addView(style.create(this).also { it.demo = true },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    // ---------- Backup brain ----------
    private fun accountCard(): LinearLayout {
        val c = this
        val card = Ui.card(c)
        card.addView(Ui.heading(c, "Account"))
        card.addView(Ui.note(c, "Jarvis calls you ${Profile.name(c)}." + if (Profile.isOwner(c)) " Owner mode is on." else ""))
        card.addView(Ui.button(c, "Change name") {
            Profile.signOut(c)
            startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }, Ui.params(c, 10))
        return card
    }

    private fun brainCard(owner: Boolean): LinearLayout {
        val c = this
        val card = Ui.card(c)
        val key = Ui.field(c, if (brain.key.isEmpty()) "Groq key (backup brain)" else "Groq key saved. Paste to replace.", secret = true)
        val status = Ui.note(c, if (owner) "Used only when DFX cannot be reached."
            else "Optional. A free Groq key lets Jarvis answer general questions. Phone commands work without it.")
        card.addView(Ui.heading(c, if (owner) "Backup brain" else "Smarter answers"))
        card.addView(key, Ui.params(c))
        card.addView(Ui.button(c, "Save Groq key") {
            val typed = key.text.toString().trim()
            if (typed.isNotEmpty()) {
                brain.key = typed
                key.setText("")
                key.hint = "Groq key saved. Paste to replace."
                status.text = "Saved"
            }
        }, Ui.params(c, 10))
        card.addView(status, Ui.params(c, 8))
        return card
    }

    // ---------- Permissions ----------
    private fun permissionsCard(): LinearLayout {
        val c = this
        val card = Ui.card(c)
        val status = Ui.note(c, "Each opens the Android screen where you switch it on.")
        card.addView(Ui.heading(c, "Permissions"))
        card.addView(Ui.button(c, "Allow background running") { allowBackground(status) }, Ui.params(c))
        card.addView(Ui.button(c, "Allow screen lock") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, Ui.params(c, 8))
        card.addView(Ui.button(c, "Allow opening apps") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }, Ui.params(c, 8))
        card.addView(Ui.button(c, "Allow notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }, Ui.params(c, 8))
        card.addView(Ui.button(c, "Allow calls, SIM and call log") {
            requestPermissions(arrayOf(
                android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.CALL_PHONE,
                android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.ANSWER_PHONE_CALLS,
                android.Manifest.permission.READ_CALL_LOG), 2)
        }, Ui.params(c, 8))
        card.addView(status, Ui.params(c, 10))
        return card
    }

    // ---------- Listening, privacy and battery ----------
    private fun listeningCard(): LinearLayout {
        val c = this
        val card = Ui.card(c)
        val prefs = getSharedPreferences("jarvis", MODE_PRIVATE)
        card.addView(Ui.heading(c, "Listening and battery"))
        card.addView(Ui.note(c, "Wake word: on-device model, runs only on this phone. Nothing is sent anywhere until you say \"Hey Jarvis\". " +
            "Hardware low-power wake detection is reserved for the phone's own assistant on Android, so Jarvis uses software detection. " +
            "While listening, Android shows its microphone indicator and Jarvis shows a notification."))
        fun toggle(label: String, key: String, default: Boolean, onChange: (Boolean) -> Unit = {}) {
            val row = Ui.button(c, "") {}
            fun paint() { row.text = label + ": " + if (prefs.getBoolean(key, default)) "On" else "Off" }
            paint()
            row.setOnClickListener {
                val next = !prefs.getBoolean(key, default)
                prefs.edit().putBoolean(key, next).apply()
                paint(); onChange(next)
            }
            card.addView(row, Ui.params(c, 10))
        }
        toggle("Keep listening when the screen is off", "listen_screen_off", true)
        val note = Ui.note(c, "Turning it off saves battery: Jarvis then only listens while the screen is on. Restart Jarvis after changing it.")
        card.addView(note, Ui.params(c, 8))
        card.addView(Ui.button(c, "Pause listening (microphone off)") {
            startForegroundService(Intent(c, JarvisService::class.java).setAction(JarvisService.ACTION_PAUSE))
            note.text = "Paused. Use the notification or the button below to resume."
        }, Ui.params(c, 10))
        card.addView(Ui.button(c, "Resume listening") {
            startForegroundService(Intent(c, JarvisService::class.java).setAction(JarvisService.ACTION_RESUME))
            note.text = "Listening again."
        }, Ui.params(c, 8))
        return card
    }

    // ---------- My words ----------
    private fun wordsCard(): LinearLayout {
        val c = this
        val card = Ui.card(c)
        val words = Ui.field(c, "Names and words (comma separated)")
        words.setText(Vocab.userWords(c).joinToString(", "))
        val status = Ui.note(c, "Jarvis and DFX will spell these exactly. Contacts and app names are added automatically.")
        card.addView(Ui.heading(c, "My words"))
        card.addView(words, Ui.params(c))
        card.addView(Ui.button(c, "Save words") {
            Vocab.saveUserWords(c, words.text.toString())
            status.text = "Saved"
        }, Ui.params(c, 10))
        card.addView(status, Ui.params(c, 8))
        return card
    }

    @SuppressLint("BatteryLife")
    private fun allowBackground(status: TextView) {
        if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            status.text = "Background running is already allowed"
        } else {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")))
        }
    }
}
