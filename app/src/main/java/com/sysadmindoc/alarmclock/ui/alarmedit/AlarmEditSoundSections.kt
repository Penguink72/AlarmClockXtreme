package com.sysadmindoc.alarmclock.ui.alarmedit

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.alarmclock.BuildConfig
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.ui.components.bilingualStringResource
import com.sysadmindoc.alarmclock.data.model.Alarm
import com.sysadmindoc.alarmclock.data.model.ShiftPattern
import com.sysadmindoc.alarmclock.domain.LocationDismissPolicy
import com.sysadmindoc.alarmclock.domain.NextAlarmCalculator
import com.sysadmindoc.alarmclock.ui.components.AppFilterChip
import com.sysadmindoc.alarmclock.ui.components.AppSectionTitle
import com.sysadmindoc.alarmclock.ui.components.AppStatusChip
import com.sysadmindoc.alarmclock.ui.components.AppSurfaceCard
import com.sysadmindoc.alarmclock.ui.components.AppInputShape
import com.sysadmindoc.alarmclock.ui.components.appOutlinedTextFieldColors
import com.sysadmindoc.alarmclock.ui.components.appSwitchColors
import com.sysadmindoc.alarmclock.ui.ringtone.RingtonePickerSheet
import com.sysadmindoc.alarmclock.ui.theme.*
import com.sysadmindoc.alarmclock.util.LocationHelper
import com.sysadmindoc.alarmclock.util.PhotoMatcher
import com.sysadmindoc.alarmclock.worker.GuardianEscalationPolicy
import com.sysadmindoc.alarmclock.worker.GuardianReadiness
import com.sysadmindoc.alarmclock.worker.GuardianSmsPath
import java.time.DayOfWeek
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
internal fun LazyListScope.alarmEditSoundSections(
    editorPage: AlarmEditorPage,
    state: AlarmEditUiState,
    viewModel: AlarmEditViewModel,
    musicSettings: AlarmMusicSettingsUiState,
    onOpenRingtonePicker: () -> Unit,
    onEditAlarmTime: () -> Unit = {},
    onOpenMusicLibrary: () -> Unit = {},
    onOpenAlarmMusicSettings: () -> Unit = {},
    onManagePlaylists: () -> Unit = {},
    onPreviewCurrentSound: () -> Unit = {},
    onStopSoundPreview: () -> Unit = {},
    onRunSystemAlarmDeliveryTest: () -> Unit = {},
    onCancelSystemAlarmDeliveryTest: () -> Unit = {},
    onRunProductionAlarmTest: () -> Unit = {},
    onCancelProductionAlarmTest: () -> Unit = {},
    previewActive: Boolean = false,
    previewBusy: Boolean = false
) {
    // Sound settings
    SettingsSection(editorPage, AlarmEditorSection.SOUND) {
        val hapticOnlyActive = state.overrideSystemVolume && state.volume == 0 && state.vibrationEnabled

        SettingsRow(label = stringResource(R.string.alarm_edit_partner_mode)) {
            OutlinedButton(
                onClick = viewModel::applyDontWakePartnerProfile,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(bilingualStringResource(R.string.alarm_edit_apply))
            }
        }
        SettingsHint(
            stringResource(R.string.alarm_edit_partner_mode_hint),
            tone = HintTone.Neutral
        )
        if (hapticOnlyActive) {
            AppStatusChip(
                label = stringResource(R.string.alarm_edit_haptic_profile_active),
                icon = Icons.AutoMirrored.Filled.VolumeOff,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        SettingsRow(
            label = stringResource(R.string.alarm_edit_alarm_sound),
            trailing = {
                SettingsValueButton(
                    // Show the active source, not the dormant ringtone
                    // value retained while a music playlist is selected.
                    label = if (state.randomMusicEnabled) {
                        com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.music_library_title, "music_library_title")
                    } else when (state.ringtoneUri) {
                        "" -> stringResource(R.string.alarm_edit_default)
                        "silent" -> stringResource(R.string.alarm_edit_silent)
                        else -> stringResource(R.string.alarm_edit_custom)
                    },
                    onClick = onOpenRingtonePicker
                )
            }
        )

        SettingsRow(
            label = stringResource(R.string.alarm_edit_random_music_library),
            trailing = {
                Switch(
                    checked = state.randomMusicEnabled,
                    onCheckedChange = viewModel::updateRandomMusicEnabled,
                    colors = appSwitchColors()
                )
            }
        )
        SettingsHint(
            stringResource(R.string.alarm_edit_random_music_library_hint),
            tone = HintTone.Neutral
        )
        if (state.randomMusicEnabled) {
            SettingsRow(label = bilingualStringResource(R.string.music_start_clock_label)) {
                OutlinedButton(onClick = onEditAlarmTime) {
                    Text(String.format(Locale.getDefault(), "%02d:%02d", state.hour, state.minute))
                }
            }
            val stopRule = state.musicStopRule
            SettingsRow(label = bilingualStringResource(R.string.alarm_music_stop_label)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val modes = listOf(
                            AlarmMusicStopMode.UNTIL_DISMISSED to R.string.music_stop_mode_unlimited,
                            AlarmMusicStopMode.AFTER_COMPLETED_TRACKS to R.string.music_stop_mode_tracks,
                            AlarmMusicStopMode.AFTER_ELAPSED_MINUTES to R.string.music_stop_mode_minutes,
                            AlarmMusicStopMode.AT_LOCAL_TIME to R.string.music_stop_mode_clock
                        )
                        modes.forEach { (mode, caption) ->
                            FilterChip(
                                selected = stopRule.mode == mode,
                                onClick = { viewModel.updateMusicStopMode(mode) },
                                label = { Text(bilingualStringResource(caption)) }
                            )
                        }
                    }
                    when (stopRule.mode) {
                        AlarmMusicStopMode.UNTIL_DISMISSED -> Unit
                        AlarmMusicStopMode.AFTER_COMPLETED_TRACKS -> {
                            var countInput by remember(stopRule.completedTracks) {
                                mutableStateOf(stopRule.completedTracks.toString())
                            }
                            OutlinedTextField(
                                value = countInput,
                                onValueChange = { input ->
                                    countInput = input.filter { it.isDigit() }.take(3)
                                    countInput.toIntOrNull()?.let(viewModel::updateMusicStopTrackCount)
                                },
                                label = { Text(bilingualStringResource(R.string.music_stop_track_count_unit)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.width(200.dp),
                                isError = countInput.toIntOrNull()?.let { it in 1..999 } != true
                            )
                        }
                        AlarmMusicStopMode.AFTER_ELAPSED_MINUTES -> {
                            var minuteInput by remember(stopRule.elapsedMinutes) {
                                mutableStateOf(stopRule.elapsedMinutes.toString())
                            }
                            OutlinedTextField(
                                value = minuteInput,
                                onValueChange = { input ->
                                    minuteInput = input.filter { it.isDigit() }.take(4)
                                    minuteInput.toIntOrNull()?.let(viewModel::updateMusicStopAfterMinutes)
                                },
                                label = { Text(bilingualStringResource(R.string.music_stop_minutes_input_label)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.width(275.dp),
                                isError = minuteInput.toIntOrNull()?.let { it in 1..1440 } != true
                            )
                        }
                        AlarmMusicStopMode.AT_LOCAL_TIME -> {
                            val context = LocalContext.current
                            OutlinedButton(
                                onClick = {
                                    android.app.TimePickerDialog(
                                        context,
                                        { _, hour, minute ->
                                            viewModel.updateMusicStopClockTime(hour, minute)
                                        },
                                        stopRule.stopHour,
                                        stopRule.stopMinute,
                                        true
                                    ).show()
                                }
                            ) {
                                Text(
                                    stringResource(
                                        R.string.music_stop_clock_choose,
                                        stopRule.stopHour,
                                        stopRule.stopMinute
                                    )
                                )
                            }
                            val nextStart = state.forecastDates
                                .firstOrNull { !it.skippedByVacation }?.timeMillis
                                ?: System.currentTimeMillis()
                            stopRule.stopDeadlineAfter(nextStart)?.let { stopAt ->
                                val display = java.time.Instant.ofEpochMilli(stopAt)
                                    .atZone(java.time.ZoneId.systemDefault())
                                    .format(
                                        java.time.format.DateTimeFormatter.ofPattern(
                                            "yyyy-MM-dd HH:mm", Locale.getDefault()
                                        )
                                    )
                                Text(stringResource(R.string.music_stop_next_deadline, display))
                            }
                        }
                    }
                }
            }
            SettingsHint(
                bilingualStringResource(R.string.music_stop_rule_hint),
                tone = HintTone.Neutral
            )
            SettingsHint(
                bilingualStringResource(R.string.music_stop_start_at_alarm),
                tone = HintTone.Neutral
            )
        }
        SettingsRow(
            label = com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.music_library_title, "music_library_title"),
            trailing = {
                SettingsValueButton(
                    label = stringResource(R.string.music_library_button),
                    onClick = onOpenMusicLibrary
                )
            }
        )
        SettingsHint(
            stringResource(R.string.alarm_music_settings_repeat_lifecycle),
            tone = HintTone.Neutral
        )
        val selectedPlaylistName = musicSettings.playlists
            .firstOrNull { it.playlistId == musicSettings.draft.playlistId }?.name
            ?: com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.alarm_music_settings_playlist_smart_all, "alarm_music_settings_playlist_smart_all")
        SettingsRow(
            label = stringResource(R.string.alarm_music_settings_playlist_label),
            trailing = {
                SettingsValueButton(
                    label = selectedPlaylistName,
                    onClick = onOpenAlarmMusicSettings
                )
            }
        )
        val strategyName = stringResource(
            when (musicSettings.draft.playbackStrategy) {
                AlarmMusicPlaybackStrategy.RANDOM_WITH_REPEATS ->
                    R.string.alarm_music_settings_strategy_random
                AlarmMusicPlaybackStrategy.SHUFFLE_WITHOUT_REPEATS ->
                    R.string.alarm_music_settings_strategy_shuffle
                AlarmMusicPlaybackStrategy.PLAYLIST_ORDER ->
                    R.string.alarm_music_settings_strategy_order
            }
        )
        SettingsHint(
            stringResource(
                R.string.alarm_edit_music_source_summary,
                musicSettings.matchingPlayableTrackCount,
                strategyName
            ),
            tone = HintTone.Neutral
        )
        SettingsRow(label = bilingualStringResource(R.string.alarm_edit_manage_playlists)) {
            OutlinedButton(onClick = onManagePlaylists) {
                Text(bilingualStringResource(R.string.alarm_edit_manage_playlists))
            }
        }
        SettingsRow(label = bilingualStringResource(R.string.alarm_edit_preview_current_sound)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPreviewCurrentSound, enabled = !previewBusy) {
                    Text(bilingualStringResource(R.string.alarm_edit_preview_current_sound))
                }
                OutlinedButton(onClick = onStopSoundPreview, enabled = previewActive) {
                    Text(com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.replay_action_stop, "replay_action_stop"))
                }
            }
        }
        SettingsHint(
            stringResource(R.string.alarm_edit_preview_current_sound_description),
            tone = HintTone.Neutral
        )
        // The existing onboarding diagnostic uses a separate OS-scheduled
        // PendingIntent. It checks AlarmManager/notification/device delivery,
        // NOT the selected playlist or production AlarmService chain.
        SettingsRow(label = stringResource(R.string.alarm_edit_delivery_test_label)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRunSystemAlarmDeliveryTest) {
                    Text(bilingualStringResource(R.string.alarm_edit_delivery_test_run))
                }
                OutlinedButton(onClick = onCancelSystemAlarmDeliveryTest) {
                    Text(bilingualStringResource(R.string.alarm_edit_delivery_test_cancel))
                }
            }
        }
        SettingsHint(
            com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.alarm_edit_delivery_test_limitation, "alarm_edit_delivery_test_limitation"),
            tone = HintTone.Neutral
        )

        // Separate production-path diagnostic. The onboarding delivery-only
        // test above is retained and explicitly named for its narrower scope.
        SettingsRow(label = stringResource(R.string.b2_test_title)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRunProductionAlarmTest) {
                    Text(bilingualStringResource(R.string.b2_test_run))
                }
                OutlinedButton(onClick = onCancelProductionAlarmTest) {
                    Text(com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.b2_test_cancel, "b2_test_cancel"))
                }
            }
        }
        SettingsHint(com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.b2_test_saved_only, "b2_test_saved_only"), tone = HintTone.Neutral)

        SettingsRow(
            label = stringResource(R.string.alarm_edit_override_volume),
            trailing = {
                Switch(
                    checked = state.overrideSystemVolume,
                    onCheckedChange = viewModel::updateOverrideVolume,
                    colors = appSwitchColors()
                )
            }
        )

        if (state.overrideSystemVolume) {
            SettingsRow(label = stringResource(R.string.volume)) {
                Text(
                    if (state.volume == 0) {
                        stringResource(R.string.alarm_edit_muted)
                    } else {
                        stringResource(R.string.alarm_edit_percent, state.volume)
                    },
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = state.volume.toFloat(),
                onValueChange = { viewModel.updateVolume(it.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier.padding(horizontal = 16.dp),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary
                )
            )
        }

        // Gradual volume - interactive slider
        var showGradualMenu by remember { mutableStateOf(false) }
        SettingsRow(label = stringResource(R.string.alarm_edit_gradual_volume)) {
            Box {
                SettingsValueButton(
                    label = when (state.gradualVolumeSeconds) {
                        0 -> stringResource(R.string.alarm_edit_off)
                        else -> stringResource(
                            R.string.alarm_edit_minutes_seconds_short,
                            state.gradualVolumeSeconds / 60,
                            state.gradualVolumeSeconds % 60
                        )
                    },
                    onClick = { showGradualMenu = true }
                )
                DropdownMenu(
                    expanded = showGradualMenu,
                    onDismissRequest = { showGradualMenu = false }
                ) {
                    listOf(0, 15, 30, 60, 90, 120, 180, 300).forEach { secs ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when (secs) {
                                        0 -> stringResource(R.string.alarm_edit_off_full_volume)
                                        else -> stringResource(
                                            R.string.alarm_edit_minutes_seconds_short,
                                            secs / 60,
                                            secs % 60
                                        )
                                    }
                                )
                            },
                            onClick = {
                                viewModel.updateGradualVolume(secs)
                                showGradualMenu = false
                            }
                        )
                    }
                }
            }
        }
    }

    // Vibration
    SettingsSection(editorPage, AlarmEditorSection.VIBRATION) {
        SettingsRow(
            label = stringResource(R.string.vibration),
            trailing = {
                Switch(
                    checked = state.vibrationEnabled,
                    onCheckedChange = viewModel::updateVibration,
                    colors = appSwitchColors()
                )
            }
        )

        if (state.vibrationEnabled) {
            // Vibration pattern picker
            var showPatternMenu by remember { mutableStateOf(false) }
            val patterns = listOf(
                Triple("default", stringResource(R.string.alarm_edit_default), stringResource(R.string.alarm_edit_vibration_default)),
                Triple("gentle", stringResource(R.string.alarm_edit_gentle), stringResource(R.string.alarm_edit_vibration_gentle)),
                Triple("heartbeat", com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.alarm_edit_heartbeat, "alarm_edit_heartbeat"), stringResource(R.string.alarm_edit_vibration_heartbeat)),
                Triple("escalating", stringResource(R.string.alarm_edit_escalating), stringResource(R.string.alarm_edit_vibration_escalating)),
                Triple("sos", stringResource(R.string.alarm_edit_sos), stringResource(R.string.alarm_edit_vibration_sos))
            )
            SettingsRow(label = stringResource(R.string.alarm_edit_vibration_pattern)) {
                Box {
                    SettingsValueButton(
                        label = patterns.find { it.first == state.vibrationPattern }?.second
                            ?: stringResource(R.string.alarm_edit_default),
                        onClick = { showPatternMenu = true }
                    )
                    DropdownMenu(
                        expanded = showPatternMenu,
                        onDismissRequest = { showPatternMenu = false }
                    ) {
                        patterns.forEach { (key, _, label) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        label,
                                        color = if (key == state.vibrationPattern) MaterialTheme.colorScheme.primary else TextPrimary
                                    )
                                },
                                onClick = {
                                    viewModel.updateVibrationPattern(key)
                                    showPatternMenu = false
                                }
                            )
                        }
                    }
                }
            }

            if (state.vibrationPattern == "escalating") {
                var showIntensityMenu by remember { mutableStateOf(false) }
                val intensities = listOf(
                    1 to stringResource(R.string.alarm_edit_gentle),
                    2 to stringResource(R.string.alarm_edit_strong)
                )
                SettingsRow(label = stringResource(R.string.alarm_edit_ramp_strength)) {
                    Box {
                        SettingsValueButton(
                            label = intensities.firstOrNull {
                                it.first == state.vibrationIntensity
                            }?.second ?: stringResource(R.string.alarm_edit_strong),
                            onClick = { showIntensityMenu = true }
                        )
                        DropdownMenu(
                            expanded = showIntensityMenu,
                            onDismissRequest = { showIntensityMenu = false }
                        ) {
                            intensities.forEach { (intensity, label) ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            label,
                                            color = if (intensity == state.vibrationIntensity) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                TextPrimary
                                            }
                                        )
                                    },
                                    onClick = {
                                        viewModel.updateVibrationIntensity(intensity)
                                        showIntensityMenu = false
                                    }
                                )
                            }
                        }
                    }
                }
                SettingsHint(
                    stringResource(R.string.alarm_edit_haptic_envelope_hint),
                    tone = HintTone.Neutral
                )
            }

            // v1.12.0 (roadmap N7): vibration start-delay
            var showVibDelayMenu by remember { mutableStateOf(false) }
            SettingsRow(label = stringResource(R.string.alarm_edit_vibration_delay)) {
                Box {
                    SettingsValueButton(
                        label = when (state.vibrationDelaySeconds) {
                            0 -> stringResource(R.string.alarm_edit_immediately)
                            in 1..59 -> stringResource(R.string.alarm_edit_seconds_short, state.vibrationDelaySeconds)
                            else -> stringResource(
                                R.string.alarm_edit_minutes_seconds_short,
                                state.vibrationDelaySeconds / 60,
                                state.vibrationDelaySeconds % 60
                            )
                        },
                        onClick = { showVibDelayMenu = true }
                    )
                    DropdownMenu(
                        expanded = showVibDelayMenu,
                        onDismissRequest = { showVibDelayMenu = false }
                    ) {
                        listOf(0, 10, 30, 60, 120, 300, 600).forEach { secs ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when (secs) {
                                            0 -> com.sysadmindoc.alarmclock.ui.settings.Lp2PreviewText.text(R.string.alarm_edit_immediately_default, "alarm_edit_immediately_default")
                                            in 1..59 -> pluralStringResource(R.plurals.alarm_edit_seconds, secs, secs)
                                            else -> pluralStringResource(R.plurals.alarm_edit_minutes, secs / 60, secs / 60)
                                        },
                                        color = if (secs == state.vibrationDelaySeconds) MaterialTheme.colorScheme.primary else TextPrimary
                                    )
                                },
                                onClick = {
                                    viewModel.updateVibrationDelay(secs)
                                    showVibDelayMenu = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
