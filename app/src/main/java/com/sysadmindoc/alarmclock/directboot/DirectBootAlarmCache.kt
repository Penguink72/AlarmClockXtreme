package com.sysadmindoc.alarmclock.directboot

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.text.format.DateFormat
import android.util.Log
import com.sysadmindoc.alarmclock.data.model.Alarm
import com.sysadmindoc.alarmclock.util.AlarmTimeFormatter

object DirectBootAlarmCache {
    private const val TAG = "DirectBootAlarmCache"
    private const val PREFS_NAME = "direct_boot_next_alarm"
    private const val KEY_SCHEMA_VERSION = "schema_version"
    private const val KEY_ALARM_ID = "alarm_id"
    private const val KEY_TRIGGER_TIME = "trigger_time"
    private const val KEY_LABEL = "label"
    private const val KEY_TIME_LABEL = "time_label"
    private const val KEY_PLAY_DEFAULT_SOUND = "play_default_sound"
    private const val KEY_VIBRATION_ENABLED = "vibration_enabled"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val KEY_TIMEZONE_POLICY = "timezone_policy"
    private const val KEY_FIXED_TIMEZONE_ID = "fixed_timezone_id"
    private const val KEY_FIRED_ALARM_ID = "fired_alarm_id"
    private const val KEY_FIRED_TRIGGER_TIME = "fired_trigger_time"
    private const val KEY_FIRED_AT = "fired_at"
    // The active OS fallback can outlive the cache while the next snapshot is rebuilt.
    private const val KEY_ARMED_ID = "armed_id"
    private const val KEY_ARMED_AT = "armed_at"
    private const val KEY_DELIVERED_ID = "delivered_id"
    private const val KEY_DELIVERED_AT = "delivered_at"
    private const val KEY_FAILURE_ID = "registration_failure_id"
    private const val KEY_FAILURE_AT = "registration_failure_target"
    private const val KEY_FAILURE_TIME = "registration_failure_time"
    private const val DIRECT_BOOT_SHOW_REQUEST_CODE = 91_700

    @Synchronized
    fun saveIfEarlier(
        context: Context,
        alarm: Alarm,
        triggerTime: Long,
        now: Long = System.currentTimeMillis()
    ) {
        if (triggerTime <= now || alarm.id <= 0L) return

        val snapshot = DirectBootAlarmSnapshot.fromAlarm(
            alarm = alarm,
            triggerTime = triggerTime,
            timeLabel = formatTriggerTime(context, triggerTime),
            now = now
        )
        val current = read(context)
        if (current == null ||
            !current.isSchedulable(now) ||
            current.alarmId == snapshot.alarmId ||
            snapshot.triggerTime < current.triggerTime
        ) {
            write(context, snapshot)
        }
    }

    @Synchronized
    fun clear(context: Context) {
        prefs(context).edit()
            .remove(KEY_SCHEMA_VERSION)
            .remove(KEY_ALARM_ID)
            .remove(KEY_TRIGGER_TIME)
            .remove(KEY_LABEL)
            .remove(KEY_TIME_LABEL)
            .remove(KEY_PLAY_DEFAULT_SOUND)
            .remove(KEY_VIBRATION_ENABLED)
            .remove(KEY_UPDATED_AT)
            .remove(KEY_TIMEZONE_POLICY)
            .remove(KEY_FIXED_TIMEZONE_ID)
            .apply()
    }

    @Synchronized
    fun removeIfMatches(context: Context, alarmId: Long) {
        cancelScheduledFallback(context, alarmId)
        if (read(context)?.alarmId == alarmId) clear(context)
    }

    @Synchronized
    fun scheduleCachedAlarm(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val snapshot = read(context)
        // This runs once after a restart. A prior boot's alarm tokens are gone.
        prefs(context).edit().remove(KEY_ARMED_ID).remove(KEY_ARMED_AT).apply()
        if (snapshot?.isSchedulable(now) != true) {
            clear(context)
            return false
        }

        return try {
            scheduleFallback(context, snapshot)
            prefs(context).edit()
                .putLong(KEY_ARMED_ID, snapshot.alarmId)
                .putLong(KEY_ARMED_AT, snapshot.triggerTime)
                .remove(KEY_FAILURE_ID).remove(KEY_FAILURE_AT).remove(KEY_FAILURE_TIME)
                .apply()
            true
        } catch (e: Exception) {
            prefs(context).edit()
                .putLong(KEY_FAILURE_ID, snapshot.alarmId)
                .putLong(KEY_FAILURE_AT, snapshot.triggerTime)
                .putLong(KEY_FAILURE_TIME, now)
                .apply()
            Log.e(TAG, "Failed to schedule direct-boot fallback alarm", e)
            false
        }
    }

    /** Room is unavailable at locked boot. Import a failed registration after unlock. */
    @Synchronized
    internal fun reportFailure(context: Context, report: (Long, Long, Long) -> Unit) {
        val store = prefs(context)
        val id = store.getLong(KEY_FAILURE_ID, -1L)
        if (id <= 0L) return
        report(id, store.getLong(KEY_FAILURE_AT, 0L), store.getLong(KEY_FAILURE_TIME, 0L))
        store.edit().remove(KEY_FAILURE_ID).remove(KEY_FAILURE_AT).remove(KEY_FAILURE_TIME).apply()
    }

    @Synchronized
    internal fun armedAlarmId(context: Context): Long = prefs(context).getLong(KEY_ARMED_ID, -1L)

    @Synchronized
    internal fun isArmed(context: Context, alarmId: Long, triggerTime: Long): Boolean =
        alarmId > 0 && triggerTime > 0 && armedAlarmId(context) == alarmId &&
            prefs(context).getLong(KEY_ARMED_AT, 0L) == triggerTime

    @Synchronized
    internal fun wasDelivered(context: Context, alarmId: Long, triggerTime: Long): Boolean {
        val store = prefs(context)
        return alarmId > 0 && triggerTime > 0 &&
            store.getLong(KEY_DELIVERED_ID, -1L) == alarmId &&
            store.getLong(KEY_DELIVERED_AT, 0L) == triggerTime
    }

    // Both receivers run in the app process. Serialize the handoff with the boot worker.
    // If launch throws, leave the other route eligible.
    @Synchronized
    internal fun deliverFallback(context: Context, id: Long, at: Long, start: () -> Unit): Boolean {
        if (!isArmed(context, id, at) || wasDelivered(context, id, at)) return false
        start()
        prefs(context).edit()
            .remove(KEY_ARMED_ID).remove(KEY_ARMED_AT)
            .putLong(KEY_DELIVERED_ID, id).putLong(KEY_DELIVERED_AT, at)
            .apply()
        return true
    }

    @Synchronized
    internal fun completeRegistration(context: Context, alarm: Alarm, at: Long, exact: Boolean) {
        // A degraded registration must keep the existing fallback for that occurrence.
        // An edit to a different time supersedes the old occurrence even when degraded.
        if (shouldRetireBootAlarm(
                armedAlarmId(context), prefs(context).getLong(KEY_ARMED_AT, 0L), alarm.id, at, exact
            )
        ) {
            cancelScheduledFallback(context, alarm.id)
        }
        saveIfEarlier(context, alarm, at)
    }

    @Synchronized
    fun cancelScheduledFallback(context: Context, alarmId: Long) {
        if (armedAlarmId(context) == alarmId) {
            prefs(context).edit().remove(KEY_ARMED_ID).remove(KEY_ARMED_AT).apply()
        }
        val protectedContext = protectedContext(context)
        val pendingIntent = DirectBootAlarmReceiver.pendingIntent(
            context = protectedContext,
            snapshot = DirectBootAlarmSnapshot(
                alarmId = alarmId,
                triggerTime = 1L,
                label = "",
                timeLabel = "",
                playDefaultSound = true,
                vibrationEnabled = true,
                updatedAt = 0L
            ),
            flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        val alarmManager = protectedContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
    }

    @Synchronized
    fun recordFired(context: Context, alarmId: Long, triggerTime: Long, firedAt: Long) {
        val edit = prefs(context).edit()
            .putLong(KEY_FIRED_ALARM_ID, alarmId)
            .putLong(KEY_FIRED_TRIGGER_TIME, triggerTime)
            .putLong(KEY_FIRED_AT, firedAt)
        read(context)?.let { current ->
            if (current.alarmId == alarmId && current.triggerTime == triggerTime) {
                edit
                    .remove(KEY_SCHEMA_VERSION)
                    .remove(KEY_ALARM_ID)
                    .remove(KEY_TRIGGER_TIME)
                    .remove(KEY_LABEL)
                    .remove(KEY_TIME_LABEL)
                    .remove(KEY_PLAY_DEFAULT_SOUND)
                    .remove(KEY_VIBRATION_ENABLED)
                    .remove(KEY_UPDATED_AT)
                    .remove(KEY_TIMEZONE_POLICY)
                    .remove(KEY_FIXED_TIMEZONE_ID)
            }
        }
        edit.apply()
    }

    @Synchronized
    fun consumeFiredOneShotMarker(context: Context, alarm: Alarm, now: Long): Boolean {
        if (alarm.isRecurringSchedule) return false

        val prefs = prefs(context)
        val firedAlarmId = prefs.getLong(KEY_FIRED_ALARM_ID, -1L)
        val firedTriggerTime = prefs.getLong(KEY_FIRED_TRIGGER_TIME, 0L)
        if (firedAlarmId != alarm.id || firedTriggerTime <= 0L || firedTriggerTime > now) {
            return false
        }

        val matchesPersistedTrigger = alarm.nextTriggerTime <= 0L ||
            alarm.nextTriggerTime == firedTriggerTime ||
            alarm.nextTriggerTime <= now
        if (!matchesPersistedTrigger) return false

        prefs.edit()
            .remove(KEY_FIRED_ALARM_ID)
            .remove(KEY_FIRED_TRIGGER_TIME)
            .remove(KEY_FIRED_AT)
            .apply()
        return true
    }

    @Synchronized
    fun read(context: Context): DirectBootAlarmSnapshot? {
        val prefs = prefs(context)
        val alarmId = prefs.getLong(KEY_ALARM_ID, -1L)
        val triggerTime = prefs.getLong(KEY_TRIGGER_TIME, 0L)
        if (alarmId <= 0L || triggerTime <= 0L) return null

        return DirectBootAlarmSnapshot(
            alarmId = alarmId,
            triggerTime = triggerTime,
            label = prefs.getString(KEY_LABEL, "").orEmpty(),
            timeLabel = prefs.getString(KEY_TIME_LABEL, "").orEmpty(),
            playDefaultSound = prefs.getBoolean(KEY_PLAY_DEFAULT_SOUND, true),
            vibrationEnabled = prefs.getBoolean(KEY_VIBRATION_ENABLED, true),
            updatedAt = prefs.getLong(KEY_UPDATED_AT, 0L),
            timezonePolicy = prefs.getString(
                KEY_TIMEZONE_POLICY,
                Alarm.TIMEZONE_POLICY_LOCAL
            ).orEmpty(),
            fixedTimezoneId = prefs.getString(KEY_FIXED_TIMEZONE_ID, "").orEmpty(),
            schemaVersion = prefs.getInt(
                KEY_SCHEMA_VERSION,
                DirectBootAlarmSnapshot.CURRENT_SCHEMA_VERSION
            )
        )
    }

    private fun write(context: Context, snapshot: DirectBootAlarmSnapshot) {
        prefs(context).edit()
            .putInt(KEY_SCHEMA_VERSION, snapshot.schemaVersion)
            .putLong(KEY_ALARM_ID, snapshot.alarmId)
            .putLong(KEY_TRIGGER_TIME, snapshot.triggerTime)
            .putString(KEY_LABEL, snapshot.label)
            .putString(KEY_TIME_LABEL, snapshot.timeLabel)
            .putBoolean(KEY_PLAY_DEFAULT_SOUND, snapshot.playDefaultSound)
            .putBoolean(KEY_VIBRATION_ENABLED, snapshot.vibrationEnabled)
            .putLong(KEY_UPDATED_AT, snapshot.updatedAt)
            .putString(KEY_TIMEZONE_POLICY, snapshot.timezonePolicy)
            .putString(KEY_FIXED_TIMEZONE_ID, snapshot.fixedTimezoneId)
            .apply()
    }

    private fun scheduleFallback(context: Context, snapshot: DirectBootAlarmSnapshot) {
        val protectedContext = protectedContext(context)
        val alarmManager = protectedContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val operation = DirectBootAlarmReceiver.pendingIntent(protectedContext, snapshot)
            ?: error("Missing Direct Boot operation")
        registerBootAlarm(
            clock = {
                alarmManager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(snapshot.triggerTime, showIntent(protectedContext)),
                    operation
                )
            },
            exact = {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, snapshot.triggerTime, operation
                )
            }
        )
    }

    private fun showIntent(context: Context): PendingIntent {
        val snapshot = read(context)
        val launch = DirectBootAlarmActivity.intent(
            context = context,
            alarmId = snapshot?.alarmId ?: -1L,
            timeLabel = snapshot?.timeLabel.orEmpty()
        )
        return PendingIntent.getActivity(
            context,
            DIRECT_BOOT_SHOW_REQUEST_CODE,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun prefs(context: Context) = protectedContext(context).getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private fun protectedContext(context: Context): Context {
        return context.applicationContext.createDeviceProtectedStorageContext()
    }

    private fun formatTriggerTime(context: Context, triggerTime: Long): String =
        AlarmTimeFormatter.format(triggerTime, DateFormat.is24HourFormat(context))
}

internal fun shouldRetireBootAlarm(
    armedId: Long,
    armedAt: Long,
    registeredId: Long,
    registeredAt: Long,
    exact: Boolean
): Boolean = armedId > 0L && armedId == registeredId && (exact || armedAt != registeredAt)

/** Only permission rejection warrants a second API. Both failures propagate to the boot cache. */
internal fun registerBootAlarm(clock: () -> Unit, exact: () -> Unit) {
    try {
        clock()
    } catch (denied: SecurityException) {
        try {
            exact()
        } catch (error: Exception) {
            error.addSuppressed(denied)
            throw error
        }
    }
}
