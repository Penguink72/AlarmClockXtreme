package com.sysadmindoc.alarmclock.domain

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.sysadmindoc.alarmclock.receiver.ScheduledMusicReceiver
import com.sysadmindoc.alarmclock.service.ScheduledMusicService
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/**
 * Single, independent, one-shot Music Center schedule. This is NOT a wake-up
 * alarm: never reuse AlarmService actions, snooze events or dismiss semantics.
 *
 * Scheduling is explicitly best-effort when an OEM/OS denies exact alarms or
 * foreground media playback; callers must not call ARMED a playback success.
 */
data class ScheduledMusicPlan(
    val token: String,
    val playlistId: String,
    val startAtMillis: Long,
    val stopRule: AlarmMusicStopRule,
    val status: String = "ARMED"
) {
    /** The advertised stop time belongs to the scheduled start, not a delayed audio callback. */
    fun clockDeadline(zone: ZoneId = ZoneId.systemDefault()): Long? =
        stopRule.stopDeadlineAfter(startAtMillis, zone)

    fun clockWindowExpired(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        clockDeadline(zone)?.let { nowMillis >= it } == true
}

object ScheduledMusicController {
    const val ACTION_START = "com.sysadmindoc.alarmclock.MUSIC_SCHEDULE_START"
    const val ACTION_STOP = "com.sysadmindoc.alarmclock.MUSIC_SCHEDULE_STOP"
    const val EXTRA_TOKEN = "music_schedule_token"
    const val EXTRA_EPOCH = "music_track_epoch"
    const val ACTION_PAUSE = "com.sysadmindoc.alarmclock.MUSIC_SCHEDULE_PAUSE"
    const val ACTION_RESUME = "com.sysadmindoc.alarmclock.MUSIC_SCHEDULE_RESUME"
    const val ACTION_NEXT = "com.sysadmindoc.alarmclock.MUSIC_SCHEDULE_NEXT"
    const val ACTION_EXCLUDE = "com.sysadmindoc.alarmclock.MUSIC_SCHEDULE_EXCLUDE"

    /** Foreground user actions target the observed playback, not any later track. */
    fun control(context: Context, token: String, epoch: Long, action: String) {
        if (action !in setOf(ACTION_PAUSE, ACTION_RESUME, ACTION_NEXT, ACTION_EXCLUDE) || read(context)?.token != token ||
            ScheduledMusicService.activeScheduleToken != token) return
        runCatching {
            context.startService(Intent(context, ScheduledMusicService::class.java).apply {
                this.action = action
                putExtra(EXTRA_TOKEN, token)
                putExtra(EXTRA_EPOCH, epoch)
            })
        }
    }
    const val START_REQUEST_CODE = 85310
    const val STOP_REQUEST_CODE = 85311
    private const val PREFS = "music_center_schedule_v1"

    fun nextLocalClock(hour: Int, minute: Int, fromMillis: Long = System.currentTimeMillis()): Long {
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(fromMillis)
        val localDate = now.atZone(zone).toLocalDate()
        var candidate = localDate.atTime(LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
            .atZone(zone).toInstant()
        if (!candidate.isAfter(now)) {
            candidate = localDate.plusDays(1).atTime(
                LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            ).atZone(zone).toInstant()
        }
        return candidate.toEpochMilli()
    }

    // Observe persisted state without a media scan or a second playback owner.
    fun observe(context: Context) = callbackFlow<ScheduledMusicPlan?> {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(read(app))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(read(app))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun read(context: Context): ScheduledMusicPlan? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = p.getString("token", null)?.takeIf { it.isNotBlank() } ?: return null
        val playlist = p.getString("playlist", null)?.takeIf { it.isNotBlank() } ?: return null
        val startAt = p.getLong("startAt", 0L).takeIf { it > 0L } ?: return null
        val mode = runCatching {
            AlarmMusicStopMode.valueOf(
                p.getString("stopMode", AlarmMusicStopMode.UNTIL_DISMISSED.name).orEmpty()
            )
        }.getOrDefault(AlarmMusicStopMode.UNTIL_DISMISSED)
        return ScheduledMusicPlan(
            token = token,
            playlistId = playlist,
            startAtMillis = startAt,
            stopRule = AlarmMusicStopRule(
                mode = mode,
                completedTracks = p.getInt("count", 3),
                elapsedMinutes = p.getInt("minutes", 60),
                stopHour = p.getInt("hour", 11),
                stopMinute = p.getInt("minute", 20)
            ).sanitized(),
            status = p.getString("status", "ARMED").orEmpty()
        )
    }

    /**
     * Replaces one existing music-only schedule. No DB migration and no
     * duplicate alarms; the caller must be a foreground user gesture.
     */
    fun schedule(
        context: Context,
        playlistId: String,
        startAtMillis: Long,
        stopRule: AlarmMusicStopRule
    ): Boolean {
        if (playlistId.isBlank() || startAtMillis <= 0L) return false
        cancel(context)
        val token = UUID.randomUUID().toString()
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rule = stopRule.sanitized()
        val stored = p.edit()
            .putString("token", token)
            .putString("playlist", playlistId)
            .putLong("startAt", startAtMillis)
            .putString("stopMode", rule.mode.name)
            .putInt("count", rule.completedTracks)
            .putInt("minutes", rule.elapsedMinutes)
            .putInt("hour", rule.stopHour)
            .putInt("minute", rule.stopMinute)
            .putString("status", "ARMED")
            .commit()
        if (!stored) return false
        val plan = read(context) ?: return false
        return try {
            if (startAtMillis <= System.currentTimeMillis()) {
                startNow(context, plan)
            } else {
                register(context, ACTION_START, startAtMillis, token, START_REQUEST_CODE)
            }
            true
        } catch (_: Exception) {
            mark(context, token, "SCHEDULE_FAILED")
            false
        }
    }

    fun mark(context: Context, token: String, status: String) {
        if (read(context)?.token != token) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("status", status).apply()
    }

    fun armStop(context: Context, token: String, deadlineMillis: Long) {
        if (read(context)?.token != token || deadlineMillis <= 0L) return
        runCatching { register(context, ACTION_STOP, deadlineMillis, token, STOP_REQUEST_CODE) }
    }

    fun cancel(context: Context) {
        val token = read(context)?.token
        val manager = context.getSystemService(AlarmManager::class.java)
        if (manager != null) {
            for ((action, requestCode) in listOf(
                ACTION_START to START_REQUEST_CODE,
                ACTION_STOP to STOP_REQUEST_CODE
            )) {
                runCatching { manager.cancel(pending(context, action, requestCode, token.orEmpty())) }
            }
        }
        if (token != null) {
            runCatching {
                context.startService(Intent(context, ScheduledMusicService::class.java).apply {
                    action = ACTION_STOP
                    putExtra(EXTRA_TOKEN, token)
                })
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    fun rearmIfFuture(context: Context) {
        val plan = read(context) ?: return
        if (plan.status != "ARMED" && plan.status != "ARMED_INEXACT") return
        if (plan.startAtMillis < System.currentTimeMillis()) {
            mark(context, plan.token, "MISSED_WHILE_OFFLINE")
            return
        }
        runCatching {
            register(context, ACTION_START, plan.startAtMillis, plan.token, START_REQUEST_CODE)
        }.onFailure { mark(context, plan.token, "RESCHEDULE_FAILED") }
    }

    fun startNow(context: Context, plan: ScheduledMusicPlan) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, ScheduledMusicService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TOKEN, plan.token)
            }
        )
    }

    private fun pending(
        context: Context,
        action: String,
        requestCode: Int,
        token: String
    ): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode,
        Intent(context, ScheduledMusicReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_TOKEN, token)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun register(
        context: Context, action: String, whenMillis: Long, token: String, requestCode: Int
    ) {
        val manager = context.getSystemService(AlarmManager::class.java)
            ?: throw IllegalStateException("No AlarmManager")
        val intent = pending(context, action, requestCode, token)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, intent)
            if (action == ACTION_START) mark(context, token, "ARMED_INEXACT")
        } else {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, intent)
            } catch (_: SecurityException) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, intent)
                if (action == ACTION_START) mark(context, token, "ARMED_INEXACT")
            }
        }
    }
}
