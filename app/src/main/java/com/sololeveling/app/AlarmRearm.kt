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
