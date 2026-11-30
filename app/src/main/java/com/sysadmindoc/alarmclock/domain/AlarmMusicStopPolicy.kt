package com.sysadmindoc.alarmclock.domain

import android.content.Context

/**
 * Per-alarm sound-duration preference, separate from the wake-up alarm's
 * schedule and database row. 0 means no additional music stop timer.
 * It deliberately does not modify the global missed-alarm auto-silence policy.
 */
object AlarmMusicStopPolicy {
    val supportedMinutes = setOf(0, 5, 10, 15, 30, 60)
    fun sanitize(minutes: Int): Int = minutes.takeIf { it in supportedMinutes } ?: 0
}

object AlarmMusicStopPrefs {
    private const val PREFS = "alarm_music_stop_after"
    private fun key(id: Long) = "alarm_${id}_stop_after_minutes"

    fun get(context: Context, alarmId: Long): Int {
        if (alarmId <= 0L) return 0
        return AlarmMusicStopPolicy.sanitize(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(key(alarmId), 0)
        )
    }

    fun save(context: Context, alarmId: Long, minutes: Int): Boolean {
        if (alarmId <= 0L) return false
        val value = AlarmMusicStopPolicy.sanitize(minutes)
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(key(alarmId), value).commit()
    }

    fun delete(context: Context, alarmId: Long): Boolean {
        if (alarmId <= 0L) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(key(alarmId)).commit()
    }
}
