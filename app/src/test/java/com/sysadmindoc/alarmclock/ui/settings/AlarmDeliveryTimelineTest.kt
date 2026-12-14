package com.sysadmindoc.alarmclock.ui.settings

import com.sysadmindoc.alarmclock.data.local.entity.AlarmIncidentEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlarmDeliveryTimelineTest {
    private fun event(code: String, time: Long, fire: String = "alarm-2-1000") =
        AlarmIncidentEvent(
            alarmId = 2, scheduledAt = 1000, fireId = fire, eventAt = time,
            elapsedMs = time - 1000, type = AlarmIncidentEvent.TYPE_AUDIO,
            status = AlarmIncidentEvent.STATUS_SUCCEEDED, reasonCode = code, source = "AlarmService",
            sdkInt = 36, standbyBucket = "", exactAlarmAllowed = "", notificationPermissionGranted = "",
            fullScreenIntentAllowed = "", batteryOptimizationsIgnored = "", algorithmVersion = ""
        )

    @Test fun playlistUsesFirstConfirmedStartAndSeparatesUnlockReplay() {
        val replay = "alarm-2-5000"
        val rows = deliveryTimelines(listOf(
            event("MEDIA3_PLAYER_STARTED", 6100, replay),
            event("START_COMMAND_RECEIVED", 6090, replay),
            event("MISSED_REPLAY_REQUESTED", 6000, replay).copy(source = "MissedAlarmUnlockReceiver"),
            event("MEDIA3_MUSIC_ON_IS_PLAYING_TRUE", 4000),
            event("MEDIA3_MUSIC_ON_IS_PLAYING_TRUE", 1400),
            event("START_COMMAND_RECEIVED", 1250),
            event("ALARM_MANAGER_DELIVERED", 1100)
        ))
        assertEquals(2, rows.size)
        assertEquals(AlarmDeliveryTimeline(2, 1000, null, 6090, 6100, 6000, false), rows[0])
        assertEquals(AlarmDeliveryTimeline(2, 1000, 1100, 1250, 1400, null, false), rows[1])
    }

    @Test fun preparationAndFailedAudioDoNotProvePlayback() {
        val row = deliveryTimelines(listOf(
            event("MEDIA3_PLAYER_STARTED", 1400).copy(status = AlarmIncidentEvent.STATUS_FAILED),
            event("MEDIA3_PLAYER_PREPARING", 1300),
            event("START_COMMAND_RECEIVED", 1250)
        )).single()
        assertNull(row.playing)
        assertNull(row.received)
    }
}
