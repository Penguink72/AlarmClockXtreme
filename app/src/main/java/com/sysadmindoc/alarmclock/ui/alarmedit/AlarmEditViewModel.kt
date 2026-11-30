package com.sysadmindoc.alarmclock.ui.alarmedit

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sysadmindoc.alarmclock.R
import com.sysadmindoc.alarmclock.data.model.Alarm
import com.sysadmindoc.alarmclock.data.model.ShiftPattern
import com.sysadmindoc.alarmclock.data.repository.AlarmRepository
import com.sysadmindoc.alarmclock.data.repository.MusicLibraryRepository
import com.sysadmindoc.alarmclock.domain.AlarmScheduler
import com.sysadmindoc.alarmclock.domain.LocationDismissPolicy
import com.sysadmindoc.alarmclock.domain.AlarmSnoozeMusicModeStore
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopPrefs
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopRule
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopMode
import com.sysadmindoc.alarmclock.domain.AlarmMusicStopPolicy
import com.sysadmindoc.alarmclock.domain.AlarmSchedulingOutcome
import com.sysadmindoc.alarmclock.domain.NextAlarmCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject

data class AlarmEditUiState(
    val hour: Int = 9,
    val minute: Int = 0,
    val label: String = "",
    val repeatDays: Set<DayOfWeek> = emptySet(),
    val ringtoneUri: String = "",
    val vibrationEnabled: Boolean = true,
    val vibrationIntensity: Int = 2,
    val volume: Int = 100,
    val overrideSystemVolume: Boolean = true,
    val gradualVolumeSeconds: Int = 60,
    val snoozeDurationMinutes: Int = 10,
    val maxSnoozeCount: Int = 3,
    val showOnLockScreen: Boolean = true,
    val challengeType: String = "NONE",
    val group: String = "",
    val flashWake: Boolean = false,
    val vibrationPattern: String = "default",
    val isEditing: Boolean = false,
    val isSaving: Boolean = false,
    val saveError: String? = null,
    val isEnabled: Boolean = true,
    val createdAt: Long = 0,
    val is24HourFormat: Boolean = false,
    val notFound: Boolean = false,
    // F3: TTS morning announcement
    val ttsEnabled: Boolean = false,
    // F4: Walk-steps challenge
    val walkStepsRequired: Int = 30,
    // Squat challenge
    val requiredSquats: Int = 10,
    // F5: Wake confirmation
    val wakeConfirmEnabled: Boolean = false,
    val wakeConfirmDelayMinutes: Int = 10,
    // F6: Smart alarm (light-sleep detection)
    val smartAlarmEnabled: Boolean = false,
    val smartAlarmWindowMinutes: Int = 30,
    // F13: Holiday skip
    val skipOnHolidays: Boolean = false,
    // F7: NFC tag challenge
    val nfcTagId: String = "",
    // F8: Barcode challenge
    val barcodeValue: String = "",
    // F14: Spotify ringtone
    val spotifyUri: String = "",
    // Fires once the alarm is dismissed: NONE, WEBHOOK, HUE_SCENE or BROADCAST.
    val dismissActionType: String = "NONE",
    val dismissActionPayload: String = "",
    // F15: Philips Hue sunrise
    val hueEnabled: Boolean = false,
    val huePreWakeMinutes: Int = 30,
    // F16: Photo match challenge
    val photoMatchUri: String = "",
    // v1.2.0 new features
    val challengeChain: String = "",
    val progressiveSnooze: Boolean = false,
    val backupSoundEnabled: Boolean = false,
    val backupSoundDelaySec: Int = 40,
    val sunriseSimulation: Boolean = false,
    val sunriseMinutes: Int = 15,
    val specificDate: String = "",
    val profileName: String = "",
    val earlyDismissMinutes: Int = 0,
    val guardianEnabled: Boolean = false,
    val guardianPhone: String = "",
    val guardianDelaySec: Int = 300,
    val locationDismissEnabled: Boolean = false,
    val locationDismissLat: Double = 0.0,
    val locationDismissLng: Double = 0.0,
    val locationDismissRadius: Int = 100,
    val wifiDismissSsid: String = "",
    val internetRadioUrl: String = "",
    val flashlightStrobe: Boolean = false,
    val morningRoutine: String = "",
    // v1.4.0: Hardware button action during firing (NONE/SNOOZE/DISMISS)
    val hardwareButtonAction: String = "NONE",
    // v1.4.0: Auto-dismiss when the chosen ringtone finishes naturally
    val dismissAtRingtoneEnd: Boolean = false,
    // v1.10.3: Require a deliberate hold before dismiss on the firing screen
    val holdToDismissEnabled: Boolean = false,
    // v1.4.0: Random ringtone pool (comma-separated URIs)
    val ringtonePool: String = "",
    val randomMusicEnabled: Boolean = false,
    val musicStopRule: AlarmMusicStopRule = AlarmMusicStopRule(),
    // v1.5.0: Sunrise/sunset-relative firing (minutes offset; 0 = use fixed time)
    val solarOffsetMinutes: Int = 0,
    // v1.5.0: Solar-offset anchor: "SUNRISE" or "SUNSET"
    val solarAnchor: String = "SUNRISE",
    // v1.12.0 (roadmap N7): pre-vibration delay in seconds (pairs with
    // gradualVolumeSeconds for a "gentle wake" preset).
    val vibrationDelaySeconds: Int = 0,
    val weatherEarlyMinutes: Int = 0,
    val firingBackgroundImageEnabled: Boolean = false,
    val firingBackgroundImageUri: String = "",
    val firingBackgroundBlurEnabled: Boolean = true,
    val shiftPattern: String = "",
    val shiftPatternStartDate: String = "",
    val timezonePolicy: String = Alarm.TIMEZONE_POLICY_LOCAL,
    val fixedTimezoneId: String = "",
    val forecastDates: List<ForecastEntry> = emptyList(),
    val hasUnsavedChanges: Boolean = false
)

internal fun AlarmEditUiState.hasDraftChangesFrom(original: AlarmEditUiState): Boolean {
    fun AlarmEditUiState.comparableDraft() = copy(
        isSaving = false,
        saveError = null,
        notFound = false,
        forecastDates = emptyList(),
        hasUnsavedChanges = false
    )
    return comparableDraft() != original.comparableDraft()
}

data class ForecastEntry(
    val timeMillis: Long,
    val skippedByVacation: Boolean = false
)

/**
 * U2 single effective source authority: selecting a system/custom ringtone
 * disables music-library playback; selecting any playlist enables it.
 * Retain the inactive source preferences for later manual switching.
 */
internal fun AlarmEditUiState.withSelectedRingtone(uri: String): AlarmEditUiState =
    copy(ringtoneUri = uri, randomMusicEnabled = false)

internal fun AlarmEditUiState.withSelectedMusicSource(): AlarmEditUiState =
    copy(randomMusicEnabled = true)

internal fun shouldApplyMusicEvaluation(
    requestId: Long,
    latestRequestId: Long,
    requested: AlarmMusicSettingsDraft,
    current: AlarmMusicSettingsDraft
): Boolean = requestId == latestRequestId &&
    // Snooze playback mode does not affect eligible playlist evaluation.
    // Changing only this mode while a 4,935-track query is in flight must
    // not leave the screen stuck with loading=true forever.
    requested.copy(snoozeMusicMode = current.snoozeMusicMode) == current

@HiltViewModel
class AlarmEditViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val repository: AlarmRepository,
    private val scheduler: AlarmScheduler,
    private val calculator: NextAlarmCalculator,
    private val preferencesManager: com.sysadmindoc.alarmclock.data.preferences.PreferencesManager,
    private val musicLibraryRepository: MusicLibraryRepository
) : ViewModel() {

    private val alarmId: Long = savedStateHandle.get<Long>("alarmId") ?: -1

    /** B2 diagnostics must use an existing persisted alarm, never unsaved edits. */
    fun savedAlarmIdForProductionTest(): Long =
        alarmId.takeIf { it > 0L && _uiState.value.isEditing } ?: -1L

    private var loadedDraft: AlarmEditUiState? = null
    private var loadedMusicDraft: AlarmMusicSettingsDraft? = null
    private val _uiState = MutableStateFlow(AlarmEditUiState())
    private val musicEvaluationRequest = AtomicLong(0L)
    private val alarmSaveInFlight = AtomicBoolean(false)
    private val _alarmMusicSettingsState = MutableStateFlow(
        AlarmMusicSettingsUiState(integrationAvailable = true, loading = true)
    )
    // Any sound-only change must participate in the editor's discard warning;
    // UI alone is not the authority for playlist, strategy or snooze mode.
    val uiState: StateFlow<AlarmEditUiState> = combine(
        _uiState, _alarmMusicSettingsState
    ) { state, music ->
        state.copy(
            hasUnsavedChanges =
                (loadedDraft?.let { state.hasDraftChangesFrom(it) } == true) ||
                (loadedMusicDraft?.let { music.draft != it } == true)
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _uiState.value)

    val alarmMusicSettingsState: StateFlow<AlarmMusicSettingsUiState> =
        _alarmMusicSettingsState.asStateFlow()

    init {
        viewModelScope.launch {
            val settings = preferencesManager.getCurrentSettings()
            val is24h = settings.is24HourFormat

            if (alarmId > 0) {
                val alarm = repository.getById(alarmId)
                if (alarm != null) {
                    _uiState.value = AlarmEditUiState(
                        hour = alarm.hour,
                        minute = alarm.minute,
                        label = alarm.label,
                        repeatDays = alarm.repeatDays,
                        ringtoneUri = alarm.ringtoneUri,
                        vibrationEnabled = alarm.vibrationEnabled,
                        vibrationIntensity = alarm.vibrationIntensity,
                        volume = alarm.volume,
                        overrideSystemVolume = alarm.overrideSystemVolume,
                        gradualVolumeSeconds = alarm.gradualVolumeSeconds,
                        snoozeDurationMinutes = alarm.snoozeDurationMinutes,
                        maxSnoozeCount = alarm.maxSnoozeCount,
                        showOnLockScreen = alarm.showOnLockScreen,
                        challengeType = alarm.challengeType,
                        group = alarm.group,
                        flashWake = alarm.flashWake,
                        vibrationPattern = alarm.vibrationPattern,
                        isEditing = true,
                        isEnabled = alarm.isEnabled,
                        createdAt = alarm.createdAt,
                        is24HourFormat = is24h,
                        ttsEnabled = alarm.ttsEnabled,
                        walkStepsRequired = alarm.walkStepsRequired,
                        requiredSquats = alarm.requiredSquats,
                        wakeConfirmEnabled = alarm.wakeConfirmEnabled,
                        wakeConfirmDelayMinutes = alarm.wakeConfirmDelayMinutes,
                        smartAlarmEnabled = alarm.smartAlarmEnabled,
                        smartAlarmWindowMinutes = alarm.smartAlarmWindowMinutes,
                        skipOnHolidays = alarm.skipOnHolidays,
                        nfcTagId = alarm.nfcTagId,
                        barcodeValue = alarm.barcodeValue,
                        spotifyUri = alarm.spotifyUri,
                        dismissActionType = alarm.dismissActionType,
                        dismissActionPayload = alarm.dismissActionPayload,
                        hueEnabled = alarm.hueEnabled,
                        huePreWakeMinutes = alarm.huePreWakeMinutes,
                        photoMatchUri = alarm.photoMatchUri,
                        challengeChain = alarm.challengeChain,
                        progressiveSnooze = alarm.progressiveSnooze,
                        backupSoundEnabled = alarm.backupSoundEnabled,
                        backupSoundDelaySec = alarm.backupSoundDelaySec,
                        sunriseSimulation = alarm.sunriseSimulation,
                        sunriseMinutes = alarm.sunriseMinutes,
                        specificDate = alarm.specificDate,
                        profileName = alarm.profileName,
                        earlyDismissMinutes = alarm.earlyDismissMinutes,
                        guardianEnabled = alarm.guardianEnabled,
                        guardianPhone = alarm.guardianPhone,
                        guardianDelaySec = alarm.guardianDelaySec,
                        locationDismissEnabled = alarm.locationDismissEnabled,
                        locationDismissLat = alarm.locationDismissLat,
                        locationDismissLng = alarm.locationDismissLng,
                        locationDismissRadius = alarm.locationDismissRadius,
                        wifiDismissSsid = alarm.wifiDismissSsid,
                        internetRadioUrl = alarm.internetRadioUrl,
                        flashlightStrobe = alarm.flashlightStrobe,
                        morningRoutine = alarm.morningRoutine,
                        hardwareButtonAction = alarm.hardwareButtonAction,
                        dismissAtRingtoneEnd = alarm.dismissAtRingtoneEnd,
                        holdToDismissEnabled = alarm.holdToDismissEnabled,
                        ringtonePool = alarm.ringtonePool,
                        randomMusicEnabled = alarm.randomMusicEnabled,
                        musicStopRule = AlarmMusicStopPrefs.getRule(context, alarmId),
                        solarOffsetMinutes = alarm.solarOffsetMinutes,
                        solarAnchor = alarm.solarAnchor,
                        vibrationDelaySeconds = alarm.vibrationDelaySeconds,
                        weatherEarlyMinutes = alarm.weatherEarlyMinutes,
                        firingBackgroundImageEnabled = alarm.firingBackgroundImageEnabled,
                        firingBackgroundImageUri = alarm.firingBackgroundImageUri,
                        firingBackgroundBlurEnabled = alarm.firingBackgroundBlurEnabled,
                        shiftPattern = alarm.shiftPattern,
                        shiftPatternStartDate = alarm.shiftPatternStartDate,
                        timezonePolicy = alarm.timezonePolicy,
                        fixedTimezoneId = alarm.fixedTimezoneId
                    )
                    loadedDraft = _uiState.value
                } else {
                    _uiState.value = _uiState.value.copy(notFound = true, is24HourFormat = is24h)
                }
            } else {
                // New alarm: default to current time rounded up to next 5 minutes
                val now = LocalTime.now()
                val roundedMinute = ((now.minute / 5) + 1) * 5
                val adjustedHour = if (roundedMinute >= 60) (now.hour + 1) % 24 else now.hour
                // Settings > Defaults promises these apply to new alarms; the
                // editor used to ignore them and hardcode 10 min / 60 s.
                _uiState.value = AlarmEditUiState(
                    hour = adjustedHour,
                    minute = roundedMinute % 60,
                    is24HourFormat = is24h,
                    snoozeDurationMinutes = settings.defaultSnoozeDuration,
                    gradualVolumeSeconds = settings.defaultGradualVolume
                )
                loadedDraft = _uiState.value
            }
            val initialMusicDraft = if (alarmId > 0) {
                runCatching { musicLibraryRepository.getSettings(alarmId) }
                    .getOrElse { AlarmMusicSettingsDraft() }
                    .copy(snoozeMusicMode = AlarmSnoozeMusicModeStore.get(context, alarmId))
            } else {
                AlarmMusicSettingsDraft()
            }
            loadedMusicDraft = initialMusicDraft
            _alarmMusicSettingsState.update {
                it.copy(draft = initialMusicDraft, loading = true, error = null)
            }
            refreshMusicSettingsEvaluation()
        }
    }

    fun refreshMusicSettingsEvaluation() {
        // Capture the draft before dispatch. A previous 4,935-track query may
        // complete after a newer playlist choice, and must never roll back
        // that selection or show a stale playable count as current.
        val requestId = musicEvaluationRequest.incrementAndGet()
        val requestedDraft = _alarmMusicSettingsState.value.draft
        viewModelScope.launch {
            try {
                val evaluated = musicLibraryRepository.evaluateAlarmMusicDraft(requestedDraft)
                _alarmMusicSettingsState.update { current ->
                    if (!shouldApplyMusicEvaluation(
                            requestId, musicEvaluationRequest.get(),
                            requestedDraft, current.draft
                        )) current else current.copy(
                        playlists = evaluated.playlists,
                        artists = evaluated.artists,
                        folders = evaluated.folders,
                        matchingPlayableTrackCount = evaluated.matchingPlayableTrackCount,
                        unavailableTrackCount = evaluated.unavailableTrackCount,
                        loading = false,
                        error = null,
                        integrationAvailable = true
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _alarmMusicSettingsState.update { current ->
                    if (!shouldApplyMusicEvaluation(
                            requestId, musicEvaluationRequest.get(),
                            requestedDraft, current.draft
                        )) current else current.copy(
                        loading = false,
                        error = error.message ?: context.getString(
                            R.string.alarm_edit_save_error_generic
                        )
                    )
                }
            }
        }
    }

    fun onAlarmMusicSettingsAction(action: AlarmMusicSettingsAction) {
        // A whole-alarm Save captured a coherent source + playlist draft.
        // Ignore later selection changes while that transaction is in flight.
        if (alarmSaveInFlight.get()) return
        when (action) {
            is AlarmMusicSettingsAction.SelectPlaylist -> {
                _uiState.value = _uiState.value.withSelectedMusicSource()
                val nextStrategy = if (
                    action.playlistId == null &&
                    _alarmMusicSettingsState.value.draft.playbackStrategy ==
                    AlarmMusicPlaybackStrategy.PLAYLIST_ORDER
                ) {
                    AlarmMusicPlaybackStrategy.RANDOM_WITH_REPEATS
                } else {
                    _alarmMusicSettingsState.value.draft.playbackStrategy
                }
                _alarmMusicSettingsState.update { state ->
                    state.copy(
                        draft = state.draft.copy(
                            playlistId = action.playlistId,
                            playbackStrategy = nextStrategy
                        ),
                        saved = false,
                        error = null
                    )
                }
                refreshMusicSettingsEvaluation()
            }
            is AlarmMusicSettingsAction.SetSnoozeMusicMode -> {
                _alarmMusicSettingsState.update { current ->
                    current.copy(
                        draft = current.draft.copy(snoozeMusicMode = action.mode),
                        saved = false,
                        error = null
                    )
                }
            }
            is AlarmMusicSettingsAction.SetPlaybackStrategy -> {
                _alarmMusicSettingsState.update { state ->
                    state.copy(
                        draft = state.draft.copy(playbackStrategy = action.strategy),
                        saved = false,
                        error = null
                    )
                }
                refreshMusicSettingsEvaluation()
            }
            is AlarmMusicSettingsAction.ToggleArtist -> {
                _alarmMusicSettingsState.update { state ->
                    val current = state.draft.artistFilters
                    val updated = if (action.artistId in current) {
                        current - action.artistId
                    } else {
                        current + action.artistId
                    }
                    state.copy(
                        draft = state.draft.copy(artistFilters = updated),
                        saved = false,
                        error = null
                    )
                }
                refreshMusicSettingsEvaluation()
            }
            is AlarmMusicSettingsAction.ToggleFolder -> {
                _alarmMusicSettingsState.update { state ->
                    val current = state.draft.folderFilters
                    val updated = if (action.folderId in current) {
                        current - action.folderId
                    } else {
                        current + action.folderId
                    }
                    state.copy(
                        draft = state.draft.copy(folderFilters = updated),
                        saved = false,
                        error = null
                    )
                }
                refreshMusicSettingsEvaluation()
            }
            AlarmMusicSettingsAction.ClearFilters -> {
                _alarmMusicSettingsState.update { state ->
                    state.copy(
                        draft = state.draft.copy(
                            artistFilters = emptySet(),
                            folderFilters = emptySet()
                        ),
                        saved = false,
                        error = null
                    )
                }
                refreshMusicSettingsEvaluation()
            }
            is AlarmMusicSettingsAction.DuplicateSelectedPlaylistForAlarm -> {
                val sourceId = _alarmMusicSettingsState.value.draft.playlistId ?: return
                viewModelScope.launch {
                    runCatching {
                        val copy = musicLibraryRepository.duplicate(
                            playlistId = sourceId,
                            ownerAlarmId = action.alarmId.takeIf { it > 0L }
                        )
                        _alarmMusicSettingsState.update { state ->
                            // A user can select a different source while the
                            // duplicate operation awaits Room. Do not let the
                            // late result hijack their newer selection.
                            if (state.draft.playlistId != sourceId) state else state.copy(
                                draft = state.draft.copy(playlistId = copy.playlistId),
                                saved = false,
                                error = null
                            )
                        }
                        refreshMusicSettingsEvaluation()
                    }.onFailure { error ->
                        _alarmMusicSettingsState.update { state ->
                            state.copy(
                                error = error.message ?: context.getString(R.string.alarm_edit_save_error_generic)
                            )
                        }
                    }
                }
            }

        }
    }

    /**
     * Resolve one sample from the unsaved sound draft, without creating an
     * alarm, rescheduling AlarmManager or writing playback history.
     * This is a sample preview, not a full AlarmService test.
     */
    suspend fun resolveCurrentSoundPreviewUri(): String? {
        val current = _uiState.value
        if (current.randomMusicEnabled) {
            val draft = _alarmMusicSettingsState.value.draft
            val eligible = musicLibraryRepository
                .buildPlaylistSnapshotForDraft(draft)
                .eligibleEntries()
            val choice = when (draft.playbackStrategy) {
                AlarmMusicPlaybackStrategy.PLAYLIST_ORDER -> eligible.firstOrNull()
                AlarmMusicPlaybackStrategy.RANDOM_WITH_REPEATS,
                AlarmMusicPlaybackStrategy.SHUFFLE_WITHOUT_REPEATS -> eligible.randomOrNull()
            }
            return choice?.track?.uri
        }
        if (current.ringtoneUri == "silent") return null
        return current.ringtoneUri.takeIf { it.isNotBlank() }
            ?: android.media.RingtoneManager
                .getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)?.toString()
    }

    fun updateTime(hour: Int, minute: Int) {
        _uiState.value = _uiState.value.copy(hour = hour, minute = minute)
    }

    fun updateLabel(label: String) {
        _uiState.value = _uiState.value.copy(label = label)
    }

    fun toggleDay(day: DayOfWeek) {
        val current = _uiState.value.repeatDays
        _uiState.value = _uiState.value.copy(
            repeatDays = if (day in current) current - day else current + day
        )
    }

    fun updateVibration(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(vibrationEnabled = enabled)
    }

    fun updateVibrationIntensity(intensity: Int) {
        _uiState.value = _uiState.value.copy(vibrationIntensity = intensity.coerceIn(1, 2))
    }

    fun updateVolume(volume: Int) {
        _uiState.value = _uiState.value.copy(volume = volume.coerceIn(0, 100))
    }

    fun updateGradualVolume(seconds: Int) {
        _uiState.value = _uiState.value.copy(gradualVolumeSeconds = seconds)
    }

    /** v1.12.0 (roadmap N7): set per-alarm vibration start-delay (seconds). */
    fun updateVibrationDelay(seconds: Int) {
        _uiState.value = _uiState.value.copy(vibrationDelaySeconds = seconds.coerceIn(0, 600))
    }

    fun updateWeatherEarlyMinutes(minutes: Int) {
        _uiState.value = _uiState.value.copy(weatherEarlyMinutes = minutes.coerceIn(0, 60))
    }

    fun updateOverrideVolume(override: Boolean) {
        _uiState.value = _uiState.value.copy(overrideSystemVolume = override)
    }

    fun applyDontWakePartnerProfile() {
        _uiState.value = _uiState.value.copy(
            ringtoneUri = "",
            overrideSystemVolume = true,
            volume = 0,
            gradualVolumeSeconds = 0,
            vibrationEnabled = true,
            vibrationIntensity = 1,
            vibrationPattern = "default",
            backupSoundEnabled = false
        )
    }

    fun updateSnoozeDuration(minutes: Int) {
        _uiState.value = _uiState.value.copy(snoozeDurationMinutes = minutes)
    }

    /** 0 means unlimited. */
    fun updateMaxSnoozeCount(count: Int) {
        _uiState.value = _uiState.value.copy(maxSnoozeCount = count.coerceAtLeast(0))
    }

    fun updateChallengeType(type: String) {
        _uiState.value = _uiState.value.copy(challengeType = type)
    }

    fun updateRingtoneUri(uri: String) {
        if (alarmSaveInFlight.get()) return
        _uiState.value = _uiState.value.withSelectedRingtone(uri)
    }

    fun updateRandomMusicEnabled(enabled: Boolean) {
        if (alarmSaveInFlight.get()) return
        _uiState.value = _uiState.value.copy(randomMusicEnabled = enabled)
    }

    fun updateMusicStopMode(mode: AlarmMusicStopMode) {
        if (alarmSaveInFlight.get()) return
        _uiState.value = _uiState.value.copy(
            musicStopRule = _uiState.value.musicStopRule.copy(mode = mode)
        )
    }

    fun updateMusicStopTrackCount(count: Int) {
        if (alarmSaveInFlight.get() || count !in 1..999) return
        _uiState.value = _uiState.value.copy(
            musicStopRule = _uiState.value.musicStopRule.copy(completedTracks = count)
        )
    }

    fun updateMusicStopAfterMinutes(minutes: Int) {
        if (alarmSaveInFlight.get() || minutes !in 1..1440) return
        _uiState.value = _uiState.value.copy(
            musicStopRule = _uiState.value.musicStopRule.copy(elapsedMinutes = minutes)
        )
    }

    fun updateMusicStopClockTime(hour: Int, minute: Int) {
        if (alarmSaveInFlight.get() || hour !in 0..23 || minute !in 0..59) return
        _uiState.value = _uiState.value.copy(
            musicStopRule = _uiState.value.musicStopRule.copy(stopHour = hour, stopMinute = minute)
        )
    }

    fun updateGroup(group: String) {
        _uiState.value = _uiState.value.copy(group = group)
    }

    fun updateFlashWake(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(flashWake = enabled)
    }

    fun updateVibrationPattern(pattern: String) {
        _uiState.value = _uiState.value.copy(vibrationPattern = pattern)
    }

    fun updateTtsEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(ttsEnabled = enabled)
    }

    fun updateWalkSteps(steps: Int) {
        _uiState.value = _uiState.value.copy(walkStepsRequired = steps)
    }

    fun updateRequiredSquats(count: Int) {
        _uiState.value = _uiState.value.copy(requiredSquats = count)
    }

    fun updateWakeConfirm(enabled: Boolean, delayMinutes: Int? = null) {
        _uiState.value = _uiState.value.copy(
            wakeConfirmEnabled = enabled,
            wakeConfirmDelayMinutes = delayMinutes ?: _uiState.value.wakeConfirmDelayMinutes
        )
    }

    fun updateSmartAlarm(enabled: Boolean, windowMinutes: Int? = null) {
        _uiState.value = _uiState.value.copy(
            smartAlarmEnabled = enabled,
            smartAlarmWindowMinutes = (windowMinutes ?: _uiState.value.smartAlarmWindowMinutes)
                .coerceIn(0, Alarm.MAX_SMART_ALARM_WINDOW_MINUTES)
        )
    }

    fun updateSkipOnHolidays(skip: Boolean) {
        _uiState.value = _uiState.value.copy(skipOnHolidays = skip)
    }

    fun updateNfcTagId(tagId: String) {
        _uiState.value = _uiState.value.copy(nfcTagId = tagId)
    }

    fun updateBarcodeValue(value: String) {
        _uiState.value = _uiState.value.copy(barcodeValue = value)
    }

    fun updateSpotifyUri(uri: String) {
        _uiState.value = _uiState.value.copy(spotifyUri = uri)
    }

    fun updateDismissAction(type: String, payload: String? = null) {
        _uiState.value = _uiState.value.copy(
            dismissActionType = type,
            dismissActionPayload = if (type == "NONE") {
                ""
            } else {
                payload ?: _uiState.value.dismissActionPayload
            }
        )
    }

    fun updateHue(enabled: Boolean, preWakeMinutes: Int? = null) {
        _uiState.value = _uiState.value.copy(
            hueEnabled = enabled,
            huePreWakeMinutes = preWakeMinutes ?: _uiState.value.huePreWakeMinutes
        )
    }

    fun updatePhotoMatchUri(uri: String) {
        _uiState.value = _uiState.value.copy(photoMatchUri = uri)
    }

    fun updateChallengeChain(chain: String) { _uiState.value = _uiState.value.copy(challengeChain = chain) }
    fun updateProgressiveSnooze(enabled: Boolean) { _uiState.value = _uiState.value.copy(progressiveSnooze = enabled) }
    fun updateBackupSound(enabled: Boolean, delaySec: Int? = null) {
        _uiState.value = _uiState.value.copy(backupSoundEnabled = enabled, backupSoundDelaySec = delaySec ?: _uiState.value.backupSoundDelaySec)
    }
    fun updateSunriseSimulation(enabled: Boolean, minutes: Int? = null) {
        _uiState.value = _uiState.value.copy(sunriseSimulation = enabled, sunriseMinutes = minutes ?: _uiState.value.sunriseMinutes)
    }
    fun updateFiringBackgroundImage(uri: String) {
        val trimmed = uri.trim()
        _uiState.value = _uiState.value.copy(
            firingBackgroundImageUri = trimmed,
            firingBackgroundImageEnabled = trimmed.isNotBlank()
        )
    }
    fun updateFiringBackgroundImageEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(
            firingBackgroundImageEnabled = enabled && _uiState.value.firingBackgroundImageUri.isNotBlank()
        )
    }
    fun updateFiringBackgroundBlur(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(firingBackgroundBlurEnabled = enabled)
    }
    fun clearFiringBackgroundImage() {
        _uiState.value = _uiState.value.copy(
            firingBackgroundImageEnabled = false,
            firingBackgroundImageUri = "",
            firingBackgroundBlurEnabled = true
        )
    }
    fun updateSpecificDate(date: String) { _uiState.value = _uiState.value.copy(specificDate = date) }
    fun updateProfileName(name: String) { _uiState.value = _uiState.value.copy(profileName = name) }
    fun updateShiftPattern(pattern: String) {
        val sanitized = ShiftPattern.normalizedKey(pattern)
        _uiState.value = if (sanitized.isBlank()) {
            _uiState.value.copy(shiftPattern = "", shiftPatternStartDate = "")
        } else {
            _uiState.value.copy(
                shiftPattern = sanitized,
                shiftPatternStartDate = _uiState.value.shiftPatternStartDate.ifBlank {
                    LocalDate.now().toString()
                }
            )
        }
    }
    fun updateShiftPatternStartDate(date: String) {
        _uiState.value = _uiState.value.copy(shiftPatternStartDate = date)
    }
    fun updateTimezonePolicy(policy: String) {
        val fixed = policy == Alarm.TIMEZONE_POLICY_FIXED
        _uiState.value = _uiState.value.copy(
            timezonePolicy = if (fixed) Alarm.TIMEZONE_POLICY_FIXED else Alarm.TIMEZONE_POLICY_LOCAL,
            fixedTimezoneId = if (fixed) {
                _uiState.value.fixedTimezoneId.ifBlank { ZoneId.systemDefault().id }
            } else {
                ""
            }
        )
    }
    fun updateFixedTimezoneId(zoneId: String) {
        _uiState.value = _uiState.value.copy(fixedTimezoneId = zoneId)
    }
    fun updateEarlyDismiss(minutes: Int) { _uiState.value = _uiState.value.copy(earlyDismissMinutes = minutes) }
    fun updateGuardian(enabled: Boolean, phone: String? = null, delaySec: Int? = null) {
        _uiState.value = _uiState.value.copy(
            guardianEnabled = enabled,
            guardianPhone = phone ?: _uiState.value.guardianPhone,
            guardianDelaySec = delaySec ?: _uiState.value.guardianDelaySec
        )
    }
    fun updateLocationDismiss(enabled: Boolean) { _uiState.value = _uiState.value.copy(locationDismissEnabled = enabled) }
    fun updateLocationDismissTarget(latitude: Double, longitude: Double) {
        if (!LocationDismissPolicy.hasTarget(latitude, longitude)) return
        _uiState.value = _uiState.value.copy(
            locationDismissEnabled = true,
            locationDismissLat = latitude,
            locationDismissLng = longitude
        )
    }
    fun updateLocationDismissRadius(radiusMeters: Int) {
        _uiState.value = _uiState.value.copy(
            locationDismissRadius = LocationDismissPolicy.coerceRadius(radiusMeters)
        )
    }
    fun updateWifiDismissSsid(ssid: String) { _uiState.value = _uiState.value.copy(wifiDismissSsid = ssid) }
    fun updateInternetRadioUrl(url: String) { _uiState.value = _uiState.value.copy(internetRadioUrl = url) }
    fun updateFlashlightStrobe(enabled: Boolean) { _uiState.value = _uiState.value.copy(flashlightStrobe = enabled) }
    fun updateMorningRoutine(routine: String) { _uiState.value = _uiState.value.copy(morningRoutine = routine) }
    // v1.4.0 setters
    fun updateHardwareButtonAction(action: String) {
        val sanitized = when (action.uppercase()) {
            "SNOOZE", "DISMISS" -> action.uppercase()
            else -> "NONE"
        }
        _uiState.value = _uiState.value.copy(hardwareButtonAction = sanitized)
    }
    fun updateDismissAtRingtoneEnd(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(dismissAtRingtoneEnd = enabled)
    }
    fun updateHoldToDismiss(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(holdToDismissEnabled = enabled)
    }
    fun updateRingtonePool(pool: String) {
        // Normalise: trim each URI, drop blanks, dedupe while preserving order.
        val cleaned = pool.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
        _uiState.value = _uiState.value.copy(ringtonePool = cleaned)
    }
    // v1.5.0 setters
    fun updateSolarOffset(minutes: Int) {
        // Clamp ±12h so a typo can't strand an alarm off the day grid.
        _uiState.value = _uiState.value.copy(solarOffsetMinutes = minutes.coerceIn(-720, 720))
    }
    fun updateSolarAnchor(anchor: String) {
        val sanitized = if (anchor.uppercase() == "SUNSET") "SUNSET" else "SUNRISE"
        _uiState.value = _uiState.value.copy(solarAnchor = sanitized)
    }

    fun clearSaveError() {
        _uiState.value = _uiState.value.copy(saveError = null)
    }

    fun computeForecast() {
        viewModelScope.launch {
            val s = _uiState.value
            val probe = Alarm(
                hour = s.hour,
                minute = s.minute,
                repeatDays = s.repeatDays,
                specificDate = s.specificDate,
                solarOffsetMinutes = s.solarOffsetMinutes,
                solarAnchor = s.solarAnchor,
                shiftPattern = s.shiftPattern,
                shiftPatternStartDate = s.shiftPatternStartDate,
                timezonePolicy = s.timezonePolicy,
                fixedTimezoneId = s.fixedTimezoneId,
                skipOnHolidays = s.skipOnHolidays,
                isEnabled = true
            )
            val settings = preferencesManager.getCurrentSettings()
            val zone = java.time.ZoneId.systemDefault()
            val entries = mutableListOf<ForecastEntry>()
            var cursor = java.time.ZonedDateTime.now()
            repeat(7) {
                val raw = calculator.calculate(probe, cursor)
                if (raw <= 0L) return@repeat
                val adj = com.sysadmindoc.alarmclock.domain.VacationAlarmPolicy
                    .adjustTrigger(probe, raw, settings, zone) { a, from ->
                        calculator.calculate(a, from)
                    }
                entries.add(ForecastEntry(adj.triggerTime, adj.skippedByVacation))
                cursor = java.time.Instant.ofEpochMilli(raw)
                    .atZone(zone)
                    .plusMinutes(1)
            }
            _uiState.value = _uiState.value.copy(forecastDates = entries)
        }
    }

    private fun String.toChallengeReferenceLabel(): String = context.getString(
        when (this) {
            "NFC_SCAN" -> R.string.alarm_edit_challenge_ref_nfc
            "BARCODE_SCAN" -> R.string.alarm_edit_challenge_ref_barcode
            "PHOTO_MATCH" -> R.string.alarm_edit_challenge_ref_photo
            "WIFI_CONNECT" -> R.string.alarm_edit_challenge_ref_wifi
            else -> R.string.alarm_edit_challenge_ref_generic
        }
    )

    fun save(onComplete: () -> Unit) {
        // Claim before coroutine dispatch: a second tap cannot enqueue another
        // row insert or race music-source settings against the alarm row.
        if (!alarmSaveInFlight.compareAndSet(false, true)) return
        val s = _uiState.value
        val musicDraft = _alarmMusicSettingsState.value.draft
        _uiState.value = s.copy(isSaving = true, saveError = null)
        viewModelScope.launch {
            try {
            // Physical-challenge readiness preflight: refuse to save an alarm whose
            // dismiss challenge has no registered reference, because it could never
            // be dismissed. Hardware/permission gaps only warn (handled in the UI);
            // missing references are a hard block.
            val missingReferences = missingChallengeReferences(
                challengeType = s.challengeType,
                challengeChain = s.challengeChain,
                references = ChallengeReferences(
                    nfcTagId = s.nfcTagId,
                    barcodeValue = s.barcodeValue,
                    photoMatchUri = s.photoMatchUri,
                    wifiDismissSsid = s.wifiDismissSsid
                )
            )
            if (missingReferences.isNotEmpty()) {
                val labels = missingReferences.joinToString(", ") { it.toChallengeReferenceLabel() }
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    saveError = context.getString(R.string.alarm_edit_save_error_missing_refs, labels)
                )
                return@launch
            }
            if (
                s.locationDismissEnabled &&
                !LocationDismissPolicy.hasTarget(s.locationDismissLat, s.locationDismissLng)
            ) {
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    saveError = context.getString(R.string.alarm_edit_save_error_location)
                )
                return@launch
            }

            val alarm = Alarm(
                id = if (s.isEditing) alarmId else 0,
                hour = s.hour,
                minute = s.minute,
                label = s.label,
                isEnabled = if (s.isEditing) s.isEnabled else true,
                repeatDays = s.repeatDays,
                ringtoneUri = s.ringtoneUri,
                vibrationEnabled = s.vibrationEnabled,
                vibrationIntensity = s.vibrationIntensity,
                volume = s.volume,
                overrideSystemVolume = s.overrideSystemVolume,
                gradualVolumeSeconds = s.gradualVolumeSeconds,
                snoozeDurationMinutes = s.snoozeDurationMinutes,
                maxSnoozeCount = s.maxSnoozeCount,
                showOnLockScreen = s.showOnLockScreen,
                challengeType = s.challengeType,
                group = s.group,
                flashWake = s.flashWake,
                vibrationPattern = s.vibrationPattern,
                createdAt = if (s.isEditing && s.createdAt > 0) s.createdAt else System.currentTimeMillis(),
                ttsEnabled = s.ttsEnabled,
                walkStepsRequired = s.walkStepsRequired,
                requiredSquats = s.requiredSquats,
                wakeConfirmEnabled = s.wakeConfirmEnabled,
                wakeConfirmDelayMinutes = s.wakeConfirmDelayMinutes,
                smartAlarmEnabled = s.smartAlarmEnabled,
                smartAlarmWindowMinutes = s.smartAlarmWindowMinutes,
                skipOnHolidays = s.skipOnHolidays,
                nfcTagId = s.nfcTagId,
                barcodeValue = s.barcodeValue,
                spotifyUri = s.spotifyUri,
                dismissActionType = s.dismissActionType,
                dismissActionPayload = s.dismissActionPayload,
                hueEnabled = s.hueEnabled,
                huePreWakeMinutes = s.huePreWakeMinutes,
                photoMatchUri = s.photoMatchUri,
                challengeChain = s.challengeChain,
                progressiveSnooze = s.progressiveSnooze,
                backupSoundEnabled = s.backupSoundEnabled,
                backupSoundDelaySec = s.backupSoundDelaySec,
                sunriseSimulation = s.sunriseSimulation,
                sunriseMinutes = s.sunriseMinutes,
                specificDate = s.specificDate,
                profileName = s.profileName,
                earlyDismissMinutes = s.earlyDismissMinutes,
                guardianEnabled = s.guardianEnabled,
                guardianPhone = s.guardianPhone,
                guardianDelaySec = s.guardianDelaySec,
                locationDismissEnabled = s.locationDismissEnabled,
                locationDismissLat = s.locationDismissLat,
                locationDismissLng = s.locationDismissLng,
                locationDismissRadius = s.locationDismissRadius,
                wifiDismissSsid = s.wifiDismissSsid,
                internetRadioUrl = s.internetRadioUrl,
                flashlightStrobe = s.flashlightStrobe,
                morningRoutine = s.morningRoutine,
                hardwareButtonAction = s.hardwareButtonAction,
                dismissAtRingtoneEnd = s.dismissAtRingtoneEnd,
                holdToDismissEnabled = s.holdToDismissEnabled,
                ringtonePool = s.ringtonePool,
                randomMusicEnabled = s.randomMusicEnabled,
                solarOffsetMinutes = s.solarOffsetMinutes,
                solarAnchor = s.solarAnchor,
                vibrationDelaySeconds = s.vibrationDelaySeconds,
                weatherEarlyMinutes = s.weatherEarlyMinutes,
                firingBackgroundImageEnabled = s.firingBackgroundImageEnabled,
                firingBackgroundImageUri = s.firingBackgroundImageUri,
                firingBackgroundBlurEnabled = s.firingBackgroundBlurEnabled,
                shiftPattern = s.shiftPattern,
                shiftPatternStartDate = s.shiftPatternStartDate,
                timezonePolicy = s.timezonePolicy,
                fixedTimezoneId = s.fixedTimezoneId
            ).sanitized()

            try {
                // A settings failure must not report success. Undo the unscheduled
                // alarm-row write so a retry cannot silently create duplicates.
                val previousAlarm = if (s.isEditing) repository.getById(alarmId) else null
                val previousMusic = if (s.isEditing) {
                    musicLibraryRepository.getSettings(alarmId)
                } else null
                val previousSnoozeMode = if (s.isEditing) {
                    AlarmSnoozeMusicModeStore.get(context, alarmId)
                } else null
                val previousMusicStop = if (s.isEditing) {
                    AlarmMusicStopPrefs.getRule(context, alarmId)
                } else null
                val savedId = repository.save(alarm)
                val savedAlarm = alarm.copy(
                    id = if (s.isEditing) alarmId else savedId
                )
                try {
                    // Use the music snapshot from the same click as the alarm's
                    // randomMusicEnabled flag, not a newer UI selection.
                    musicLibraryRepository.saveSettings(savedAlarm.id, musicDraft)
                    check(AlarmSnoozeMusicModeStore.save(
                        context, savedAlarm.id, musicDraft.snoozeMusicMode
                    )) { "Could not save snooze playback mode" }
                    check(AlarmMusicStopPrefs.saveRule(
                        context, savedAlarm.id, s.musicStopRule
                    )) { "Could not save alarm sound cutoff" }
                } catch (musicSaveError: Exception) {
                    // A failed preference write can happen AFTER the music
                    // Room transaction commits. Roll back every written layer,
                    // not just the Alarm row.
                    runCatching {
                        if (previousMusic != null) {
                            musicLibraryRepository.saveSettings(savedAlarm.id, previousMusic)
                        } else {
                            musicLibraryRepository.deleteSettings(savedAlarm.id)
                        }
                    }.onFailure { rollbackError ->
                        android.util.Log.e("AlarmEditViewModel", "Music rollback failed", rollbackError)
                    }
                    runCatching {
                        if (previousSnoozeMode != null) {
                            AlarmSnoozeMusicModeStore.save(
                                context, savedAlarm.id, previousSnoozeMode
                            )
                        } else {
                            AlarmSnoozeMusicModeStore.delete(context, savedAlarm.id)
                        }
                    }.onFailure { rollbackError ->
                        android.util.Log.e("AlarmEditViewModel", "Snooze rollback failed", rollbackError)
                    }
                    runCatching {
                        if (previousMusicStop != null) {
                            AlarmMusicStopPrefs.saveRule(context, savedAlarm.id, previousMusicStop)
                        } else {
                            AlarmMusicStopPrefs.delete(context, savedAlarm.id)
                        }
                    }
                    runCatching {
                        if (previousAlarm != null) {
                            repository.save(previousAlarm)
                        } else {
                            repository.deleteById(savedId)
                        }
                    }.onFailure { rollbackError ->
                        android.util.Log.e(
                            "AlarmEditViewModel",
                            "Failed to roll back alarm after music-settings save error",
                            rollbackError
                        )
                    }
                    throw musicSaveError
                }
                if (savedAlarm.isEnabled) {
                    when (scheduler.scheduleWithResult(savedAlarm)) {
                        AlarmSchedulingOutcome.FAILED -> {
                            // A newly inserted unarmed row would duplicate on
                            // retry because this editor still has alarmId=-1.
                            // Remove all new per-ID stores before returning.
                            if (!s.isEditing) {
                                runCatching { musicLibraryRepository.deleteSettings(savedAlarm.id) }
                                runCatching { AlarmSnoozeMusicModeStore.delete(context, savedAlarm.id) }
                                runCatching { AlarmMusicStopPrefs.delete(context, savedAlarm.id) }
                                runCatching { repository.deleteById(savedAlarm.id) }
                            } else {
                                // Existing ID is stable; retain persisted edits
                                // for an explicit retry, but never claim armed.
                                loadedDraft = s.copy(isSaving = false)
                                loadedMusicDraft = musicDraft
                            }
                            _uiState.value = _uiState.value.copy(
                                isSaving = false,
                                saveError = context.getString(
                                    if (s.isEditing) R.string.alarm_edit_schedule_failed
                                    else R.string.alarm_edit_schedule_failed_new
                                )
                            )
                            return@launch
                        }
                        AlarmSchedulingOutcome.SUPPRESSED -> {
                            // An intentionally unscheduled NEW alarm is still
                            // persisted, so leave the new editor rather than
                            // letting a second Save insert a duplicate row.
                            loadedDraft = s.copy(isSaving = false)
                            loadedMusicDraft = musicDraft
                            _uiState.value = _uiState.value.copy(
                                isSaving = false,
                                saveError = if (s.isEditing)
                                    context.getString(R.string.alarm_edit_saved_unarmed) else null
                            )
                            if (!s.isEditing) {
                                android.widget.Toast.makeText(
                                    context,
                                    context.getString(R.string.alarm_edit_saved_unarmed),
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                onComplete()
                            }
                            return@launch
                        }
                        AlarmSchedulingOutcome.EXACT,
                        AlarmSchedulingOutcome.INEXACT -> Unit
                    }
                } else {
                    // Edit flow may have just disabled the alarm — make sure any
                    // previously-armed AlarmManager / worker entry is torn down.
                    if (s.isEditing) scheduler.cancel(alarmId)
                    scheduler.syncBedtimeDndRule()
                }
                // This is the single real persistence acknowledgement, shared
                // by the alarm and music drafts. The dialog only edits drafts.
                loadedDraft = s.copy(isSaving = false)
                loadedMusicDraft = musicDraft
                _uiState.value = _uiState.value.copy(isSaving = false, saveError = null)
                _alarmMusicSettingsState.update { current ->
                    current.copy(saved = current.draft == musicDraft, saving = false)
                }
                onComplete()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    saveError = context.getString(R.string.alarm_edit_save_error_generic)
                )
            }
            } finally {
                // Includes early preflight returns and coroutine cancellation.
                alarmSaveInFlight.set(false)
            }
        }
    }
}
