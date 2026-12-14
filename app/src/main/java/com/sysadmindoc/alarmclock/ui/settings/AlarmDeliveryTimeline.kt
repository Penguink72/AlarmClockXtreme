package com.sysadmindoc.alarmclock.ui.settings

import com.sysadmindoc.alarmclock.data.local.entity.AlarmIncidentEvent

data class AlarmDeliveryTimeline(
    val alarmId: Long,
    val target: Long?,
    val received: Long?,
    val service: Long?,
    val playing: Long?,
    val replay: Long?,
    val powerDisconnected: Boolean
)

private val playbackSignals = setOf(
    "MEDIA3_MUSIC_ON_IS_PLAYING_TRUE", "MEDIA3_PLAYER_STARTED", "MEDIA3_INTERNET_RADIO_STARTED",
    "MEDIA_PLAYER_STARTED", "DEFAULT_FALLBACK_STARTED", "INTERNET_RADIO_STARTED"
)

/** The DAO returns newest first. Ignore track changes and asynchronous insert order. */
internal fun deliveryTimelines(events: List<AlarmIncidentEvent>): List<AlarmDeliveryTimeline> =
    events.groupBy { it.fireId }.values.mapNotNull { group ->
        val replay = group.firstOrNull {
            it.reasonCode == "MISSED_REPLAY_REQUESTED" || it.reasonCode.startsWith("MISSED_REPLAY_START_FAILED")
        }
        val received = group.lastOrNull { it.reasonCode == "ALARM_MANAGER_DELIVERED" }
        val service = group.lastOrNull { it.reasonCode == "START_COMMAND_RECEIVED" }
        val start = replay ?: received ?: service ?: return@mapNotNull null
        val playing = group.filter {
            it.type == AlarmIncidentEvent.TYPE_AUDIO && it.status == AlarmIncidentEvent.STATUS_SUCCEEDED &&
                it.reasonCode in playbackSignals
        }.minOfOrNull { it.eventAt }
        AlarmDeliveryTimeline(
            alarmId = start.alarmId,
            target = start.scheduledAt.takeIf { it > 0L },
            received = received?.eventAt,
            service = service?.eventAt,
            playing = playing,
            replay = replay?.eventAt,
            powerDisconnected = replay?.source == "MissedAlarmPowerDisconnectReceiver"
        )
    }.sortedByDescending { it.replay ?: it.received ?: it.service }.take(3)
