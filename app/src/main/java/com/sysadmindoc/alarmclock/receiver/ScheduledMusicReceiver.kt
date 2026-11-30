package com.sysadmindoc.alarmclock.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.sysadmindoc.alarmclock.domain.ScheduledMusicController
import com.sysadmindoc.alarmclock.service.AlarmService
import com.sysadmindoc.alarmclock.service.ScheduledMusicService

/** Independent music player wake/stop; never dispatches AlarmService actions. */
class ScheduledMusicReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra(ScheduledMusicController.EXTRA_TOKEN).orEmpty()
        val plan = ScheduledMusicController.read(context) ?: return
        if (token.isBlank() || token != plan.token) return

        when (intent.action) {
            ScheduledMusicController.ACTION_START -> {
                if (plan.status != "ARMED" && plan.status != "ARMED_INEXACT") return
                val now = System.currentTimeMillis()
                if (plan.clockWindowExpired(now)) {
                    ScheduledMusicController.mark(context, token, "MISSED_STOP_WINDOW")
                    return
                }
                val lag = now - plan.startAtMillis
                if (lag > 15L * 60L * 1000L) {
                    ScheduledMusicController.mark(context, token, "MISSED_TOO_LATE")
                    return
                }
                if (AlarmService.activeAlarm.get() != null) {
                    ScheduledMusicController.mark(context, token, "BLOCKED_BY_WAKE_ALARM")
                    return
                }
                try {
                    ScheduledMusicController.startNow(context, plan)
                } catch (error: Exception) {
                    Log.e("ScheduledMusicReceiver", "Cannot start media FGS", error)
                    ScheduledMusicController.mark(context, token, "SERVICE_START_DENIED")
                }
            }
            ScheduledMusicController.ACTION_STOP -> {
                if (ScheduledMusicService.activeScheduleToken != token) return
                runCatching {
                    context.startService(Intent(context, ScheduledMusicService::class.java).apply {
                        action = ScheduledMusicController.ACTION_STOP
                        putExtra(ScheduledMusicController.EXTRA_TOKEN, token)
                    })
                }.onFailure { error ->
                    Log.w("ScheduledMusicReceiver", "Music stop delivery deferred", error)
                }
            }
        }
    }
}
