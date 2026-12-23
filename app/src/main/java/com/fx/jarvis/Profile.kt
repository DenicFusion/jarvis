package com.fx.jarvis

import android.content.Context
import java.security.MessageDigest

/**
 * Who is using this copy of Jarvis. The owner (the names below plus a password) sees the DFX settings.
 * Everyone else just enters a name, which is what Jarvis calls them. Only a salted hash is stored here,
 * never the password itself. This hides settings; the real protection is that the DFX address and key
 * are never inside the app and are only on the owner's phone.
 */
object Profile {
    private const val SALT = "jarvis-owner-v1:"
    private const val HASH = "029e85250c97d15ad26193ae3caac1f8c0bbec273be8d9b3bfa1d31143e56973"

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun name(c: Context): String = prefs(c).getString("user_name", "").orEmpty()
    fun isOwner(c: Context): Boolean = prefs(c).getBoolean("owner", false)

    /** True when this name is one of the owner's names and so needs the password. */
    fun isOwnerName(name: String): Boolean {
        val n = name.lowercase().filter { it in 'a'..'z' }
        return n == "denic" || n == "emzzytech" || n == "emzytech" || n == "emztech"
    }

    private fun hash(password: String): String =
        MessageDigest.getInstance("SHA-256").digest((SALT + password).toByteArray()).joinToString("") { "%02x".format(it) }

    fun signInGuest(c: Context, name: String) {
        prefs(c).edit().putString("user_name", name.trim().take(30)).putBoolean("owner", false).apply()
    }

    /** Returns true and signs in as owner when the password is right. */
    fun signInOwner(c: Context, name: String, password: String): Boolean {
        if (!isOwnerName(name) || hash(password) != HASH) return false
        prefs(c).edit().putString("user_name", name.trim().take(30)).putBoolean("owner", true).apply()
        return true
    }

    fun signOut(c: Context) {
        prefs(c).edit().remove("user_name").putBoolean("owner", false).apply()
    }
}
