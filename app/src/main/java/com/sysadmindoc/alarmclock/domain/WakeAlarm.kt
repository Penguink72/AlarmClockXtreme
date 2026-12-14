package com.sysadmindoc.alarmclock.domain

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.sysadmindoc.alarmclock.MainActivity

/** Same clock semantics for wake-ups and diagnostics. Each caller owns its fire intent. */
internal fun AlarmManager.setAlarmClock(
    context: Context,
    triggerTime: Long,
    showRequestCode: Int,
    operation: PendingIntent
) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val show = PendingIntent.getActivity(
        context, showRequestCode, launch,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    setAlarmClock(AlarmManager.AlarmClockInfo(triggerTime, show), operation)
}
