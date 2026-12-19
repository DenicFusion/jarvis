package com.fx.jarvis

import android.Manifest
import android.app.SearchManager
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Turns a spoken sentence into a phone action and returns what Jarvis should say. */
class Commands(private val context: Context, private val clearScreen: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    fun run(spoken: String): String = try {
        handle(spoken.replace(Regex("[\\s\\u00A0-]+"), " ").trim())
    } catch (e: Exception) {
        "Sorry, that didn't work"
    }

    private fun match(pattern: String, text: String) =
        Regex(pattern, RegexOption.IGNORE_CASE).find(text)

    private fun handle(text: String): String {
        val lower = text.lowercase()
        fun has(vararg words: String) = words.any { match("\\b$it\\b", lower) != null }

        if (match("^(?:please )?lock (?:my |the )?(?:phone|screen)", text) != null) return lock()
        match("^(?:send (?:a )?)?whatsapp (?:message )?(?:to )?(.+?) (?:saying|that says) (.+)$", text)
            ?.let { return message(it.groupValues[1], it.groupValues[2], true) }
        match("^(?:send (?:a )?)?(?:text|sms|message) (?:message )?(?:to )?(.+?) (?:saying|that says) (.+)$", text)
            ?.let { return message(it.groupValues[1], it.groupValues[2], false) }
        match("^(?:please )?call (.+)$", text)?.let { return call(it.groupValues[1]) }
        if (match("\\bd\\s?f\\s?x\\b", lower) != null &&
            has("open", "show", "how", "check", "status", "dashboard", "app", "launch")) return openDfx()
        if (has("screenshot", "screen shot")) return screenshot()
        match("^(?:please )?play (.+?) (?:on|from|in) spotify$", text)
            ?.let { return spotify(it.groupValues[1]) }
        if (has("selfie", "take a picture", "take a photo", "camera")) return camera(has("selfie"))
        if (has("flashlight", "flash light", "flashlights", "flash", "torch", "torchlight", "torch light")) {
            return torch(!has("off", "of"))
        }
        if (has("alarm")) return alarm(lower)
        match("^(?:please )?(?:open|launch) (.+)$", text)?.let { return openApp(it.groupValues[1]) }
        if (has("volume")) {
            return if (has("up", "increase", "raise")) volume(AudioManager.ADJUST_RAISE)
            else volume(AudioManager.ADJUST_LOWER)
        }
        if (has("next song", "next track", "skip")) return media(KeyEvent.KEYCODE_MEDIA_NEXT, "Next song")
        if (has("previous song", "previous track")) return media(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous song")
        if (has("pause", "stop music", "stop the music")) return media(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused")
        if (has("play music", "play a song", "play some music", "resume")) {
            return media(KeyEvent.KEYCODE_MEDIA_PLAY, "Playing")
        }
        if (has("battery")) {
            val level = context.getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return "Your battery is at $level percent"
        }
        if (has("time")) return "It is " + SimpleDateFormat("h:mm a", Locale.US).format(Date())
        if (has("date", "what day")) return "Today is " + SimpleDateFormat("EEEE, d MMMM", Locale.US).format(Date())
        return "I heard: $text. I can't do that yet."
    }

    private fun lock(): String {
        val access = JarvisAccess.instance
        if (access == null || Build.VERSION.SDK_INT < 28) {
            return "Open Jarvis and turn on Jarvis in Accessibility first"
        }
        main.postDelayed({
            access.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        }, 1500)
        return "Locking your phone"
    }

    private fun screenshot(): String {
        val access = JarvisAccess.instance
        if (access == null || Build.VERSION.SDK_INT < 28) {
            return "Open Jarvis and turn on Jarvis in Accessibility first"
        }
        main.postDelayed({
            clearScreen()
            main.postDelayed({
                access.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            }, 500)
        }, 2000)
        return "Taking a screenshot"
    }

    private fun spotify(song: String): String {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage("com.spotify.music")
            .putExtra(SearchManager.QUERY, song)
        return open(intent, "Playing $song on Spotify")
    }

    private fun camera(front: Boolean): String {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        if (front) {
            intent.putExtra("android.intent.extras.CAMERA_FACING", 1)
                .putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
        }
        return open(intent, "Camera is open. Tap the shutter.")
    }

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Name to number for the best matches: exact name first, then starts with, then contains. */
    private fun contacts(name: String): Map<String, String> {
        val all = mutableListOf<Pair<String, String>>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { while (it.moveToNext()) all.add(it.getString(0).orEmpty() to it.getString(1).orEmpty()) }
        val wanted = name.trim().lowercase()
        val tiers = listOf<(String) -> Boolean>(
            { it == wanted }, { it.startsWith(wanted) }, { wanted in it })
        for (test in tiers) {
            val found = all.filter { test(it.first.lowercase()) }
            if (found.isNotEmpty()) return found.distinctBy { it.first }.toMap()
        }
        return emptyMap()
    }

    private fun tooMany(found: Map<String, String>) =
        "I found " + found.keys.take(3).joinToString(", ") + ". Say the full name."

    private fun call(name: String): String {
        if (!granted(Manifest.permission.READ_CONTACTS) || !granted(Manifest.permission.CALL_PHONE)) {
            return "Allow contacts and phone permission first"
        }
        val found = contacts(name)
        if (found.isEmpty()) return "I couldn't find $name in your contacts"
        if (found.size > 1) return tooMany(found)
        val (person, number) = found.entries.first().toPair()
        main.postDelayed({
            context.getSystemService(TelecomManager::class.java)
                .placeCall(Uri.fromParts("tel", number, null), Bundle())
        }, 2000)
        return "Calling $person"
    }

    private fun message(name: String, body: String, whatsapp: Boolean): String {
        if (!granted(Manifest.permission.READ_CONTACTS)) return "Allow contacts permission first"
        val found = contacts(name)
        if (found.isEmpty()) return "I couldn't find $name in your contacts"
        if (found.size > 1) return tooMany(found)
        val (person, number) = found.entries.first().toPair()
        val intent = if (whatsapp) {
            var digits = number.filter { it.isDigit() }
            // Local Nigerian numbers need the country code for WhatsApp.
            if (digits.length == 11 && digits.startsWith("0")) digits = "234" + digits.drop(1)
            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=" + Uri.encode(body)))
        } else {
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
                .putExtra("sms_body", body)
        }
        return open(intent, "Message to $person is ready. Tap send.")
    }

    /** Android only lets a background app open screens with "Display over other apps". */
    private fun open(intent: Intent, reply: String): String {
        if (!Settings.canDrawOverlays(context)) return "Open Jarvis and tap Allow opening apps first"
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return reply
    }

    private fun openDfx(): String {
        val base = Brain(context).dfxUrl.trim().trimEnd('/')
        if (base.isEmpty()) return "DFX isn't connected yet. Open Jarvis settings first"
        return open(Intent(Intent.ACTION_VIEW, Uri.parse("$base/")), "Opening DFX")
    }

    private fun openApp(name: String): String {
        val packages = context.packageManager
        val launchable = packages.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val wanted = name.lowercase().replace(" ", "")
        fun label(i: Int) = launchable[i].loadLabel(packages).toString().lowercase().replace(" ", "")
        val index = launchable.indices.firstOrNull { label(it) == wanted }
            ?: launchable.indices.firstOrNull { wanted in label(it) }
            ?: return "I couldn't find an app called $name"
        val intent = packages.getLaunchIntentForPackage(launchable[index].activityInfo.packageName)
            ?: return "I couldn't open $name"
        return open(intent, "Opening $name")
    }

    private fun alarm(text: String): String {
        val time = match("(\\d{1,2})(?:[:. ]?(\\d{2}))?\\s*([ap])?\\.?\\s?(?:m\\b)?", text)
            ?: return "Tell me the time, like set alarm for 6 30 a m"
        var hour = time.groupValues[1].toInt()
        val minute = time.groupValues[2].toIntOrNull() ?: 0
        val half = time.groupValues[3]
        if (half == "p" && hour < 12) hour += 12
        if (half == "a" && hour == 12) hour = 0
        if (hour > 23 || minute > 59) return "That time doesn't look right"
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return open(intent, String.format(Locale.US, "Alarm set for %02d:%02d", hour, minute))
    }

    private fun volume(direction: Int): String {
        context.getSystemService(AudioManager::class.java)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return "Done"
    }

    private fun media(key: Int, reply: String): String {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return reply
    }

    private fun torch(on: Boolean): String {
        val cameras = context.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.first {
            cameras.getCameraCharacteristics(it)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
        cameras.setTorchMode(id, on)
        return if (on) "Flashlight on" else "Flashlight off"
    }
}
