package com.sysadmindoc.alarmclock.ui.ringtone

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.domain.ScheduledMusicController
import com.sysadmindoc.alarmclock.ui.components.AppSurfaceCard
import com.sysadmindoc.alarmclock.ui.components.bilingualStringResource

@Composable
internal fun musicScheduleStatus(status: String): String = bilingualStringResource(when {
    status == "ARMED" -> R.string.music_panel_armed
    status == "ARMED_INEXACT" -> R.string.music_panel_inexact
    status == "LOADING" -> R.string.music_schedule_loading
    status == "PLAYING" -> R.string.music_panel_playing
    status == "PAUSED" -> R.string.music_panel_paused
    status == "MISSED_STOP_WINDOW" -> R.string.music_panel_missed_window
    status.startsWith("COMPLETED_") || status == "REACHED_STOP_TIME" || status == "STOPPED_BY_SCHEDULE" -> R.string.music_panel_finished
    status.contains("WAKE_ALARM") -> R.string.music_panel_alarm_priority
    status == "PREEMPTED_BY_MANUAL_AUDIO" -> R.string.music_panel_preempted
    else -> R.string.music_panel_failed
})

@Composable
internal fun ScheduledMusicHomeCard(
    repository: MusicPlaylistRepository,
    onEdit: () -> Unit,
    onPlayNow: () -> Unit,
    onMusicCenter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val plans = remember(context) { ScheduledMusicController.observe(context) }
    val plan by plans.collectAsStateWithLifecycle(initialValue = ScheduledMusicController.read(context))
    val progress by com.sysadmindoc.alarmclock.service.PlaybackProgressState.scheduled.collectAsStateWithLifecycle()
    val playlistsFlow = remember(repository) { repository.observePlaylists() }
    val playlists by playlistsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    Box(modifier) {
        AppSurfaceCard(contentPadding = PaddingValues(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(bilingualStringResource(R.string.music_schedule_title), style = MaterialTheme.typography.titleMedium)
                val current = plan
                if (current == null) {
                    Text(bilingualStringResource(R.string.music_schedule_no_schedule))
                } else {
                    Text(musicScheduleStatus(current.status), color = MaterialTheme.colorScheme.primary)
                    Text(bilingualStringResource(R.string.music_schedule_source))
                    Text(playlists.firstOrNull { it.playlistId == current.playlistId }?.name
                        ?: bilingualStringResource(R.string.music_panel_source_unknown))
                    Text(bilingualStringResource(R.string.music_schedule_start) + " · " + musicScheduleDate(current.startAtMillis))
                    Text(bilingualStringResource(R.string.music_schedule_stop) + " · " + musicStopSummary(current.stopRule))
                    val live = progress?.takeIf { it.token == current.token }
                    if (live != null) {
                        Text(live.title, style = MaterialTheme.typography.titleMedium)
                        PlaybackProgressFields(live)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(onClick = {
                                ScheduledMusicController.control(context, live.token, live.epoch,
                                    if (live.paused) ScheduledMusicController.ACTION_RESUME else ScheduledMusicController.ACTION_PAUSE)
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(bilingualStringResource(if (live.paused) R.string.music_panel_resume else R.string.music_panel_pause))
                            }
                            OutlinedButton(onClick = {
                                ScheduledMusicController.control(context, live.token, live.epoch, ScheduledMusicController.ACTION_NEXT)
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(bilingualStringResource(R.string.firing_next_music))
                            }
                        }
                        OutlinedButton(onClick = {
                            ScheduledMusicController.control(context, live.token, live.epoch, ScheduledMusicController.ACTION_EXCLUDE)
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(bilingualStringResource(R.string.music_exclude_now), color = MaterialTheme.colorScheme.error)
                        }
                        Button(onClick = { ScheduledMusicController.cancel(context) }, modifier = Modifier.fillMaxWidth()) {
                            Text(bilingualStringResource(R.string.music_panel_stop_now))
                        }
                    } else if (current.status == "ARMED" || current.status == "ARMED_INEXACT") {
                        current.stopRule.stopDeadlineAfter(current.startAtMillis)?.let { end ->
                            Text(bilingualStringResource(R.string.music_stop_next_deadline, musicScheduleDate(end)), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Button(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                    Text(bilingualStringResource(if (current == null) R.string.music_schedule_save else R.string.music_panel_edit))
                }
                if (progress?.token != current?.token || current == null) {
                    OutlinedButton(onClick = onPlayNow, modifier = Modifier.fillMaxWidth()) {
                        Text(bilingualStringResource(R.string.music_schedule_start_now))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onMusicCenter, modifier = Modifier.weight(1f)) {
                        Text(bilingualStringResource(R.string.music_panel_center))
                    }
                    if (current != null && progress?.token != current.token) {
                        TextButton(onClick = { ScheduledMusicController.cancel(context) }, modifier = Modifier.weight(1f)) {
                            Text(bilingualStringResource(R.string.music_schedule_cancel))
                        }
                    }
                }
            }
        }
    }
}
