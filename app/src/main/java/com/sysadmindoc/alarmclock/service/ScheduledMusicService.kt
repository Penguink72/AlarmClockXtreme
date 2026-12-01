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
    @Inject lateinit var arbiter: ManualPlaybackArbiter
    private var ownerToken: Long? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var token: String? = null
    private var player: ExoPlayer? = null
    private var entries: List<MusicPlaylistItem> = emptyList()
    private var selectedUri: String? = null
    private var excludingEpoch: Long? = null
    private var sessionGeneration = 0L
    private var completedTracks = 0
    private var failedTracks = 0
    private var firstAudioStartedAt = 0L
    private var currentTitle: String? = null
    private var deadlineMillis: Long? = null
    private var pausedByUser = false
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
        arbiter.registerStopHandler(ManualAudioOwner.SCHEDULED_MUSIC) {
            val previous = ownerToken
            scope.launch {
                if (previous != null && ownerToken == previous &&
                    !arbiter.isCurrent(ManualAudioOwner.SCHEDULED_MUSIC, previous) && !stopped) {
                    stopSession("PREEMPTED_BY_MANUAL_AUDIO")
                }
            }
        }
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
            ScheduledMusicController.ACTION_PAUSE,
            ScheduledMusicController.ACTION_RESUME,
            ScheduledMusicController.ACTION_NEXT,
            ScheduledMusicController.ACTION_EXCLUDE -> {
                val plan = ScheduledMusicController.read(this)
                val exo = player
                if (plan != null && exo != null && token == requestedToken && plan.token == requestedToken &&
                    !stopped && currentTitle != null &&
                    intent?.getLongExtra(ScheduledMusicController.EXTRA_EPOCH, -1L) == sessionGeneration) {
                    when (intent?.action) {
                        ScheduledMusicController.ACTION_PAUSE -> {
                            pausedByUser = true
                            exo.pause()
                            ScheduledMusicController.mark(this, plan.token, "PAUSED")
                            publishProgress(plan)
                        }
                        ScheduledMusicController.ACTION_RESUME -> {
                            if (pausedByUser) {
                                pausedByUser = false
                                ScheduledMusicController.mark(this, plan.token, "LOADING")
                                exo.play()
                                publishProgress(plan)
                            }
                        }
                        ScheduledMusicController.ACTION_NEXT -> playNext(plan, sessionGeneration)
                        ScheduledMusicController.ACTION_EXCLUDE -> excludeCurrentTrack(plan, sessionGeneration)
                    }
                }
                return START_NOT_STICKY
            }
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
                if (plan == null || plan.token != requestedToken || requestedToken.isBlank()) {
                    // A stale start must not stop a newer live session.
                    if (token == null) stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (AlarmService.activeAlarm.get() != null) {
                    ScheduledMusicController.mark(this, requestedToken, "BLOCKED_BY_WAKE_ALARM")
                    if (token == null) stopSelf(startId) else stopSession("PREEMPTED_BY_WAKE_ALARM")
                    return START_NOT_STICKY
                }
                if (token == requestedToken && !stopped) return START_NOT_STICKY
                ownerToken = arbiter.claim(ManualAudioOwner.SCHEDULED_MUSIC)
                sessionGeneration++
                closePlayer()
                deadlineJob?.cancel()
                alarmPriorityJob?.cancel()
                token = requestedToken
                activeScheduleToken = requestedToken
                stopped = false
                completedTracks = 0
                failedTracks = 0
                firstAudioStartedAt = 0L
                currentTitle = null
                deadlineMillis = null
                pausedByUser = false
                PlaybackProgressState.scheduled(null)
                selectedUri = null
                excludingEpoch = null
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
                val clockDeadline = plan.clockDeadline()
                if (clockDeadline != null) {
                    if (clockDeadline <= System.currentTimeMillis()) {
                        stopSession("MISSED_STOP_WINDOW")
                        return START_NOT_STICKY
                    }
                    armDeadline(plan, clockDeadline)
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
                        if (deadlineMillis?.let { System.currentTimeMillis() >= it } == true) {
                            stopSession("REACHED_STOP_TIME")
                            break
                        }
                        publishProgress(plan)
                        delay(500L)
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
            if (token == plan.token && sessionGeneration == generation && !stopped) stopSession("CATALOG_UNAVAILABLE")
        }
    }

    private fun excludeCurrentTrack(plan: ScheduledMusicPlan, epoch: Long) {
        val uri = selectedUri ?: return
        if (excludingEpoch != null || token != plan.token || sessionGeneration != epoch || stopped) return
        excludingEpoch = epoch
        val removed = entries.filter { it.trackUri == uri }
        entries = entries.filterNot { it.trackUri == uri }
        scope.launch {
            try {
                library.setPoolMembership(listOf(uri), included = false)
            } catch (error: Exception) {
                if (token == plan.token && !stopped) entries = (entries + removed).distinctBy { it.trackUri }
                Log.w(TAG, "Could not exclude scheduled music", error)
                android.widget.Toast.makeText(this@ScheduledMusicService,
                    R.string.music_exclude_failed, android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            } finally {
                if (excludingEpoch == epoch) excludingEpoch = null
            }
            android.widget.Toast.makeText(this@ScheduledMusicService,
                R.string.music_exclude_done, android.widget.Toast.LENGTH_SHORT).show()
            // A natural transition during persistence must not skip its successor.
            if (!stopped && token == plan.token && sessionGeneration == epoch) {
                playNext(plan, epoch)
            }
        }
    }

    private fun playNext(plan: ScheduledMusicPlan, generation: Long) {
        if (stopped || token != plan.token || sessionGeneration != generation) return
        if (entries.isEmpty()) {
            stopSession("NO_PLAYABLE_TRACKS")
            return
        }
        if (AlarmService.activeAlarm.get() != null) {
            stopSession("PREEMPTED_BY_WAKE_ALARM")
            return
        }
        if (deadlineMillis?.let { System.currentTimeMillis() >= it } == true) {
            stopSession("REACHED_STOP_TIME")
            return
        }
        val others = entries.filterNot { it.trackUri == selectedUri }
        val candidate = (others.ifEmpty { entries }).random(Random.Default)
        selectedUri = candidate.trackUri
        val trackGeneration = ++sessionGeneration
        currentTitle = null
        pausedByUser = false
        PlaybackProgressState.scheduled(null)
        ScheduledMusicController.mark(this, plan.token, "LOADING")
        closePlayer()
        val trackStarted = AtomicBoolean(false)
        val resolved = AtomicBoolean(false)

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
                        token == plan.token && !stopped && !pausedByUser) {
                        if (deadlineMillis?.let { System.currentTimeMillis() >= it } == true) {
                            stopSession("REACHED_STOP_TIME")
                            return
                        }
                        val first = trackStarted.compareAndSet(false, true)
                        failedTracks = 0
                        currentTitle = candidate.displayTitle
                        ScheduledMusicController.mark(this@ScheduledMusicService, plan.token, "PLAYING")
                        if (first) {
                            updateForeground(candidate.displayTitle)
                            armStopRule(plan)
                            val startedAt = System.currentTimeMillis()
                            val title = candidate.displayTitle
                            val uri = candidate.trackUri
                            scope.launch(Dispatchers.IO) {
                                runCatching { library.recordStarted("music:${plan.token}", startedAt, title, uri) }
                                    .onFailure { Log.w(TAG, "Scheduled music history write failed", it) }
                            }
                        }
                        publishProgress(plan)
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
        if (plan.stopRule.mode == AlarmMusicStopMode.AFTER_ELAPSED_MINUTES) {
            armDeadline(plan, firstAudioStartedAt + plan.stopRule.elapsedMinutes * 60_000L)
        }
    }

    private fun armDeadline(plan: ScheduledMusicPlan, deadlineAt: Long) {
        deadlineJob?.cancel()
        deadlineMillis = deadlineAt
        ScheduledMusicController.armStop(this, plan.token, deadlineAt)
        deadlineJob = scope.launch {
            delay((deadlineAt - System.currentTimeMillis()).coerceAtLeast(0L))
            if (token == plan.token && !stopped) {
                stopSession("REACHED_STOP_TIME")
            }
        }
    }

    private fun publishProgress(plan: ScheduledMusicPlan) {
        if (token != plan.token || stopped) return
        val exo = player ?: return
        val title = currentTitle ?: return
        PlaybackProgressState.scheduled(
            PlaybackProgressInfo(
                plan.token, sessionGeneration, title,
                exo.currentPosition.takeIf { it >= 0L }, exo.duration.takeIf { it > 0L },
                completedTracks, plan.stopRule, deadlineMillis, paused = pausedByUser
            )
        )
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
        currentTitle = null
        PlaybackProgressState.scheduled(null)
        closePlayer()
        deadlineJob?.cancel()
        deadlineJob = null
        alarmPriorityJob?.cancel()
        alarmPriorityJob = null
        token?.let { ScheduledMusicController.mark(this, it, reason) }
        ownerToken?.let { arbiter.release(ManualAudioOwner.SCHEDULED_MUSIC, it) }
        ownerToken = null
        token = null
        activeScheduleToken = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        if (!stopped) token?.let { ScheduledMusicController.mark(this, it, "PLAYBACK_INTERRUPTED") }
        PlaybackProgressState.scheduled(null)
        stopped = true
        sessionGeneration++
        closePlayer()
        deadlineJob?.cancel()
        alarmPriorityJob?.cancel()
        ownerToken?.let { arbiter.release(ManualAudioOwner.SCHEDULED_MUSIC, it) }
        ownerToken = null
        arbiter.registerStopHandler(ManualAudioOwner.SCHEDULED_MUSIC) {}
        scope.cancel()
        activeScheduleToken = null
        super.onDestroy()
    }
}
