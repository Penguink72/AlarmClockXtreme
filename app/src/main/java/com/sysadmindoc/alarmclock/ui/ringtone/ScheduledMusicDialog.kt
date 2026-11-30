package com.sysadmindoc.alarmclock.ui.ringtone

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopRule
import com.sysadmindoc.alarmclock.domain.ScheduledMusicController
import com.sysadmindoc.alarmclock.domain.ScheduledMusicPlan
import com.sysadmindoc.alarmclock.ui.components.bilingualStringResource
import kotlinx.coroutines.flow.collect
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Music Center's actual timer switch; kept separate from the wake-up-alarm
 * editor and its challenge/dismiss/snooze state.
 */
@Composable
fun ScheduledMusicDialog(
    onDismiss: () -> Unit,
    repository: MusicPlaylistRepository?
) {
    val context = LocalContext.current
    var playlists by remember { mutableStateOf<List<MusicPlaylist>>(emptyList()) }
    var selectedPlaylist by remember { mutableStateOf(MusicPlaylistRepository.SMART_ALL_PLAYLIST_ID) }
    var startAtClock by remember { mutableStateOf(false) }
    val now = remember { LocalTime.now() }
    var startHour by remember { mutableStateOf(now.hour) }
    var startMinute by remember { mutableStateOf(now.minute) }
    var rule by remember { mutableStateOf(AlarmMusicStopRule()) }
    var existing by remember { mutableStateOf<ScheduledMusicPlan?>(ScheduledMusicController.read(context)) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(repository) {
        repository?.observePlaylists()?.collect { available ->
            playlists = available
            if (available.isNotEmpty() && available.none { it.playlistId == selectedPlaylist }) {
                selectedPlaylist = available.first().playlistId
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(bilingualStringResource(R.string.music_schedule_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 510.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(bilingualStringResource(R.string.music_schedule_note))
                Text(bilingualStringResource(R.string.music_schedule_source))
                if (playlists.isEmpty()) {
                    Text(bilingualStringResource(R.string.music_schedule_no_playlists))
                } else {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        playlists.forEach { playlist ->
                            FilterChip(
                                selected = selectedPlaylist == playlist.playlistId,
                                onClick = { selectedPlaylist = playlist.playlistId },
                                label = { Text(playlist.name) }
                            )
                        }
                    }
                }
                Text(bilingualStringResource(R.string.music_schedule_start))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !startAtClock,
                        onClick = { startAtClock = false },
                        label = { Text(bilingualStringResource(R.string.music_schedule_start_now)) }
                    )
                    FilterChip(
                        selected = startAtClock,
                        onClick = { startAtClock = true },
                        label = { Text(bilingualStringResource(R.string.music_schedule_start_clock)) }
                    )
                }
                if (startAtClock) {
                    OutlinedButton(onClick = {
                        android.app.TimePickerDialog(context, { _, h, m ->
                            startHour = h
                            startMinute = m
                        }, startHour, startMinute, true).show()
                    }) {
                        Text(stringResource(R.string.music_schedule_start_choose, startHour, startMinute))
                    }
                }
                Text(bilingualStringResource(R.string.music_schedule_stop))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for ((mode, name) in listOf(
                        AlarmMusicStopMode.UNTIL_DISMISSED to R.string.music_schedule_stop_never,
                        AlarmMusicStopMode.AFTER_COMPLETED_TRACKS to R.string.music_schedule_stop_tracks,
                        AlarmMusicStopMode.AFTER_ELAPSED_MINUTES to R.string.music_schedule_stop_minutes,
                        AlarmMusicStopMode.AT_LOCAL_TIME to R.string.music_schedule_stop_clock
                    )) {
                        FilterChip(
                            selected = rule.mode == mode,
                            onClick = { rule = rule.copy(mode = mode) },
                            label = { Text(bilingualStringResource(name)) }
                        )
                    }
                }
                when (rule.mode) {
                    AlarmMusicStopMode.UNTIL_DISMISSED -> Unit
                    AlarmMusicStopMode.AFTER_COMPLETED_TRACKS -> {
                        var text by remember(rule.completedTracks) {
                            mutableStateOf(rule.completedTracks.toString())
                        }
                        OutlinedTextField(
                            value = text,
                            onValueChange = { raw ->
                                text = raw.filter { it.isDigit() }.take(3)
                                text.toIntOrNull()?.takeIf { it in 1..999 }?.let {
                                    rule = rule.copy(completedTracks = it)
                                }
                            },
                            label = { Text(bilingualStringResource(R.string.music_schedule_track_count)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                    }
                    AlarmMusicStopMode.AFTER_ELAPSED_MINUTES -> {
                        var text by remember(rule.elapsedMinutes) {
                            mutableStateOf(rule.elapsedMinutes.toString())
                        }
                        OutlinedTextField(
                            value = text,
                            onValueChange = { raw ->
                                text = raw.filter { it.isDigit() }.take(4)
                                text.toIntOrNull()?.takeIf { it in 1..1440 }?.let {
                                    rule = rule.copy(elapsedMinutes = it)
                                }
                            },
                            label = { Text(bilingualStringResource(R.string.music_schedule_duration)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                    }
                    AlarmMusicStopMode.AT_LOCAL_TIME -> {
                        OutlinedButton(onClick = {
                            android.app.TimePickerDialog(context, { _, h, m ->
                                rule = rule.copy(stopHour = h, stopMinute = m)
                            }, rule.stopHour, rule.stopMinute, true).show()
                        }) {
                            Text(
                                stringResource(
                                    R.string.music_schedule_stop_choose,
                                    rule.stopHour, rule.stopMinute
                                )
                            )
                        }
                    }
                }
                existing?.let { schedule ->
                    val date = Instant.ofEpochMilli(schedule.startAtMillis)
                        .atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    Text(
                        stringResource(R.string.music_schedule_status, "${schedule.status} · $date")
                    )
                    OutlinedButton(onClick = {
                        ScheduledMusicController.cancel(context)
                        existing = null
                        failed = false
                    }) {
                        Text(bilingualStringResource(R.string.music_schedule_cancel))
                    }
                } ?: Text(bilingualStringResource(R.string.music_schedule_no_schedule))
                if (failed) Text(bilingualStringResource(R.string.music_schedule_save_failed))
            }
        },
        confirmButton = {
            TextButton(
                enabled = playlists.any {
                    it.playlistId == selectedPlaylist && it.playableTrackCount > 0
                },
                onClick = {
                    val startAt = if (startAtClock) {
                        ScheduledMusicController.nextLocalClock(startHour, startMinute)
                    } else System.currentTimeMillis()
                    failed = !ScheduledMusicController.schedule(
                        context, selectedPlaylist, startAt, rule
                    )
                    existing = ScheduledMusicController.read(context)
                }
            ) {
                Text(bilingualStringResource(R.string.music_schedule_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
