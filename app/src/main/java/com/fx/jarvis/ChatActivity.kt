package com.fx.jarvis

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Gemini-style conversation screen: long answers read better here than on the floating orb. */
class ChatActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        list = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16))
        }
        scroll = ScrollView(c).apply { addView(list) }
        val header = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 16), Ui.dp(c, 36), Ui.dp(c, 16), Ui.dp(c, 8))
            addView(IconButton(c, IconButton.MINIMIZE) { finish() }.apply { rotation = 90f }, LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)))
            addView(TextView(c).apply {
                text = "JARVIS"; setTextColor(Ui.gold); textSize = 16f; letterSpacing = 0.3f
                setPadding(Ui.dp(c, 14), 0, 0, 0)
            })
        }
        val input = Ui.field(c, "Type to Jarvis").apply { imeOptions = EditorInfo.IME_ACTION_SEND }
        fun send() {
            val t = input.text.toString().trim()
            if (t.isEmpty()) return
            input.setText("")
            serviceCall(JarvisService.ACTION_TEXT, t)
        }
        input.setOnEditorActionListener { _, _, _ -> send(); true }
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 16))
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Ui.button(c, "Send", primary = true) { send() }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(c, 8) })
            addView(Ui.button(c, "Talk") { serviceCall(JarvisService.ACTION_LISTEN, "") },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(c, 8) })
        }
        setContentView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(Ui.BACKGROUND))
            addView(header)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar)
        })
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun serviceCall(action: String, text: String) {
        val intent = Intent(this, JarvisService::class.java).setAction(action).putExtra("text", text)
        startForegroundService(intent)
    }

    override fun onResume() {
        super.onResume()
        Convo.onChange = { render() }
        render()
    }

    override fun onPause() {
        Convo.onChange = null
        super.onPause()
    }

    private fun render() {
        val c = this
        list.removeAllViews()
        if (Convo.messages.isEmpty()) {
            list.addView(Ui.note(c, "Say \"Hey Jarvis\" or type below."))
        }
        for (m in Convo.messages.toList()) {
            val row = FrameLayout(c)
            val bubble = TextView(c).apply {
                text = m.text
                setTextColor(if (m.fromUser) Color.BLACK else Color.parseColor("#F2F2F7"))
                textSize = 16f
                setTextIsSelectable(true)
                setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10))
                background = GradientDrawable().apply {
                    cornerRadius = Ui.dp(c, 18).toFloat()
                    setColor(if (m.fromUser) Ui.gold else Color.parseColor("#1B1B22"))
                }
                maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
            }
            row.addView(bubble, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                if (m.fromUser) Gravity.END else Gravity.START))
            list.addView(row, Ui.params(c, 10))
        }
        scroll.post { scroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }
}
