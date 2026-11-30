package com.sysadmindoc.alarmclock.ui.ringtone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopRule
import com.sysadmindoc.alarmclock.ui.components.bilingualStringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun musicScheduleDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

@Composable
internal fun musicStopSummary(rule: AlarmMusicStopRule): String = when (rule.mode) {
    AlarmMusicStopMode.UNTIL_DISMISSED -> bilingualStringResource(R.string.music_schedule_stop_never)
    AlarmMusicStopMode.AFTER_COMPLETED_TRACKS -> stringResource(R.string.music_panel_tracks_summary, rule.completedTracks)
    AlarmMusicStopMode.AFTER_ELAPSED_MINUTES -> stringResource(R.string.music_panel_minutes_summary, rule.elapsedMinutes)
    AlarmMusicStopMode.AT_LOCAL_TIME -> stringResource(R.string.music_schedule_stop_choose, rule.stopHour, rule.stopMinute)
}

/** One stop-rule editor for alarm and independent music. Invalid drafts never commit. */
@Composable
internal fun MusicStopRuleFields(
    rule: AlarmMusicStopRule,
    onRuleChange: (AlarmMusicStopRule) -> Unit,
    onValidityChange: (Boolean) -> Unit,
    startAtMillis: Long? = null,
    alarm: Boolean = false
) {
    val context = LocalContext.current
    var count by rememberSaveable { mutableStateOf(rule.completedTracks.toString()) }
    var minutes by rememberSaveable { mutableStateOf(rule.elapsedMinutes.toString()) }
    fun valid(mode: AlarmMusicStopMode, countText: String, minuteText: String): Boolean = when (mode) {
        AlarmMusicStopMode.AFTER_COMPLETED_TRACKS -> countText.toIntOrNull()?.let { it in 1..999 } == true
        AlarmMusicStopMode.AFTER_ELAPSED_MINUTES -> minuteText.toIntOrNull()?.let { it in 1..1440 } == true
        else -> true
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val modes = listOf(
            AlarmMusicStopMode.UNTIL_DISMISSED to (if (alarm) R.string.music_stop_mode_unlimited else R.string.music_schedule_stop_never),
            AlarmMusicStopMode.AFTER_COMPLETED_TRACKS to R.string.music_schedule_stop_tracks,
            AlarmMusicStopMode.AFTER_ELAPSED_MINUTES to R.string.music_schedule_stop_minutes,
            AlarmMusicStopMode.AT_LOCAL_TIME to R.string.music_schedule_stop_clock
        )
        modes.forEach { (mode, label) ->
            val select = {
                onRuleChange(rule.copy(mode = mode))
                onValidityChange(valid(mode, count, minutes))
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = rule.mode == mode, role = Role.RadioButton, onClick = select),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = rule.mode == mode, onClick = null)
                Spacer(Modifier.width(8.dp))
                Text(bilingualStringResource(label))
            }
        }
        when (rule.mode) {
            AlarmMusicStopMode.UNTIL_DISMISSED -> Unit
            AlarmMusicStopMode.AFTER_COMPLETED_TRACKS -> OutlinedTextField(
                value = count,
                onValueChange = { raw ->
                    count = raw.filter { it in '0'..'9' }.take(3)
                    count.toIntOrNull()?.takeIf { it in 1..999 }?.let { onRuleChange(rule.copy(completedTracks = it)) }
                    onValidityChange(valid(rule.mode, count, minutes))
                },
                label = { Text(bilingualStringResource(R.string.music_schedule_track_count)) },
                isError = !valid(rule.mode, count, minutes),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            AlarmMusicStopMode.AFTER_ELAPSED_MINUTES -> OutlinedTextField(
                value = minutes,
                onValueChange = { raw ->
                    minutes = raw.filter { it in '0'..'9' }.take(4)
                    minutes.toIntOrNull()?.takeIf { it in 1..1440 }?.let { onRuleChange(rule.copy(elapsedMinutes = it)) }
                    onValidityChange(valid(rule.mode, count, minutes))
                },
                label = { Text(bilingualStringResource(R.string.music_schedule_duration)) },
                isError = !valid(rule.mode, count, minutes),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            AlarmMusicStopMode.AT_LOCAL_TIME -> {
                OutlinedButton(onClick = {
                    android.app.TimePickerDialog(context, { _, h, m ->
                        onRuleChange(rule.copy(stopHour = h, stopMinute = m))
                    }, rule.stopHour, rule.stopMinute, true).show()
                }) { Text(musicStopSummary(rule)) }
                startAtMillis?.let { start ->
                    rule.stopDeadlineAfter(start)?.let { end ->
                        Text(stringResource(R.string.music_stop_next_deadline, musicScheduleDate(end)))
                    }
                }
            }
        }
        Text(bilingualStringResource(R.string.music_stop_rule_hint), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun AlarmMusicStopRuleDialog(
    initial: AlarmMusicStopRule,
    startAtMillis: Long,
    onDismiss: () -> Unit,
    onApply: (AlarmMusicStopRule) -> Unit
) {
    var draft by remember { mutableStateOf(initial) }
    var valid by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(bilingualStringResource(R.string.alarm_music_stop_label)) },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                MusicStopRuleFields(draft, { draft = it }, { valid = it }, startAtMillis, alarm = true)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onApply(draft); onDismiss() }) {
            Text(bilingualStringResource(R.string.music_panel_apply))
        } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    )
}
