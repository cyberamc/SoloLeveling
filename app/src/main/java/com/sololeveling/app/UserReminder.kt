package com.sololeveling.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * User-created one-time reminders, entered on the /reminders web page.
 *
 * The phone learns about new reminders by polling, so delivery works like this:
 *   - A WorkManager periodic job (every POLL_MINUTES) fetches pending reminders and
 *     arms a one-shot exact alarm for any that fall inside the next polling window.
 *   - armAllNow() runs the same fetch immediately on app open and on boot, so a
 *     reminder created moments ago is picked up as soon as the app is opened.
 *
 * Practical consequence: a reminder set more than POLL_MINUTES out fires without any
 * interaction; one set sooner than that should be followed by opening the app. The web
 * page warns when the chosen time falls inside that window.
 *
 * Each reminder's server id doubles as its alarm request code and notification id, so
 * re-arming the same reminder replaces its alarm rather than stacking duplicates.
 */
object UserReminder {
    const val CHANNEL_ID = "user_reminder"
    const val HOLD_CHANNEL_ID = "hold_the_line_v2" /*HOLD_SOUND*/

    private const val BASE_URL = "https://mysololeveling.us"
    private const val WORK_NAME = "user_reminder_poll"

    /** How often the background poll runs. WorkManager's floor is 15 minutes. */
    const val POLL_MINUTES = 30L

    // Offset so reminder alarm request codes can't collide with the fixed reminders
    // (which use codes in the 1000–3999 range).
    private const val REQ_BASE = 500000
    private const val NOTIF_BASE = 500000

    const val ACTION_FIRE = "com.sololeveling.app.USER_REMINDER_FIRE"
    const val EXTRA_ID = "reminder_id"
    const val EXTRA_TITLE = "reminder_title"
    const val ACTION_HOLD_REPOST = "com.sololeveling.app.HOLD_THE_LINE_REPOST"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = "Your scheduled one-time reminders" }
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            mgr.createNotificationChannel(channel)
            // "Hold The Line" reminders get their own louder, distinct channel.
            val hold = NotificationChannel(HOLD_CHANNEL_ID, "Hold The Line", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Hold The Line reminders"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 250, 700, 250, 1000)
                enableLights(true)
                lightColor = android.graphics.Color.RED
                setSound(
                    android.net.Uri.parse("android.resource://" + context.packageName + "/raw/pain_speech"),
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }
            mgr.deleteNotificationChannel("hold_the_line")
            mgr.createNotificationChannel(hold)
        }
    }

    /** Enqueue the periodic poll. Safe to call repeatedly — keeps the existing schedule. */
    fun enqueuePolling(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<ReminderPollWorker>(
            POLL_MINUTES, TimeUnit.MINUTES
        ).setConstraints(constraints).build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Fetch pending reminders and arm alarms for any due soon.
     * Must be called off the main thread (does a network request).
     */
    fun armAllNow(context: Context) {
        val pending = fetchPending() ?: return
        val now = System.currentTimeMillis()
        // Arm anything from now up to a little past the next poll, so nothing slips
        // between polling cycles. Re-arming an already-armed reminder is harmless.
        val horizon = now + TimeUnit.MINUTES.toMillis(POLL_MINUTES * 2)

        for (r in pending) {
            if (r.atMillis <= now) continue          // already passed
            if (r.atMillis > horizon) continue       // too far out; a later poll will get it
            armOne(context, r.id, r.title, r.atMillis)
        }
    }

    private fun armOne(context: Context, id: Int, title: String, atMillis: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, UserReminderReceiver::class.java).apply {
            action = ACTION_FIRE
            putExtra(EXTRA_ID, id)
            putExtra(EXTRA_TITLE, title)
        }
        val pi = PendingIntent.getBroadcast(
            context, REQ_BASE + id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    data class Pending(val id: Int, val title: String, val atMillis: Long)

    /** GET /api/reminders → pending list. Returns null if the fetch fails. */
    private fun fetchPending(): List<Pending>? {
        return try {
            val url = URL("$BASE_URL/api/reminders")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            val text = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            val obj = JSONObject(text)
            val arr = obj.optJSONArray("reminders") ?: return emptyList()
            val out = ArrayList<Pending>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optInt("id", -1)
                val title = o.optString("title")
                val at = parseLocalDateTime(o.optString("remind_at"))
                if (id >= 0 && at != null) {
                    out.add(Pending(id, title, at))
                }
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    /** Parse "YYYY-MM-DD HH:MM:SS" (server local time) into epoch millis. */
    private fun parseLocalDateTime(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            fmt.parse(s)?.time
        } catch (e: Exception) {
            null
        }
    }

    /** Tell the server this reminder has been delivered so it stops appearing as pending. */
    fun markFired(id: Int) {
        try {
            val url = URL("$BASE_URL/api/reminders/$id/fired")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write("{}".toByteArray()) }
            conn.inputStream.bufferedReader().readText()
            conn.disconnect()
        } catch (e: Exception) {
            // Best effort — the server's day-of-grace purge cleans up if this fails.
        }
    }

    /** True for reminders about holding the line (the title can be a whole sentence). */
    fun isHoldTheLine(title: String): Boolean =
        Regex("(?i)\\b(hold|held) the line\\b").containsMatchIn(title)

    fun showHoldTheLine(context: Context, id: Int, title: String, silent: Boolean = false) { /*HOLD_REPOST*/
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context, NOTIF_BASE + id, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val heading = "Hold The Line, Aaron"
        // Drop a leading "Hold The Line, Aaron." from the message: the heading already says it. /*HOLD_STRIP_PREFIX*/
        val stripped = title.trim().replace(Regex("(?i)^(hold|held) the line[,.:!\\s-]*(aaron)?[,.:!\\s-]*"), "")
        val text = (if (stripped.isBlank()) "The willpower you earn from your other streaks is almost erased by a failed Held The Line. Remember your oath." else stripped).split(" ").joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } } /*HOLD_TITLE_CASE*/
        val repostIntent = Intent(context, UserReminderReceiver::class.java).apply {
            action = ACTION_HOLD_REPOST
            putExtra(EXTRA_ID, id)
            putExtra(EXTRA_TITLE, title)
        }
        val deletePi = PendingIntent.getBroadcast(
            context, REQ_BASE + 100000 + id, repostIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, HOLD_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(heading)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(heading).bigText(text))
            .setColor(0xFFDC2626.toInt())
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVibrate(longArrayOf(0, 700, 250, 700, 250, 1000))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOngoing(true)
            .setSilent(silent)
            .setDeleteIntent(deletePi)
            .setContentIntent(contentPi)
            .build()
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIF_BASE + id, notification)
    }

    fun showNotification(context: Context, id: Int, title: String) {
        if (isHoldTheLine(title)) { showHoldTheLine(context, id, title); return }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context, NOTIF_BASE + id, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("\u23F0 " + (if (title.isBlank()) "Reminder" else title))
            .setDeleteIntent(ReminderDismissed.pendingFor(context, id))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()

        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIF_BASE + id, notification)
    }
}

/** Reminder killswitch: while "off for today" is set, regular reminders and the bedtime alarm stay quiet until midnight. */
object RemindersOff {
    private const val PREFS = "reminders_killswitch"
    private const val KEY = "off_date"
    private fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
    fun isOffToday(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) == today()
    fun setOffToday(context: Context, off: Boolean) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (off) e.putString(KEY, today()) else e.remove(KEY)
        e.apply()
    }
}

/** Periodic background poll: fetch pending reminders and arm any that are due soon. */
class ReminderPollWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {
    override fun doWork(): Result {
        return try {
            UserReminder.createChannel(applicationContext)
            UserReminder.armAllNow(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

class UserReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == UserReminder.ACTION_HOLD_REPOST) {
            val rid = intent.getIntExtra(UserReminder.EXTRA_ID, -1)
            val rtitle = intent.getStringExtra(UserReminder.EXTRA_TITLE) ?: ""
            // Swiping the Hold The Line reminder away now counts as dismissing it: no re-post. /*HOLD_NO_REPOST*/
            return
        }
        if (intent.action == ReminderDismissed.ACTION_DISMISSED) { ReminderDismissed.mark(context, intent.getIntExtra(UserReminder.EXTRA_ID, -1)); return }
        if (intent.action != UserReminder.ACTION_FIRE) return
        val id = intent.getIntExtra(UserReminder.EXTRA_ID, -1)
        val title = intent.getStringExtra(UserReminder.EXTRA_TITLE) ?: ""
        if (id < 0) return

        // Show immediately, then retire the reminder server-side off the main thread.
        ReminderDismissed.unmark(context, id)
        if (!RemindersOff.isOffToday(context)) UserReminder.showNotification(context, id, title)
        ReminderDismissed.removeOlderReminders(context, id)
        ReminderDismissed.purgeSoon(context)
        val pending = goAsync()
        Thread {
            try {
                UserReminder.markFired(id)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** Daily 5 AM morning brief — custom sound, full-screen intent. */
object MorningBrief {
    const val CHANNEL_ID = "morning_brief"
    const val ACTION_FIRE = "com.sololeveling.app.MORNING_BRIEF_FIRE"
    private const val REQ_CODE = 9001
    private const val NOTIF_ID = 9001

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val soundUri = android.net.Uri.parse(
                "android.resource://${context.packageName}/raw/morning_alarm"
            )
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val channel = NotificationChannel(
                CHANNEL_ID, "Morning Brief", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Daily morning brief alarm"
                setSound(soundUri, attrs)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500)
            }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    fun schedule(context: Context, hour: Int = 5, minute: Int = 0) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, MorningBriefReceiver::class.java).apply {
            action = ACTION_FIRE
        }
        val pi = PendingIntent.getBroadcast(
            context, REQ_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, MorningBriefReceiver::class.java).apply { action = ACTION_FIRE }
        val pi = PendingIntent.getBroadcast(context, REQ_CODE, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarmManager.cancel(pi)
    }

    fun showNotification(context: Context) {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("navigate_to", "morning_brief")
        }
        val contentPi = PendingIntent.getActivity(
            context, NOTIF_ID, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val fullScreenPi = PendingIntent.getActivity(
            context, NOTIF_ID + 1, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val soundUri = android.net.Uri.parse(
            "android.resource://${context.packageName}/raw/wake_bassjackers_soft_v1"
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Wake up")
            .setContentText("Tap to see your tasks for today.")
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText("Tap to see your tasks for today."))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setSound(soundUri)
            .setVibrate(longArrayOf(0, 500, 200, 500))
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .setFullScreenIntent(fullScreenPi, true)
            .build()

        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, notification)
    }
}

/** Bedtime reminder — simple notification at a configurable time, on/off toggle. */
object BedtimeAlarm {
    const val CHANNEL_ID = "bedtime_alarm"
    const val ACTION_FIRE = "com.sololeveling.app.BEDTIME_ALARM_FIRE"
    private const val REQ_CODE = 9002
    const val NOTIF_ID = 9002

    fun schedule(context: Context, hour: Int = 21, minute: Int = 30) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, BedtimeAlarmReceiver::class.java).apply { action = ACTION_FIRE }
        val pi = PendingIntent.getBroadcast(context, REQ_CODE, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, BedtimeAlarmReceiver::class.java).apply { action = ACTION_FIRE }
        val pi = PendingIntent.getBroadcast(context, REQ_CODE, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarmManager.cancel(pi)
    }

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val soundUri = android.net.Uri.parse("android.resource://${context.packageName}/raw/morning_alarm")
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val channel = android.app.NotificationChannel(
                "bedtime_alarm", "Bedtime Alarm", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Nightly bedtime reminder"
                setSound(soundUri, attrs)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500)
            }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    fun showNotification(context: Context) {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(context, NOTIF_ID, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val soundUri = android.net.Uri.parse("android.resource://${context.packageName}/raw/morning_alarm")
        val notification = androidx.core.app.NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Bedtime")
            .setContentText("Time to wind down. Lights out soon.")
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setSound(soundUri)
            .setVibrate(longArrayOf(0, 500, 200, 500))
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notification)
    }
}

class BedtimeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BedtimeAlarm.ACTION_FIRE) return
        // Start the alarm service with evening brief type
        if (!RemindersOff.isOffToday(context)) MorningAlarmService.start(context, MorningAlarmService.TYPE_EVENING)
        ReminderDismissed.purgeSoon(context)
        // Reschedule for tomorrow
        val prefs = context.getSharedPreferences("bedtime_alarm", Context.MODE_PRIVATE)
        val hour = prefs.getInt("alarm_hour", 21)
        val minute = prefs.getInt("alarm_minute", 30)
        BedtimeAlarm.schedule(context, hour, minute)
    }
}

// Regular "your brief is ready" notification (default sound), shown 10 minutes after the morning alarm (BRIEF_LATER).
object MorningBriefLater {
    const val ACTION_LATER = "com.sololeveling.app.MORNING_BRIEF_LATER"
    private const val CHANNEL_ID = "morning_brief_later"
    private const val REQ_CODE = 9003
    private const val NOTIF_ID = 9004

    fun schedule(context: Context, minutes: Int = 10) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, MorningBriefReceiver::class.java).apply { action = ACTION_LATER }
        val pi = PendingIntent.getBroadcast(
            context, REQ_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val atMillis = System.currentTimeMillis() + minutes * 60_000L
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    fun show(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Morning Brief Ready", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Your morning brief is ready"
            }
            nm.createNotificationChannel(channel)
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("navigate_to", "morning_brief")
        }
        val contentPi = PendingIntent.getActivity(
            context, NOTIF_ID, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Morning brief")
            .setContentText("Tap to see today's overview.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()
        nm.notify(NOTIF_ID, notification)
    }
}

class MorningBriefReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == MorningBriefLater.ACTION_LATER) { MorningBriefLater.show(context); return }
        if (intent.action != MorningBrief.ACTION_FIRE) return
        // Start the alarm service (plays audio, shows full-screen)
        MorningAlarmService.start(context)
        ReminderDismissed.purgeSoon(context)
        // Reschedule for tomorrow since we use setExact (not setRepeating)
        val (hour, minute) = MorningDefault.resolve(context, true)
        MorningBrief.schedule(context, hour, minute)
    }
}

/**
 * Reminders you cleared stay cleared. The phone can bring cleared notifications back when a new one arrives;
 * this remembers which reminders you swiped away and removes them again.
 */
object ReminderDismissed {
    const val ACTION_DISMISSED = "com.sololeveling.app.USER_REMINDER_DISMISSED"
    private const val PREFS = "reminder_dismissed"
    private const val KEY = "ids"
    private const val NOTIF_BASE = 500000   // same as UserReminder: notification id = NOTIF_BASE + reminder id
    private const val REQ_DISMISS = 700000

    /** Delete intent for a reminder notification: fires when you swipe it away or clear it. */
    fun pendingFor(context: android.content.Context, id: Int): android.app.PendingIntent {
        val i = android.content.Intent(context, UserReminderReceiver::class.java).apply {
            action = ACTION_DISMISSED
            putExtra(UserReminder.EXTRA_ID, id)
        }
        return android.app.PendingIntent.getBroadcast(
            context, REQ_DISMISS + id, i,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun prefs(context: android.content.Context) =
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    fun mark(context: android.content.Context, id: Int) {
        if (id < 0) return
        val p = prefs(context)
        val set = HashSet<String>(p.getStringSet(KEY, emptySet()) ?: emptySet())
        if (set.size > 300) set.clear()
        set.add(id.toString())
        p.edit().putStringSet(KEY, set).apply()
    }

    fun unmark(context: android.content.Context, id: Int) {
        val p = prefs(context)
        val set = HashSet<String>(p.getStringSet(KEY, emptySet()) ?: emptySet())
        if (set.remove(id.toString())) p.edit().putStringSet(KEY, set).apply()
    }

    /** Remove any reminder notification that is showing even though you cleared it. */
    fun purge(context: android.content.Context) {
        val set = prefs(context).getStringSet(KEY, emptySet()) ?: return
        if (set.isEmpty()) return
        val nm = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        try {
            for (sbn in nm.activeNotifications) {
                if (sbn.packageName != context.packageName) continue
                val rid = sbn.id - NOTIF_BASE
                if (rid >= 0 && rid < 100000 && set.contains(rid.toString())) nm.cancel(sbn.id)
            }
        } catch (e: Exception) {
            // Best effort.
        }
    }

    private val recentFired = HashMap<Int, Long>()

    /**
     * When a reminder fires, remove every older reminder notification so only the newest is ever showing.
     * Runs now and again 2 s and 10 s later, since the phone can bring old notifications back just after a new one posts.
     */
    fun removeOlderReminders(context: android.content.Context, keepId: Int) {
        val app = context.applicationContext
        synchronized(recentFired) { recentFired[keepId] = System.currentTimeMillis() }
        sweepOlder(app)
        Thread {
            try {
                Thread.sleep(2000)
                sweepOlder(app)
                Thread.sleep(8000)
                sweepOlder(app)
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun sweepOlder(context: android.content.Context) {
        val now = System.currentTimeMillis()
        val keep = HashSet<Int>()
        synchronized(recentFired) {
            val iter = recentFired.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (now - e.value > 60000) iter.remove() else keep.add(e.key)
            }
        }
        val nm = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        try {
            for (sbn in nm.activeNotifications) {
                if (sbn.packageName != context.packageName) continue
                val rid = sbn.id - NOTIF_BASE
                if (rid < 0 || rid >= 100000 || keep.contains(rid)) continue
                val n = sbn.notification
                if ((n.flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0) continue
                if (n.deleteIntent == null) continue   // only the regular reminder notifications carry our delete intent
                nm.cancel(sbn.id)
            }
        } catch (e: Exception) {
            // Best effort.
        }
    }

    /** Purge now, and again a moment later, since the phone may bring them back just after a new notification posts. */
    fun purgeSoon(context: android.content.Context) {
        val app = context.applicationContext
        purge(app)
        Thread {
            try {
                Thread.sleep(2000)
                purge(app)
                Thread.sleep(8000)
                purge(app)
            } catch (e: Exception) {
            }
        }.start()
    }
}
