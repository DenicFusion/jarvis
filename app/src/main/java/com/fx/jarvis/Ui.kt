package com.fx.jarvis

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Small helpers so every screen looks the same: dark, rounded, quiet. */
object Ui {
    val gold = Color.parseColor("#D4AF37")
    val good = Color.parseColor("#5CFF9D")
    val bad = Color.parseColor("#FF6B6B")
    const val BACKGROUND = "#0B0B0D"

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun params(c: Context, top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(c, top) }

    fun card(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 18))
        background = GradientDrawable().apply {
            cornerRadius = dp(c, 20).toFloat()
            setColor(Color.parseColor("#141418"))
        }
    }

    fun heading(c: Context, label: String): TextView = TextView(c).apply {
        text = label.uppercase()
        setTextColor(gold)
        textSize = 12f
        letterSpacing = 0.15f
        setPadding(0, 0, 0, dp(c, 10))
    }

    fun note(c: Context, label: String): TextView = TextView(c).apply {
        text = label
        setTextColor(Color.GRAY)
        textSize = 13f
    }

    fun button(c: Context, label: String, primary: Boolean = false, action: () -> Unit): Button =
        Button(c).apply {
            text = label
            setAllCaps(false)
            textSize = 15f
            stateListAnimator = null
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 14).toFloat()
                setColor(if (primary) gold else Color.parseColor("#1F1F26"))
            }
            setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12))
            setOnClickListener { action() }
        }

    fun field(c: Context, hint: String, secret: Boolean = false, uri: Boolean = false): EditText =
        EditText(c).apply {
            this.hint = hint
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or when {
                secret -> InputType.TYPE_TEXT_VARIATION_PASSWORD
                uri -> InputType.TYPE_TEXT_VARIATION_URI
                else -> 0
            }
            setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 12).toFloat()
                setColor(Color.parseColor("#1F1F26"))
            }
        }
}
