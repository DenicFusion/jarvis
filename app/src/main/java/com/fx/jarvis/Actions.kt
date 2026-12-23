package com.fx.jarvis

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Runs the structured actions. Rules: never pretend something worked, never pick between several contacts
 * on his behalf, and ask which SIM when the phone has two.
 */
class Actions(private val context: Context, private val commands: Commands) {
    private val main = Handler(Looper.getMainLooper())

    fun run(plan: Plan): Outcome {
        val said = mutableListOf<String>()
        var last: Outcome? = null
        for (a in plan.actions) {
            val o = try { one(a) } catch (e: Exception) { Outcome("Sorry, ${a.type.replace('_', ' ')} didn't work", keepOpen = false) }
            if (o.pending != null) return Outcome((said + o.say).joinToString(". "), (said + o.display).joinToString("\n"), o.pending)
            said.add(o.say)
            last = o
        }
        val end = last ?: return Outcome(plan.say.ifBlank { "I'm not sure what to do" })
        return Outcome(said.joinToString(". "), said.joinToString(". "), null, end.keepOpen, end.verifyMs, end.verify)
    }

    private fun one(a: Action): Outcome = when (a.type) {
        "open_app" -> openApp(a.s("app"))
        "open_dfx" -> Outcome(commands.openDfx(), keepOpen = false)
        "play_media" -> Media.play(context, commands, a.s("query"), a.s("app"))
        "media_control" -> mediaControl(a.s("op"))
        "call" -> call(a.s("name"), a.i("sim"))
        "redial" -> redial()
        "end_call" -> endCall(reject = false)
        "reject_call" -> endCall(reject = true)
        "answer_call" -> answerCall()
        "open_contacts" -> Outcome(commands.open(Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI), "Opening contacts"), keepOpen = false)
        "find_contact" -> findContact(a.s("name"), info = false)
        "contact_info" -> findContact(a.s("name"), info = true)
        "message" -> message(a.s("name"), a.s("text"), a.s("channel") == "whatsapp")
        "timer" -> timer(a.i("seconds"), a.s("label"))
        "alarm" -> alarm(a.i("hour", -1), a.i("minute"), a.s("label"))
        "reminder" -> calendar(a.s("text"), a.s("when"), "", "", reminder = true)
        "calendar_event" -> calendar(a.s("title"), a.s("start"), a.s("end"), a.s("location"), reminder = false)
        "navigate" -> navigate(a.s("destination"), a.s("mode"))
        "web_search" -> Outcome(commands.open(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, a.s("query")), "Searching for ${a.s("query")}"), keepOpen = false)
        "settings" -> settings(a.s("target"))
        "toggle" -> Toggles.run(context, a.s("target"), a.b("on", true)).let { r ->
            Outcome(r.say, if (r.detail.isBlank()) r.say else r.say + "\n\n" + r.detail, keepOpen = false)
        }
        "torch" -> Outcome(commands.run(if (a.b("on", true)) "turn on flashlight" else "turn off flashlight"), keepOpen = false)
        "volume" -> volume(a.s("dir"))
        "screenshot" -> Outcome(commands.run("take a screenshot"), keepOpen = false)
        "lock" -> Outcome(commands.run("lock my phone"), keepOpen = false)
        "camera" -> Outcome(if (a.b("video")) "I can open the camera, but I can't start a video yet" else commands.run(if (a.b("front")) "take a selfie" else "open the camera"), keepOpen = false)
        "read_notifications" -> notifications()
        "open_files" -> Outcome(commands.open(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS), "Opening your downloads"), keepOpen = false)
        "battery" -> Outcome(commands.run("battery"))
        "time" -> Outcome(commands.run("what time is it"))
        "date" -> Outcome(commands.run("what is the date"))
        else -> Outcome("I can't do that yet", keepOpen = false)
    }

    // ---------- apps and media ----------
    private fun openApp(app: String): Outcome {
        val reply = commands.openApp(app)
        val ok = reply.startsWith("Opening")
        if (ok) {
            Convo.lastApp = app
            if (Media.isMediaApp(app)) Convo.lastMedia = app
        }
        // Stay listening after a successful open so "play Asake" can follow without the wake word.
        return Outcome(reply, keepOpen = ok)
    }

    private fun mediaControl(op: String): Outcome {
        val (key, reply) = when (op) {
            "pause" -> Pair(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused")
            "next" -> Pair(KeyEvent.KEYCODE_MEDIA_NEXT, "Next song")
            "previous" -> Pair(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous song")
            "stop" -> Pair(KeyEvent.KEYCODE_MEDIA_STOP, "Stopped")
            else -> Pair(KeyEvent.KEYCODE_MEDIA_PLAY, "Playing")
        }
        return Outcome(commands.media(key, reply), keepOpen = false)
    }

    private fun volume(dir: String): Outcome {
        val audio = context.getSystemService(AudioManager::class.java)
        when (dir) {
            "max" -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI)
            "mute" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            "up" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            else -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
        return Outcome("Done", keepOpen = false)
    }

    // ---------- people ----------
    private fun need(vararg perms: String): String? {
        val missing = perms.filter { !People.granted(context, it) }
        return if (missing.isEmpty()) null else "Open Jarvis and tap Start to allow contacts and phone permissions first"
    }

    private fun spokenList(items: List<String>): String =
        if (items.size <= 3) items.joinToString(", ") else items.take(3).joinToString(", ") + " and ${items.size - 3} more"

    /** Several matches: ask. One close match: go. One loose match: confirm. */
    private fun choosePerson(found: List<Person>, wanted: String, verb: String, next: (Person) -> Outcome): Outcome {
        if (found.size == 1) {
            val p = found[0]
            if (p.score >= 70) return next(p)
            return Outcome("Did you mean ${p.name}?", pending = Pending.confirm("Did you mean ${p.name}?") { next(p) })
        }
        val dupNames = found.groupBy { it.name.lowercase() }.filter { it.value.size > 1 }.keys
        val labels = found.map { p ->
            val n = p.numbers.firstOrNull()
            if (n != null && p.name.lowercase() in dupNames) "${p.name}, ${n.short}" else p.name
        }
        val display = found.mapIndexed { i, p ->
            val n = p.numbers.firstOrNull()
            "${i + 1}. ${p.name}" + if (n != null) "  ·  ${n.short}" else ""
        }
        val say = "I found ${found.size} contacts for $wanted. " +
            labels.take(5).mapIndexed { i, l -> "${i + 1}, $l" }.joinToString(". ") +
            ". Which one should I $verb?"
        return Outcome(say, "I found ${found.size} contacts for $wanted:\n" + display.joinToString("\n") + "\nWhich one should I $verb?",
            Pending(Pending.Kind.CHOICE, say, labels) { i -> next(found[i]) })
    }

    private fun chooseNumber(p: Person, next: (String) -> Outcome): Outcome {
        val nums = p.numbers
        if (nums.size == 1) return next(nums[0].number)
        val mobiles = nums.filter { it.label == "mobile" }
        if (mobiles.size == 1) return next(mobiles[0].number)
        val labels = nums.map { it.short }
        val say = "${p.name} has ${nums.size} numbers. " + labels.mapIndexed { i, l -> "${i + 1}, $l" }.joinToString(". ") + ". Which one?"
        return Outcome(say, "${p.name} has ${nums.size} numbers:\n" + labels.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n"),
            Pending(Pending.Kind.CHOICE, say, labels) { i -> next(nums[i].number) })
    }

    private fun call(nameIn: String, sim: Int = 0): Outcome {
        need(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)?.let { return Outcome(it, keepOpen = false) }
        val name = if (nameIn.lowercase() in setOf("him", "her", "them", "back", "again")) Convo.lastContact else nameIn
        if (name.isBlank()) return Outcome("Who should I call?")
        val found = People.search(context, name)
        if (found.isEmpty()) return Outcome("I couldn't find $name in your contacts", keepOpen = false)
        return choosePerson(found, name, "call") { person -> chooseNumber(person) { number -> placeCall(person.name, number, sim) } }
    }

    private fun redial(): Outcome {
        need(Manifest.permission.CALL_PHONE)?.let { return Outcome(it, keepOpen = false) }
        val last = People.lastOutgoing(context)
            ?: return Outcome("I can't see your call history. Allow call log permission, or tell me who to call", keepOpen = false)
        return placeCall(last.first.ifBlank { last.second }, last.second, 0)
    }

    /** Asks which SIM when there are two, then dials. */
    private fun placeCall(name: String, number: String, wanted: Int = 0): Outcome {
        if (!People.granted(context, Manifest.permission.READ_PHONE_STATE)) {
            // Cannot read the SIMs: place the call and let Android show its own SIM chooser if the phone has two.
            return dial(name, number, null, "Calling $name. If Android asks, choose the SIM on the screen")
        }
        val sims = Sims.list(context)
        if (wanted in 1..sims.size) return dial(name, number, sims[wanted - 1])
        if (sims.size > 1) {
            val labels = sims.map { it.label }
            val say = "Which SIM would you like to use? " + labels.mapIndexed { i, l -> if (i == 0) l else "or $l" }.joinToString(" ") + "?"
            return Outcome(say, "Calling $name. Which SIM?\n" + labels.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n"),
                Pending(Pending.Kind.CHOICE, say, labels) { i -> dial(name, number, sims[i]) })
        }
        return dial(name, number, sims.firstOrNull())
    }

    private fun dial(name: String, number: String, sim: Sims.Sim?, say: String? = null): Outcome {
        Convo.lastContact = name
        val spokenSim = if (sim != null && Sims.list(context).size > 1) " on ${sim.label.substringBefore(',')}" else ""
        main.postDelayed({
            try { Sims.place(context, number, sim) } catch (_: Exception) { }
        }, 1800)
        return Outcome(say ?: "Calling $name$spokenSim", keepOpen = false, verifyMs = 8000, verify = {
            if (Sims.inCall(context) == false) "I don't think the call started. Please check your phone." else null
        })
    }

    private fun endCall(reject: Boolean): Outcome {
        if (Build.VERSION.SDK_INT < 28) return Outcome("This phone's Android version doesn't let me end calls", keepOpen = false)
        if (!People.granted(context, Manifest.permission.ANSWER_PHONE_CALLS)) return Outcome("Open Jarvis and tap Start to allow phone permissions first", keepOpen = false)
        val ok = try { context.getSystemService(TelecomManager::class.java).endCall() } catch (_: Exception) { false }
        return Outcome(if (ok) (if (reject) "Call rejected" else "Call ended") else "There is no call to end", keepOpen = false)
    }

    private fun answerCall(): Outcome {
        if (!People.granted(context, Manifest.permission.ANSWER_PHONE_CALLS)) return Outcome("Open Jarvis and tap Start to allow phone permissions first", keepOpen = false)
        return try {
            context.getSystemService(TelecomManager::class.java).acceptRingingCall()
            Outcome("Answering", keepOpen = false)
        } catch (_: Exception) { Outcome("There is no call to answer", keepOpen = false) }
    }

    private fun findContact(name: String, info: Boolean): Outcome {
        need(Manifest.permission.READ_CONTACTS)?.let { return Outcome(it, keepOpen = false) }
        val found = People.search(context, name)
        if (found.isEmpty()) return Outcome("I couldn't find $name in your contacts", keepOpen = false)
        if (!info) {
            Convo.lastContact = found[0].name
            val display = found.mapIndexed { i, p -> "${i + 1}. ${p.name}  ·  " + p.numbers.joinToString(", ") { it.short } }.joinToString("\n")
            return Outcome(if (found.size == 1) "I found ${found[0].name}" else "I found ${found.size} contacts: " + spokenList(found.map { it.name }),
                "Contacts matching $name:\n$display", keepOpen = false)
        }
        return choosePerson(found, name, "show") { p ->
            Convo.lastContact = p.name
            Outcome("Here is ${p.name}'s information", p.name + "\n" + p.numbers.joinToString("\n") { "${it.label}: ${it.number}" }, keepOpen = false)
        }
    }

    private fun message(name: String, text: String, whatsapp: Boolean): Outcome {
        need(Manifest.permission.READ_CONTACTS)?.let { return Outcome(it, keepOpen = false) }
        if (text.isBlank()) return Outcome("What should the message say?")
        val found = People.search(context, if (name.lowercase() in setOf("him", "her", "them")) Convo.lastContact else name)
        if (found.isEmpty()) return Outcome("I couldn't find $name in your contacts", keepOpen = false)
        return choosePerson(found, name, "message") { person ->
            chooseNumber(person) { number ->
                Convo.lastContact = person.name
                val intent = if (whatsapp) {
                    var digits = number.filter { it.isDigit() }
                    if (digits.length == 11 && digits.startsWith("0")) digits = "234" + digits.drop(1)
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=" + Uri.encode(text)))
                } else {
                    Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).putExtra("sms_body", text)
                }
                Outcome(commands.open(intent, "Message to ${person.name} is ready. Tap send."), keepOpen = false)
            }
        }
    }

    // ---------- time, places, settings ----------
    private fun timer(seconds: Int, label: String): Outcome {
        if (seconds <= 0) return Outcome("How long should the timer be?")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        val spoken = when {
            seconds % 3600 == 0 -> "${seconds / 3600} hour" + if (seconds / 3600 > 1) "s" else ""
            seconds % 60 == 0 -> "${seconds / 60} minute" + if (seconds / 60 > 1) "s" else ""
            else -> "$seconds seconds"
        }
        return Outcome(commands.open(intent, "Timer set for $spoken"), keepOpen = false)
    }

    private fun alarm(hour: Int, minute: Int, label: String): Outcome {
        if (hour !in 0..23 || minute !in 0..59) return Outcome("What time should the alarm be?")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return Outcome(commands.open(intent, String.format(Locale.US, "Alarm set for %02d:%02d", hour, minute)), keepOpen = false)
    }

    private fun calendar(title: String, start: String, end: String, place: String, reminder: Boolean): Outcome {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val begin = try { format.parse(start)?.time } catch (_: Exception) { null }
            ?: return Outcome("When should that be?")
        val finish = try { format.parse(end)?.time } catch (_: Exception) { null } ?: (begin + 30 * 60_000)
        val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, finish)
            .putExtra(CalendarContract.Events.TITLE, title.ifBlank { if (reminder) "Reminder" else "Event" })
            .putExtra(CalendarContract.Events.EVENT_LOCATION, place)
        val reply = commands.open(intent, "I opened your calendar with ${title.ifBlank { "the event" }}. Tap save to confirm it.")
        return Outcome(reply, keepOpen = false)
    }

    private fun navigate(destination: String, mode: String): Outcome {
        if (destination.isBlank()) return Outcome("Where to?")
        val m = when (mode) { "walking" -> "w"; "transit" -> "r"; else -> "d" }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(destination) + "&mode=" + m))
            .setPackage("com.google.android.apps.maps")
        val usable = if (intent.resolveActivity(context.packageManager) != null) intent
        else Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(destination)))
        return Outcome(commands.open(usable, "Starting directions to $destination"), keepOpen = false)
    }

    private fun settings(target: String): Outcome {
        val (action, name) = when (target) {
            "wifi" -> Pair(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi")
            "bluetooth" -> Pair(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")
            "display", "brightness" -> Pair(Settings.ACTION_DISPLAY_SETTINGS, "display")
            "sound" -> Pair(Settings.ACTION_SOUND_SETTINGS, "sound")
            "battery" -> Pair(Intent.ACTION_POWER_USAGE_SUMMARY, "battery")
            "location" -> Pair(Settings.ACTION_LOCATION_SOURCE_SETTINGS, "location")
            "airplane" -> Pair(Settings.ACTION_AIRPLANE_MODE_SETTINGS, "airplane mode")
            "nfc" -> Pair(Settings.ACTION_NFC_SETTINGS, "NFC")
            "storage" -> Pair(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "storage")
            "accessibility" -> Pair(Settings.ACTION_ACCESSIBILITY_SETTINGS, "accessibility")
            "date" -> Pair(Settings.ACTION_DATE_SETTINGS, "date and time")
            "language" -> Pair(Settings.ACTION_LOCALE_SETTINGS, "language")
            "notification", "notifications" -> Pair(Settings.ACTION_APP_NOTIFICATION_SETTINGS, "notification")
            "apps" -> Pair(Settings.ACTION_APPLICATION_SETTINGS, "apps")
            else -> Pair(Settings.ACTION_SETTINGS, "")
        }
        val intent = Intent(action)
        if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        // Android no longer lets apps flip these switches silently, so the honest answer is the settings screen.
        return Outcome(commands.open(intent, "Opening ${name.ifBlank { "settings" }} settings. Android needs you to flip the switch yourself."), keepOpen = false)
    }

    private fun notifications(): Outcome {
        val service = JarvisNotifications.instance
            ?: return Outcome("Turn on notification access for Jarvis in settings first", keepOpen = false)
        val lines = service.recent()
        if (lines.isEmpty()) return Outcome("You have no new notifications", keepOpen = false)
        return Outcome("You have ${lines.size} recent notifications. " + lines.take(3).joinToString(". "),
            lines.joinToString("\n"), keepOpen = false)
    }
}
