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
    private class Spec(val spoken: String, val labels: List<String>, val read: (Context) -> Boolean?, val panel: String, val extra: List<String> = emptyList())

    class Result(val say: String, val detail: String = "")

    private const val INTERNET_PANEL = "android.settings.panel.action.INTERNET_CONNECTIVITY"
    private const val WIFI_PANEL = "android.settings.panel.action.WIFI"

    private fun globalInt(c: Context, key: String): Boolean? = try { Settings.Global.getInt(c.contentResolver, key) != 0 } catch (_: Exception) { null }

    private val specs = mapOf(
        "wifi" to Spec("Wi-Fi", listOf("wi-fi", "wifi", "wlan"),
            { c -> try { c.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled } catch (_: Exception) { null } },
            Settings.ACTION_WIFI_SETTINGS, listOf(WIFI_PANEL, INTERNET_PANEL)),
        "bluetooth" to Spec("Bluetooth", listOf("bluetooth"), { c -> globalInt(c, "bluetooth_on") }, Settings.ACTION_BLUETOOTH_SETTINGS),
        "mobile_data" to Spec("Mobile data", listOf("mobile data", "cellular data", "data"), { c -> globalInt(c, "mobile_data") }, Settings.ACTION_DATA_ROAMING_SETTINGS, listOf(INTERNET_PANEL, Settings.ACTION_WIRELESS_SETTINGS)),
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

    /** Blocking. Run on a worker thread. Returns what Jarvis should say, plus diagnostic detail if it failed. */
    fun run(context: Context, target: String, on: Boolean): Result {
        when (target) {
            "dnd" -> return Result(dnd(context, on))
            "silent", "vibrate" -> return Result(ringer(context, target, on))
        }
        val spec = specs[target] ?: return Result("I can't switch that yet")
        val word = if (on) "on" else "off"
        if (spec.read(context) == on) return Result("${spec.spoken} is already $word")

        val access = JarvisAccess.instance
        if (access == null || !access.canReadTiles()) return Result(fallback(context, spec, word,
            "To do this by voice, turn Jarvis's accessibility permission off and on again in Android settings so it can tap the switch"))

        val log = StringBuilder()
        fun verdict(): String? {
            Thread.sleep(1400)
            return when (spec.read(context)) {
                on -> "${spec.spoken} is now $word"
                null -> "I tapped the ${spec.spoken} switch. Please check it is $word"
                else -> null
            }
        }

        // Route 1: the Quick Settings tile
        val tile = access.tapTile(spec.labels, on)
        log.append("Quick Settings: $tile. ")
        if (tile == JarvisAccess.Tap.NOT_FOUND) log.append("Saw: ${access.dump().take(300)}. ")
        if (tile == JarvisAccess.Tap.TAPPED) verdict()?.let { return Result(it) }

        // Route 2: the system's own panels and settings pages, flipping the switch on them
        for (action in spec.extra + spec.panel) {
            try { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { continue }
            Thread.sleep(1500)
            val tap = access.tapSwitch(spec.labels, on)
            log.append("${action.substringAfterLast('.')}: $tap. ")
            if (tap == JarvisAccess.Tap.NOT_FOUND) log.append("Saw: ${access.dump().take(300)}. ")
            val said = if (tap != JarvisAccess.Tap.NOT_FOUND) verdict() else null
            access.back(); Thread.sleep(300)
            if (said != null) { if (spec.read(context) == on) access.back(); return Result(said) }
            if (tap == JarvisAccess.Tap.ALREADY && spec.read(context) == on) return Result("${spec.spoken} is now $word")
        }
        runCatching { context.startActivity(Intent(spec.panel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return Result("I couldn't switch ${spec.spoken} $word on this phone. I opened its settings so you can do it there", log.toString())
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
