package com.sysadmindoc.alarmclock.ui.alarmedit

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.domain.SnoozeMusicResumeMode
import com.sysadmindoc.alarmclock.ui.components.AppSurfaceCard
import com.sysadmindoc.alarmclock.ui.components.bilingualStringResource
import com.sysadmindoc.alarmclock.ui.ringtone.AlarmMusicStopRuleDialog
import com.sysadmindoc.alarmclock.ui.ringtone.musicStopSummary

/** Overview uses the existing editor draft and existing source picker, never a second save. */
@Composable
internal fun AlarmOverviewMusicCard(
    state: AlarmEditUiState,
    music: AlarmMusicSettingsUiState,
    viewModel: AlarmEditViewModel,
    onRingtone: () -> Unit,
    onMusicSettings: () -> Unit,
    onMusicLibrary: () -> Unit
) {
    var showStop by remember { mutableStateOf(false) }
    AppSurfaceCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(bilingualStringResource(R.string.music_panel_alarm_title), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(bilingualStringResource(R.string.alarm_edit_random_music_library), Modifier.weight(1f))
            Switch(checked = state.randomMusicEnabled, onCheckedChange = viewModel::updateRandomMusicEnabled)
        }
        if (!state.randomMusicEnabled) {
            OverviewMusicValue(
                bilingualStringResource(R.string.alarm_edit_alarm_sound),
                bilingualStringResource(when (state.ringtoneUri) {
                    "" -> R.string.alarm_edit_default
                    "silent" -> R.string.alarm_edit_silent
                    else -> R.string.alarm_edit_custom
                }), onRingtone
            )
            Text(bilingualStringResource(R.string.music_panel_enable_hint), style = MaterialTheme.typography.bodySmall)
        } else {
            val source = music.playlists.firstOrNull { it.playlistId == music.draft.playlistId }?.name
                ?: if (music.draft.playlistId == null) bilingualStringResource(R.string.alarm_music_settings_playlist_smart_all)
                else bilingualStringResource(R.string.music_panel_source_unknown)
            OverviewMusicValue(bilingualStringResource(R.string.alarm_music_settings_playlist_label), source, onMusicSettings)
            OverviewMusicValue(
                bilingualStringResource(R.string.alarm_music_settings_strategy),
                bilingualStringResource(when (music.draft.playbackStrategy) {
                    AlarmMusicPlaybackStrategy.RANDOM_WITH_REPEATS -> R.string.alarm_music_settings_strategy_random
                    AlarmMusicPlaybackStrategy.SHUFFLE_WITHOUT_REPEATS -> R.string.alarm_music_settings_strategy_shuffle
                    AlarmMusicPlaybackStrategy.PLAYLIST_ORDER -> R.string.alarm_music_settings_strategy_order
                }), onMusicSettings
            )
            OverviewMusicValue(bilingualStringResource(R.string.alarm_music_stop_label), musicStopSummary(state.musicStopRule)) { showStop = true }
            OverviewMusicValue(
                bilingualStringResource(R.string.u4_snooze_mode_label),
                bilingualStringResource(if (music.draft.snoozeMusicMode == SnoozeMusicResumeMode.RESUME_INTERRUPTED)
                    R.string.u4_snooze_resume_position else R.string.u4_snooze_next_different),
                onMusicSettings
            )
        }
        TextButton(onClick = onMusicLibrary, modifier = Modifier.fillMaxWidth()) {
            Text(bilingualStringResource(R.string.music_panel_center))
        }
    }
    if (showStop && state.randomMusicEnabled) {
        AlarmMusicStopRuleDialog(
            initial = state.musicStopRule,
            startAtMillis = state.forecastDates.firstOrNull { !it.skippedByVacation }?.timeMillis ?: System.currentTimeMillis(),
            onDismiss = { showStop = false },
            onApply = { rule ->
                viewModel.updateMusicStopTrackCount(rule.completedTracks)
                viewModel.updateMusicStopAfterMinutes(rule.elapsedMinutes)
                viewModel.updateMusicStopClockTime(rule.stopHour, rule.stopMinute)
                viewModel.updateMusicStopMode(rule.mode)
            }
        )
    }
}

@Composable
private fun OverviewMusicValue(label: String, value: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(value) }
    }
}
