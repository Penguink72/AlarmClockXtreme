package com.sysadmindoc.alarmclock.domain

import android.content.Context
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * STOP is a playback-session action, never the wake-up alarm's dismiss action.
 * Free integer minute input replaces the hardcoded v168 preset set. A
 * completed-track count advances only on a successfully played track's
 * natural onEnded, NOT on Next Song, buffering failure, or a service restart.
 */
enum class AlarmMusicStopMode {
    UNTIL_DISMISSED,
    AFTER_COMPLETED_TRACKS,
    AFTER_ELAPSED_MINUTES,
    AT_LOCAL_TIME
}

data class AlarmMusicStopRule(
    val mode: AlarmMusicStopMode = AlarmMusicStopMode.UNTIL_DISMISSED,
    val completedTracks: Int = 3,
    val elapsedMinutes: Int = 60,
    val stopHour: Int = 11,
    val stopMinute: Int = 20
) {
    fun sanitized(): AlarmMusicStopRule = copy(
        completedTracks = completedTracks.coerceIn(1, 999),
        elapsedMinutes = elapsedMinutes.coerceIn(1, 1440),
        stopHour = stopHour.coerceIn(0, 23),
        stopMinute = stopMinute.coerceIn(0, 59)
    )

    /**
     * Next real occurrence of HH:mm strictly AFTER playback begins, including
     * when a clock time crosses midnight or is equal to the start minute.
     * The device's current time zone is used for wall-clock semantics.
     */
    fun stopDeadlineAfter(startedAtMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (mode != AlarmMusicStopMode.AT_LOCAL_TIME || startedAtMillis <= 0L) return null
        val started = Instant.ofEpochMilli(startedAtMillis)
        val day = started.atZone(zone).toLocalDate()
        var candidate = day.atTime(LocalTime.of(stopHour, stopMinute)).atZone(zone).toInstant()
        if (!candidate.isAfter(started)) {
            candidate = day.plusDays(1)
                .atTime(LocalTime.of(stopHour, stopMinute)).atZone(zone).toInstant()
        }
        return candidate.toEpochMilli()
    }
}

object AlarmMusicStopPolicy {
    // Legacy call points remain tolerant so an old installation never loses
    // its saved v168 integer (5/10/15/30/60) during the migration.
    fun sanitize(minutes: Int): Int = minutes.takeIf { it in 1..1440 } ?: 0
    fun sanitizeCompletedTracks(count: Int): Int = count.coerceIn(1, 999)
}

object AlarmMusicStopPrefs {
    private const val PREFS = "alarm_music_stop_after"
    private fun key(id: Long) = "alarm_${id}_stop_after_minutes"
    private fun prefix(id: Long) = "alarm_${id}_stop_rule_"

    fun getRule(context: Context, alarmId: Long): AlarmMusicStopRule {
        if (alarmId <= 0L) return AlarmMusicStopRule()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = prefix(alarmId)
        val mode = prefs.getString(p + "mode", null)
            ?.let { runCatching { AlarmMusicStopMode.valueOf(it) }.getOrNull() }
            ?: if (AlarmMusicStopPolicy.sanitize(prefs.getInt(key(alarmId), 0)) > 0)
                AlarmMusicStopMode.AFTER_ELAPSED_MINUTES
            else AlarmMusicStopMode.UNTIL_DISMISSED
        return AlarmMusicStopRule(
            mode = mode,
            completedTracks = prefs.getInt(p + "count", 3),
            elapsedMinutes = prefs.getInt(
                p + "minutes",
                AlarmMusicStopPolicy.sanitize(prefs.getInt(key(alarmId), 0)).takeIf { it > 0 } ?: 60
            ),
            stopHour = prefs.getInt(p + "hour", 11),
            stopMinute = prefs.getInt(p + "minute", 20)
        ).sanitized()
    }

    fun saveRule(context: Context, alarmId: Long, rule: AlarmMusicStopRule): Boolean {
        if (alarmId <= 0L) return false
        val safe = rule.sanitized()
        val p = prefix(alarmId)
        // Preserve the old minutes key for downgrade compatibility but do
        // not allow it to override the new explicit stop mode.
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(p + "mode", safe.mode.name)
            .putInt(p + "count", safe.completedTracks)
            .putInt(p + "minutes", safe.elapsedMinutes)
            .putInt(p + "hour", safe.stopHour)
            .putInt(p + "minute", safe.stopMinute)
            .putInt(
                key(alarmId),
                if (safe.mode == AlarmMusicStopMode.AFTER_ELAPSED_MINUTES) safe.elapsedMinutes else 0
            )
            .commit()
    }

    /** Backward-compatibility for existing saved settings and older callers. */
    fun get(context: Context, alarmId: Long): Int =
        getRule(context, alarmId).let {
            if (it.mode == AlarmMusicStopMode.AFTER_ELAPSED_MINUTES) it.elapsedMinutes else 0
        }

    fun save(context: Context, alarmId: Long, minutes: Int): Boolean {
        val sanitized = AlarmMusicStopPolicy.sanitize(minutes)
        return saveRule(
            context, alarmId,
            AlarmMusicStopRule(
                mode = if (sanitized > 0) AlarmMusicStopMode.AFTER_ELAPSED_MINUTES
                       else AlarmMusicStopMode.UNTIL_DISMISSED,
                elapsedMinutes = sanitized.takeIf { it > 0 } ?: 60
            )
        )
    }

    fun delete(context: Context, alarmId: Long): Boolean {
        if (alarmId <= 0L) return false
        val p = prefix(alarmId)
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(key(alarmId))
            .remove(p + "mode")
            .remove(p + "count")
            .remove(p + "minutes")
            .remove(p + "hour")
            .remove(p + "minute")
            .commit()
    }
}
