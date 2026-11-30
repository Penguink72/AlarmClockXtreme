package com.sysadmindoc.alarmclock.service

import com.sysadmindoc.alarmclock.domain.AlarmMusicStopRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Display-only snapshots. Each owner publishes independently; no UI owns a player. */
data class PlaybackProgressInfo(
    val token: String,
    val epoch: Long,
    val title: String,
    val positionMs: Long?,
    val durationMs: Long?,
    val completedTracks: Int,
    val stopRule: AlarmMusicStopRule,
    val deadlineMillis: Long?,
    val paused: Boolean = false,
    val alarmId: Long? = null
)

object PlaybackProgressState {
    private val _alarm = MutableStateFlow<PlaybackProgressInfo?>(null)
    val alarm = _alarm.asStateFlow()
    private val _scheduled = MutableStateFlow<PlaybackProgressInfo?>(null)
    val scheduled = _scheduled.asStateFlow()
    internal fun alarm(value: PlaybackProgressInfo?) { _alarm.value = value }
    internal fun scheduled(value: PlaybackProgressInfo?) { _scheduled.value = value }
}
