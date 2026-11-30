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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import kotlinx.coroutines.delay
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
    repository: MusicPlaylistRepository?,
    initialPlayNow: Boolean = false
) {
    val context = LocalContext.current
    val initial = remember { ScheduledMusicController.read(context) }
    val plans = remember(context) { ScheduledMusicController.observe(context) }
    val existing by plans.collectAsStateWithLifecycle(initialValue = initial)
    var playlists by remember { mutableStateOf<List<MusicPlaylist>>(emptyList()) }
    var selectedPlaylist by remember { mutableStateOf(initial?.playlistId ?: MusicPlaylistRepository.SMART_ALL_PLAYLIST_ID) }
    var startAtClock by remember { mutableStateOf(!initialPlayNow) }
    val defaultClock = remember { LocalTime.now().plusMinutes(1) }
    val initialStart = remember {
        initial?.takeIf { it.status in setOf("ARMED", "ARMED_INEXACT") &&
            it.startAtMillis > System.currentTimeMillis() }?.startAtMillis
            ?: ScheduledMusicController.nextLocalClock(defaultClock.hour, defaultClock.minute)
    }
    var selectedStartAt by remember { mutableStateOf(initialStart) }
    val chosenClock = Instant.ofEpochMilli(selectedStartAt).atZone(ZoneId.systemDefault()).toLocalTime()
    var currentMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    val expired = startAtClock && selectedStartAt <= currentMillis
    LaunchedEffect(Unit) {
        while (true) {
            currentMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }
    var rule by remember { mutableStateOf(initial?.stopRule ?: AlarmMusicStopRule()) }
    var valid by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(repository) {
        repository?.observePlaylists()?.collect { available ->
            playlists = available
            if (initial == null && available.isNotEmpty() && available.none { it.playlistId == selectedPlaylist }) {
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
                    if (playlists.none { it.playlistId == selectedPlaylist }) {
                        Text(bilingualStringResource(R.string.music_schedule_no_playlists))
                    }
                }
                Text(bilingualStringResource(R.string.music_schedule_start))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                            selectedStartAt = ScheduledMusicController.nextLocalClock(h, m)
                            currentMillis = System.currentTimeMillis()
                            failed = false
                        }, chosenClock.hour, chosenClock.minute, true).show()
                    }) {
                        Text(bilingualStringResource(R.string.music_schedule_start_choose, chosenClock.hour, chosenClock.minute))
                    }
                    Text(musicScheduleDate(selectedStartAt))
                    if (expired) Text(bilingualStringResource(R.string.music_panel_start_expired))
                }
                Text(bilingualStringResource(R.string.music_schedule_stop))
                MusicStopRuleFields(
                    rule, { rule = it }, { valid = it },
                    startAtMillis = if (startAtClock) selectedStartAt else currentMillis
                )
                if (existing != null) {
                    Text(bilingualStringResource(R.string.music_panel_replace_note))
                }
                existing?.let { schedule ->
                    val date = Instant.ofEpochMilli(schedule.startAtMillis)
                        .atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    Text(
                        stringResource(R.string.music_schedule_status, musicScheduleStatus(schedule.status) + " · " + date)
                    )
                    OutlinedButton(onClick = {
                        ScheduledMusicController.cancel(context)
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
                enabled = valid && !expired && playlists.any {
                    it.playlistId == selectedPlaylist && it.playableTrackCount > 0
                },
                onClick = {
                    val now = System.currentTimeMillis()
                    currentMillis = now
                    if (!startAtClock || selectedStartAt > now) {
                        val startAt = if (startAtClock) selectedStartAt else now
                        failed = !ScheduledMusicController.schedule(
                            context, selectedPlaylist, startAt, rule
                        )
                        if (!failed) onDismiss()
                    }
                }
            ) {
                Text(bilingualStringResource(if (startAtClock) R.string.music_schedule_save else R.string.music_schedule_start_now))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
