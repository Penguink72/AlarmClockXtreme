package com.sysadmindoc.alarmclock.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.*
import android.speech.tts.TextToSpeech
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.OptIn as AndroidXOptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.sysadmindoc.alarmclock.data.readiness.ProductionTestAlarmScheduler
import com.sysadmindoc.alarmclock.data.readiness.ProductionTestSessionStore
import com.sysadmindoc.alarmclock.data.readiness.ProductionTestStage
import com.sysadmindoc.alarmclock.ui.onboarding.ProductionTestAlarmActivity
import com.sysadmindoc.alarmclock.data.local.entity.AlarmIncidentEvent
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.data.local.entity.AlarmEvent
import com.sysadmindoc.alarmclock.data.local.entity.MusicTrack
import com.sysadmindoc.alarmclock.data.local.entity.displayTitle
import com.sysadmindoc.alarmclock.data.model.Alarm
import com.sysadmindoc.alarmclock.data.remote.WeatherCodes
import com.sysadmindoc.alarmclock.data.repository.AlarmEventRepository
import com.sysadmindoc.alarmclock.data.repository.AlarmIncidentRepository
import com.sysadmindoc.alarmclock.data.repository.AlarmRepository
import com.sysadmindoc.alarmclock.data.repository.CalendarRepository
import com.sysadmindoc.alarmclock.data.repository.MusicLibraryRepository
import com.sysadmindoc.alarmclock.data.repository.WeatherRepository
import com.sysadmindoc.alarmclock.domain.AlarmSnoozeMusicModeStore
import com.sysadmindoc.alarmclock.domain.SnoozeMusicResumeMode
import com.sysadmindoc.alarmclock.domain.SnoozeMusicRestoreCheckpoint
import com.sysadmindoc.alarmclock.domain.SnoozeMusicRestoreStore
import com.sysadmindoc.alarmclock.domain.AlarmMusicSession
import com.sysadmindoc.alarmclock.domain.AlarmMusicSessionId
import com.sysadmindoc.alarmclock.domain.NextAlarmTrackDecision
import com.sysadmindoc.alarmclock.domain.OnCallDndOverride
import com.sysadmindoc.alarmclock.domain.AlarmScheduler
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopPrefs
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopRule
import com.sysadmindoc.alarmclock.domain.PlaybackTrackCandidate
import com.sysadmindoc.alarmclock.domain.SnoozeCapOutcome
import com.sysadmindoc.alarmclock.domain.SnoozeCapPolicy
import com.sysadmindoc.alarmclock.receiver.DismissReceiver
import com.sysadmindoc.alarmclock.receiver.SnoozeCountdownReceiver
import com.sysadmindoc.alarmclock.receiver.SnoozeReceiver
import com.sysadmindoc.alarmclock.ui.alarmfiring.MorningBriefingActivity
import com.sysadmindoc.alarmclock.util.AlarmTimeFormatter
import com.sysadmindoc.alarmclock.util.AlarmPublicText
import com.sysadmindoc.alarmclock.util.LocaleRuntimeTextBridge
import com.sysadmindoc.alarmclock.wear.WearNextAlarmBridge
import com.sysadmindoc.alarmclock.worker.WakeConfirmWorker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import java.util.Locale
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/**
 * Foreground service that handles alarm firing:
 * - Plays alarm sound with gradual volume increase
 * - Triggers vibration
 * - Shows full-screen notification + launches dismiss/snooze Activity
 * - Handles snooze and dismiss actions
 */
@AndroidEntryPoint
class AlarmService : Service() {

    @Inject lateinit var repository: AlarmRepository
    @Inject lateinit var alarmScheduler: AlarmScheduler
    @Inject lateinit var eventRepository: AlarmEventRepository
    @Inject lateinit var alarmIncidentRepository: AlarmIncidentRepository
    @Inject lateinit var preferencesManager: com.sysadmindoc.alarmclock.data.preferences.PreferencesManager
    @Inject lateinit var webhookService: WebhookService
    @Inject lateinit var wearNextAlarmBridge: WearNextAlarmBridge
    @Inject lateinit var dismissActionExecutor: DismissActionExecutor
    @Inject lateinit var weatherRepository: WeatherRepository
    @Inject lateinit var calendarRepository: CalendarRepository
    @Inject lateinit var musicLibraryRepository: MusicLibraryRepository

    /** Immutable result of one user-requested snooze occurrence. */
    data class SnoozeResponse(
        val alarmId: Long,
        val fireId: String,
        val accepted: Boolean,
        val scheduledForMs: Long = 0L,
        val reasonCode: String = ""
    )

    companion object {
        const val ACTION_START_ALARM = "com.sysadmindoc.alarmclock.START_ALARM"
        const val ACTION_PRODUCTION_TEST_SNOOZE = "com.sysadmindoc.alarmclock.B2_TEST_SNOOZE"
        const val ACTION_PRODUCTION_TEST_DISMISS = "com.sysadmindoc.alarmclock.B2_TEST_DISMISS"
        const val EXTRA_PRODUCTION_TEST_SESSION_ID = "b2_test_session_id"
        const val ACTION_SNOOZE = "com.sysadmindoc.alarmclock.SNOOZE"
        const val ACTION_NEXT_MUSIC = "com.sysadmindoc.alarmclock.NEXT_MUSIC"
        const val ACTION_EXCLUDE_MUSIC = "com.sysadmindoc.alarmclock.EXCLUDE_MUSIC"
        const val EXTRA_MUSIC_TRACK_EPOCH = "music_track_epoch"
        const val ACTION_DISMISS = "com.sysadmindoc.alarmclock.DISMISS"
        const val ACTION_SET_CHALLENGE_DUCKING =
            "com.sysadmindoc.alarmclock.SET_CHALLENGE_DUCKING"
        const val EXTRA_CUSTOM_SNOOZE_MINUTES = "custom_snooze_minutes"
        const val EXTRA_SNOOZE_UNTIL_MILLIS = "snooze_until_millis"
        const val EXTRA_CHALLENGE_RETRY_COUNT = "challenge_retry_count"
        const val EXTRA_CHALLENGE_SOLVE_TIME_MS = "challenge_solve_time_ms"
        const val EXTRA_WAKE_CONFIRM_REFIRE_COUNT = "wake_confirm_refire_count"
        const val EXTRA_CHALLENGE_DUCKING_ACTIVE = "challenge_ducking_active"
        const val EXTRA_CHALLENGE_DUCK_PERCENT = "challenge_duck_percent"
        private const val MIN_CUSTOM_SNOOZE_MINUTES = 1
        private const val MAX_CUSTOM_SNOOZE_MINUTES = 120

        const val CHANNEL_ALARM = "alarm_channel"
        const val CHANNEL_UPCOMING = "upcoming_alarm_channel"
        const val CHANNEL_MISSED = "missed_alarm_channel"
        // v1.12.1 (roadmap N8): dedicated channel for "your timer finished"
        // posts so the user can disable just timer pings without losing the
        // missed-alarm reliability path.
        const val CHANNEL_TIMER = "timer_finished_channel"
        const val NOTIFICATION_ID = 1001
        const val MISSED_NOTIFICATION_ID = 1003
        const val DEFAULT_AUTO_SILENCE_MINUTES = 10L
        // Grace period for a Media3 player to actually start before we assume it
        // stalled and fall back to the default tone.
        private const val PLAYBACK_START_TIMEOUT_MS = 8_000L
        internal const val MAX_MUSIC_TRACK_SKIPS = 5
        private const val TAG = "AlarmService"

        data class ActiveAlarmSnapshot(
            val alarmId: Long,
            val scheduledAt: Long,
            val fireId: String
        )

        /**
         * v1.5.1: Live-alarm state surfaced to [MissedAlarmUnlockReceiver] and
         * [MainActivity] so they can detect a firing alarm. AtomicReference
         * ensures readers always see a consistent triplet — the previous three
         * separate @Volatile fields could tear across concurrent reads.
         */
        @JvmField
        internal val activeAlarm = AtomicReference<ActiveAlarmSnapshot?>(null)

        internal val activeAlarmId: Long get() = activeAlarm.get()?.alarmId ?: -1L

        /** Process-local acknowledgement for the exact firing occurrence that
         * requested snooze. Service start dispatch is NOT snooze success.
         * The UI only closes when accepted=true for the matching fireId.
         */
        internal val lastSnoozeResponse = AtomicReference<SnoozeResponse?>(null)

        fun createNotificationChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)

            val alarmChannel = NotificationChannel(
                CHANNEL_ALARM,
                context.getString(R.string.alarm_notification_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_channel_alarm_desc)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            }

            nm.createNotificationChannel(alarmChannel)

            val upcomingChannel = NotificationChannel(
                CHANNEL_UPCOMING,
                context.getString(R.string.upcoming_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_channel_upcoming_desc)
            }
            nm.createNotificationChannel(upcomingChannel)

            val missedChannel = NotificationChannel(
                CHANNEL_MISSED,
                context.getString(R.string.missed_notification_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_channel_missed_desc)
            }

            // v1.12.1 (roadmap N8): timer-finished channel. IMPORTANCE_HIGH
            // so it heads-up and bypasses standard "minimised" treatment,
            // mirroring the missed-alarm class. Vibration is disabled at the
            // channel — the timer's own MediaPlayer + vibrator handle the
            // foreground experience; this notification is the
            // user-isn't-looking-at-the-app surface.
            val timerChannel = NotificationChannel(
                CHANNEL_TIMER,
                context.getString(R.string.notif_channel_timer_finished),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_channel_timer_finished_desc)
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(timerChannel)
            nm.createNotificationChannel(missedChannel)
        }
    }

    private var alarmPlayback: AlarmPlaybackPlayer? = null
    private var mediaSession: MediaSession? = null
    private var vibrator: Vibrator? = null
    private var volumeJob: Job? = null
    private var hapticOnlyJob: Job? = null
    // Fires the guaranteed default tone if the Media3 player never actually
    // starts (stuck buffering with no onPlayerError) so the alarm can't ring silently.
    private var playbackWatchdogJob: Job? = null
    @Volatile
    private var forceBuiltInSpeakerForFallback: Boolean = false
    @Volatile private var activeProductionTestSessionId: String? = null
    private var currentAlarmId: Long = -1
    private var currentFireId: String = ""
    private var currentScheduledAt: Long = 0L
    private var alarmFiredAt: Long = 0
    private var autoSilenceJob: Job? = null
    private var musicStopJob: Job? = null
    private var musicProgressJob: Job? = null
    private var musicStopDeadlineMillis: Long? = null
    private val musicCompletedTracks = java.util.concurrent.atomic.AtomicInteger(0)
    private val musicStopDeadlineArmed = AtomicBoolean(false)
    private var currentMusicStopRule: AlarmMusicStopRule = AlarmMusicStopRule()
    private var backupSoundJob: Job? = null
    @Volatile
    private var backupSoundOriginalAlarmVolume: Int? = null
    private var flashlightJob: Job? = null
    private var currentSnoozeCount: Int = 0
    private var currentWakeConfirmRefireCount: Int = 0
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private val snoozeRequestActive = AtomicBoolean(false)
    // v1.9.1: AtomicBoolean (was @Volatile Boolean). Multiple coroutines on
    // serviceScope's IO dispatcher can race the foreground stop path — e.g.
    // the auto-silence job firing at the same moment the user taps Dismiss.
    // The previous check-then-act on a volatile Boolean was non-atomic, so
    // both paths could pass the `if (isForeground)` guard and call
    // stopForeground() twice; some OEMs (Samsung One UI 6) treat the second
    // call as fatal. compareAndSet makes the transition single-fire.
    private val isForeground = AtomicBoolean(false)
    // v1.5.1: Guard against re-entering startAudio() from the internet-radio
    // error path — if both the radio and the default fallback fail, we could
    // otherwise leak orphaned playback instances.
    private val audioStarting = AtomicBoolean(false)
    private val musicSessionGeneration = AtomicLong(0L)
    // A manually skipped Media3 player may still dispatch an onEnded callback.
    // The per-track epoch prevents that old callback advancing a second time.
    private val musicTrackEpoch = AtomicLong(0L)
    private val manualNextInFlight = AtomicBoolean(false)
    private val activeMusicSession = AtomicReference<AlarmMusicSession?>(null)
    private data class ActiveMusicPlayback(
        val alarmId: Long,
        val fireId: String,
        val uri: String,
        val playlistId: String?,
        val playback: AlarmPlaybackPlayer
    )
    private val activeMusicPlayback = AtomicReference<ActiveMusicPlayback?>(null)
    private val failedMusicUris = Collections.synchronizedSet(mutableSetOf<String>())
    // Bounded skip: an unmounted SD card with thousands of pool tracks must not
    // keep the alarm silent while every URI is tried. After this many
    // consecutive tracks fail to actually start, fall back to the default tone.
    private val consecutiveMusicFailures = java.util.concurrent.atomic.AtomicInteger(0)

    // v1.11.2 (roadmap N2): Telephony-aware muting. When a call is OFFHOOK or
    // RINGING during alarm playback the player is muted (vibration and
    // the firing screen are intentionally kept so the user still has wake
    // cues that don't interrupt the call audio). On IDLE the player is
    // restored to full volume. We register on first startAudio() and
    // unregister in stopAlarmPlayback()/onDestroy() so the listener only
    // exists while the alarm is actually ringing — registering globally
    // would mean every passive call state change touched the player ref.
    @Volatile
    private var callMutedAudio: Boolean = false
    @Volatile
    private var challengeAudioDuckingActive: Boolean = false
    @Volatile
    private var challengeAudioDuckPercent: Int = 35
    @Volatile
    private var playbackRampGain: Float = 1f
    private var telephonyCallback: TelephonyCallback? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        OnCallDndOverride.restoreStale(this)
        createNotificationChannels(this)

        // v1.5.4: Safe cast + defensive try around acquire(); rare OEM builds
        // throw SecurityException from newWakeLock() when the process is in a
        // restricted state.
        //
        // v1.11.4 (roadmap N4) Play wake-lock policy audit:
        //   This wake lock is held by AlarmService — a `mediaPlayback`
        //   foreground service playing AudioAttributes.USAGE_ALARM content.
        //   Both the FGS type and the alarm-audio activity are documented
        //   exempt categories under the Play Store March-2026 wake-lock
        //   technical-quality treatment, so the 30-minute ceiling does not
        //   count against the 2 h / 24 h non-exempt budget. The wake lock
        //   is released in onDestroy() as soon as the alarm is dismissed,
        //   snoozed, or auto-silenced — in practice the held time is the
        //   few seconds between alarm-fire and user-dismiss.
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        try {
            wakeLock = pm?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "AlarmClockXtreme::AlarmWakeLock"
            )?.apply {
                acquire(30 * 60 * 1000L) // 30 minutes — covers max auto-silence; released in onDestroy()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wake lock acquisition failed", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PRODUCTION_TEST_SNOOZE, ACTION_PRODUCTION_TEST_DISMISS -> {
                handleProductionTestAction(intent)
                return START_NOT_STICKY
            }
            ACTION_START_ALARM -> {
                val diagnosticSession = intent.getStringExtra(EXTRA_PRODUCTION_TEST_SESSION_ID)
                if (!diagnosticSession.isNullOrBlank()) {
                    startProductionTest(intent, diagnosticSession)
                    return START_NOT_STICKY
                }
                if (activeProductionTestSessionId != null) {
                    // Real alarms always win: never report a test as an
                    // ordinary missed alarm or let its audio preempt a wakeup.
                    abortProductionTestForRealAlarm()
                }
                val alarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, -1)
                if (alarmId != -1L) {
                    val scheduledAt = intent.getLongExtra(AlarmScheduler.EXTRA_SCHEDULED_AT, 0L)
                    val fireId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID)
                        ?: AlarmIncidentEvent.fireIdFor(alarmId, scheduledAt)
                    // A different alarm still mid-ring is being preempted (two
                    // alarms in the same minute, or one firing inside another's
                    // auto-silence window). Finalize it first: record the missed
                    // outcome and re-arm its next occurrence — otherwise a
                    // repeating alarm is left with a stale past nextTriggerTime
                    // and no armed PendingIntent, silently losing every future
                    // occurrence until the next full reschedule pass.
                    val preemptedAlarmId = currentAlarmId
                    if (preemptedAlarmId != -1L && preemptedAlarmId != alarmId) {
                        val preemptedScheduledAt = currentScheduledAt
                        val preemptedFiredAt = alarmFiredAt
                        val preemptedSnoozeCount = currentSnoozeCount
                        val preemptedFireId = currentFireId
                        serviceScope.launch {
                            finalizePreemptedAlarm(
                                alarmId = preemptedAlarmId,
                                scheduledAt = preemptedScheduledAt,
                                firedAt = preemptedFiredAt,
                                snoozeCount = preemptedSnoozeCount,
                                fireId = preemptedFireId
                            )
                        }
                    }
                    // Cancel any prior auto-silence/fade jobs before starting new alarm
                    autoSilenceJob?.cancel()
                    volumeJob?.cancel()
                    stopAlarmPlayback()
                    currentAlarmId = alarmId
                    currentScheduledAt = scheduledAt
                    currentFireId = fireId
                    activeAlarm.set(ActiveAlarmSnapshot(alarmId, scheduledAt, fireId))
                    currentSnoozeCount = readPersistedSnoozeCount(alarmId)
                    currentWakeConfirmRefireCount = intent.getIntExtra(
                        EXTRA_WAKE_CONFIRM_REFIRE_COUNT, 0
                    )
                    alarmFiredAt = System.currentTimeMillis()
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_FOREGROUND_SERVICE,
                        status = AlarmIncidentEvent.STATUS_RECEIVED,
                        reasonCode = "START_COMMAND_RECEIVED",
                        source = "AlarmService"
                    )
                    // Paired with AlarmReceiver's DELIVERY_SCREEN_* incident.
                    // If the receiver ran on time but audio did not start until
                    // screen-off, these timestamps distinguish service delay
                    // from actual AlarmManager delivery delay.
                    val screenInteractive = (getSystemService(POWER_SERVICE)
                        as? PowerManager)?.isInteractive == true
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_SCHEDULE,
                        status = AlarmIncidentEvent.STATUS_RECEIVED,
                        reasonCode = if (screenInteractive) "SERVICE_START_SCREEN_ON"
                        else "SERVICE_START_SCREEN_OFF",
                        source = "AlarmService"
                    )
                    activateAlarmMediaSession("START_COMMAND")
                    // v1.5.4: Android 14+ requires startForeground() within ~5 s of
                    // startForegroundService() or the app crashes with
                    // ForegroundServiceDidNotStartInTimeException. Previously the
                    // call happened inside the IO-dispatched coroutine below, which
                    // on a busy device (cold start from Doze, heavy IO contention)
                    // could miss the window. Promote startForeground() out of the
                    // coroutine using a placeholder; startAlarm() later replaces
                    // the notification via nm.notify() with the labelled version.
                    startForegroundWithPlaceholder()
                    serviceScope.launch { startAlarm(alarmId) }
                }
            }
            ACTION_NEXT_MUSIC -> {
                // Music changes may not dismiss, snooze, reschedule or mutate
                // wake challenges. Require this exact active firing occurrence.
                if (activeProductionTestSessionId != null) return START_NOT_STICKY
                val requestedAlarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, -1L)
                val requestedFireId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID).orEmpty()
                val snapshot = activeAlarm.get()
                if (snapshot != null && requestedAlarmId == snapshot.alarmId &&
                    requestedFireId.isNotBlank() && requestedFireId == snapshot.fireId &&
                    manualNextInFlight.compareAndSet(false, true)) {
                    serviceScope.launch {
                        try {
                            skipCurrentMusicTrack(requestedAlarmId, requestedFireId)
                        } finally {
                            manualNextInFlight.set(false)
                        }
                    }
                }
            }
            ACTION_EXCLUDE_MUSIC -> {
                if (activeProductionTestSessionId != null) return START_NOT_STICKY
                val alarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, -1L)
                val fireId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID).orEmpty()
                val epoch = intent.getLongExtra(EXTRA_MUSIC_TRACK_EPOCH, -1L)
                val progress = PlaybackProgressState.alarm.value
                val active = activeMusicPlayback.get()
                val session = activeMusicSession.get()
                if (progress != null && active != null && session != null &&
                    progress.alarmId == alarmId && progress.token == fireId && progress.epoch == epoch &&
                    active.alarmId == alarmId && active.fireId == fireId && musicTrackEpoch.get() == epoch &&
                    alarmPlayback === active.playback && manualNextInFlight.compareAndSet(false, true)) {
                    serviceScope.launch {
                        try {
                            val added = session.excludeUri(active.uri)
                            try {
                                musicLibraryRepository.setPoolMembership(listOf(active.uri), included = false)
                            } catch (error: Exception) {
                                if (added) session.restoreExcludedUri(active.uri)
                                Log.w(TAG, "Could not exclude active alarm music", error)
                                withContext(Dispatchers.Main.immediate) {
                                    android.widget.Toast.makeText(this@AlarmService,
                                        R.string.music_exclude_failed, android.widget.Toast.LENGTH_SHORT).show()
                                }
                                return@launch
                            }
                            withContext(Dispatchers.Main.immediate) {
                                android.widget.Toast.makeText(this@AlarmService,
                                    R.string.music_exclude_done, android.widget.Toast.LENGTH_SHORT).show()
                            }
                            // Never skip a different track after the database write suspends.
                            if (activeMusicSession.get() === session)
                                skipCurrentMusicTrack(alarmId, fireId, expectedEpoch = epoch)
                        } finally {
                            manualNextInFlight.set(false)
                        }
                    }
                }
            }
            ACTION_SNOOZE -> {
                // A B2 test intentionally borrows the source alarm ID only
                // for playback. Never let a normal notification/button action
                // schedule a real snooze for that borrowed identity.
                if (activeProductionTestSessionId != null) return START_NOT_STICKY
                val alarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, currentAlarmId)
                val scheduledAt = intent.getLongExtra(AlarmScheduler.EXTRA_SCHEDULED_AT, currentScheduledAt)
                val fireId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID)
                    ?: currentFireId.ifBlank { AlarmIncidentEvent.fireIdFor(alarmId, scheduledAt) }
                val customMinutes = intent.getIntExtra(EXTRA_CUSTOM_SNOOZE_MINUTES, -1)
                    .takeIf { it > 0 }
                    ?.coerceIn(MIN_CUSTOM_SNOOZE_MINUTES, MAX_CUSTOM_SNOOZE_MINUTES)
                val snoozeAtMillis = intent.getLongExtra(EXTRA_SNOOZE_UNTIL_MILLIS, -1L)
                    .takeIf { it > System.currentTimeMillis() }
                // Stale/duplicate button or notification actions must not
                // extend an already-armed snooze for the same fireId.
                val completed = lastSnoozeResponse.get()
                if (completed?.alarmId == alarmId && completed.fireId == fireId &&
                    completed.accepted
                ) {
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_USER_ACTION,
                        status = AlarmIncidentEvent.STATUS_SKIPPED,
                        reasonCode = "DUPLICATE_SNOOZE_ALREADY_ARMED",
                        source = "AlarmService", alarmId = alarmId
                    )
                    return START_NOT_STICKY
                }
                if (!snoozeRequestActive.compareAndSet(false, true)) {
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_USER_ACTION,
                        status = AlarmIncidentEvent.STATUS_SKIPPED,
                        reasonCode = "DUPLICATE_SNOOZE_IN_PROGRESS",
                        source = "AlarmService", alarmId = alarmId
                    )
                    return START_NOT_STICKY
                }
                // A notification snooze may cold-start AlarmService after the
                // ringing process was reclaimed. startForegroundService() MUST
                // be acknowledged synchronously, not after the IO-dispatched
                // scheduler completes; otherwise Android 14+ can kill the
                // process before the next snooze PendingIntent is registered.
                val restoredFromColdStart = currentAlarmId == -1L && alarmId > 0L
                if (restoredFromColdStart) {
                    currentAlarmId = alarmId
                    currentScheduledAt = scheduledAt
                    currentFireId = fireId
                    currentSnoozeCount = readPersistedSnoozeCount(alarmId)
                    startForegroundWithPlaceholder()
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_FOREGROUND_SERVICE,
                        status = AlarmIncidentEvent.STATUS_RECEIVED,
                        reasonCode = "COLD_SNOOZE_COMMAND_RECEIVED",
                        source = "AlarmService",
                        alarmId = alarmId
                    )
                }
                serviceScope.launch {
                    try {
                        snoozeAlarm(alarmId, fireId, customMinutes, snoozeAtMillis)
                    } catch (error: Exception) {
                        android.util.Log.e(TAG, "Snooze failed without confirmation", error)
                        lastSnoozeResponse.set(
                            SnoozeResponse(
                                alarmId, fireId, accepted = false,
                                reasonCode = "SNOOZE_UNEXPECTED_${error.javaClass.simpleName}"
                            )
                        )
                        recordIncidentAsync(
                            type = AlarmIncidentEvent.TYPE_USER_ACTION,
                            status = AlarmIncidentEvent.STATUS_FAILED,
                            reasonCode = "SNOOZE_UNEXPECTED_${error.javaClass.simpleName}",
                            source = "AlarmService",
                            alarmId = alarmId
                        )
                    } finally {
                        snoozeRequestActive.set(false)
                        // If the restored cold service rejected snooze, there
                        // is no ringing activity to keep a placeholder FGS alive.
                        // A new alarm might have preempted the action while we
                        // suspended on Room; never tear that new alarm down.
                        val reply = lastSnoozeResponse.get()
                        if (shouldStopRejectedColdSnooze(
                                restoredFromColdStart,
                                alarmId,
                                fireId,
                                currentAlarmId,
                                currentFireId,
                                reply?.let {
                                    it.alarmId == alarmId && it.fireId == fireId && it.accepted
                                } == true
                            )
                        ) {
                            recordIncidentAsync(
                                type = AlarmIncidentEvent.TYPE_FOREGROUND_SERVICE,
                                status = AlarmIncidentEvent.STATUS_FAILED,
                                reasonCode = "COLD_SNOOZE_REJECTED_SERVICE_STOPPED",
                                source = "AlarmService",
                                alarmId = alarmId
                            )
                            currentAlarmId = -1L
                            currentFireId = ""
                            activeAlarm.updateAndGet { snapshot ->
                                if (snapshot?.alarmId == alarmId && snapshot.fireId == fireId) null
                                else snapshot
                            }
                            if (isForeground.compareAndSet(true, false)) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                            }
                            stopSelf()
                        }
                    }
                }
            }
            ACTION_SET_CHALLENGE_DUCKING -> {
                val alarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, -1L)
                if (alarmId == currentAlarmId && alarmId > 0L) {
                    challengeAudioDuckingActive = intent.getBooleanExtra(
                        EXTRA_CHALLENGE_DUCKING_ACTIVE,
                        false
                    )
                    challengeAudioDuckPercent = intent.getIntExtra(
                        EXTRA_CHALLENGE_DUCK_PERCENT,
                        35
                    ).coerceIn(10, 80)
                    applyPlaybackGain()
                }
            }
            ACTION_DISMISS -> {
                // Only ACTION_PRODUCTION_TEST_DISMISS may terminate a test;
                // normal dismiss side effects would mutate the source row.
                if (activeProductionTestSessionId != null) return START_NOT_STICKY
                val alarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, currentAlarmId)
                val scheduledAt = intent.getLongExtra(AlarmScheduler.EXTRA_SCHEDULED_AT, currentScheduledAt)
                val fireId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID)
                    ?: currentFireId.ifBlank { AlarmIncidentEvent.fireIdFor(alarmId, scheduledAt) }
                val challengeRetryCount = intent
                    .getIntExtra(EXTRA_CHALLENGE_RETRY_COUNT, 0)
                    .coerceAtLeast(0)
                val challengeSolveTimeMs = intent
                    .getLongExtra(EXTRA_CHALLENGE_SOLVE_TIME_MS, 0L)
                    .coerceAtLeast(0L)
                // v1.5.1: Same service-restart protection as ACTION_SNOOZE.
                if (currentAlarmId == -1L && alarmId > 0L) {
                    currentAlarmId = alarmId
                    currentScheduledAt = scheduledAt
                    currentFireId = fireId
                    currentSnoozeCount = readPersistedSnoozeCount(alarmId)
                }
                serviceScope.launch {
                    dismissAlarm(
                        alarmId = alarmId,
                        challengeRetryCount = challengeRetryCount,
                        challengeSolveTimeMs = challengeSolveTimeMs
                    )
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * B2 diagnostic runs the same AlarmService music pipeline as a real alarm,
     * but has no real AlarmEvent, AlarmRuntimeState, nextTriggerTime, Guardian,
     * webhook or playback history effects. A real alarm preempts it immediately.
     */
    private fun startProductionTest(intent: Intent, sessionId: String) {
        val now = System.currentTimeMillis()
        val proof = ProductionTestSessionStore.read(this, now)
        if (proof == null) {
            rejectUnmatchedProductionTestStart()
            return
        }
        val session = proof.session
        val alarmId = intent.getLongExtra(AlarmScheduler.EXTRA_ALARM_ID, -1L)
        val fireId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID).orEmpty()
        val scheduledAt = intent.getLongExtra(AlarmScheduler.EXTRA_SCHEDULED_AT, 0L)
        val expected = if (session.nextOccurrence == 0) {
            ProductionTestStage.RECEIVER_DELIVERED
        } else {
            ProductionTestStage.SNOOZE_DELIVERED
        }
        if (proof.stage != expected ||
            !session.matchesDelivery(alarmId, sessionId, fireId, scheduledAt, now)) {
            rejectUnmatchedProductionTestStart()
            return
        }
        if (currentAlarmId != -1L || activeProductionTestSessionId != null) {
            ProductionTestSessionStore.advance(
                this, sessionId, fireId, ProductionTestStage.FAILED, now
            )
            return
        }

        activeProductionTestSessionId = sessionId
        currentAlarmId = alarmId
        currentFireId = fireId
        currentScheduledAt = scheduledAt
        startForegroundWithPlaceholder()
        serviceScope.launch {
            try {
                val source = repository.getById(alarmId)?.sanitized()
                    ?: error("B2 source alarm no longer exists")
                if (activeProductionTestSessionId != sessionId || currentFireId != fireId) {
                    return@launch
                }
                if (session.nextOccurrence == 0 && !ProductionTestSessionStore.advance(
                        this@AlarmService, sessionId, fireId,
                        ProductionTestStage.SERVICE_ACKNOWLEDGED, System.currentTimeMillis()
                    )) error("B2 service acknowledgement failed")
                val diagnosticAlarm = source.copy(
                    randomMusicEnabled = true,
                    gradualVolumeSeconds = 0,
                    overrideSystemVolume = false,
                    vibrationEnabled = false,
                    backupSoundEnabled = false,
                    guardianEnabled = false,
                    // A source alarm may auto-dismiss at ringtone end. Its
                    // fallback player must never invoke real dismissAlarm()
                    // or mutate the source alarm from a B2 diagnostic.
                    dismissAtRingtoneEnd = false
                )
                val activityIntent = Intent(
                    this@AlarmService, ProductionTestAlarmActivity::class.java
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(ProductionTestAlarmScheduler.EXTRA_SESSION_ID, sessionId)
                }
                val activityPi = PendingIntent.getActivity(
                    this@AlarmService, 20261, activityIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notification = NotificationCompat.Builder(
                    this@AlarmService, CHANNEL_ALARM
                )
                    .setSmallIcon(R.drawable.ic_alarm)
                    .setContentTitle(LocaleRuntimeTextBridge.text(this@AlarmService, R.string.b2_test_title))
                    .setContentText(LocaleRuntimeTextBridge.text(this@AlarmService, R.string.b2_test_description))
                    .setContentIntent(activityPi)
                    .setFullScreenIntent(activityPi, true)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setOngoing(true)
                    .build()
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, notification)
                runCatching { startActivity(activityIntent) }
                startAudio(diagnosticAlarm)
            } catch (e: Exception) {
                Log.e(TAG, "B2 diagnostic startup failed", e)
                ProductionTestSessionStore.advance(
                    this@AlarmService, sessionId, fireId,
                    ProductionTestStage.FAILED, System.currentTimeMillis()
                )
                if (activeProductionTestSessionId == sessionId && currentFireId == fireId) {
                    stopProductionTestPlayback()
                }
            }
        }
    }

    private fun rejectUnmatchedProductionTestStart() {
        // The receiver may have handed off a test before its cancellation
        // committed. Android still requires a foreground-service response.
        // Never touch an unrelated live alarm while rejecting an old test.
        if (currentAlarmId != -1L) return
        startForegroundWithPlaceholder()
        if (isForeground.compareAndSet(true, false)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun onProductionTestTrackStarted(fireId: String, sessionId: String) {
        val now = System.currentTimeMillis()
        val proof = ProductionTestSessionStore.read(this, now) ?: return
        val stage = if (proof.session.nextOccurrence == 0) {
            ProductionTestStage.AUDIO_STARTED
        } else {
            ProductionTestStage.AUDIO_RESTARTED
        }
        ProductionTestSessionStore.advance(this, sessionId, fireId, stage, now)
    }

    private fun handleProductionTestAction(intent: Intent) {
        val sessionId = intent.getStringExtra(EXTRA_PRODUCTION_TEST_SESSION_ID).orEmpty()
        val fireId = intent.getStringExtra(
            ProductionTestAlarmScheduler.EXTRA_TEST_FIRE_ID
        ).orEmpty()
        if (activeProductionTestSessionId != sessionId || currentFireId != fireId ||
            sessionId.isBlank()) {
            // A late editor cancellation may start an otherwise idle Service.
            // Do not leave a background Service alive, and never stop a real
            // alarm or another live diagnostic in this stale-action branch.
            if (currentAlarmId == -1L && activeProductionTestSessionId == null) {
                stopSelf()
            }
            return
        }
        serviceScope.launch {
            val now = System.currentTimeMillis()
            val proof = ProductionTestSessionStore.read(this@AlarmService, now)
                ?: return@launch
            if (!proof.session.canAccept(sessionId, fireId, now)) return@launch
            if (intent.action == ACTION_PRODUCTION_TEST_SNOOZE) {
                if (ProductionTestAlarmScheduler.scheduleSnooze(
                        this@AlarmService, proof.session
                    )) {
                    stopProductionTestPlayback()
                }
            } else if (intent.action == ACTION_PRODUCTION_TEST_DISMISS) {
                ProductionTestSessionStore.advance(
                    this@AlarmService, sessionId, fireId,
                    ProductionTestStage.DISMISSED, now
                )
                ProductionTestAlarmScheduler.cancel(this@AlarmService)
                stopProductionTestPlayback()
            }
        }
    }

    private fun stopProductionTestPlayback() {
        stopAlarmPlayback()
        activeProductionTestSessionId = null
        currentAlarmId = -1L
        currentFireId = ""
        currentScheduledAt = 0L
        if (isForeground.compareAndSet(true, false)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun abortProductionTestForRealAlarm() {
        val sessionId = activeProductionTestSessionId ?: return
        val fireId = currentFireId
        ProductionTestSessionStore.advance(
            this, sessionId, fireId,
            ProductionTestStage.CANCELLED, System.currentTimeMillis()
        )
        ProductionTestAlarmScheduler.cancel(this)
        stopAlarmPlayback()
        activeProductionTestSessionId = null
        currentAlarmId = -1L
        currentFireId = ""
        currentScheduledAt = 0L
        if (isForeground.compareAndSet(true, false)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private suspend fun startAlarm(alarmId: Long) {
        SnoozeCountdownReceiver.cancel(this)
        // v1.5.1: Sanitise before any downstream logic touches the row. This
        // catches corrupt challengeType / vibrationPattern / specificDate /
        // ringtonePool entries so a bad backup restore or buggy older-version
        // write can't crash the firing path.
        val alarm = repository.getById(alarmId)?.sanitized() ?: run {
            recordIncident(
                type = AlarmIncidentEvent.TYPE_FOREGROUND_SERVICE,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "ALARM_ROW_MISSING",
                source = "AlarmService"
            )
            clearAlarmRuntimeState(alarmId)
            activeAlarm.set(null)
            releaseAlarmMediaSession()
            stopSelf()
            return
        }

        // This is an occurrence-scoped setting. Edits to another alarm
        // cannot retroactively shorten or stop the currently playing session.
        musicCompletedTracks.set(0)
        musicStopDeadlineArmed.set(false)
        currentMusicStopRule = if (alarm.randomMusicEnabled)
            AlarmMusicStopPrefs.getRule(this, alarm.id) else AlarmMusicStopRule()

        val settings = preferencesManager.getCurrentSettings()
        try {
            OnCallDndOverride.begin(this, settings.onCallModeEnabled)
        } catch (e: Exception) {
            Log.e(TAG, "Optional DND override failed; alarm must still play", e)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_FOREGROUND_SERVICE,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "ON_CALL_DND_OVERRIDE_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
        }

        // Audible wake-up is the primary operation. The synchronous
        // foreground placeholder is already active, so playback must not
        // depend on rich notifications, wearables, or lock-screen UI. Some
        // startup paths (including a corrupted custom ringtone) can throw
        // before their own asynchronous fallback has been installed.
        try {
            startAudio(alarm)
        } catch (error: Exception) {
            Log.e(TAG, "Primary alarm audio startup failed; using built-in tone", error)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "PRIMARY_AUDIO_START_FAILED_${error.javaClass.simpleName}",
                source = "AlarmService"
            )
            try {
                runCatching { alarmPlayback?.stopAndRelease() }
                alarmPlayback = null
                // No custom URI, playlist, internet radio, or gradual ramp:
                // route straight to the existing MediaPlayer alarm-tone path.
                startMusicDefaultFallback(
                    alarm.copy(
                        randomMusicEnabled = false,
                        ringtoneUri = "",
                        ringtonePool = "",
                        internetRadioUrl = "",
                        spotifyUri = "",
                        gradualVolumeSeconds = 0,
                        dismissAtRingtoneEnd = false
                    )
                )
            } catch (fallbackError: Exception) {
                Log.e(TAG, "Built-in tone fallback also failed", fallbackError)
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "BUILTIN_AUDIO_FALLBACK_FAILED_${fallbackError.javaClass.simpleName}",
                    source = "AlarmService"
                )
                val notificationPosted = AlarmFullScreenFallback.postEmergency(
                    this, alarm.id, currentScheduledAt, currentFireId
                )
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_NOTIFICATION,
                    status = if (notificationPosted) AlarmIncidentEvent.STATUS_SUCCEEDED
                             else AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = if (notificationPosted) "AUDIO_FAILURE_EMERGENCY_NOTIFICATION_POSTED"
                                 else "AUDIO_FAILURE_EMERGENCY_NOTIFICATION_FAILED",
                    source = "AlarmService"
                )
            }
        }

        // Foreground promotion already happened synchronously in onStartCommand.
        // Building the rich notification or syncing a wearable must never be a
        // prerequisite for audible alarm playback (especially cold starts in Doze).
        // A failed update leaves the already-posted placeholder foreground
        // notification intact while the actual alarm continues.
        val notification = try {
            buildAlarmNotification(alarm)
        } catch (e: Exception) {
            Log.e(TAG, "Alarm notification construction failed; audio must continue", e)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_NOTIFICATION,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "ALARM_NOTIFICATION_BUILD_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
            null
        }
        try {
            wearNextAlarmBridge.publishAlarmFiring(alarm)
        } catch (e: Exception) {
            Log.e(TAG, "Wearable bridge failed; audio must continue", e)
        }
        if (notification != null) {
            try {
                if (isForeground.compareAndSet(false, true)) {
                    startForeground(NOTIFICATION_ID, notification)
                } else {
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, notification)
                }
                recordIncident(
                    type = AlarmIncidentEvent.TYPE_NOTIFICATION,
                    status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                    reasonCode = "ALARM_NOTIFICATION_POSTED",
                    source = "AlarmService"
                )
            } catch (e: Exception) {
                // Notification update failure is not an audible alarm failure.
                Log.e(TAG, "Alarm notification update failed; audio must continue", e)
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_NOTIFICATION,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "ALARM_NOTIFICATION_FAILED_${e.javaClass.simpleName}",
                    source = "AlarmService"
                )
            }
        }

        val firingIntent = AlarmFireDismissContract.firingActivityIntent(
            context = this,
            alarmId = alarmId,
            scheduledAt = currentScheduledAt,
            fireId = currentFireId
        )
        try {
            startActivity(firingIntent)
            recordIncident(
                type = AlarmIncidentEvent.TYPE_ACTIVITY_LAUNCH,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "FIRING_ACTIVITY_LAUNCHED",
                source = "AlarmService"
            )
        } catch (e: Exception) {
            recordIncident(
                type = AlarmIncidentEvent.TYPE_ACTIVITY_LAUNCH,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "FIRING_ACTIVITY_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
        }

        AlarmHapticController.vibrationDelayMillis(alarm)?.let { delayMillis ->
            // v1.12.0 (roadmap N7): optional pre-vibration delay. Defers haptic
            // onset for `vibrationDelaySeconds` so it can pair with a long
            // gradualVolumeSeconds fade-in ("audio first, vibration when the
            // fade is well underway"). The delay job is cancellable via
            // volumeJob's parent scope — snooze / dismiss / auto-silence all
            // cancel serviceScope, so a queued vibration never fires after the
            // alarm is gone.
            if (delayMillis > 0) {
                serviceScope.launch {
                    kotlinx.coroutines.delay(delayMillis)
                    // Re-check the live alarm id — service-restart races could
                    // otherwise vibrate for an alarm the user already dismissed.
                    if (currentAlarmId == alarmId) startVibration(alarm)
                }
            } else {
                startVibration(alarm)
            }
        }

        // F8: Webhook on alarm fire (fire-and-forget on its own scope; see WebhookService)
        webhookService.fireAsync(
            event = WebhookEvent.AlarmFired,
            alarmId = alarm.id,
            label = alarm.label,
            timeFormatted = wireAlarmTime(alarm),
            scheduledForMillis = currentScheduledAt.takeIf { it > 0L },
            fireId = currentFireId
        )
        AlarmBroadcastContract.send(
            this, AlarmBroadcastContract.ACTION_ALARM_FIRED,
            alarmId = alarm.id, label = alarm.label,
            displayTime = wireAlarmTime(alarm), fireId = currentFireId
        )

        // Time and count limits are now armed by the *first actual track start*
        // or its natural completion respectively. A delayed media load must
        // not consume minutes before playback, nor count failed tracks.

        // Auto-silence after timeout - records as missed.
        // Continuous music alarms (alarm.randomMusicEnabled) deliberately ignore
        // global autoSilenceMinutes so tracks continue playing across songs until
        // the user snoozes or dismisses the alarm.
        val autoSilenceMinutes = settings.autoSilenceMinutes.toLong()
        if (autoSilenceMinutes > 0 && !alarm.randomMusicEnabled) {
            autoSilenceJob = serviceScope.launch {
                kotlinx.coroutines.delay(autoSilenceMinutes * 60 * 1000L)
                val missedAlarm = repository.getById(alarmId)
                if (missedAlarm != null) {
                    // Once the auto-silence delay elapses the outcome IS "missed".
                    // A dismiss arriving at this exact instant can cancel
                    // serviceScope (onDestroy -> serviceScope.cancel()) and drop
                    // these writes half-finished. NonCancellable guarantees the
                    // missed event, incident, webhook, broadcast, notification,
                    // and repeat-missed state all land atomically before teardown.
                    withContext(NonCancellable) {
                        recordEvent(missedAlarm, com.sysadmindoc.alarmclock.data.local.entity.AlarmEvent.ACTION_MISSED)
                        recordIncident(
                            type = AlarmIncidentEvent.TYPE_AUTO_SILENCE,
                            status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                            reasonCode = "AUTO_SILENCED_AFTER_${autoSilenceMinutes}_MINUTES",
                            source = "AlarmService"
                        )
                        webhookService.fireAsync(
                            event = WebhookEvent.AlarmMissed,
                            alarmId = missedAlarm.id,
                            label = missedAlarm.label,
                            timeFormatted = wireAlarmTime(missedAlarm),
                            scheduledForMillis = currentScheduledAt.takeIf { it > 0L },
                            fireId = currentFireId
                        )
                        AlarmBroadcastContract.send(
                            this@AlarmService, AlarmBroadcastContract.ACTION_ALARM_MISSED,
                            alarmId = missedAlarm.id, label = missedAlarm.label,
                            displayTime = wireAlarmTime(missedAlarm), fireId = currentFireId
                        )
                        showMissedNotification(missedAlarm, autoSilenceMinutes)
                        // v1.4.0/v1.15.20: Repeat missed alarms — record the alarm
                        // id / timestamp so MissedAlarmUnlockReceiver can re-fire
                        // when the user unlocks or unplugs soon after.
                        if (settings.repeatMissedAlarms) {
                            recordMissedAlarmForReplay(missedAlarm.id)
                        }
                    }
                }
                clearAlarmRuntimeState(alarmId)
                currentSnoozeCount = 0
                currentAlarmId = -1
                activeAlarm.set(null)
                alarmScheduler.handleAlarmFired(alarmId, currentScheduledAt)
                stopAlarmPlayback()
                if (isForeground.compareAndSet(true, false)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
                stopSelf()
            }
        }

        // v1.2.0: Backup sound escalation
        if (alarm.backupSoundEnabled && !AlarmHapticController.usesMutedAlarmAudio(alarm)) {
            backupSoundJob = serviceScope.launch {
                delay(alarm.backupSoundDelaySec * 1000L)
                // Escalate: set volume to max and switch to system alarm tone.
                // v1.11.2: the call observer still has priority — if we're
                // muted because of a call, escalate the *system* stream so the
                // post-call audio is loud, but don't unmute the player
                // mid-call.
                val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return@launch
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                backupSoundOriginalAlarmVolume = backupSoundOriginalAlarmVolume
                    ?: audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                recordIncident(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                    reasonCode = "BACKUP_SOUND_ESCALATED",
                    source = "AlarmService"
                )
                playbackRampGain = 1f
                applyPlaybackGain()
            }
        }

        // v1.2.0: Flashlight strobe
        val flashingAllowed = com.sysadmindoc.alarmclock.util.MotionPolicy.allowsMotion(
            this,
            settings.reduceMotionAndFlashing
        )
        AlarmFlashlightController.strobePlan(alarm, flashingAllowed)?.let { plan ->
            startFlashlightStrobe(plan)
        }

        // v1.2.0: Guardian Angel — schedule emergency contact call if not dismissed.
        // Floor at 30 s so a misconfigured 0-second delay can't fire the guardian
        // before the user has any reasonable chance to interact with the alarm.
        if (alarm.guardianEnabled && alarm.guardianPhone.isNotBlank()) {
            val guardianDelay = alarm.guardianDelaySec.coerceAtLeast(30).toLong()
            val guardianData = workDataOf(
                "alarm_id" to alarm.id,
                "guardian_phone" to alarm.guardianPhone,
                "alarm_label" to alarm.label
            )
            val guardianRequest = OneTimeWorkRequestBuilder<com.sysadmindoc.alarmclock.worker.GuardianWorker>()
                .setInitialDelay(guardianDelay, TimeUnit.SECONDS)
                .setInputData(guardianData)
                .build()
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                "guardian_${alarm.id}",
                ExistingWorkPolicy.REPLACE,
                guardianRequest
            )
        }
    }

    /**
     * v1.5.4: Synchronous foreground promotion with a minimal notification so
     * Android 14+'s 5-second startForeground() deadline is always met. The
     * real labelled notification replaces this via NotificationManager.notify()
     * once the alarm row has been fetched from Room.
     */
    private fun startForegroundWithPlaceholder() {
        // compareAndSet ensures only one caller wins the foreground transition;
        // a concurrent ACTION_START_ALARM (rare but possible if the AlarmReceiver
        // re-fires while we're still tearing down) won't double-start.
        if (!isForeground.compareAndSet(false, true)) return
        try {
            val placeholder = NotificationCompat.Builder(this, CHANNEL_ALARM)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(getString(R.string.notif_alarm_title))
                .setContentText(getString(R.string.notif_alarm_ringing))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .build()
            startForeground(NOTIFICATION_ID, placeholder)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_FOREGROUND_PROMOTION,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "PLACEHOLDER_FOREGROUND_STARTED",
                source = "AlarmService"
            )
        } catch (e: Exception) {
            // Roll back the flag on failure so a subsequent retry can try again
            // (instead of pretending we already foregrounded).
            isForeground.set(false)
            // ForegroundServiceStartNotAllowedException can surface if the app
            // is background-restricted at fire time. The AlarmManager exact
            // alarm guarantee makes this very rare; log and continue.
            Log.w(TAG, "Failed to foreground service with placeholder", e)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_FOREGROUND_PROMOTION,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "PLACEHOLDER_FOREGROUND_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
        }
    }

    private fun buildAlarmNotification(alarm: Alarm): Notification {
        val fullScreenIntent = AlarmFireDismissContract.firingActivityIntent(
            context = this,
            alarmId = alarm.id,
            scheduledAt = currentScheduledAt,
            fireId = currentFireId
        )
        val fullScreenPi = PendingIntent.getActivity(
            this, alarm.id.toInt(), fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(this, SnoozeReceiver::class.java).apply {
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
            putExtra(AlarmScheduler.EXTRA_SCHEDULED_AT, currentScheduledAt)
            putExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID, currentFireId)
        }
        val snoozePi = PendingIntent.getBroadcast(
            this, alarm.id.toInt() + 10000, snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(this, DismissReceiver::class.java).apply {
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
            putExtra(AlarmScheduler.EXTRA_SCHEDULED_AT, currentScheduledAt)
            putExtra(AlarmScheduler.EXTRA_ALARM_FIRE_ID, currentFireId)
        }
        val dismissPi = PendingIntent.getBroadcast(
            this, alarm.id.toInt() + 20000, dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val timeText = displayAlarmTime(alarm)
        val hideLabel = preferencesManager.getCachedSettings().hideAlarmLabelsOnPublicSurfaces

        return NotificationCompat.Builder(this, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(LocaleRuntimeTextBridge.text(this, R.string.notif_alarm_title))
            .setContentText(
                AlarmPublicText.firingNotificationText(
                    label = alarm.label,
                    fallbackTime = timeText,
                    hideLabel = hideLabel
                )
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(fullScreenPi, true)
            .setContentIntent(fullScreenPi)
            .setOngoing(true)
            .setAutoCancel(false)
            .apply {
                // Dropped once a challenge alarm has spent its snooze cap, so
                // the notification cannot offer a way out the screen refuses.
                if (SnoozeCapPolicy.canSnooze(alarm, currentSnoozeCount)) {
                    addAction(
                        R.drawable.ic_alarm,
                        LocaleRuntimeTextBridge.formatted(this@AlarmService, R.string.notif_snooze_action, alarm.snoozeDurationMinutes),
                        snoozePi
                    )
                }
                // An alarm that gates dismissal behind a challenge or a location
                // must not hand out a one-tap Dismiss from the shade: that
                // skipped the gate entirely. Tapping the notification opens the
                // firing screen, which is where the gate (and its accessibility
                // bypass timer) lives, so the alarm can always still be stopped.
                if (!SnoozeCapPolicy.hasDismissGate(alarm)) {
                    addAction(
                        R.drawable.ic_alarm,
                        LocaleRuntimeTextBridge.text(this@AlarmService, R.string.notif_dismiss_action),
                        dismissPi
                    )
                }
            }
            .build()
    }

    /**
     * Re-posts the ongoing alarm notification so its actions match the current
     * snooze state. The alarm keeps ringing throughout.
     */
    private fun refreshFiringNotification(alarm: Alarm) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildAlarmNotification(alarm))
        }
    }

    private fun activateAlarmMediaSession(reasonCode: String) {
        val session = mediaSession ?: run {
            MediaSession(this, "AlarmClockXtremeAlarm").also { created ->
                mediaSession = created
            }
        }
        try {
            session.isActive = true
            updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "MEDIA_SESSION_ACTIVE_$reasonCode",
                source = "AlarmService"
            )
        } catch (e: Exception) {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "MEDIA_SESSION_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
        }
    }

    private fun updateAlarmMediaSessionState(state: Int) {
        val session = mediaSession ?: return
        val speed = if (state == PlaybackState.STATE_PLAYING) 1f else 0f
        try {
            val playbackState = PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_STOP)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, speed)
                .build()
            session.setPlaybackState(playbackState)
        } catch (e: Exception) {
            Log.w(TAG, "MediaSession playback state update failed", e)
        }
    }

    private fun releaseAlarmMediaSession() {
        val session = mediaSession ?: return
        try {
            updateAlarmMediaSessionState(PlaybackState.STATE_STOPPED)
            session.isActive = false
            session.release()
        } catch (e: Exception) {
            Log.w(TAG, "MediaSession release failed", e)
        } finally {
            mediaSession = null
        }
    }

    private fun restoreBackupSoundVolume() {
        val originalVolume = backupSoundOriginalAlarmVolume ?: return
        backupSoundOriginalAlarmVolume = null
        val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        try {
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            audioManager.setStreamVolume(
                AudioManager.STREAM_ALARM,
                originalVolume.coerceIn(0, maxVol),
                0
            )
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "BACKUP_SOUND_VOLUME_RESTORED",
                source = "AlarmService"
            )
        } catch (e: Exception) {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "BACKUP_SOUND_VOLUME_RESTORE_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
        }
    }

    // Title lookups are UI-only; guard against asynchronous results from a
    // prior alarm or an earlier media item overwriting the currently playing
    // song on the firing screen.
    private val nowPlayingTitleEpoch = AtomicLong(0L)

    private fun announceToneTitle(alarm: Alarm, uri: Uri, defaultTone: Boolean) {
        val epoch = nowPlayingTitleEpoch.incrementAndGet()
        if (defaultTone) {
            MusicPlaybackState.updateNowPlaying(
                NowPlayingInfo(
                    title = getString(R.string.firing_now_playing_default),
                    source = NowPlayingSource.SYSTEM_RINGTONE
                )
            )
            return
        }
        val activeFireId = currentFireId
        serviceScope.launch(Dispatchers.IO) {
            val title = runCatching {
                NowPlayingTitleResolver.resolve(this@AlarmService, uri)
            }.getOrNull()
            if (currentAlarmId == alarm.id && currentFireId == activeFireId &&
                nowPlayingTitleEpoch.get() == epoch) {
                MusicPlaybackState.updateNowPlaying(
                    NowPlayingInfo(
                        title = title ?: getString(R.string.firing_now_playing_unknown),
                        source = NowPlayingSource.SELECTED_RINGTONE
                    )
                )
            }
        }
    }

    private fun startAudio(alarm: Alarm) {
        // Silent mode - skip audio entirely
        if (AlarmHapticController.usesMutedAlarmAudio(alarm) ||
            (!alarm.randomMusicEnabled && alarm.ringtoneUri == "silent")
        ) {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SKIPPED,
                reasonCode = "SILENT_OR_HAPTIC_ONLY",
                source = "AlarmService"
            )
            updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
            return
        }

        // v1.11.2 (roadmap N2): Watch for in-progress / incoming calls so the
        // alarm audio can step out of the way without tearing down the rest
        // of the alarm. No-op on silent / haptic-only paths (we returned
        // above) and on tablets without telephony.
        registerCallObserver()

        // v1.5.1: Re-entry guard — the internet-radio error path re-calls
        // startAudio on serviceScope; without this, a transient failure
        // during the default-fallback path could recurse and leak
        // playback instances. The guard is released when the method returns.
        if (!audioStarting.compareAndSet(false, true)) {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SKIPPED,
                reasonCode = "AUDIO_START_REENTRY_SKIPPED",
                source = "AlarmService"
            )
            return
        }
        try {
            if (alarm.randomMusicEnabled) {
                val generation = musicSessionGeneration.incrementAndGet()
                failedMusicUris.clear()
                consecutiveMusicFailures.set(0)
                activeMusicSession.set(null)
                startMusicSession(alarm, generation)
            } else {
                val pooledAlarm = alarm.ringtonePool.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .takeIf { it.isNotEmpty() }
                    ?.let { pool -> alarm.copy(ringtoneUri = pool.random()) }
                    ?: alarm

                startAudioInternal(pooledAlarm)
            }
        } finally {
            audioStarting.set(false)
        }
    }

    private fun isMusicSessionActive(alarm: Alarm, generation: Long): Boolean =
        alarm.randomMusicEnabled &&
            currentAlarmId == alarm.id &&
            musicSessionGeneration.get() == generation

    private fun startMusicSession(alarm: Alarm, generation: Long) {
        serviceScope.launch {
            if (!isMusicSessionActive(alarm, generation)) return@launch
            val session = try {
                val snapshot = musicLibraryRepository.loadPlaylistSnapshotForAlarm(alarm.id)
                val sessionId = AlarmMusicSessionId(
                    alarmId = alarm.id,
                    fireId = currentFireId.ifBlank {
                        AlarmIncidentEvent.fireIdFor(alarm.id, currentScheduledAt)
                    },
                    generation = generation
                )
                AlarmMusicSession(
                    sessionId = sessionId,
                    snapshot = snapshot,
                    policy = AlarmMusicSession.createPolicy(
                        strategy = snapshot.playbackStrategy,
                        playlistId = snapshot.playlistId
                    )
                )
            } catch (error: Exception) {
                Log.e(TAG, "Could not create AlarmMusicSession for alarm ${alarm.id}", error)
                null
            }
            if (!isMusicSessionActive(alarm, generation)) return@launch
            if (session == null) {
                startMusicDefaultFallback(alarm)
                return@launch
            }
            activeMusicSession.set(session)
            val checkpoint = SnoozeMusicRestoreStore.readEligible(
                this@AlarmService, alarm.id, session.sessionId.fireId,
                System.currentTimeMillis()
            )?.takeIf { it.playlistId == session.snapshot.playlistId }
            if (checkpoint == null) {
                startNextSessionMusicTrack(alarm, session, generation)
            } else if (checkpoint.mode == SnoozeMusicResumeMode.RESUME_INTERRUPTED) {
                val candidate = session.snapshot.eligibleEntries()
                    .firstOrNull { it.uri == checkpoint.uri &&
                        !it.track.fileName.endsWith(".flv", ignoreCase = true) }
                val position = checkpoint.positionMs
                if (candidate != null && position != null) {
                    startMedia3MusicTrack(alarm, session, candidate, generation, position)
                } else {
                    startNextSessionMusicTrack(alarm, session, generation)
                }
            } else {
                when (val decision = session.selectFirstTrackAvoiding(checkpoint.uri)) {
                    is NextAlarmTrackDecision.PlayTrack ->
                        startMedia3MusicTrack(alarm, session, decision.candidate, generation)
                    is NextAlarmTrackDecision.FallbackToDefaultTone ->
                        startMusicDefaultFallback(alarm)
                }
            }
        }
    }

    private suspend fun skipCurrentMusicTrack(alarmId: Long, fireId: String, expectedEpoch: Long? = null) {
        val session = activeMusicSession.get() ?: return
        val generation = musicSessionGeneration.get()
        val active = activeMusicPlayback.get() ?: return // Do not skip a track still preparing.
        val alarm = repository.getById(alarmId)?.sanitized() ?: return
        // onStartCommand replaces the active fire on the main thread. Switch
        // tracks on the same dispatcher so a new alarm cannot be preempted
        // between verifying its identity and releasing its Media3 player.
        withContext(Dispatchers.Main.immediate) {
            if (!alarm.randomMusicEnabled || !isMusicSessionActive(alarm, generation) ||
                activeMusicSession.get() !== session ||
                active.alarmId != alarmId || active.fireId != fireId ||
                currentFireId != fireId || alarmPlayback !== active.playback ||
                (expectedEpoch != null && musicTrackEpoch.get() != expectedEpoch)) return@withContext

            // Invalidate callback work BEFORE stopping the old player.
            musicTrackEpoch.incrementAndGet()
            musicProgressJob?.cancel()
            PlaybackProgressState.alarm(null)
            cancelPlaybackWatchdog()
            volumeJob?.cancel()
            volumeJob = null
            activeMusicPlayback.compareAndSet(active, null)
            alarmPlayback = null
            MusicPlaybackState.updateTitle(null)
            active.playback.stopAndRelease()
            if (!isMusicSessionActive(alarm, generation) || activeMusicSession.get() !== session ||
                currentFireId != fireId) return@withContext

            when (val next = session.selectManualRandomTrackAvoiding(active.uri)) {
                is NextAlarmTrackDecision.PlayTrack ->
                    startMedia3MusicTrack(alarm, session, next.candidate, generation)
                is NextAlarmTrackDecision.FallbackToDefaultTone ->
                    startMusicDefaultFallback(alarm)
            }
        }
    }

    private fun startNextSessionMusicTrack(
        alarm: Alarm,
        session: AlarmMusicSession,
        generation: Long
    ) {
        serviceScope.launch {
            if (!isMusicSessionActive(alarm, generation) || activeMusicSession.get() !== session) {
                return@launch
            }
            when (val decision = session.selectNextTrack()) {
                is NextAlarmTrackDecision.PlayTrack -> {
                    startMedia3MusicTrack(alarm, session, decision.candidate, generation)
                }
                is NextAlarmTrackDecision.FallbackToDefaultTone -> {
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_FAILED,
                        reasonCode = "MUSIC_SESSION_FALLBACK_${decision.reasonCode}_${session.consecutiveFailureCount()}",
                        source = "AlarmService"
                    )
                    startMusicDefaultFallback(alarm)
                }
            }
        }
    }

    private fun armMusicStopFromFirstTrack(alarmId: Long, fireId: String) {
        if (currentAlarmId != alarmId || currentFireId != fireId ||
            !musicStopDeadlineArmed.compareAndSet(false, true)) return
        val rule = currentMusicStopRule
        val startedAt = System.currentTimeMillis()
        val endAt = when (rule.mode) {
            AlarmMusicStopMode.AFTER_ELAPSED_MINUTES ->
                startedAt + rule.elapsedMinutes * 60_000L
            AlarmMusicStopMode.AT_LOCAL_TIME -> rule.stopDeadlineAfter(startedAt)
            else -> null
        } ?: return

        musicStopDeadlineMillis = endAt
        musicStopJob?.cancel()
        musicStopJob = serviceScope.launch {
            delay((endAt - System.currentTimeMillis()).coerceAtLeast(0L))
            // Same main dispatcher as active alarm replacement and Media3
            // callback delivery. Never tear down a newer alarm's player.
            withContext(Dispatchers.Main.immediate) {
                stopMusicForActiveFire(
                    alarmId = alarmId,
                    fireId = fireId,
                    reason = if (rule.mode == AlarmMusicStopMode.AT_LOCAL_TIME)
                        "MUSIC_STOPPED_AT_LOCAL_TIME"
                    else "MUSIC_STOPPED_AFTER_${rule.elapsedMinutes}_MINUTES"
                )
            }
        }
    }

    /**
     * Stop ONLY current sound session. Do not mark dismissed/missed, snooze,
     * alter pending AlarmManager registrations or close the firing screen.
     */
    private fun stopMusicForActiveFire(alarmId: Long, fireId: String, reason: String) {
        val active = activeAlarm.get()
        if (active?.alarmId != alarmId || active.fireId != fireId ||
            currentAlarmId != alarmId || currentFireId != fireId) return
        musicStopJob = null
        stopAlarmPlayback()
        MusicPlaybackState.updateNowPlaying(
            NowPlayingInfo(
                title = getString(R.string.firing_music_timed_stopped),
                source = NowPlayingSource.UNKNOWN
            )
        )
        recordIncidentAsync(
            type = AlarmIncidentEvent.TYPE_AUDIO,
            status = AlarmIncidentEvent.STATUS_SUCCEEDED,
            reasonCode = reason,
            source = "AlarmService"
        )
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
    }

    private fun startMedia3MusicTrack(
        alarm: Alarm,
        session: AlarmMusicSession,
        candidate: PlaybackTrackCandidate,
        generation: Long,
        restorePositionMs: Long? = null
    ) {
        try {
            val trackEpoch = musicTrackEpoch.incrementAndGet()
            musicProgressJob?.cancel()
            PlaybackProgressState.alarm(null)
            val fadeInMs = alarm.gradualVolumeSeconds * 1000L
            playbackRampGain = if (fadeInMs > 0) 0f else 1f
            MusicPlaybackState.updateTitle(null)
            val initialVolume = alarmPlaybackGain(
                callMuted = callMutedAudio,
                challengeDuckingActive = challengeAudioDuckingActive,
                challengeDuckPercent = challengeAudioDuckPercent,
                rampGain = playbackRampGain
            )
            var playbackRef: AlarmPlaybackPlayer? = null
            val playbackStarted = AtomicBoolean(false)
            val trackLogged = AtomicBoolean(false)
            val trackTransitionOnce = AtomicBoolean(false)
            val fireId = currentFireId
            val playback = createMedia3Playback(
                mediaItem = MediaItem.fromUri(Uri.parse(candidate.uri)),
                audioAttributes = AlarmAudioRouting.media3AlarmSonificationAttributes(),
                repeatMode = Player.REPEAT_MODE_OFF,
                initialVolume = initialVolume,
                initialSeekPositionMs = restorePositionMs,
                onReady = onReady@{
                    // READY only means the media is buffered. Playback can still
                    // be suppressed without sound, so the start watchdog stays
                    // armed until onIsPlayingChanged(true) (onStarted) arrives.
                    if (!isMusicSessionActive(alarm, generation) ||
                        musicTrackEpoch.get() != trackEpoch) return@onReady
                    if (alarm.overrideSystemVolume) setConfiguredAlarmStreamVolume(alarm)
                    updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
                },
                onStarted = {
                    if (isMusicSessionActive(alarm, generation) &&
                        activeMusicSession.get() === session &&
                        musicTrackEpoch.get() == trackEpoch &&
                        trackLogged.compareAndSet(false, true)
                    ) {
                        playbackStarted.set(true)
                        cancelPlaybackWatchdog()
                        consecutiveMusicFailures.set(0)
                        recordIncidentAsync(
                            type = AlarmIncidentEvent.TYPE_AUDIO,
                            status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                            reasonCode = "MEDIA3_MUSIC_ON_IS_PLAYING_TRUE",
                            source = "AlarmService"
                        )
                        session.onTrackStarted(candidate)
                        armMusicStopFromFirstTrack(alarm.id, fireId)
                        playbackRef?.let { player ->
                            activeMusicPlayback.set(
                                ActiveMusicPlayback(
                                    alarmId = alarm.id,
                                    fireId = fireId,
                                    uri = candidate.uri,
                                    playlistId = session.snapshot.playlistId,
                                    playback = player
                                )
                            )
                        }
                        MusicPlaybackState.updateNowPlaying(
                            NowPlayingInfo(
                                title = candidate.track.displayTitle,
                                source = if (session.snapshot.playlistId != null)
                                    NowPlayingSource.PLAYLIST else NowPlayingSource.MUSIC_LIBRARY,
                                folderName = NowPlayingInfo.folderNameFrom(candidate.folderIds)
                            )
                        )
                        musicProgressJob?.cancel()
                        musicProgressJob = serviceScope.launch(Dispatchers.Main.immediate) {
                            while (isMusicSessionActive(alarm, generation) &&
                                currentFireId == fireId && musicTrackEpoch.get() == trackEpoch &&
                                activeMusicSession.get() === session) {
                                val live = activeMusicPlayback.get()
                                if (live != null && live.fireId == fireId && live.uri == candidate.uri) {
                                    val position = runCatching { live.playback.positionMs() }.getOrNull()
                                    val duration = runCatching { live.playback.durationMs() }.getOrNull()?.takeIf { it > 0L }
                                    PlaybackProgressState.alarm(
                                        PlaybackProgressInfo(fireId, trackEpoch, candidate.track.displayTitle,
                                            position, duration, musicCompletedTracks.get(),
                                            currentMusicStopRule, musicStopDeadlineMillis, alarmId = alarm.id)
                                    )
                                }
                                delay(500L)
                            }
                        }
                        val testId = activeProductionTestSessionId
                        if (testId != null) {
                            onProductionTestTrackStarted(fireId, testId)
                        } else {
                            if (SnoozeMusicRestoreStore.readEligible(
                                    this@AlarmService, alarm.id, fireId,
                                    System.currentTimeMillis()
                                ) != null) {
                                SnoozeMusicRestoreStore.clear(this@AlarmService, alarm.id)
                            }
                            val startedAt = System.currentTimeMillis()
                            serviceScope.launch {
                                runCatching {
                                    musicLibraryRepository.recordStarted(fireId, startedAt, candidate.track)
                                }.onFailure { error ->
                                    Log.e(TAG, "Could not record started music playback", error)
                                }
                            }
                        }
                    }
                },
                onEnded = {
                    if (isMusicSessionActive(alarm, generation) && activeMusicSession.get() === session &&
                        musicTrackEpoch.get() == trackEpoch &&
                        trackTransitionOnce.compareAndSet(false, true)) {
                        cancelPlaybackWatchdog()
                        volumeJob?.cancel()
                        volumeJob = null
                        MusicPlaybackState.updateTitle(null)
                        musicProgressJob?.cancel()
                        PlaybackProgressState.alarm(null)
                        playbackRef?.let(::releasePlaybackIfCurrent)
                        if (playbackStarted.get()) {
                            val completed = musicCompletedTracks.incrementAndGet()
                            val rule = currentMusicStopRule
                            if (rule.mode == AlarmMusicStopMode.AFTER_COMPLETED_TRACKS &&
                                completed >= rule.completedTracks) {
                                stopMusicForActiveFire(
                                    alarm.id, fireId,
                                    "MUSIC_STOPPED_AFTER_${completed}_COMPLETED_TRACKS"
                                )
                            } else {
                                startNextSessionMusicTrack(alarm, session, generation)
                            }
                        } else {
                            // Ended without ever producing sound (empty/corrupt file):
                            // count it so a pool of broken files still falls back.
                            skipFailedMusicTrack(
                                alarm,
                                session,
                                candidate,
                                generation,
                                "ENDED_WITHOUT_START"
                            )
                        }
                    }
                },
                onError = { error ->
                    if (isMusicSessionActive(alarm, generation) && activeMusicSession.get() === session &&
                        musicTrackEpoch.get() == trackEpoch &&
                        trackTransitionOnce.compareAndSet(false, true)) {
                        cancelPlaybackWatchdog()
                        volumeJob?.cancel()
                        volumeJob = null
                        musicProgressJob?.cancel()
                        PlaybackProgressState.alarm(null)
                        playbackRef?.let(::releasePlaybackIfCurrent)
                        skipFailedMusicTrack(alarm, session, candidate, generation, "ERROR")
                    }
                    Log.w(TAG, "Skipping unavailable alarm music track", error)
                },
                disableVideoTracks = true
            )
            playbackRef = playback
            // A very short/local file can enter onIsPlaying before the
            // createMedia3Playback() call returns an adapter. Preserve the
            // actually-playing reference for a subsequent U4 snooze capture.
            if (playbackStarted.get() && isMusicSessionActive(alarm, generation) &&
                activeMusicSession.get() === session) {
                activeMusicPlayback.set(
                    ActiveMusicPlayback(
                        alarmId = alarm.id,
                        fireId = fireId,
                        uri = candidate.uri,
                        playlistId = session.snapshot.playlistId,
                        playback = playback
                    )
                )
            }
            if (!isMusicSessionActive(alarm, generation) || activeMusicSession.get() !== session ||
                musicTrackEpoch.get() != trackEpoch) {
                playback.stopAndRelease()
                return
            }
            alarmPlayback = playback
            armMedia3PlaybackWatchdog(
                alarm = alarm,
                playback = playback,
                playbackStarted = playbackStarted,
                onStartTimeout = {
                    if (isMusicSessionActive(alarm, generation) && activeMusicSession.get() === session &&
                        musicTrackEpoch.get() == trackEpoch &&
                        trackTransitionOnce.compareAndSet(false, true)) {
                        Log.w(TAG, "Skipping alarm music track that did not start: ${candidate.uri}")
                        skipFailedMusicTrack(alarm, session, candidate, generation, "START_TIMEOUT")
                    }
                }
            )
            if (fadeInMs > 0) {
                volumeJob = serviceScope.launch {
                    val steps = 50
                    val stepDelay = (fadeInMs / steps).coerceAtLeast(1L)
                    for (i in 1..steps) {
                        delay(stepDelay)
                        if (!isMusicSessionActive(alarm, generation) || alarmPlayback !== playback) {
                            return@launch
                        }
                        playbackRampGain = i.toFloat() / steps
                        applyPlaybackGain()
                    }
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to start selected alarm music track", error)
            if (isMusicSessionActive(alarm, generation) && activeMusicSession.get() === session) {
                skipFailedMusicTrack(alarm, session, candidate, generation, "SETUP_FAILED")
            }
        }
    }

    /**
     * Marks [candidate] as failed for this alarm session and either tries another
     * pool track or, after [MAX_MUSIC_TRACK_SKIPS] consecutive failures,
     * falls back to the default alarm tone so the alarm is never silent.
     */
    private fun skipFailedMusicTrack(
        alarm: Alarm,
        session: AlarmMusicSession,
        candidate: PlaybackTrackCandidate,
        generation: Long,
        reason: String
    ) {
        if (!isMusicSessionActive(alarm, generation) || activeMusicSession.get() !== session) return
        failedMusicUris.add(candidate.uri)
        when (val decision = session.onTrackFailed(candidate, reason)) {
            is NextAlarmTrackDecision.PlayTrack -> {
                consecutiveMusicFailures.set(session.consecutiveFailureCount())
                serviceScope.launch {
                    if (isMusicSessionActive(alarm, generation) && activeMusicSession.get() === session) {
                        startMedia3MusicTrack(alarm, session, decision.candidate, generation)
                    }
                }
            }
            is NextAlarmTrackDecision.FallbackToDefaultTone -> {
                val failures = session.consecutiveFailureCount()
                consecutiveMusicFailures.set(failures)
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "MUSIC_SKIP_LIMIT_${reason}_$failures",
                    source = "AlarmService"
                )
                startMusicDefaultFallback(alarm)
            }
        }
    }

    private fun startMusicDefaultFallback(alarm: Alarm) {
        musicProgressJob?.cancel()
        PlaybackProgressState.alarm(null)
        nowPlayingTitleEpoch.incrementAndGet()
        volumeJob?.cancel()
        volumeJob = null
        MusicPlaybackState.updateTitle(null)
        startMedia3DefaultFallback(
            alarm.copy(
                randomMusicEnabled = false,
                ringtoneUri = "",
                ringtonePool = "",
                internetRadioUrl = "",
                spotifyUri = ""
            )
        )
    }

    private fun startAudioInternal(alarm: Alarm) {

        // F14: Spotify ringtone — open Spotify URI and skip in-app playback.
        // Only accept canonical Spotify schemes ("spotify:..." or
        // "https://open.spotify.com/...") so a typo'd setting can't accidentally
        // open the browser or another deep-linked app at alarm time.
        val spotifyUri = alarm.spotifyUri.trim()
        if (spotifyUri.isNotBlank() && (
                spotifyUri.startsWith("spotify:", ignoreCase = true) ||
                spotifyUri.startsWith("https://open.spotify.com/", ignoreCase = true)
            )
        ) {
            try {
                val parsed = Uri.parse(spotifyUri)
                val spotifyIntent = android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    parsed
                ).apply {
                    setPackage("com.spotify.music")
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("android.intent.extra.START_PLAYBACK", true)
                }
                // Verify Spotify is actually installed before launching; if not,
                // fall through to the default ringtone path so the alarm still
                // makes noise instead of silently no-oping.
                if (spotifyIntent.resolveActivity(packageManager) != null) {
                    startActivity(spotifyIntent)
                    updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                        reasonCode = "SPOTIFY_DELEGATED",
                        source = "AlarmService"
                    )
                    // Delegation is a promise, not proof. A background-activity
                    // start can be refused without throwing, and Spotify can
                    // open without playing (logged out, offline, free tier).
                    // Either way the alarm would be completely silent, so watch
                    // for real playback and fall back if none arrives.
                    armSpotifyPlaybackWatchdog(alarm, mediaStreamsBefore())
                    return
                }
            } catch (_: Exception) {
                // Spotify not installed or URI invalid — fall through to default audio
            }
        }

        // Media3 is the only entry point. The MediaPlayer path below is not
        // dead: startMedia3DefaultFallback drops into it whenever Media3
        // cannot play, which is the safety net for the app's whole reason to
        // exist.
        startMedia3AudioInternal(alarm)
    }

    /**
     * commit(), not apply(): this marker has to outlive the process. The whole
     * point of it is that MissedAlarmUnlockReceiver finds it after this service
     * is gone, and a queued write that never flushed loses the missed alarm.
     */
    @SuppressLint("ApplySharedPref")
    private fun recordMissedAlarmForReplay(missedAlarmId: Long) {
        getSharedPreferences("missed_alarm_state", MODE_PRIVATE)
            .edit()
            .putLong("last_missed_at", System.currentTimeMillis())
            .putLong("last_missed_id", missedAlarmId)
            .putLong("last_missed_target", currentScheduledAt)
            .commit()
    }

    private fun startMedia3AudioInternal(alarm: Alarm) {
        val radioUrl = alarm.internetRadioUrl.trim()
        // https only: cleartext is blocked at this targetSdk, so an http stream
        // would stall until the watchdog escalated instead of failing fast.
        if (radioUrl.startsWith("https://", ignoreCase = true)) {
            if (startMedia3Radio(alarm, radioUrl)) {
                return
            }
        }

        val uri = if (alarm.ringtoneUri.isNotBlank()) {
            runCatching { Uri.parse(alarm.ringtoneUri) }.getOrNull()
        } else {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        } ?: run {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SKIPPED,
                reasonCode = "NO_DEFAULT_TONE",
                source = "AlarmService"
            )
            return
        }

        startMedia3Tone(alarm, uri)
    }

    private fun startMedia3Radio(alarm: Alarm, radioUrl: String): Boolean {
        return try {
            var playbackRef: AlarmPlaybackPlayer? = null
            val playbackStarted = AtomicBoolean(false)
            val playback = createMedia3Playback(
                mediaItem = MediaItem.fromUri(radioUrl),
                audioAttributes = AlarmAudioRouting.media3AlarmMusicAttributes(),
                repeatMode = Player.REPEAT_MODE_OFF,
                initialVolume = alarmPlaybackGain(
                    callMuted = callMutedAudio,
                    challengeDuckingActive = challengeAudioDuckingActive,
                    challengeDuckPercent = challengeAudioDuckPercent,
                    rampGain = 1f
                ),
                onReady = {
                    if (alarm.overrideSystemVolume) {
                        setConfiguredAlarmStreamVolume(alarm)
                    }
                    playbackRampGain = 1f
                    applyPlaybackGain()
                },
                onStarted = started@{
                    // Buffered audio can still be suppressed. Only isPlaying acknowledges start.
                    if (playbackRef !== alarmPlayback || !playbackStarted.compareAndSet(false, true)) {
                        return@started
                    }
                    cancelPlaybackWatchdog()
                    updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                        reasonCode = "MEDIA3_INTERNET_RADIO_STARTED",
                        source = "AlarmService"
                    )
                    MusicPlaybackState.updateNowPlaying(
                        NowPlayingInfo(
                            title = NowPlayingTitleResolver.radioHost(radioUrl) ?: radioUrl,
                            source = NowPlayingSource.INTERNET_RADIO
                        )
                    )
                },
                onEnded = {},
                onError = { error ->
                    cancelPlaybackWatchdog()
                    playbackRef?.let { releasePlaybackIfCurrent(it) }
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_FAILED,
                        reasonCode = "MEDIA3_INTERNET_RADIO_ERROR_${error.javaClass.simpleName}",
                        source = "AlarmService"
                    )
                    serviceScope.launch { escalateMedia3PlaybackFailure(alarm) }
                }
            )
            playbackRef = playback
            alarmPlayback = playback
            armMedia3PlaybackWatchdog(alarm, playback, playbackStarted)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_REQUESTED,
                reasonCode = "MEDIA3_INTERNET_RADIO_PREPARING",
                source = "AlarmService"
            )
            true
        } catch (e: Exception) {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "MEDIA3_INTERNET_RADIO_SETUP_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
            try { alarmPlayback?.stopAndRelease() } catch (_: Exception) {}
            alarmPlayback = null
            false
        }
    }

    private fun startMedia3Tone(alarm: Alarm, uri: Uri) {
        try {
            val fadeInMs = alarm.gradualVolumeSeconds * 1000L
            val initialVolume = when {
                fadeInMs > 0 -> 0f
                else -> alarmPlaybackGain(
                    callMuted = callMutedAudio,
                    challengeDuckingActive = challengeAudioDuckingActive,
                    challengeDuckPercent = challengeAudioDuckPercent,
                    rampGain = 1f
                )
            }
            playbackRampGain = if (fadeInMs > 0) 0f else 1f
            var playbackRef: AlarmPlaybackPlayer? = null
            val playbackStarted = AtomicBoolean(false)
            val playback = createMedia3Playback(
                mediaItem = MediaItem.fromUri(uri),
                audioAttributes = AlarmAudioRouting.media3AlarmSonificationAttributes(),
                repeatMode = if (alarm.dismissAtRingtoneEnd) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE,
                initialVolume = initialVolume,
                onReady = {
                    seekToRandomPoolOffset(alarm, playbackRef)
                    if (alarm.overrideSystemVolume) {
                        setConfiguredAlarmStreamVolume(alarm)
                    }
                    applyPlaybackGain()
                },
                onStarted = started@{
                    // Buffered audio can still be suppressed. Only isPlaying acknowledges start.
                    if (playbackRef !== alarmPlayback || !playbackStarted.compareAndSet(false, true)) {
                        return@started
                    }
                    cancelPlaybackWatchdog()
                    updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                        reasonCode = "MEDIA3_PLAYER_STARTED",
                        source = "AlarmService"
                    )
                    announceToneTitle(
                        alarm, uri,
                        defaultTone = alarm.ringtoneUri.isBlank()
                    )
                },
                onEnded = {
                    if (alarm.dismissAtRingtoneEnd) {
                        val id = currentAlarmId
                        if (id != -1L) {
                            serviceScope.launch { dismissAlarm(id) }
                        }
                    }
                },
                onError = { error ->
                    cancelPlaybackWatchdog()
                    playbackRef?.let { releasePlaybackIfCurrent(it) }
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_FAILED,
                        reasonCode = "MEDIA3_PLAYER_FAILED_${error.javaClass.simpleName}",
                        source = "AlarmService"
                    )
                    escalateMedia3PlaybackFailure(alarm)
                }
            )
            playbackRef = playback
            alarmPlayback = playback
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_REQUESTED,
                reasonCode = "MEDIA3_PLAYER_PREPARING",
                source = "AlarmService"
            )

            // If the player never starts playing (for example, a stream stuck
            // buffering with no onPlayerError), escalate before the delayed
            // backup-sound timer gets a chance to fire.
            armMedia3PlaybackWatchdog(alarm, playback, playbackStarted)

            if (fadeInMs > 0) {
                volumeJob = serviceScope.launch {
                    val steps = 50
                    val stepDelay = fadeInMs / steps
                    for (i in 1..steps) {
                        delay(stepDelay)
                        val volume = i.toFloat() / steps
                        playbackRampGain = volume
                        applyPlaybackGain()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start Media3 alarm sound; falling back to default tone", e)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "MEDIA3_PLAYER_SETUP_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
            try { alarmPlayback?.stopAndRelease() } catch (_: Exception) {}
            alarmPlayback = null
            escalateMedia3PlaybackFailure(alarm)
        }
    }

    private fun armMedia3PlaybackWatchdog(
        alarm: Alarm,
        playback: AlarmPlaybackPlayer,
        playbackStarted: AtomicBoolean,
        onStartTimeout: (() -> Unit)? = null
    ) {
        cancelPlaybackWatchdog()
        playbackWatchdogJob = serviceScope.launch {
            delay(PLAYBACK_START_TIMEOUT_MS)
            if (!playbackStarted.get() && currentAlarmId == alarm.id && alarmPlayback === playback) {
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "MEDIA3_PLAYER_STALL_TIMEOUT",
                    source = "AlarmService"
                )
                releasePlaybackIfCurrent(playback)
                if (onStartTimeout == null) {
                    escalateMedia3PlaybackFailure(alarm)
                } else {
                    onStartTimeout()
                }
            }
        }
    }

    /**
     * Falls back to the in-app tone when nothing is actually playing a few
     * seconds after Spotify was handed the alarm.
     */
    /**
     * How many media streams are playing right now.
     *
     * `isMusicActive` alone is not proof Spotify started: a podcast or
     * white-noise app the user fell asleep to keeps it true, and the alarm
     * would stay silent while the watchdog congratulated itself. Counting
     * active media configurations lets a *new* stream be distinguished from
     * one that was already running.
     */
    private fun mediaStreamsBefore(): Int {
        val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return 0
        return runCatching {
            audioManager.activePlaybackConfigurations.count {
                it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
            }
        }.getOrDefault(if (audioManager.isMusicActive) 1 else 0)
    }

    private fun armSpotifyPlaybackWatchdog(alarm: Alarm, mediaStreamsAtLaunch: Int) {
        cancelPlaybackWatchdog()
        playbackWatchdogJob = serviceScope.launch {
            delay(PLAYBACK_START_TIMEOUT_MS)
            if (currentAlarmId != alarm.id || alarmPlayback != null) return@launch
            val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
            val started = audioManager != null && mediaStreamsBefore() > mediaStreamsAtLaunch
            if (started) {
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                    reasonCode = "SPOTIFY_PLAYBACK_CONFIRMED",
                    source = "AlarmService"
                )
                return@launch
            }
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "SPOTIFY_FALLBACK",
                source = "AlarmService"
            )
            startMedia3DefaultFallback(alarm)
        }
    }

    private fun cancelPlaybackWatchdog() {
        playbackWatchdogJob?.cancel()
        playbackWatchdogJob = null
    }

    private fun escalateMedia3PlaybackFailure(alarm: Alarm) {
        cancelPlaybackWatchdog()
        forceBuiltInSpeakerForFallback = true
        val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            runCatching {
                backupSoundOriginalAlarmVolume = backupSoundOriginalAlarmVolume
                    ?: audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
                audioManager.setStreamVolume(
                    AudioManager.STREAM_ALARM,
                    audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                    0
                )
            }.onFailure { error ->
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "MEDIA3_FALLBACK_VOLUME_FAILED_${error.javaClass.simpleName}",
                    source = "AlarmService"
                )
            }
        }
        recordIncidentAsync(
            type = AlarmIncidentEvent.TYPE_AUDIO,
            status = AlarmIncidentEvent.STATUS_FAILED,
            reasonCode = "MEDIA3_FALLBACK_ROUTING_FORCED",
            source = "AlarmService"
        )
        startMedia3DefaultFallback(alarm)
    }

    private fun startMedia3DefaultFallback(alarm: Alarm) {
        cancelPlaybackWatchdog()
        recordIncidentAsync(
            type = AlarmIncidentEvent.TYPE_AUDIO,
            status = AlarmIncidentEvent.STATUS_REQUESTED,
            reasonCode = "MEDIA3_DEFAULT_FALLBACK_TO_LEGACY",
            source = "AlarmService"
        )
        startMediaPlayerAudioInternal(
            alarm.copy(
                internetRadioUrl = "",
                spotifyUri = ""
            )
        )
    }

    @AndroidXOptIn(UnstableApi::class)
    private fun createMedia3Playback(
        mediaItem: MediaItem,
        audioAttributes: androidx.media3.common.AudioAttributes,
        repeatMode: Int,
        initialVolume: Float,
        initialSeekPositionMs: Long? = null,
        onReady: () -> Unit,
        onStarted: () -> Unit = {},
        onEnded: () -> Unit,
        onError: (PlaybackException) -> Unit,
        disableVideoTracks: Boolean = false
    ): AlarmPlaybackPlayer {
        return callOnPlaybackMainThread {
            var readyReported = false
            val playerBuilder = ExoPlayer.Builder(this)
                .setLooper(Looper.getMainLooper())
            if (disableVideoTracks) {
                playerBuilder.setTrackSelector(
                    DefaultTrackSelector(this).apply {
                        parameters = buildUponParameters()
                            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                            .build()
                    }
                )
            }
            val player = playerBuilder.build().apply {
                setAudioAttributes(audioAttributes, false)
                setMediaItem(mediaItem)
                // Apply saved position before prepare/playWhenReady so READY
                // cannot race the assignment of the player adapter.
                initialSeekPositionMs?.let { seekTo(it.coerceAtLeast(0L)) }
                this.repeatMode = repeatMode
                volume = initialVolume.coerceIn(0f, 1f)
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) onStarted()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> {
                                if (!readyReported) {
                                    readyReported = true
                                    onReady()
                                }
                            }
                            Player.STATE_ENDED -> onEnded()
                            // Buffering and idle are transitions, not outcomes.
                            // The playback watchdog catches a player that stays there.
                            Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        onError(error)
                    }
                })
                prepare()
                playWhenReady = true
            }
            forcedSpeakerDevice()?.let { runCatching { player.setPreferredAudioDevice(it) } }
            Media3AlarmPlaybackPlayer(player)
        }
    }

    /**
     * The built-in speaker to force alarm output to when the user enabled
     * "use phone speakers", or null to keep default routing. Never overrides
     * system-managed hearing-aid / BLE devices.
     */
    private fun forcedSpeakerDevice(): android.media.AudioDeviceInfo? {
        val usePhoneSpeakers = forceBuiltInSpeakerForFallback ||
            preferencesManager.getCachedSettings().usePhoneSpeakers
        if (!usePhoneSpeakers) return null
        val audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return null
        val outputTypes = audioManager
            .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { it.type }
        if (!AlarmAudioRouting.shouldForceBuiltInSpeaker(usePhoneSpeakers, outputTypes)) {
            return null
        }
        return AlarmAudioRouting.builtInSpeaker(audioManager)
    }

    private fun releasePlaybackIfCurrent(playback: AlarmPlaybackPlayer) {
        try { playback.stopAndRelease() } catch (_: Exception) {}
        if (alarmPlayback === playback) {
            alarmPlayback = null
        }
    }

    private fun setConfiguredAlarmStreamVolume(alarm: Alarm) {
        val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val targetVol = (maxVol * alarm.volume / 100f).toInt().coerceIn(1, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
    }

    private fun startMediaPlayerAudioInternal(alarm: Alarm) {
        // v1.2.0: Internet radio stream. Defensive: only accept http(s) URLs so a
        // malformed setting can't crash MediaPlayer with an unknown scheme.
        val radioUrl = alarm.internetRadioUrl.trim()
        // https only: cleartext is blocked at this targetSdk, so an http stream
        // would stall until the watchdog escalated instead of failing fast.
        if (radioUrl.startsWith("https://", ignoreCase = true)) {
            try {
                val player = MediaPlayer()
                val playback = MediaPlayerAlarmPlaybackPlayer(player)
                alarmPlayback = playback
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    forcedSpeakerDevice()?.let { runCatching { player.setPreferredDevice(it) } }
                }
                player.apply {
                    setAudioAttributes(AlarmAudioRouting.alarmMusicAttributes())
                    setDataSource(radioUrl)
                    isLooping = false  // Streams don't loop
                    setOnPreparedListener { mp ->
                        mp.start()
                        updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
                        MusicPlaybackState.updateNowPlaying(
                            NowPlayingInfo(
                                title = NowPlayingTitleResolver.radioHost(radioUrl) ?: radioUrl,
                                source = NowPlayingSource.INTERNET_RADIO
                            )
                        )
                        recordIncidentAsync(
                            type = AlarmIncidentEvent.TYPE_AUDIO,
                            status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                            reasonCode = "INTERNET_RADIO_STARTED",
                            source = "AlarmService"
                        )
                        if (alarm.overrideSystemVolume) {
                            val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                            val targetVol = (maxVol * alarm.volume / 100f).toInt().coerceIn(1, maxVol)
                            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
                        }
                        // v1.11.2: if a call landed during prepareAsync, honour it.
                        playbackRampGain = 1f
                        applyPlaybackGain()
                    }
                    // Without an OnErrorListener, a stream failure (DNS, 404, codec
                    // mismatch) results in a silent alarm — fall back to the device
                    // default ringtone via the standard path below.
                    setOnErrorListener { mp, _, _ ->
                        try { playback.stopAndRelease() } catch (_: Exception) {}
                        if (alarmPlayback === playback) alarmPlayback = null
                        recordIncidentAsync(
                            type = AlarmIncidentEvent.TYPE_AUDIO,
                            status = AlarmIncidentEvent.STATUS_FAILED,
                            reasonCode = "INTERNET_RADIO_ERROR",
                            source = "AlarmService"
                        )
                        // Re-enter startAudio without the radio URL so the default
                        // ringtone path runs. Done on the service scope so the
                        // OnErrorListener returns immediately.
                        serviceScope.launch {
                            startAudio(alarm.copy(internetRadioUrl = ""))
                        }
                        true
                    }
                    prepareAsync()
                }
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_REQUESTED,
                    reasonCode = "INTERNET_RADIO_PREPARING",
                    source = "AlarmService"
                )
                return  // Radio handles playback
            } catch (e: Exception) {
                // Fall through to default audio
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "INTERNET_RADIO_SETUP_FAILED_${e.javaClass.simpleName}",
                    source = "AlarmService"
                )
                try { alarmPlayback?.stopAndRelease() } catch (_: Exception) {}
                alarmPlayback = null
            }
        }

        val uri = if (alarm.ringtoneUri.isNotBlank()) {
            runCatching { Uri.parse(alarm.ringtoneUri) }.getOrNull()
        } else {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        } ?: run {
            // Stripped-down AOSP / managed-profile devices may not report any
            // default ringtone. Don't crash — leave the alarm silent (the
            // notification + vibration + flashlight still fire) and bail out.
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SKIPPED,
                reasonCode = "NO_DEFAULT_TONE",
                source = "AlarmService"
            )
            return
        }

        try {
            val fadeInMs = alarm.gradualVolumeSeconds * 1000L
            val player = MediaPlayer()
            val playback = MediaPlayerAlarmPlaybackPlayer(player)
            alarmPlayback = playback
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                forcedSpeakerDevice()?.let { runCatching { player.setPreferredDevice(it) } }
            }
            player.apply {
                setAudioAttributes(AlarmAudioRouting.alarmSonificationAttributes())
                setDataSource(applicationContext, uri)
                // v1.4.0: "Dismiss at ringtone end" — honour a song/ringtone's
                // natural length by disabling the loop and auto-dismissing
                // when playback completes.
                isLooping = !alarm.dismissAtRingtoneEnd
                if (alarm.dismissAtRingtoneEnd) {
                    setOnCompletionListener {
                        val id = currentAlarmId
                        if (id != -1L) {
                            serviceScope.launch { dismissAlarm(id) }
                        }
                    }
                }
                prepare()

                seekToRandomPoolOffset(alarm, playback)

                if (alarm.overrideSystemVolume) {
                    val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                    val targetVol = (maxVol * alarm.volume / 100f).toInt().coerceIn(1, maxVol)
                    audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
                }

                // For a fade-in we start at 0 so the first sample isn't the loud
                // attack of the ringtone; otherwise start at full so the user
                // hears the alarm immediately at the configured level.
                // v1.11.2: callMutedAudio overrides both — a ringing call at
                // alarm fire-time keeps audio at 0 until the call ends.
                playbackRampGain = if (fadeInMs > 0) 0f else 1f
                val initialGain = alarmPlaybackGain(
                    callMuted = callMutedAudio,
                    challengeDuckingActive = challengeAudioDuckingActive,
                    challengeDuckPercent = challengeAudioDuckPercent,
                    rampGain = playbackRampGain
                )
                setVolume(initialGain, initialGain)
                start()
                updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
            }
            announceToneTitle(alarm, uri, defaultTone = alarm.ringtoneUri.isBlank())
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "MEDIA_PLAYER_STARTED",
                source = "AlarmService"
            )

            if (fadeInMs > 0) {
                volumeJob = serviceScope.launch {
                    val steps = 50
                    val stepDelay = fadeInMs / steps
                    for (i in 1..steps) {
                        delay(stepDelay)
                        // v1.11.2: the call observer takes priority; don't ramp
                        // volume during a call (it'll be restored on IDLE).
                        val volume = i.toFloat() / steps
                        playbackRampGain = volume
                        applyPlaybackGain()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start configured alarm sound; falling back to default tone", e)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "MEDIA_PLAYER_FAILED_${e.javaClass.simpleName}",
                source = "AlarmService"
            )
            try { alarmPlayback?.stopAndRelease() } catch (_: Exception) {}
            alarmPlayback = null
            // Fallback to default alarm sound
            try {
                val fallbackUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                if (fallbackUri != null) {
                    val player = MediaPlayer()
                    val playback = MediaPlayerAlarmPlaybackPlayer(player)
                    alarmPlayback = playback
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        forcedSpeakerDevice()?.let { runCatching { player.setPreferredDevice(it) } }
                    }
                    player.apply {
                        setAudioAttributes(AlarmAudioRouting.alarmSonificationAttributes())
                        setDataSource(applicationContext, fallbackUri)
                        isLooping = true
                        prepare()
                        // v1.11.2: honour an active call right out of the gate.
                        playbackRampGain = 1f
                        val gain = alarmPlaybackGain(
                            callMuted = callMutedAudio,
                            challengeDuckingActive = challengeAudioDuckingActive,
                            challengeDuckPercent = challengeAudioDuckPercent,
                            rampGain = playbackRampGain
                        )
                        setVolume(gain, gain)
                        start()
                        updateAlarmMediaSessionState(PlaybackState.STATE_PLAYING)
                    }
                    announceToneTitle(alarm, fallbackUri, defaultTone = true)
                    recordIncidentAsync(
                        type = AlarmIncidentEvent.TYPE_AUDIO,
                        status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                        reasonCode = "DEFAULT_FALLBACK_STARTED",
                        source = "AlarmService"
                    )
                }
            } catch (fallbackError: Exception) {
                // Last resort - alarm fires silently but notification is still shown
                recordIncidentAsync(
                    type = AlarmIncidentEvent.TYPE_AUDIO,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "DEFAULT_FALLBACK_FAILED_${fallbackError.javaClass.simpleName}",
                    source = "AlarmService"
                )
            }
        }
    }

    private fun seekToRandomPoolOffset(alarm: Alarm, playback: AlarmPlaybackPlayer?) {
        if (alarm.ringtonePool.isBlank() || playback == null) return
        // Dismiss-at-ringtone-end auto-dismisses when the track finishes;
        // combined with a random start offset the guaranteed ring window
        // shrinks to the ~15 s seek tail — far too short to wake anyone.
        // A pool alarm with that mode always plays from the top.
        if (alarm.dismissAtRingtoneEnd) return
        val offset = randomRingtoneStartOffsetMs(
            durationMs = playback.durationMs(),
            randomUnit = kotlin.random.Random.nextDouble()
        )
        if (offset > 0L) {
            runCatching { playback.seekTo(offset) }
        }
    }

    private fun startVibration(alarm: Alarm) {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        // Devices without a vibrator (some tablets, Wear shells, emulators) — skip silently.
        if (vibrator == null || vibrator?.hasVibrator() != true) return

        if (Build.VERSION.SDK_INT >= 36 && startEscalatingEnvelope(alarm)) {
            return
        }

        if (
            alarm.vibrationPattern != "escalating" &&
            AlarmHapticController.usesHapticOnlyProfile(alarm) &&
            startHapticOnlyCompositionLoop()
        ) {
            return
        }

        val waveform = AlarmHapticController.waveform(alarm)

        val vibrationAttributes = alarmVibrationAttributes()
        if (vibrator?.hasAmplitudeControl() == true) {
            vibrator?.vibrate(
                VibrationEffect.createWaveform(waveform.pattern, waveform.amplitudes, 0),
                vibrationAttributes
            )
        } else {
            vibrator?.vibrate(VibrationEffect.createWaveform(waveform.pattern, 0), vibrationAttributes)
        }
    }

    @androidx.annotation.RequiresApi(36)
    private fun startEscalatingEnvelope(alarm: Alarm): Boolean {
        val activeVibrator = vibrator ?: return false
        val plan = AlarmHapticController.escalatingEnvelope(alarm) ?: return false
        return runCatching {
            if (!activeVibrator.areEnvelopeEffectsSupported()) return@runCatching false
            val builder = VibrationEffect.BasicEnvelopeBuilder()
                .setInitialSharpness(plan.initialSharpness)
            plan.points.forEach { point ->
                builder.addControlPoint(point.intensity, point.sharpness, point.durationMillis)
            }
            val repeatingEffect = VibrationEffect.createRepeatingEffect(builder.build())
            activeVibrator.vibrate(
                repeatingEffect,
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)
            )
            true
        }.getOrDefault(false)
    }

    private fun startHapticOnlyCompositionLoop(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val activeVibrator = vibrator ?: return false
        if (!activeVibrator.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_TICK,
                VibrationEffect.Composition.PRIMITIVE_CLICK
            )
        ) {
            return false
        }

        val vibrationAttributes = alarmVibrationAttributes()
        hapticOnlyJob?.cancel()
        hapticOnlyJob = serviceScope.launch {
            while (isActive) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.55f, 180)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.78f, 620)
                    .compose()
                activeVibrator.vibrate(effect, vibrationAttributes)
                delay(AlarmHapticController.HAPTIC_ONLY_COMPOSITION_INTERVAL_MS)
            }
        }
        return true
    }

    private fun alarmVibrationAttributes(): AudioAttributes {
        return AlarmAudioRouting.alarmSonificationAttributes()
    }

    /**
     * The next AlarmManager occurrence must already be armed. Persist a
     * track that truly entered onIsPlaying=true before releasing Media3.
     * A failed checkpoint does not cancel the successfully armed snooze.
     */
    private fun saveSnoozedMusicPosition(
        alarm: Alarm, sourceFireId: String, targetAt: Long
    ) {
        if (targetAt <= 0L || !alarm.randomMusicEnabled ||
            activeProductionTestSessionId != null) return
        val active = activeMusicPlayback.get() ?: return
        if (active.alarmId != alarm.id || active.fireId != sourceFireId ||
            active.playback !== alarmPlayback) return
        val now = System.currentTimeMillis()
        val mode = AlarmSnoozeMusicModeStore.get(this, alarm.id)
        val position = runCatching { active.playback.positionMs() }.getOrNull()
        val checkpoint = SnoozeMusicRestoreCheckpoint(
            alarmId = alarm.id,
            sourceFireId = sourceFireId,
            nextFireId = AlarmIncidentEvent.fireIdFor(alarm.id, targetAt),
            uri = active.uri,
            positionMs = position,
            playlistId = active.playlistId,
            mode = mode,
            recordedAtMs = now,
            expiresAtMs = minOf(
                targetAt + 5 * 60_000L,
                now + SnoozeMusicRestoreCheckpoint.MAX_CHECKPOINT_TTL_MS
            )
        )
        if (!SnoozeMusicRestoreStore.save(this, checkpoint)) {
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_AUDIO,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "U4_SNOOZE_CHECKPOINT_UNAVAILABLE",
                source = "AlarmService"
            )
        }
    }

    private suspend fun snoozeAlarm(
        alarmId: Long,
        requestedFireId: String,
        customMinutes: Int? = null,
        snoozeAtMillis: Long? = null
    ) {
        fun acknowledge(accepted: Boolean, reason: String, target: Long = 0L) {
            lastSnoozeResponse.set(
                SnoozeResponse(alarmId, requestedFireId, accepted, target, reason)
            )
        }

        // Reject stale actions. An overlapping alarm must not be torn down by
        // a late snooze from the full-screen UI for the previous occurrence.
        if (currentAlarmId != alarmId || currentFireId != requestedFireId) {
            acknowledge(false, "SNOOZE_STALE_FIRE")
            return
        }
        val alarm = repository.getById(alarmId)?.sanitized()
        if (alarm == null) {
            recordIncident(
                type = AlarmIncidentEvent.TYPE_USER_ACTION,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "SNOOZE_ALARM_ROW_MISSING",
                source = "AlarmService",
                alarmId = alarmId
            )
            acknowledge(false, "SNOOZE_ALARM_ROW_MISSING")
            return
        }

        val capOutcome = SnoozeCapPolicy.outcomeFor(alarm, currentSnoozeCount)
        if (capOutcome == SnoozeCapOutcome.REFUSE) {
            recordIncident(
                type = AlarmIncidentEvent.TYPE_USER_ACTION,
                status = AlarmIncidentEvent.STATUS_SKIPPED,
                reasonCode = "SNOOZE_CAP_REACHED",
                source = "AlarmService",
                alarmId = alarmId
            )
            refreshFiringNotification(alarm)
            acknowledge(false, "SNOOZE_CAP_REACHED")
            return
        }

        val previousScheduledAt = currentScheduledAt
        val previousFireId = currentFireId
        val nextCount = currentSnoozeCount + 1
        val snoozeStartedAt = System.currentTimeMillis()
        val targetAt = if (capOutcome == SnoozeCapOutcome.AUTO_DISMISS) {
            0L
        } else {
            val effectiveMinutes =
                if (alarm.progressiveSnooze && customMinutes == null && snoozeAtMillis == null) {
                    (alarm.snoozeDurationMinutes - nextCount).coerceAtLeast(1)
                } else {
                    (customMinutes ?: alarm.snoozeDurationMinutes).coerceAtLeast(1)
                }
            (snoozeAtMillis ?: snoozeStartedAt + effectiveMinutes * 60_000L)
                .coerceAtLeast(snoozeStartedAt + 1_000L)
        }

        // Arm the next occurrence BEFORE touching current audio, vibration,
        // snooze count, or the activity. A failed registration must leave the
        // current alarm ringing and the user able to retry or dismiss it.
        if (capOutcome != SnoozeCapOutcome.AUTO_DISMISS) {
            val registered = alarmScheduler.scheduleSnoozeAt(alarm, targetAt)
            if (!registered) {
                recordIncident(
                    type = AlarmIncidentEvent.TYPE_USER_ACTION,
                    status = AlarmIncidentEvent.STATUS_FAILED,
                    reasonCode = "SNOOZE_SCHEDULE_NOT_ARMED",
                    source = "AlarmService",
                    alarmId = alarm.id
                )
                acknowledge(false, "SNOOZE_SCHEDULE_NOT_ARMED", targetAt)
                return
            }
        }

        // Record a valid playback checkpoint before stopAlarmPlayback()
        // releases the Media3 player, without risking the armed snooze.
        if (capOutcome != SnoozeCapOutcome.AUTO_DISMISS) {
            saveSnoozedMusicPosition(alarm, previousFireId, targetAt)
        }
        // The OS has accepted the next occurrence at this point. Any
        // remaining bookkeeping failure is nonfatal to the scheduled alarm.
        // Always clear the old firing state and acknowledge the registered
        // target, even if a webhook, history write, or notification throws.
        try {
            val stillCurrent = currentAlarmId == alarmId && currentFireId == requestedFireId
            if (stillCurrent) {
                SnoozeCountdownReceiver.cancel(this)
                autoSilenceJob?.cancel()
                backupSoundJob?.cancel()
                flashlightJob?.cancel()
                volumeJob?.cancel()
                stopAlarmPlayback()
            }

            if (alarm.guardianEnabled) {
                WorkManager.getInstance(applicationContext)
                    .cancelUniqueWork("guardian_${alarm.id}")
            }

            val webhookEvent: WebhookEvent
            if (capOutcome == SnoozeCapOutcome.AUTO_DISMISS) {
                recordEvent(alarm, AlarmEvent.ACTION_DISMISSED)
                recordIncident(
                    type = AlarmIncidentEvent.TYPE_USER_ACTION,
                    status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                    reasonCode = "MAX_SNOOZE_DISMISSED",
                    source = "AlarmService",
                    alarmId = alarm.id
                )
                if (AlarmPostDismissController.shouldScheduleWakeConfirmation(alarm)) {
                    scheduleWakeConfirmation(
                        alarm = alarm, fireId = previousFireId,
                        scheduledAt = previousScheduledAt
                    )
                }
                clearAlarmRuntimeState(alarmId)
                alarmScheduler.handleAlarmFired(alarmId, previousScheduledAt)
                webhookEvent = WebhookEvent.AlarmDismissed
            } else {
                persistSnoozeCount(alarmId, nextCount)
                runCatching {
                    SnoozeCountdownReceiver.schedule(
                        context = this@AlarmService,
                        startAtMillis = snoozeStartedAt,
                        endAtMillis = targetAt
                    )
                }.onFailure { error ->
                    android.util.Log.e(TAG, "Could not show snooze countdown", error)
                }
                recordEvent(alarm, AlarmEvent.ACTION_SNOOZED)
                recordIncident(
                    type = AlarmIncidentEvent.TYPE_USER_ACTION,
                    status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                    reasonCode = "SNOOZED_ARMED",
                    source = "AlarmService",
                    alarmId = alarm.id
                )
                webhookEvent = WebhookEvent.AlarmSnoozed
            }

            webhookService.fireAsync(
                event = webhookEvent,
                alarmId = alarm.id,
                label = alarm.label,
                timeFormatted = wireAlarmTime(alarm),
                scheduledForMillis = previousScheduledAt.takeIf { it > 0L },
                fireId = previousFireId
            )
            AlarmBroadcastContract.send(
                this, AlarmBroadcastContract.ACTION_ALARM_SNOOZED,
                alarmId = alarm.id, label = alarm.label,
                displayTime = wireAlarmTime(alarm), fireId = previousFireId
            )
            wearNextAlarmBridge.publishAlarmIdle(alarm.id)
        } catch (error: Exception) {
            android.util.Log.e(TAG, "Snooze was armed; an ancillary action failed", error)
            recordIncidentAsync(
                type = AlarmIncidentEvent.TYPE_USER_ACTION,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "SNOOZE_ARMED_POSTWORK_${error.javaClass.simpleName}",
                source = "AlarmService",
                alarmId = alarmId
            )
        } finally {
            // A second alarm could have preempted us during the suspending
            // history/event writes. Never stop, clear, or close its Service.
            val belongsToThisFire =
                currentAlarmId == alarmId && currentFireId == requestedFireId
            if (belongsToThisFire) {
                currentSnoozeCount = if (capOutcome == SnoozeCapOutcome.AUTO_DISMISS) 0 else nextCount
                currentAlarmId = -1
                currentFireId = ""
                activeAlarm.updateAndGet { snapshot ->
                    if (snapshot?.alarmId == alarmId && snapshot.fireId == requestedFireId) null
                    else snapshot
                }
            }
            acknowledge(
                true,
                if (targetAt > 0L) "SNOOZE_ARMED" else "SNOOZE_CAP_AUTO_DISMISS",
                targetAt
            )
            if (belongsToThisFire) {
                if (isForeground.compareAndSet(true, false)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
                stopSelf()
            }
        }
    }

    private suspend fun dismissAlarm(
        alarmId: Long,
        challengeRetryCount: Int = 0,
        challengeSolveTimeMs: Long = 0L
    ) {
        if (activeProductionTestSessionId != null) {
            // Defense in depth for a late ringtone-completion or other
            // internal dismiss callback. A B2 test must not write a real
            // alarm event, snooze count, next trigger, or external action.
            ProductionTestAlarmScheduler.cancel(this)
            stopProductionTestPlayback()
            return
        }
        SnoozeCountdownReceiver.cancel(this)
        autoSilenceJob?.cancel()
        backupSoundJob?.cancel()
        flashlightJob?.cancel()
        volumeJob?.cancel()
        stopAlarmPlayback()
        val alarm = repository.getById(alarmId)?.sanitized()
        if (alarm != null) {
            val wakeConfirmFireId = currentFireId.ifBlank {
                AlarmIncidentEvent.fireIdFor(alarm.id, currentScheduledAt)
            }
            val wakeConfirmScheduledAt = currentScheduledAt
            recordEvent(
                alarm = alarm,
                action = AlarmEvent.ACTION_DISMISSED,
                challengeRetryCount = challengeRetryCount,
                challengeSolveTimeMs = challengeSolveTimeMs
            )
            recordIncident(
                type = AlarmIncidentEvent.TYPE_USER_ACTION,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "DISMISSED",
                source = "AlarmService",
                alarmId = alarm.id
            )
            clearAlarmRuntimeState(alarmId)
            currentSnoozeCount = 0
            currentAlarmId = -1
            activeAlarm.set(null)

            // F8: Webhook on dismiss (fire-and-forget on its own scope)
            webhookService.fireAsync(
                event = WebhookEvent.AlarmDismissed,
                alarmId = alarm.id,
                label = alarm.label,
                timeFormatted = wireAlarmTime(alarm),
                scheduledForMillis = wakeConfirmScheduledAt.takeIf { it > 0L },
                fireId = wakeConfirmFireId
            )
            AlarmBroadcastContract.send(
                this, AlarmBroadcastContract.ACTION_ALARM_DISMISSED,
                alarmId = alarm.id, label = alarm.label,
                displayTime = wireAlarmTime(alarm), fireId = wakeConfirmFireId
            )

            // v1.15.1: Per-alarm dismiss action (AlarmKit pattern)
            dismissActionExecutor.executeAsync(alarm)

            // F11: TTS morning announcement
            if (AlarmPostDismissController.shouldSpeakMorningAnnouncement(alarm)) {
                speakMorningAnnouncement()
            }

            // F12: Morning briefing screen
            showMorningBriefing(alarm)

            // F5: Post-alarm wake confirmation
            if (AlarmPostDismissController.shouldScheduleWakeConfirmation(alarm)) {
                scheduleWakeConfirmation(
                    alarm = alarm,
                    fireId = wakeConfirmFireId,
                    scheduledAt = wakeConfirmScheduledAt
                )
            }

            // v1.2.0: Cancel guardian if active (alarm was dismissed in time)
            WorkManager.getInstance(applicationContext).cancelUniqueWork("guardian_${alarm.id}")
        } else {
            recordIncident(
                type = AlarmIncidentEvent.TYPE_USER_ACTION,
                status = AlarmIncidentEvent.STATUS_FAILED,
                reasonCode = "DISMISS_ALARM_ROW_MISSING",
                source = "AlarmService",
                alarmId = alarmId
            )
            clearAlarmRuntimeState(alarmId)
            currentSnoozeCount = 0
            currentAlarmId = -1
            activeAlarm.set(null)
        }
        alarmScheduler.handleAlarmFired(alarmId, currentScheduledAt)
        wearNextAlarmBridge.publishAlarmIdle(alarmId)
        if (isForeground.compareAndSet(true, false)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    // F11: TTS morning announcement
    //
    // Shutdown is driven by [UtteranceProgressListener] (onDone/onError/onStop)
    // rather than a serviceScope.delay-based timer. The previous approach
    // relied on a coroutine launched in serviceScope; when the service was
    // destroyed within 8 s of dismiss (which is the common case — dismiss
    // immediately stops the service) the cleanup coroutine was cancelled
    // before it could call `tts.shutdown()`, leaking the TTS engine.
    //
    // Hard 30 s safety net is scheduled via the AppContext-bound
    // ScheduledExecutorService below (independent of serviceScope) so a
    // pathological TTS backend never holds the engine forever.
    private fun speakMorningAnnouncement() {
        // The spoken clock stays 12-hour whatever the display setting says:
        // a text-to-speech engine reads "seven oh five" naturally and
        // "oh seven hundred" badly.
        val now = java.time.LocalTime.now()
        val text = AlarmPostDismissController.morningAnnouncementText(
            template = getString(R.string.briefing_spoken_time_and_date),
            spokenTime = AlarmTimeFormatter.format(now.hour, now.minute, is24Hour = false),
            now = now
        )

        val ttsRef = java.util.concurrent.atomic.AtomicReference<TextToSpeech?>()
        val safetyCancel = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.ScheduledFuture<*>?>()
        val safetyExecutor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "AlarmTtsSafety").apply { isDaemon = true }
        }

        fun shutdownAll() {
            try { safetyCancel.getAndSet(null)?.cancel(false) } catch (_: Exception) {}
            try { ttsRef.getAndSet(null)?.shutdown() } catch (_: Exception) {}
            try { safetyExecutor.shutdownNow() } catch (_: Exception) {}
        }

        val listener = TextToSpeech.OnInitListener { status ->
            if (status != TextToSpeech.SUCCESS) {
                shutdownAll()
                return@OnInitListener
            }
            val tts = ttsRef.get() ?: return@OnInitListener
            tts.setOnUtteranceProgressListener(
                object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { shutdownAll() }
                    @Deprecated("legacy", ReplaceWith(""))
                    override fun onError(utteranceId: String?) { shutdownAll() }
                    override fun onError(utteranceId: String?, errorCode: Int) { shutdownAll() }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) { shutdownAll() }
                }
            )
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "morning_announcement")
            // Hard cap: even if the TTS engine never reports completion (some
            // OEM impls swallow callbacks) we won't leak past 30 s.
            safetyCancel.set(
                safetyExecutor.schedule({ shutdownAll() }, 30, java.util.concurrent.TimeUnit.SECONDS)
            )
        }
        // v1.5.1: TextToSpeech constructor can throw on stripped-down AOSP or
        // managed-profile devices with no TTS engine installed. Don't crash
        // the service — the alarm is already dismissed, announcement is
        // best-effort.
        try {
            ttsRef.set(TextToSpeech(applicationContext, listener))
        } catch (_: Exception) {
            shutdownAll()
        }
    }

    // F12: Launch morning briefing Activity
    private fun showMorningBriefing(alarm: Alarm) {
        val settings = preferencesManager.getCachedSettings()
        if (!AlarmPostDismissController.shouldShowMorningBriefing(settings)) return

        val hasLocation = settings.lastKnownLatitude != 0.0 || settings.lastKnownLongitude != 0.0
        val cachedWeather = if (settings.showWeatherOnDashboard) {
            weatherRepository.getCachedWeather(
                latitude = settings.lastKnownLatitude.takeIf { hasLocation },
                longitude = settings.lastKnownLongitude.takeIf { hasLocation }
            )
        } else {
            null
        }
        val events = if (settings.showCalendarOnDashboard) {
            calendarRepository.getTodayEvents().getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val payload = AlarmPostDismissController.morningBriefingPayload(
            alarm = alarm,
            is24Hour = preferencesManager.getCachedSettings().is24HourFormat,
            weather = AlarmPostDismissController.cachedWeatherSummary(
                weather = cachedWeather,
                describeCode = { code -> getString(WeatherCodes.describeRes(code)) }
            ),
            nextEvent = AlarmPostDismissController.nextCalendarEventSummary(
                events = events,
                untitledLabel = getString(R.string.briefing_calendar_event),
                allDayTemplate = getString(R.string.briefing_calendar_all_day),
                atTemplate = getString(R.string.briefing_calendar_at),
                is24Hour = preferencesManager.getCachedSettings().is24HourFormat
            )
        )

        val intent = Intent(this, MorningBriefingActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MorningBriefingActivity.EXTRA_TIME, payload.time)
            putExtra(MorningBriefingActivity.EXTRA_DATE, payload.date)
            putExtra(MorningBriefingActivity.EXTRA_WEATHER, payload.weather)  // Weather cached separately
            putExtra(MorningBriefingActivity.EXTRA_NEXT_EVENT, payload.nextEvent)
            putExtra(MorningBriefingActivity.EXTRA_ROUTINE, payload.routine)
        }
        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "Post-dismiss summary could not be shown", it) }
    }

    // F5: Schedule wake confirmation via WorkManager. Clamp the configured
    // delay to a sane minimum so a value of 0 (or a negative one resulting
    // from a corrupt setting) doesn't fire the worker the same instant we
    // dismissed — which would race the worker's prompt against the morning
    // briefing animation.
    private fun scheduleWakeConfirmation(
        alarm: Alarm,
        fireId: String,
        scheduledAt: Long,
        refireCount: Int = currentWakeConfirmRefireCount
    ) {
        val plan = AlarmPostDismissController.wakeConfirmationPlan(
            alarm = alarm,
            fireId = fireId,
            scheduledAt = scheduledAt,
            refireCount = refireCount
        )
        val request = OneTimeWorkRequestBuilder<WakeConfirmWorker>()
            .setInitialDelay(plan.delayMinutes, TimeUnit.MINUTES)
            .setInputData(plan.inputData)
            .addTag(plan.tag)
            .build()
        WorkManager.getInstance(applicationContext)
            .enqueueUniqueWork(
                plan.uniqueWorkName,
                ExistingWorkPolicy.REPLACE,
                request
            )
        recordIncidentAsync(
            type = AlarmIncidentEvent.TYPE_WAKE_CONFIRM,
            status = AlarmIncidentEvent.STATUS_REQUESTED,
            reasonCode = "WAKE_CONFIRM_SCHEDULED",
            source = "AlarmService",
            alarmId = alarm.id,
            fireId = fireId,
            scheduledAt = scheduledAt
        )
    }

    /**
     * The time as this phone shows it, for a notification a person reads.
     *
     * Follows the device locale, so a Japanese phone gets the Japanese
     * meridiem and the ringing notification matches the alarm card that
     * launched it. Deliberately not the same function as [wireAlarmTime].
     */
    private fun displayAlarmTime(alarm: Alarm): String = AlarmTimeFormatter.format(
        alarm.time.hour,
        alarm.time.minute,
        preferencesManager.getCachedSettings().is24HourFormat
    )

    /**
     * The time as it goes out over a webhook payload or a broadcast extra.
     *
     * Pinned to Locale.US on purpose: this is a value another system parses or
     * matches on, and it must not change shape when the phone's language does.
     * Anything a person reads should call [displayAlarmTime] instead.
     */
    private fun wireAlarmTime(alarm: Alarm): String {
        val time = alarm.time
        return if (preferencesManager.getCachedSettings().is24HourFormat) {
            String.format(Locale.US, "%02d:%02d", time.hour, time.minute)
        } else {
            val h = if (time.hour % 12 == 0) 12 else time.hour % 12
            val amPm = if (time.hour < 12) "AM" else "PM"
            String.format(Locale.US, "%d:%02d %s", h, time.minute, amPm)
        }
    }

    /**
     * Completes the lifecycle of an alarm that was still ringing when a
     * different alarm's ACTION_START_ALARM preempted it: records the missed
     * outcome with the *preempted* fire's identifiers (the service fields
     * already hold the new alarm's) and re-arms the next occurrence.
     */
    private suspend fun finalizePreemptedAlarm(
        alarmId: Long,
        scheduledAt: Long,
        firedAt: Long,
        snoozeCount: Int,
        fireId: String
    ) {
        try {
            val alarm = repository.getById(alarmId)
            if (alarm != null) {
                eventRepository.record(
                    AlarmFireDismissContract.alarmEvent(
                        alarm = alarm,
                        scheduledAt = scheduledAt,
                        firedAt = firedAt,
                        action = AlarmEvent.ACTION_MISSED,
                        actionAt = System.currentTimeMillis(),
                        challengeRetryCount = 0,
                        challengeSolveTimeMs = 0L,
                        snoozeCount = snoozeCount
                    )
                )
            }
            alarmIncidentRepository.recordAsync(
                alarmId = alarmId,
                fireId = fireId.ifBlank { AlarmIncidentEvent.fireIdFor(alarmId, scheduledAt) },
                scheduledAt = scheduledAt,
                type = AlarmIncidentEvent.TYPE_FOREGROUND_SERVICE,
                status = AlarmIncidentEvent.STATUS_SUCCEEDED,
                reasonCode = "PREEMPTED_BY_OVERLAPPING_ALARM",
                source = "AlarmService"
            )
            clearAlarmRuntimeState(alarmId)
            alarmScheduler.handleAlarmFired(alarmId, scheduledAt)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to finalize preempted alarm $alarmId", e)
        }
    }

    private suspend fun recordEvent(
        alarm: Alarm,
        action: String,
        challengeRetryCount: Int = 0,
        challengeSolveTimeMs: Long = 0L
    ) {
        eventRepository.record(
            AlarmFireDismissContract.alarmEvent(
                alarm = alarm,
                scheduledAt = currentScheduledAt,
                firedAt = alarmFiredAt,
                action = action,
                actionAt = System.currentTimeMillis(),
                challengeRetryCount = challengeRetryCount,
                challengeSolveTimeMs = challengeSolveTimeMs,
                snoozeCount = currentSnoozeCount
            )
        )
    }

    private fun recordIncidentAsync(
        type: String,
        status: String,
        reasonCode: String,
        source: String,
        alarmId: Long = currentAlarmId,
        fireId: String = currentFireId,
        scheduledAt: Long = currentScheduledAt
    ) {
        if (alarmId <= 0L || activeProductionTestSessionId != null) return
        // Repository-owned scope: records issued right before stopSelf()
        // must not race serviceScope.cancel() in onDestroy().
        alarmIncidentRepository.recordAsync(
            alarmId = alarmId,
            fireId = fireId.ifBlank { AlarmIncidentEvent.fireIdFor(alarmId, scheduledAt) },
            scheduledAt = scheduledAt,
            type = type,
            status = status,
            reasonCode = reasonCode,
            source = source
        )
    }

    private suspend fun recordIncident(
        type: String,
        status: String,
        reasonCode: String,
        source: String,
        alarmId: Long = currentAlarmId,
        fireId: String = currentFireId,
        scheduledAt: Long = currentScheduledAt
    ) {
        if (alarmId <= 0L || activeProductionTestSessionId != null) return
        alarmIncidentRepository.record(
            alarmId = alarmId,
            fireId = fireId.ifBlank { AlarmIncidentEvent.fireIdFor(alarmId, scheduledAt) },
            scheduledAt = scheduledAt,
            type = type,
            status = status,
            reasonCode = reasonCode,
            source = source
        )
    }

    private fun readPersistedSnoozeCount(alarmId: Long): Int =
        AlarmRuntimeState.snoozeCount(this, alarmId)

    private fun persistSnoozeCount(alarmId: Long, count: Int) =
        AlarmRuntimeState.setSnoozeCount(this, alarmId, count)

    private fun clearAlarmRuntimeState(alarmId: Long) =
        AlarmRuntimeState.clear(this, alarmId)

    private fun showMissedNotification(alarm: Alarm, autoSilenceMinutes: Long = DEFAULT_AUTO_SILENCE_MINUTES) {
        val nm = getSystemService(NotificationManager::class.java)
        val timeStr = displayAlarmTime(alarm)
        val label = AlarmPublicText.requiredAlarmLabel(
            label = alarm.label,
            hideLabel = preferencesManager.getCachedSettings().hideAlarmLabelsOnPublicSurfaces
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(LocaleRuntimeTextBridge.text(this, R.string.notif_missed_title))
            .setContentText(
                LocaleRuntimeTextBridge.formatted(
                    this,
                    R.string.notif_missed_auto_silenced,
                    label,
                    timeStr,
                    autoSilenceMinutes
                )
            )
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .build()
        nm.notify(MISSED_NOTIFICATION_ID, notification)
    }

    private fun startFlashlightStrobe(plan: AlarmFlashlightStrobePlan) {
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return
            flashlightJob = serviceScope.launch {
                try {
                    while (isActive) {
                        try {
                            cameraManager.setTorchMode(cameraId, true)
                            delay(plan.onMillis)
                            cameraManager.setTorchMode(cameraId, false)
                            delay(plan.offMillis)
                        } catch (_: Exception) {
                            // Sensor access revoked mid-strobe (rare but possible
                            // when the user opens the Camera app during an alarm).
                            break
                        }
                    }
                } finally {
                    // v1.5.1: Always ensure the torch ends up OFF, even if the
                    // loop broke after a successful "on" call.
                    try { cameraManager.setTorchMode(cameraId, false) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    private fun stopAlarmPlayback() {
        musicProgressJob?.cancel()
        musicProgressJob = null
        musicStopDeadlineMillis = null
        PlaybackProgressState.alarm(null)
        musicStopJob?.cancel()
        musicStopJob = null
        musicStopDeadlineArmed.set(false)
        musicSessionGeneration.incrementAndGet()
        musicTrackEpoch.incrementAndGet()
        activeMusicSession.set(null)
        activeMusicPlayback.set(null)
        failedMusicUris.clear()
        consecutiveMusicFailures.set(0)
        nowPlayingTitleEpoch.incrementAndGet()
        MusicPlaybackState.updateTitle(null)
        OnCallDndOverride.end(this)
        volumeJob?.cancel()
        volumeJob = null
        playbackWatchdogJob?.cancel()
        playbackWatchdogJob = null
        hapticOnlyJob?.cancel()
        hapticOnlyJob = null
        releaseAlarmMediaSession()
        restoreBackupSoundVolume()
        flashlightJob?.cancel()
        flashlightJob = null
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            cm.cameraIdList.firstOrNull()?.let { cm.setTorchMode(it, false) }
        } catch (_: Exception) {}
        try {
            alarmPlayback?.stopAndRelease()
        } catch (_: Exception) { /* already released */ }
        alarmPlayback = null
        vibrator?.cancel()
        vibrator = null
        unregisterCallObserver()
        callMutedAudio = false
        forceBuiltInSpeakerForFallback = false
        challengeAudioDuckingActive = false
        challengeAudioDuckPercent = 35
        playbackRampGain = 1f
    }

    /**
     * v1.11.2 (roadmap N2): Register the platform-appropriate call-state
     * observer so a ringing or in-progress phone call mutes the alarm audio
     * without tearing down the rest of the alarm session.
     *
     * Permission note: `TelephonyCallback.CallStateListener` (API 31+) and
     * `PhoneStateListener.onCallStateChanged` (pre-31) both report the bare
     * state value with no permission needed. Only the optional incoming
     * number argument requires `READ_PHONE_STATE`, which we never read.
     *
     * Failure modes (no TelephonyManager on tablets without telephony,
     * `SecurityException` from stripped OEM builds, work-profile constraints)
     * are swallowed — the listener is best-effort and the alarm still rings.
     */
    private fun registerCallObserver() {
        val telephony = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (telephonyCallback != null) return
                val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        applyCallStateMute(state)
                    }
                }
                telephonyCallback = callback
                telephony.registerTelephonyCallback(mainExecutor, callback)
            } else {
                @Suppress("DEPRECATION")
                if (legacyPhoneStateListener != null) return
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Pre-API-31 fallback")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        applyCallStateMute(state)
                    }
                }
                @Suppress("DEPRECATION")
                legacyPhoneStateListener = listener
                @Suppress("DEPRECATION")
                telephony.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Call-state observer registration failed; alarm will not auto-mute on calls", e)
            telephonyCallback = null
            legacyPhoneStateListener = null
        }
    }

    private fun unregisterCallObserver() {
        val telephony = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephonyCallback?.let { cb ->
                try { telephony?.unregisterTelephonyCallback(cb) } catch (_: Exception) {}
            }
            telephonyCallback = null
        } else {
            @Suppress("DEPRECATION")
            legacyPhoneStateListener?.let { listener ->
                try {
                    @Suppress("DEPRECATION")
                    telephony?.listen(listener, PhoneStateListener.LISTEN_NONE)
                } catch (_: Exception) {}
            }
            @Suppress("DEPRECATION")
            legacyPhoneStateListener = null
        }
    }

    /**
     * Volume side-effect for a call-state change. Uses player-local volume
     * (per-player attenuation, 0..1) rather than touching the system
     * STREAM_ALARM volume so we don't fight the gradual-volume coroutine or
     * surprise the user post-call. Vibration is intentionally left alone —
     * tactile wake cues don't interrupt the call audio.
     */
    private fun applyCallStateMute(state: Int) {
        val onCall = state == TelephonyManager.CALL_STATE_OFFHOOK ||
            state == TelephonyManager.CALL_STATE_RINGING
        if (onCall && !callMutedAudio) {
            callMutedAudio = true
            applyPlaybackGain()
        } else if (!onCall && callMutedAudio) {
            callMutedAudio = false
            applyPlaybackGain()
        }
    }

    private fun applyPlaybackGain() {
        val gain = alarmPlaybackGain(
            callMuted = callMutedAudio,
            challengeDuckingActive = challengeAudioDuckingActive,
            challengeDuckPercent = challengeAudioDuckPercent,
            rampGain = playbackRampGain
        )
        try { alarmPlayback?.setVolume(gain, gain) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        autoSilenceJob?.cancel()
        backupSoundJob?.cancel()
        flashlightJob?.cancel()
        stopAlarmPlayback()
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

}
