package com.sololeveling.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Re-arms the Morning and Bedtime alarms from their saved settings. Android clears an app's alarms on
 * reinstall/update, force-stop and reboot, and these two were only scheduled when Save was pressed in
 * the Alarms dialog, so they could be "enabled" with nothing scheduled.
 */
object AlarmRearm {
    fun rearmAll(context: Context) {
        val app = context.applicationContext
        AlarmReenable.apply(app)
        val m = app.getSharedPreferences("morning_brief", Context.MODE_PRIVATE)
        if (m.getBoolean("alarm_enabled", true)) { val (mh, mm) = MorningDefault.resolve(app, false); MorningBrief.schedule(app, mh, mm) }
        val b = app.getSharedPreferences("bedtime_alarm", Context.MODE_PRIVATE)
        if (b.getBoolean("alarm_enabled", true)) BedtimeAlarm.schedule(app, b.getInt("alarm_hour", 21), b.getInt("alarm_minute", 30))
    }
}

class AlarmRearmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON" -> AlarmRearm.rearmAll(context)
            AlarmReenable.ACTION -> AlarmReenable.apply(context)
        }
    }
}

/**
 * Morning alarm default. The time is 5:00 AM unless it was changed in the Alarms dialog.
 * A changed time lasts until the next 12:00 PM after it was set, then goes back to 5:00 AM.
 */
object MorningDefault {
    private const val DEFAULT_HOUR = 5
    private const val DEFAULT_MINUTE = 0
    private const val KEY_SET_AT = "alarm_custom_set_at"

    /**
     * Hour and minute the morning alarm should be scheduled with.
     * afterFire = true: called right after the alarm rang, to pick the NEXT ring. The custom time is dropped
     *   if that next ring would land at or after the expiry.
     * afterFire = false: app start or reboot. The custom time is dropped once the expiry has passed.
     */
    fun resolve(context: android.content.Context, afterFire: Boolean): Pair<Int, Int> {
        val p = context.getSharedPreferences("morning_brief", android.content.Context.MODE_PRIVATE)
        val h = p.getInt("alarm_hour", DEFAULT_HOUR)
        val m = p.getInt("alarm_minute", DEFAULT_MINUTE)
        if (h == DEFAULT_HOUR && m == DEFAULT_MINUTE) return Pair(h, m)
        val now = System.currentTimeMillis()
        val setAt = p.getLong(KEY_SET_AT, 0L)
        if (setAt == 0L) {
            // A custom time saved before this rule existed: start its clock now.
            p.edit().putLong(KEY_SET_AT, now).apply()
            return Pair(h, m)
        }
        val expiry = java.util.Calendar.getInstance().apply {
            timeInMillis = setAt
            set(java.util.Calendar.HOUR_OF_DAY, 12)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= setAt) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        val checkAt = if (afterFire) {
            java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, h)
                set(java.util.Calendar.MINUTE, m)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
                if (timeInMillis <= now) add(java.util.Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
        } else now
        if (checkAt >= expiry) {
            p.edit().putInt("alarm_hour", DEFAULT_HOUR).putInt("alarm_minute", DEFAULT_MINUTE).remove(KEY_SET_AT).apply()
            return Pair(DEFAULT_HOUR, DEFAULT_MINUTE)
        }
        return Pair(h, m)
    }
}

/**
 * Morning and Bedtime alarms that were switched off in the Alarms dialog turn back on at the next 12:00 PM after they
 * were switched off. A wake-up is kept for that moment, and it is also checked at app start, reboot and app update.
 */
object AlarmReenable {
    const val ACTION = "com.sololeveling.app.ALARM_REENABLE"
    private const val KEY_OFF_AT = "alarm_off_set_at"
    private const val REQ_CODE = 9010
    private val FILES = listOf("morning_brief", "bedtime_alarm")

    /** The first 12:00 PM strictly after [t]. */
    private fun nextNoonAfter(t: Long): Long = java.util.Calendar.getInstance().apply {
        timeInMillis = t
        set(java.util.Calendar.HOUR_OF_DAY, 12)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
        if (timeInMillis <= t) add(java.util.Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis

    /** Called when the Alarms dialog is saved. [wasEnabled] is the switch state before the save. */
    fun record(context: android.content.Context, file: String, enabled: Boolean, wasEnabled: Boolean) {
        val p = context.getSharedPreferences(file, android.content.Context.MODE_PRIVATE)
        if (enabled) p.edit().remove(KEY_OFF_AT).apply()
        else if (wasEnabled || p.getLong(KEY_OFF_AT, 0L) == 0L) p.edit().putLong(KEY_OFF_AT, System.currentTimeMillis()).apply()
        sync(context)
    }

    /** Turns back on every alarm whose time has come, then keeps one wake-up set for the next one still waiting. */
    fun apply(context: android.content.Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        for (file in FILES) {
            val p = app.getSharedPreferences(file, android.content.Context.MODE_PRIVATE)
            if (p.getBoolean("alarm_enabled", true)) continue
            val offAt = p.getLong(KEY_OFF_AT, 0L)
            if (offAt == 0L) { p.edit().putLong(KEY_OFF_AT, now).apply(); continue }   // switched off before this rule existed: start its clock now
            if (now < nextNoonAfter(offAt)) continue
            p.edit().putBoolean("alarm_enabled", true).remove(KEY_OFF_AT).apply()
            if (file == "morning_brief") { val (h, m) = MorningDefault.resolve(app, false); MorningBrief.schedule(app, h, m) }
            else BedtimeAlarm.schedule(app, p.getInt("alarm_hour", 21), p.getInt("alarm_minute", 30))
        }
        sync(app)
    }

    private fun sync(context: android.content.Context) {
        val app = context.applicationContext
        val am = app.getSystemService(android.content.Context.ALARM_SERVICE) as android.app.AlarmManager
        val intent = android.content.Intent(app, AlarmRearmReceiver::class.java).apply { action = ACTION }
        val pi = android.app.PendingIntent.getBroadcast(app, REQ_CODE, intent, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        var next = Long.MAX_VALUE
        for (file in FILES) {
            val p = app.getSharedPreferences(file, android.content.Context.MODE_PRIVATE)
            val offAt = p.getLong(KEY_OFF_AT, 0L)
            if (!p.getBoolean("alarm_enabled", true) && offAt != 0L) next = minOf(next, nextNoonAfter(offAt))
        }
        if (next == Long.MAX_VALUE) { am.cancel(pi); return }
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi)
            else am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi)
        }
    }
}

