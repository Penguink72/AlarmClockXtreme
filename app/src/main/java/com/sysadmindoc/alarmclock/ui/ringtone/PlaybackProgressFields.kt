package com.sysadmindoc.alarmclock.ui.ringtone

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import com.sysadmindoc.alarmclock.service.PlaybackProgressInfo
import com.sysadmindoc.alarmclock.ui.components.bilingualStringResource
import java.util.Locale

private fun playbackTime(ms: Long): String = String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60)

@Composable
internal fun PlaybackProgressFields(info: PlaybackProgressInfo) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val position = info.positionMs
        val duration = info.durationMs
        if (position != null && duration != null && duration > 0L) {
            LinearProgressIndicator(
                progress = { (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Text(playbackTime(position) + " / " + playbackTime(duration), style = MaterialTheme.typography.bodySmall)
        } else if (position != null) {
            Text(playbackTime(position), style = MaterialTheme.typography.bodySmall)
        }
        when (info.stopRule.mode) {
            AlarmMusicStopMode.AFTER_COMPLETED_TRACKS -> Text(
                bilingualStringResource(R.string.music_panel_completed, info.completedTracks, info.stopRule.completedTracks)
            )
            AlarmMusicStopMode.AFTER_ELAPSED_MINUTES, AlarmMusicStopMode.AT_LOCAL_TIME ->
                info.deadlineMillis?.let { Text(bilingualStringResource(R.string.music_stop_next_deadline, musicScheduleDate(it))) }
            AlarmMusicStopMode.UNTIL_DISMISSED -> Unit
        }
    }
}
