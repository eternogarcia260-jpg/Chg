package com.example.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.control.DeviceActionExecutor
import com.example.data.GesturePreferencesRepository
import com.example.model.AnalogControlMode
import com.example.model.AnalysisFpsMode
import com.example.model.AppProfile
import com.example.model.CalibrationSettings
import com.example.model.CustomGestureTemplate
import com.example.model.DetectionSource
import com.example.model.DetectorTelemetry
import com.example.model.DeviceAction
import com.example.model.GestureEvent
import com.example.model.GestureMappingConfig
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.model.PointerMode
import com.example.model.SpatioTemporalSample
import com.example.service.AppProfileMonitor
import com.example.service.DetectorCoordinator
import com.example.service.GestureControlAccessibilityService
import com.example.service.GestureDetectorService
import com.example.vision.DtwGestureEngine
import com.example.vision.HandModelManager
import com.example.vision.HandModelState
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SandboxState(
  val isPlaying: Boolean = true,
  val trackIndex: Int = 0,
  val cardIndex: Int = 0,
  val scrollOffsetStep: Int = 0,
  val volumePercent: Int = 60,
  val brightnessPercent: Int = 75,
  val isMuted: Boolean = false,
  val lastActionLabel: String = "Esperando gesto...",
)

data class MainUiState(
  val calibration: CalibrationSettings = CalibrationSettings(),
  val mappings: List<GestureMappingConfig> = emptyList(),
  val customTemplates: List<CustomGestureTemplate> = emptyList(),
  val telemetry: DetectorTelemetry = DetectorTelemetry(),
  val isDetectorActive: Boolean = false,
  val isBackgroundRunning: Boolean = false,
  val isCameraYielded: Boolean = false,
  val userStoppedDetector: Boolean = false,
  val isAccessibilityEnabled: Boolean = false,
  val cameraError: String? = null,
  val recentEvents: List<GestureEvent> = emptyList(),
  val sandbox: SandboxState = SandboxState(),
  val detectedAppProfile: AppProfile = AppProfile.GENERAL,
  val activeAppProfile: AppProfile = AppProfile.GENERAL,
  val isRecordingCustom: Boolean = false,
  val recordingTrail: List<NormalizedPoint> = emptyList(),
  val inAppBrightness: Float? = null,
  val handModelState: HandModelState = HandModelState.NotInstalled,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
  private val appContext = application.applicationContext
  private val repository = GesturePreferencesRepository(appContext)

  private val _recentEvents = MutableStateFlow<List<GestureEvent>>(emptyList())
  private val _sandbox = MutableStateFlow(readInitialSandboxState())
  private val _accessibilitySettingsFlag = MutableStateFlow(false)
  private val _isRecordingCustom = MutableStateFlow(false)

  private val baseStateFlow =
    combine(
      repository.calibrationFlow,
      repository.mappingsFlow,
      repository.customTemplatesFlow,
      DetectorCoordinator.telemetry,
      DetectorCoordinator.isDetectorActive,
    ) { cal, maps, templates, tel, active ->
      BaseSnapshot(cal, maps, templates, tel, active)
    }

  private val serviceStateFlow =
    combine(
      DetectorCoordinator.isBackgroundServiceRunning,
      GestureControlAccessibilityService.isConnected,
      _accessibilitySettingsFlag,
      DetectorCoordinator.cameraError,
      AppProfileMonitor.detectedProfile,
    ) { bg, accConn, accFlag, err, appProfile ->
      ServiceSnapshot(bg, accConn || accFlag, err, appProfile)
    }

  private val interactionStateFlow =
    combine(
      _recentEvents,
      _sandbox,
      _isRecordingCustom,
      DetectorCoordinator.recordingTrail,
      DeviceActionExecutor.inAppBrightness,
    ) { events, sandbox, recording, trail, brightness ->
      InteractionSnapshot(events, sandbox, recording, trail, brightness)
    }

  private val detectorFlagsFlow =
    combine(DetectorCoordinator.isCameraYielded, DetectorCoordinator.userStoppedDetector) {
      yielded,
      stopped ->
      yielded to stopped
    }

  val uiState: StateFlow<MainUiState> =
    combine(
        baseStateFlow,
        serviceStateFlow,
        interactionStateFlow,
        HandModelManager.state,
        detectorFlagsFlow,
      ) { base, svc, inter, modelState, flags ->
        val (isCameraYielded, userStoppedDetector) = flags
        val effectiveProfile =
          if (base.calibration.autoSwitchAppProfiles) {
            if (svc.detectedProfile != AppProfile.GENERAL) svc.detectedProfile
            else base.calibration.manualProfileOverride
          } else {
            base.calibration.manualProfileOverride
          }

        MainUiState(
          calibration = base.calibration,
          mappings = base.mappings,
          customTemplates = base.customTemplates,
          telemetry = base.telemetry,
          isDetectorActive = base.isDetectorActive,
          isBackgroundRunning = svc.isBackgroundRunning,
          isCameraYielded = isCameraYielded,
          userStoppedDetector = userStoppedDetector,
          isAccessibilityEnabled = svc.isAccessibilityEnabled,
          cameraError = svc.cameraError,
          recentEvents = inter.events,
          sandbox = inter.sandbox,
          detectedAppProfile = svc.detectedProfile,
          activeAppProfile = effectiveProfile,
          isRecordingCustom = inter.isRecordingCustom,
          recordingTrail = inter.recordingTrail,
          inAppBrightness = inter.inAppBrightness,
          handModelState = modelState,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = MainUiState(),
      )

  private data class BaseSnapshot(
    val calibration: CalibrationSettings,
    val mappings: List<GestureMappingConfig>,
    val customTemplates: List<CustomGestureTemplate>,
    val telemetry: DetectorTelemetry,
    val isDetectorActive: Boolean,
  )

  private data class ServiceSnapshot(
    val isBackgroundRunning: Boolean,
    val isAccessibilityEnabled: Boolean,
    val cameraError: String?,
    val detectedProfile: AppProfile,
  )

  private data class InteractionSnapshot(
    val events: List<GestureEvent>,
    val sandbox: SandboxState,
    val isRecordingCustom: Boolean,
    val recordingTrail: List<NormalizedPoint>,
    val inAppBrightness: Float?,
  )

  init {
    DetectorCoordinator.ensureInitialized(appContext)
    HandModelManager.ensureAutoDownloadStarted(appContext, viewModelScope)
    refreshAccessibilityStatus()
    viewModelScope.launch {
      DeviceActionExecutor.events.collect { event ->
        _recentEvents.update { current -> (listOf(event) + current).take(40) }
        applyEventToSandbox(event)
      }
    }
    viewModelScope.launch {
      DeviceActionExecutor.analogVolumeLive.collect { vol ->
        if (vol != null) {
          _sandbox.update { it.copy(volumePercent = vol, lastActionLabel = "Volumen $vol%") }
        }
      }
    }
    viewModelScope.launch {
      DeviceActionExecutor.inAppBrightness.collect { br ->
        if (br != null) {
          val pct = (br * 100).toInt()
          _sandbox.update { it.copy(brightnessPercent = pct, lastActionLabel = "Brillo $pct%") }
        }
      }
    }
  }

  fun refreshAccessibilityStatus() {
    _accessibilitySettingsFlag.value =
      GestureControlAccessibilityService.isServiceEnabledInSettings(appContext)
  }

  fun startForegroundDetector(lifecycleOwner: LifecycleOwner) {
    DetectorCoordinator.setUserStoppedDetector(false)
    if (DetectorCoordinator.isBackgroundServiceRunning.value) return
    DetectorCoordinator.bindCamera(
      context = appContext,
      lifecycleOwner = lifecycleOwner,
      includePreview = true,
    )
  }

  fun stopForegroundDetector(lifecycleOwner: LifecycleOwner) {
    DetectorCoordinator.setUserStoppedDetector(true)
    if (DetectorCoordinator.isBackgroundServiceRunning.value) return
    DetectorCoordinator.unbindCamera(context = appContext, lifecycleOwner = lifecycleOwner)
  }

  fun toggleBackgroundService(enable: Boolean) {
    DetectorCoordinator.setUserStoppedDetector(!enable)
    if (enable) {
      val started = GestureDetectorService.start(appContext)
      if (!started) {
        DetectorCoordinator.setBackgroundServiceRunning(false)
        DetectorCoordinator.reportCameraError("No se pudo iniciar el servicio en segundo plano (verifica permisos).")
      }
    } else {
      GestureDetectorService.stop(appContext)
    }
  }

  fun toggleSoftPause() {
    DetectorCoordinator.toggleUserSoftPause()
  }

  fun simulateGestureTest(gesture: GestureType) {
    val profile = uiState.value.activeAppProfile
    val mapping = uiState.value.mappings.find { it.gesture == gesture }
    val (enabled, action) = AppProfileMonitor.effectiveMapping(profile, gesture, mapping)
    if (!enabled || action == DeviceAction.NONE) return
    DeviceActionExecutor.execute(
      context = appContext,
      gesture = gesture,
      gestureLabel = gesture.displayName,
      action = action,
      source = DetectionSource.POSE_HAND,
      confidence = 1.0f,
      hapticEnabled = uiState.value.calibration.hapticFeedback,
      activeProfile = profile,
    )
  }

  private var lastCapturedSamples: List<SpatioTemporalSample> = emptyList()

  fun startCustomRecording() {
    lastCapturedSamples = emptyList()
    _isRecordingCustom.value = true
    DetectorCoordinator.setRecordingCustomGesture(true)
  }

  fun stopCustomRecording(): List<NormalizedPoint> {
    val snapshot = DetectorCoordinator.snapshotRecordedTrajectory()
    lastCapturedSamples = DetectorCoordinator.snapshotRecordedSamples()
    _isRecordingCustom.value = false
    DetectorCoordinator.setRecordingCustomGesture(false)
    return snapshot
  }

  fun clearCapturedSamples() {
    lastCapturedSamples = emptyList()
  }

  fun saveCustomTemplate(
    name: String,
    action: DeviceAction,
    rawPoints: List<NormalizedPoint>,
    useCapturedSamples: Boolean = true,
  ) {
    val normalized = DtwGestureEngine.normalizeAndResample(rawPoints)
    if (normalized.isEmpty()) return
    val normalizedMulti =
      if (useCapturedSamples && lastCapturedSamples.size >= 8) {
        DtwGestureEngine.normalizeSpatioTemporal(lastCapturedSamples)
      } else {
        emptyList()
      }
    lastCapturedSamples = emptyList()
    val template =
      CustomGestureTemplate(
        id = UUID.randomUUID().toString(),
        name = name.trim().ifEmpty { "Gesto aéreo" },
        points = normalized,
        action = action,
        enabled = true,
        spatioTemporalSamples = normalizedMulti,
      )
    viewModelScope.launch { repository.saveCustomTemplate(template) }
  }

  fun downloadHandModel() {
    DetectorCoordinator.downloadHandModel(appContext)
  }

  fun importHandModel(uri: Uri) {
    viewModelScope.launch { HandModelManager.importFromUri(appContext, uri) }
  }

  fun deleteHandModel() {
    HandModelManager.deleteLocalModel(appContext)
  }

  fun toggleCustomTemplate(id: String, enabled: Boolean) {
    viewModelScope.launch { repository.toggleCustomTemplate(id, enabled) }
  }

  fun deleteCustomTemplate(id: String) {
    viewModelScope.launch { repository.deleteCustomTemplate(id) }
  }

  fun updateMapping(gesture: GestureType, action: DeviceAction) {
    viewModelScope.launch { repository.updateMapping(gesture, action) }
  }

  fun setGestureEnabled(gesture: GestureType, enabled: Boolean) {
    viewModelScope.launch { repository.setGestureEnabled(gesture, enabled) }
  }

  fun updateSensitivity(value: Float) {
    viewModelScope.launch { repository.updateCalibration { it.copy(sensitivity = value) } }
  }

  fun updateDtwSensitivity(value: Float) {
    viewModelScope.launch { repository.updateCalibration { it.copy(dtwSensitivity = value) } }
  }

  fun updateCooldownMs(ms: Int) {
    viewModelScope.launch { repository.updateCalibration { it.copy(cooldownMs = ms) } }
  }

  fun updateHoldDurationMs(ms: Int) {
    viewModelScope.launch { repository.updateCalibration { it.copy(holdDurationMs = ms) } }
  }

  fun updateMirrorHorizontal(enabled: Boolean) {
    viewModelScope.launch { repository.updateCalibration { it.copy(mirrorHorizontal = enabled) } }
  }

  fun updateHapticFeedback(enabled: Boolean) {
    viewModelScope.launch { repository.updateCalibration { it.copy(hapticFeedback = enabled) } }
  }

  fun updateFpsMode(mode: AnalysisFpsMode) {
    viewModelScope.launch { repository.updateCalibration { it.copy(fpsMode = mode) } }
  }

  fun updateEngineToggles(
    mediaPipe: Boolean? = null,
    pose: Boolean? = null,
    face: Boolean? = null,
    optical: Boolean? = null,
    yuvSeg: Boolean? = null,
    kalmanRoi: Boolean? = null,
  ) {
    viewModelScope.launch {
      repository.updateCalibration { current ->
        current.copy(
          enableMediaPipeEngine = mediaPipe ?: current.enableMediaPipeEngine,
          enablePoseEngine = pose ?: current.enablePoseEngine,
          enableFaceEngine = face ?: current.enableFaceEngine,
          enableOpticalEngine = optical ?: current.enableOpticalEngine,
          enableYuvSegmentation = yuvSeg ?: current.enableYuvSegmentation,
          enableKalmanRoi = kalmanRoi ?: current.enableKalmanRoi,
        )
      }
    }
  }

  fun updateAdvancedDetectorFlags(
    adaptiveWatchdog: Boolean? = null,
    imuCompensation: Boolean? = null,
    wakeGuard: Boolean? = null,
    adaptiveLowLight: Boolean? = null,
    temporalClassifier: Boolean? = null,
    bimanualGestures: Boolean? = null,
  ) {
    viewModelScope.launch {
      repository.updateCalibration { current ->
        current.copy(
          adaptivePowerWatchdog = adaptiveWatchdog ?: current.adaptivePowerWatchdog,
          imuCompensationEnabled = imuCompensation ?: current.imuCompensationEnabled,
          wakeGestureGuardEnabled = wakeGuard ?: current.wakeGestureGuardEnabled,
          adaptiveLowLightEnabled = adaptiveLowLight ?: current.adaptiveLowLightEnabled,
          enableTemporalClassifier = temporalClassifier ?: current.enableTemporalClassifier,
          enableBimanualGestures = bimanualGestures ?: current.enableBimanualGestures,
        )
      }
    }
  }

  fun updateAppProfileSettings(autoSwitch: Boolean? = null, manualProfile: AppProfile? = null) {
    viewModelScope.launch {
      repository.updateCalibration { current ->
        current.copy(
          autoSwitchAppProfiles = autoSwitch ?: current.autoSwitchAppProfiles,
          manualProfileOverride = manualProfile ?: current.manualProfileOverride,
        )
      }
    }
  }

  fun updateAnalogMode(mode: AnalogControlMode) {
    viewModelScope.launch { repository.updateCalibration { it.copy(analogControlMode = mode) } }
  }

  fun updateAnalogRange(minY: Float, maxY: Float) {
    val safeMin = minY.coerceIn(0.05f, 0.55f)
    val safeMax = maxY.coerceIn(safeMin + 0.18f, 0.95f)
    viewModelScope.launch {
      repository.updateCalibration { it.copy(analogMinY = safeMin, analogMaxY = safeMax) }
    }
  }

  fun updatePointerMode(mode: PointerMode) {
    viewModelScope.launch { repository.updateCalibration { it.copy(pointerMode = mode) } }
  }

  fun resetDefaults() {
    viewModelScope.launch { repository.resetDefaults() }
  }

  fun clearHistory() {
    _recentEvents.value = emptyList()
  }

  private fun readInitialSandboxState(): SandboxState {
    val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    val volPct =
      if (audio != null) {
        runCatching {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((cur * 100f) / max).toInt().coerceIn(0, 100)
          }
          .getOrDefault(60)
      } else {
        60
      }
    return SandboxState(volumePercent = volPct)
  }

  private fun applyEventToSandbox(event: GestureEvent) {
    val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    val currentAudioPct =
      if (audio != null) {
        runCatching {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((cur * 100f) / max).toInt().coerceIn(0, 100)
          }
          .getOrDefault(_sandbox.value.volumePercent)
      } else {
        _sandbox.value.volumePercent
      }

    _sandbox.update { cur ->
      when (event.action) {
        DeviceAction.MEDIA_PLAY_PAUSE ->
          cur.copy(isPlaying = !cur.isPlaying, lastActionLabel = event.action.displayName)
        DeviceAction.MEDIA_NEXT ->
          cur.copy(trackIndex = (cur.trackIndex + 1) % 4, lastActionLabel = event.action.displayName)
        DeviceAction.MEDIA_PREVIOUS ->
          cur.copy(
            trackIndex = (cur.trackIndex + 3) % 4,
            lastActionLabel = event.action.displayName,
          )
        DeviceAction.VOLUME_UP,
        DeviceAction.VOLUME_DOWN ->
          cur.copy(volumePercent = currentAudioPct, lastActionLabel = event.action.displayName)
        DeviceAction.VOLUME_MUTE ->
          cur.copy(
            isMuted = !cur.isMuted,
            volumePercent = currentAudioPct,
            lastActionLabel = event.action.displayName,
          )
        DeviceAction.TOUCH_SCROLL_DOWN ->
          if (event.countsTowardSandboxNav) {
            cur.copy(
              scrollOffsetStep = cur.scrollOffsetStep + 1,
              lastActionLabel = event.action.displayName,
            )
          } else {
            cur.copy(lastActionLabel = event.gestureLabel)
          }
        DeviceAction.TOUCH_SCROLL_UP ->
          if (event.countsTowardSandboxNav) {
            cur.copy(
              scrollOffsetStep = (cur.scrollOffsetStep - 1).coerceAtLeast(0),
              lastActionLabel = event.action.displayName,
            )
          } else {
            cur.copy(lastActionLabel = event.gestureLabel)
          }
        DeviceAction.TOUCH_SWIPE_LEFT ->
          if (event.countsTowardSandboxNav) {
            cur.copy(cardIndex = (cur.cardIndex + 1) % 4, lastActionLabel = event.action.displayName)
          } else {
            cur.copy(lastActionLabel = event.gestureLabel)
          }
        DeviceAction.TOUCH_SWIPE_RIGHT ->
          if (event.countsTowardSandboxNav) {
            cur.copy(cardIndex = (cur.cardIndex + 3) % 4, lastActionLabel = event.action.displayName)
          } else {
            cur.copy(lastActionLabel = event.gestureLabel)
          }
        else -> cur.copy(lastActionLabel = event.gestureLabel)
      }
    }
  }

  override fun onCleared() {
    if (_isRecordingCustom.value) {
      _isRecordingCustom.value = false
      DetectorCoordinator.setRecordingCustomGesture(false)
    }
    super.onCleared()
  }
}
