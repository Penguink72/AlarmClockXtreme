package com.sysadmindoc.alarmclock.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.sysadmindoc.alarmclock.MainActivity
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.data.repository.MusicLibraryRepository
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import com.sysadmindoc.alarmclock.domain.ScheduledMusicController
import com.sysadmindoc.alarmclock.domain.ScheduledMusicPlan
import com.sysadmindoc.alarmclock.ui.ringtone.MediaAvailability
import com.sysadmindoc.alarmclock.ui.ringtone.MusicPlaylistItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Audio-only music center owner. Intentionally independent of AlarmService:
 * it never sends wake-up-alarm, dismiss, missed or snooze events.
 *
 * This service remains an experimental scheduled-player path until Android
 * screen-off device verification. OS may deny media FGS background launches.
 */
@AndroidEntryPoint
class ScheduledMusicService : Service() {
    @Inject lateinit var library: MusicLibraryRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var token: String? = null
    private var player: ExoPlayer? = null
    private var entries: List<MusicPlaylistItem> = emptyList()
    private var selectedUri: String? = null
    private var sessionGeneration = 0L
    private var completedTracks = 0
    private var failedTracks = 0
    private var firstAudioStartedAt = 0L
    private var deadlineJob: Job? = null
    private var alarmPriorityJob: Job? = null
    private var stopped = false

    companion object {
        private const val TAG = "ScheduledMusicService"
        private const val CHANNEL = "scheduled_music_player_v1"
        private const val NOTIFICATION_ID = 76302
        @Volatile var activeScheduleToken: String? = null
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL, getString(R.string.music_schedule_title),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestedToken = intent?.getStringExtra(ScheduledMusicController.EXTRA_TOKEN).orEmpty()
        when (intent?.action) {
            ScheduledMusicController.ACTION_STOP -> {
                if (token == requestedToken && requestedToken.isNotBlank()) {
                    stopSession("STOPPED_BY_SCHEDULE")
                } else if (token == null) {
                    // A cancellation can deliver STOP after the service was
                    // already destroyed. Do not leave an idle Service alive.
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            ScheduledMusicController.ACTION_START -> {
                val plan = ScheduledMusicController.read(this)
                if (plan == null || plan.token != requestedToken ||
                    requestedToken.isBlank() || AlarmService.activeAlarm.get() != null) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (token == requestedToken && !stopped) return START_NOT_STICKY
                closePlayer()
                deadlineJob?.cancel()
                alarmPriorityJob?.cancel()
                token = requestedToken
                activeScheduleToken = requestedToken
                stopped = false
                completedTracks = 0
                failedTracks = 0
                firstAudioStartedAt = 0L
                selectedUri = null
                entries = emptyList()
                sessionGeneration++

                try {
                    promoteForeground(getString(R.string.music_schedule_loading))
                } catch (error: Exception) {
                    Log.e(TAG, "Music foreground start denied", error)
                    ScheduledMusicController.mark(this, requestedToken, "FGS_DENIED")
                    stopSession("FGS_DENIED")
                    return START_NOT_STICKY
                }
                ScheduledMusicController.mark(this, requestedToken, "LOADING")
                val generation = sessionGeneration
                scope.launch {
                    loadAndPlay(plan, generation)
                }
                alarmPriorityJob = scope.launch {
                    while (isActive && token == requestedToken && !stopped) {
                        if (AlarmService.activeAlarm.get() != null) {
                            stopSession("PREEMPTED_BY_WAKE_ALARM")
                            break
                        }
                        delay(1000L)
                    }
                }
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    private suspend fun loadAndPlay(plan: ScheduledMusicPlan, generation: Long) {
        try {
            val all = withContext(Dispatchers.IO) {
                library.observeItems(plan.playlistId).first()
            }
            if (stopped || token != plan.token || sessionGeneration != generation) return
            entries = all.filter { it.availability == MediaAvailability.PLAYABLE &&
                it.poolMembershipState != "EXCLUDED" }
                .distinctBy { it.trackUri }
            if (entries.isEmpty()) {
                stopSession("NO_PLAYABLE_TRACKS")
                return
            }
            // PLAYING is published only by the first real audio callback.
            playNext(plan, generation)
        } catch (error: Exception) {
            Log.e(TAG, "Music catalog unavailable", error)
            stopSession("CATALOG_UNAVAILABLE")
        }
    }

    private fun playNext(plan: ScheduledMusicPlan, generation: Long) {
        if (stopped || token != plan.token || sessionGeneration != generation ||
            entries.isEmpty()) return
        if (AlarmService.activeAlarm.get() != null) {
            stopSession("PREEMPTED_BY_WAKE_ALARM")
            return
        }
        val others = entries.filterNot { it.trackUri == selectedUri }
        val candidate = (others.ifEmpty { entries }).random(Random.Default)
        selectedUri = candidate.trackUri
        closePlayer()
        val trackStarted = AtomicBoolean(false)
        val resolved = AtomicBoolean(false)
        val trackGeneration = ++sessionGeneration

        try {
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            exo.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            exo.repeatMode = Player.REPEAT_MODE_OFF
            exo.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && trackGeneration == sessionGeneration &&
                        token == plan.token && !stopped &&
                        trackStarted.compareAndSet(false, true)) {
                        failedTracks = 0
                        ScheduledMusicController.mark(this@ScheduledMusicService, plan.token, "PLAYING")
                        updateForeground(candidate.displayTitle)
                        armStopRule(plan)
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState != Player.STATE_ENDED ||
                        !resolved.compareAndSet(false, true) ||
                        trackGeneration != sessionGeneration || stopped) return
                    if (trackStarted.get()) {
                        completedTracks++
                        if (plan.stopRule.mode == AlarmMusicStopMode.AFTER_COMPLETED_TRACKS &&
                            completedTracks >= plan.stopRule.completedTracks) {
                            stopSession("COMPLETED_${completedTracks}_TRACKS")
                        } else {
                            playNext(plan, trackGeneration)
                        }
                    } else {
                        failCurrentTrack(plan, trackGeneration)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "Scheduled track playback failed", error)
                    if (!resolved.compareAndSet(false, true) ||
                        trackGeneration != sessionGeneration || stopped) return
                    failCurrentTrack(plan, trackGeneration)
                }
            })
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(candidate.trackUri)))
            exo.prepare()
            exo.playWhenReady = true
        } catch (error: Exception) {
            Log.e(TAG, "Could not prepare scheduled music", error)
            failCurrentTrack(plan, trackGeneration)
        }
    }

    private fun failCurrentTrack(plan: ScheduledMusicPlan, generation: Long) {
        if (token != plan.token || stopped || generation != sessionGeneration) return
        failedTracks++
        if (failedTracks >= 8) {
            stopSession("TOO_MANY_UNPLAYABLE_TRACKS")
        } else {
            playNext(plan, generation)
        }
    }

    private fun armStopRule(plan: ScheduledMusicPlan) {
        if (firstAudioStartedAt != 0L) return
        firstAudioStartedAt = System.currentTimeMillis()
        val deadlineAt = when (plan.stopRule.mode) {
            AlarmMusicStopMode.AFTER_ELAPSED_MINUTES ->
                firstAudioStartedAt + plan.stopRule.elapsedMinutes * 60_000L
            AlarmMusicStopMode.AT_LOCAL_TIME ->
                plan.stopRule.stopDeadlineAfter(firstAudioStartedAt)
            else -> null
        } ?: return

        ScheduledMusicController.armStop(this, plan.token, deadlineAt)
        deadlineJob = scope.launch {
            delay((deadlineAt - System.currentTimeMillis()).coerceAtLeast(0L))
            if (token == plan.token && !stopped) {
                stopSession("REACHED_STOP_TIME")
            }
        }
    }

    private fun closePlayer() {
        val exo = player
        player = null
        if (exo != null) runCatching { exo.release() }
    }

    private fun promoteForeground(title: String) {
        val contentIntent = PendingIntent.getActivity(
            this, 85312, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(getString(R.string.music_schedule_title))
            .setContentText(title)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateForeground(title: String) {
        runCatching {
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(getString(R.string.music_schedule_title))
                .setContentText(title)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build()
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun stopSession(reason: String) {
        if (stopped) return
        stopped = true
        sessionGeneration++
        closePlayer()
        deadlineJob?.cancel()
        deadlineJob = null
        alarmPriorityJob?.cancel()
        alarmPriorityJob = null
        token?.let { ScheduledMusicController.mark(this, it, reason) }
        token = null
        activeScheduleToken = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        stopped = true
        sessionGeneration++
        closePlayer()
        deadlineJob?.cancel()
        alarmPriorityJob?.cancel()
        scope.cancel()
        activeScheduleToken = null
        super.onDestroy()
    }
}
