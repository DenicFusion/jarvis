package com.fx.jarvis

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.PowerManager
import android.provider.Settings

/**
 * Turns phone switches on and off. Android no longer lets ordinary apps flip Wi-Fi, data, Bluetooth and
 * the like directly, so Jarvis uses the two honest routes: Do Not Disturb and ringer mode through the
 * system API (after you allow it once), and everything else by tapping the Quick Settings tile through the
 * accessibility service. It then reads the real state back and tells you what actually happened.
 */
object Toggles {
    private class Spec(val spoken: String, val labels: List<String>, val read: (Context) -> Boolean?, val panel: String)

    private fun globalInt(c: Context, key: String): Boolean? = try { Settings.Global.getInt(c.contentResolver, key) != 0 } catch (_: Exception) { null }

    private val specs = mapOf(
        "wifi" to Spec("Wi-Fi", listOf("wi-fi", "wifi", "wlan"),
            { c -> try { c.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled } catch (_: Exception) { null } },
            Settings.ACTION_WIFI_SETTINGS),
        "bluetooth" to Spec("Bluetooth", listOf("bluetooth"), { c -> globalInt(c, "bluetooth_on") }, Settings.ACTION_BLUETOOTH_SETTINGS),
        "mobile_data" to Spec("Mobile data", listOf("mobile data", "cellular data", "data"), { c -> globalInt(c, "mobile_data") }, Settings.ACTION_DATA_ROAMING_SETTINGS),
        "airplane" to Spec("Airplane mode", listOf("airplane", "aeroplane", "flight"), { c -> globalInt(c, Settings.Global.AIRPLANE_MODE_ON) }, Settings.ACTION_AIRPLANE_MODE_SETTINGS),
        "hotspot" to Spec("Hotspot", listOf("hotspot", "tethering"), { null }, Settings.ACTION_WIRELESS_SETTINGS),
        "location" to Spec("Location", listOf("location", "gps"),
            { c -> try { Settings.Secure.getInt(c.contentResolver, Settings.Secure.LOCATION_MODE) != 0 } catch (_: Exception) { null } },
            Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        "nfc" to Spec("NFC", listOf("nfc"), { c -> try { NfcAdapter.getDefaultAdapter(c)?.isEnabled } catch (_: Exception) { null } }, Settings.ACTION_NFC_SETTINGS),
        "auto_rotate" to Spec("Auto-rotate", listOf("auto-rotate", "auto rotate", "rotation", "portrait"),
            { c -> try { Settings.System.getInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION) != 0 } catch (_: Exception) { null } },
            Settings.ACTION_DISPLAY_SETTINGS),
        "battery_saver" to Spec("Battery saver", listOf("battery saver", "power saving", "power saver", "battery saving"),
            { c -> try { c.getSystemService(PowerManager::class.java).isPowerSaveMode } catch (_: Exception) { null } },
            Settings.ACTION_BATTERY_SAVER_SETTINGS),
    )

    fun known(target: String) = target in specs || target in setOf("dnd", "silent", "vibrate")

    /** Blocking. Run on a worker thread. Returns what Jarvis should say. */
    fun run(context: Context, target: String, on: Boolean): String {
        when (target) {
            "dnd" -> return dnd(context, on)
            "silent", "vibrate" -> return ringer(context, target, on)
        }
        val spec = specs[target] ?: return "I can't switch that yet"
        val word = if (on) "on" else "off"
        val before = spec.read(context)
        if (before == on) return "${spec.spoken} is already $word"

        val access = JarvisAccess.instance
        if (access == null || !access.canReadTiles()) return fallback(context, spec, word,
            "To do this by voice, turn Jarvis's accessibility permission off and on again in Android settings so it can tap the switch")

        val found = access.tapTile(spec.labels, on)
        if (found == JarvisAccess.Tap.NOT_FOUND) return fallback(context, spec, word, "I couldn't find the ${spec.spoken} switch in your quick settings")
        Thread.sleep(1500)
        val after = spec.read(context)
        return when {
            after == on -> "${spec.spoken} is now $word"
            after == null -> "I tapped the ${spec.spoken} switch. Please check it is $word"
            else -> "I tapped ${spec.spoken}, but it is still ${if (after) "on" else "off"}"
        }
    }

    private fun fallback(context: Context, spec: Spec, word: String, why: String): String {
        runCatching { context.startActivity(Intent(spec.panel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return "$why. I opened the ${spec.spoken} settings, please turn it $word there"
    }

    private fun dnd(context: Context, on: Boolean): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) {
            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return "Please allow Jarvis under Do Not Disturb access, then ask me again"
        }
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        Thread.sleep(500)
        val isOn = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        return if (isOn == on) "Do Not Disturb is now ${if (on) "on" else "off"}" else "I asked for Do Not Disturb ${if (on) "on" else "off"}, but Android didn't change it"
    }

    private fun ringer(context: Context, target: String, on: Boolean): String {
        val audio = context.getSystemService(AudioManager::class.java)
        val mode = when {
            !on -> AudioManager.RINGER_MODE_NORMAL
            target == "silent" -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_VIBRATE
        }
        return try {
            audio.ringerMode = mode
            if (audio.ringerMode == mode) (if (!on) "Ringer is back on" else if (target == "silent") "Phone is silent" else "Phone is on vibrate")
            else "Android didn't change the ringer mode"
        } catch (_: SecurityException) {
            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "Please allow Jarvis under Do Not Disturb access so I can change the ringer"
        }
    }
}
