package com.example.service

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.example.control.DeviceActionExecutor
import com.example.data.GesturePreferencesRepository
import com.example.model.AnalogControlMode
import com.example.model.AppProfile
import com.example.model.CalibrationSettings
import com.example.model.CustomGestureTemplate
import com.example.model.DetectionSource
import com.example.model.DetectorTelemetry
import com.example.model.DeviceAction
import com.example.model.GestureMappingConfig
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.model.PipelineStage
import com.example.model.PointerMode
import com.example.model.SpatioTemporalSample
import com.example.vision.HandModelManager
import com.example.vision.HybridGestureAnalyzer
import com.example.vision.LowLightController
import com.example.vision.RawGestureDetection
import com.example.vision.SensorFusionMonitor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object DetectorCoordinator {
  private const val TAG = "DetectorCoordinator"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val _isDetectorActive = MutableStateFlow(false)
  val isDetectorActive: StateFlow<Boolean> = _isDetectorActive.asStateFlow()

  private val _isBackgroundServiceRunning = MutableStateFlow(false)
  val isBackgroundServiceRunning: StateFlow<Boolean> = _isBackgroundServiceRunning.asStateFlow()

  private val _isCameraYielded = MutableStateFlow(false)
  val isCameraYielded: StateFlow<Boolean> = _isCameraYielded.asStateFlow()

  private val _userStoppedDetector = MutableStateFlow(false)
  val userStoppedDetector: StateFlow<Boolean> = _userStoppedDetector.asStateFlow()

  private val _telemetry = MutableStateFlow(DetectorTelemetry())
  val telemetry: StateFlow<DetectorTelemetry> = _telemetry.asStateFlow()

  private val _cameraError = MutableStateFlow<String?>(null)
  val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

  private val _recordingTrail = MutableStateFlow<List<NormalizedPoint>>(emptyList())
  val recordingTrail: StateFlow<List<NormalizedPoint>> = _recordingTrail.asStateFlow()

  private val _recordingSamples = MutableStateFlow<List<SpatioTemporalSample>>(emptyList())
  val recordingSamples: StateFlow<List<SpatioTemporalSample>> = _recordingSamples.asStateFlow()

  @Volatile private var currentSettings = CalibrationSettings()
  @Volatile private var currentMappings: Map<GestureType, GestureMappingConfig> = emptyMap()
  @Volatile private var currentCustomTemplates: List<CustomGestureTemplate> = emptyList()

  private var initialized = false
  private var cameraExecutor: ExecutorService? = null
  private var analyzer: HybridGestureAnalyzer? = null
  private var sensorFusion: SensorFusionMonitor? = null
  private val lowLightController = LowLightController()
  @Volatile private var boundCamera: Camera? = null
  private var observedCameraState: LiveData<CameraState>? = null
  private var cameraStateObserver: Observer<CameraState>? = null
  private var previewUseCase: Preview? = null
  private var surfaceProvider: Preview.SurfaceProvider? = null
  private var activeLifecycleOwner: LifecycleOwner? = null
  private var includePreviewOnRebind = true

  private var availabilityCallback: CameraManager.AvailabilityCallback? = null
  private var frontCameraId: String? = null
  private var cachedAppContext: Context? = null
  private var bindGeneration: Long = 0L
  private var foregroundObserver: LifecycleEventObserver? = null
  private var observedForegroundOwner: LifecycleOwner? = null

  fun ensureInitialized(context: Context) {
    if (initialized) return
    initialized = true
    val appContext = context.applicationContext
    cachedAppContext = appContext
    AppProfileMonitor.init(appContext)
    HandModelManager.ensureAutoDownloadStarted(appContext, scope)
    sensorFusion = SensorFusionMonitor(appContext)
    DeviceActionExecutor.setDragCancelledHandler {
      scope.launch { analyzer?.cancelActivePointerDrag() }
    }
    val repo = GesturePreferencesRepository(appContext)
    scope.launch {
      repo.calibrationFlow.collect { settings ->
        currentSettings = settings
        if (settings.analogControlMode != AnalogControlMode.BRIGHTNESS) {
          DeviceActionExecutor.clearInAppBrightness()
        }
        if (!settings.adaptiveLowLightEnabled) {
          boundCamera?.let { cam ->
            lowLightController.updateLuminance(cam, _telemetry.value.meanLuma, enabled = false)
          }
        }
      }
    }
    scope.launch {
      repo.mappingsFlow.collect { list -> currentMappings = list.associateBy { it.gesture } }
    }
    scope.launch {
      repo.customTemplatesFlow.collect { list -> currentCustomTemplates = list }
    }
    registerCameraAvailabilityWatcher(appContext)
  }

  fun activeAppProfile(): AppProfile {
    val settings = currentSettings
    return if (settings.autoSwitchAppProfiles) {
      val detected = AppProfileMonitor.detectedProfile.value
      if (detected != AppProfile.GENERAL) detected else settings.manualProfileOverride
    } else {
      settings.manualProfileOverride
    }
  }

  fun setRecordingCustomGesture(recording: Boolean) {
    if (!recording) {
      _recordingTrail.value = emptyList()
      _recordingSamples.value = emptyList()
    }
    analyzer?.setRecordingMode(recording)
  }

  fun snapshotRecordedTrajectory(): List<NormalizedPoint> =
    analyzer?.getRecordedTrajectory()?.first ?: _recordingTrail.value

  fun snapshotRecordedSamples(): List<SpatioTemporalSample> =
    analyzer?.getRecordedTrajectory()?.second ?: _recordingSamples.value

  fun setUserStoppedDetector(stopped: Boolean) {
    _userStoppedDetector.value = stopped
  }

  fun setBackgroundServiceRunning(running: Boolean) {
    _isBackgroundServiceRunning.value = running
    if (running) {
      _userStoppedDetector.value = false
      _isDetectorActive.value = true
    }
  }

  fun hasAttachedPreviewSurface(): Boolean = surfaceProvider != null

  fun downloadHandModel(context: Context) {
    val appContext = context.applicationContext
    scope.launch { HandModelManager.downloadOfficialModel(appContext) }
  }

  fun toggleUserSoftPause(): Boolean {
    val paused =
      analyzer?.toggleUserSoftPause()
        ?: run {
          val next = !_telemetry.value.isUserSoftPaused
          _telemetry.value =
            _telemetry.value.copy(
              isUserSoftPaused = next,
              pipelineStage =
                if (next) PipelineStage.SLEEP_USER_PAUSED else PipelineStage.ACTIVE_TRACKING,
            )
          next
        }
    if (paused) {
      DeviceActionExecutor.updateSystemPointerOverlay(null, PointerMode.OFF, false, false)
    }
    return paused
  }

  fun setUserSoftPaused(paused: Boolean) {
    val activeAnalyzer = analyzer
    if (activeAnalyzer != null) {
      activeAnalyzer.setUserSoftPaused(paused)
    } else {
      _telemetry.value =
        _telemetry.value.copy(
          isUserSoftPaused = paused,
          pipelineStage =
            if (paused) PipelineStage.SLEEP_USER_PAUSED else PipelineStage.ACTIVE_TRACKING,
        )
    }
    if (paused) {
      DeviceActionExecutor.updateSystemPointerOverlay(null, PointerMode.OFF, false, false)
    }
  }

  fun attachPreviewSurface(provider: Preview.SurfaceProvider?) {
    surfaceProvider = provider
    previewUseCase?.surfaceProvider = provider

    val owner = activeLifecycleOwner
    val ctx = cachedAppContext
    if (
      provider != null &&
        (previewUseCase == null || !includePreviewOnRebind) &&
        owner != null &&
        ctx != null &&
        _isDetectorActive.value &&
        owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    ) {
      bindCamera(ctx, owner, includePreview = true)
    } else if (
      provider == null &&
        previewUseCase != null &&
        includePreviewOnRebind &&
        owner != null &&
        ctx != null &&
        _isDetectorActive.value
    ) {
      val shouldDetachPreview =
        if (owner is GestureDetectorService) {
          _isBackgroundServiceRunning.value &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        } else {
          owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
      if (shouldDetachPreview) {
        bindCamera(ctx, owner, includePreview = false)
      }
    }
  }

  private fun detachForegroundLifecycle(onlyForOwner: LifecycleOwner? = null) {
    val existingOwner = observedForegroundOwner
    val existingObserver = foregroundObserver
    if (
      existingOwner != null &&
        existingObserver != null &&
        (onlyForOwner == null || onlyForOwner === existingOwner)
    ) {
      existingOwner.lifecycle.removeObserver(existingObserver)
      foregroundObserver = null
      observedForegroundOwner = null
    }
  }

  private fun attachForegroundLifecycle(appContext: Context, lifecycleOwner: LifecycleOwner) {
    if (lifecycleOwner is GestureDetectorService) {
      detachForegroundLifecycle()
      return
    }
    if (observedForegroundOwner === lifecycleOwner && foregroundObserver != null) {
      return
    }
    detachForegroundLifecycle()
    val observer = LifecycleEventObserver { source, event ->
      when (event) {
        Lifecycle.Event.ON_START -> {
          if (activeLifecycleOwner === source && _isDetectorActive.value) {
            sensorFusion?.start()
          }
        }
        Lifecycle.Event.ON_STOP -> {
          if (!_isBackgroundServiceRunning.value && activeLifecycleOwner === source) {
            sensorFusion?.stop()
            analyzer?.endActivePointerDrag()
            DeviceActionExecutor.updateSystemPointerOverlay(null, PointerMode.OFF, false, false)
            DeviceActionExecutor.clearInAppBrightness()
          }
        }
        Lifecycle.Event.ON_DESTROY -> {
          detachForegroundLifecycle(source)
          if (!_isBackgroundServiceRunning.value && activeLifecycleOwner === source) {
            unbindCamera(appContext, source)
          }
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    foregroundObserver = observer
    observedForegroundOwner = lifecycleOwner
  }

  fun bindCamera(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
  ) {
    ensureInitialized(context)
    val appContext = context.applicationContext
    if (availabilityCallback == null) {
      registerCameraAvailabilityWatcher(appContext)
    }
    val generation = ++bindGeneration
    _userStoppedDetector.value = false
    activeLifecycleOwner = lifecycleOwner
    includePreviewOnRebind = includePreview
    attachForegroundLifecycle(appContext, lifecycleOwner)
    sensorFusion?.start()

    val providerFuture = ProcessCameraProvider.getInstance(appContext)
    providerFuture.addListener(
      {
        try {
          if (bindGeneration != generation || activeLifecycleOwner !== lifecycleOwner) return@addListener
          if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@addListener

          val cameraProvider = providerFuture.get()
          val executor =
            cameraExecutor?.takeIf { !it.isShutdown && !it.isTerminated }
              ?: Executors.newSingleThreadExecutor().also { cameraExecutor = it }

          detachCameraStateObserver()
          analyzer?.close()
          lowLightController.reset()
          val fusion =
            sensorFusion
              ?: SensorFusionMonitor(appContext).also {
                sensorFusion = it
                it.start()
              }

          val hybridAnalyzer =
            HybridGestureAnalyzer(
              context = appContext,
              sensorFusion = fusion,
              lowLightController = lowLightController,
              settingsProvider = { currentSettings },
              customTemplatesProvider = { currentCustomTemplates },
              actionForGestureProvider = { gesture -> resolveActionForGesture(gesture) },
              onTelemetry = { telemetry -> _telemetry.value = telemetry },
              onGestureDetected = { detection -> handleGestureDetection(appContext, detection) },
              onCustomGestureDetected = { template, conf ->
                handleCustomGestureDetection(appContext, template, conf)
              },
              onAnalogLevelChanged = { mode, level ->
                when (mode) {
                  AnalogControlMode.VOLUME,
                  AnalogControlMode.ROTARY_VOLUME ->
                    DeviceActionExecutor.applyContinuousVolume(appContext, level)
                  AnalogControlMode.BRIGHTNESS ->
                    DeviceActionExecutor.applyContinuousBrightness(appContext, level)
                  AnalogControlMode.OFF -> Unit
                }
              },
              onPointerPositionUpdated = { pos, pointerMode, isPinching, isDragging ->
                DeviceActionExecutor.updateSystemPointerOverlay(
                  pos = pos,
                  pointerMode = pointerMode,
                  isPinching = isPinching,
                  isDragging = isDragging,
                )
              },
              onPointerTap = { pos, pointerMode ->
                DeviceActionExecutor.executePointerTap(
                  context = appContext,
                  normalizedX = pos.x,
                  normalizedY = pos.y,
                  pointerMode = pointerMode,
                  hapticEnabled = currentSettings.hapticFeedback,
                  activeProfile = activeAppProfile(),
                )
              },
              onPointerDragStart = { pos, pointerMode ->
                DeviceActionExecutor.startPointerDrag(
                  context = appContext,
                  pos = pos,
                  pointerMode = pointerMode,
                  hapticEnabled = currentSettings.hapticFeedback,
                  activeProfile = activeAppProfile(),
                )
              },
              onPointerDragMove = { pos, _ ->
                DeviceActionExecutor.movePointerDrag(pos)
              },
              onPointerDragEnd = { pos, _ ->
                DeviceActionExecutor.endPointerDrag(pos)
              },
              onLuminanceSampled = { luma ->
                lowLightController.updateLuminance(
                  camera = boundCamera,
                  meanLuma = luma,
                  enabled = currentSettings.adaptiveLowLightEnabled,
                )
              },
              onRecordingPointsUpdated = { pts, samples ->
                _recordingTrail.value = pts
                _recordingSamples.value = samples
              },
              onWakeUnlocked = { pulseWakeFeedback(appContext) },
            )
          analyzer = hybridAnalyzer

          val resolutionSelector =
            ResolutionSelector.Builder()
              .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
              .setResolutionStrategy(
                ResolutionStrategy(
                  android.util.Size(640, 480),
                  ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                )
              )
              .build()

          val analysisBuilder =
            ImageAnalysis.Builder()
              .setResolutionSelector(resolutionSelector)
              .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
              .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
          lowLightController.configureImageAnalysisExtender(
            builder = analysisBuilder,
            enabled = currentSettings.adaptiveLowLightEnabled,
          )
          val imageAnalysis = analysisBuilder.build().also { it.setAnalyzer(executor, hybridAnalyzer) }

          val cameraSelector =
            if (cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
              CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
              CameraSelector.DEFAULT_BACK_CAMERA
            }

          cameraProvider.unbindAll()

          val camera =
            if (includePreview) {
              val preview = Preview.Builder().build()
              preview.surfaceProvider = surfaceProvider
              previewUseCase = preview
              cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalysis)
            } else {
              previewUseCase = null
              cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, imageAnalysis)
            }

          boundCamera = camera
          lowLightController.attachCamera(
            camera = camera,
            lifecycleOwner = lifecycleOwner,
            executor = ContextCompat.getMainExecutor(appContext),
            enabled = currentSettings.adaptiveLowLightEnabled,
          )

          val camStateLiveData = camera.cameraInfo.cameraState
          val camStateObs =
            Observer<CameraState> { camState ->
              val err = camState.error
              if (
                err != null &&
                  (err.code == CameraState.ERROR_CAMERA_IN_USE ||
                    err.code == CameraState.ERROR_MAX_CAMERAS_IN_USE ||
                    err.code == CameraState.ERROR_CAMERA_DISABLED)
              ) {
                _isCameraYielded.value = true
                _cameraError.value = "Cámara cedida temporalmente a otra app"
              } else if (camState.type == CameraState.Type.OPEN) {
                _isCameraYielded.value = false
                _cameraError.value = null
              }
            }
          observedCameraState = camStateLiveData
          cameraStateObserver = camStateObs
          camStateLiveData.observe(lifecycleOwner, camStateObs)

          _isCameraYielded.value = false
          _cameraError.value = null
          _isDetectorActive.value = true
        } catch (e: Exception) {
          Log.e(TAG, "Failed to bind front camera", e)
          detachCameraStateObserver()
          val failedAnalyzer = analyzer
          analyzer = null
          failedAnalyzer?.setRecordingMode(false)
          failedAnalyzer?.close()
          boundCamera = null
          previewUseCase = null
          lowLightController.reset()
          sensorFusion?.stop()
          runCatching { providerFuture.get().unbindAll() }
          _cameraError.value = e.localizedMessage ?: "Error al iniciar la cámara frontal"
          _isDetectorActive.value = false
        }
      },
      ContextCompat.getMainExecutor(appContext),
    )
  }

  fun onScreenOffHardwareSleep(context: Context, lifecycleOwner: LifecycleOwner) {
    analyzer?.endActivePointerDrag()
    DeviceActionExecutor.updateSystemPointerOverlay(null, PointerMode.OFF, false, false)
    DeviceActionExecutor.clearInAppBrightness()
    unbindCamera(context, lifecycleOwner)
    _telemetry.value = DetectorTelemetry(pipelineStage = PipelineStage.SLEEP_SCREEN_OFF)
  }

  fun unbindCamera(context: Context, lifecycleOwner: LifecycleOwner? = null) {
    if (lifecycleOwner != null && activeLifecycleOwner !== lifecycleOwner) return
    val appContext = context.applicationContext
    val unbindGen = ++bindGeneration
    detachCameraStateObserver()
    detachForegroundLifecycle(lifecycleOwner)
    activeLifecycleOwner = null
    boundCamera = null
    previewUseCase = null
    val oldAnalyzer = analyzer
    analyzer = null
    oldAnalyzer?.setRecordingMode(false)
    oldAnalyzer?.close()
    _recordingTrail.value = emptyList()
    _recordingSamples.value = emptyList()
    lowLightController.reset()
    sensorFusion?.stop()
    DeviceActionExecutor.updateSystemPointerOverlay(null, PointerMode.OFF, false, false)
    DeviceActionExecutor.clearInAppBrightness()
    _isCameraYielded.value = false
    _cameraError.value = null
    if (!_isBackgroundServiceRunning.value) {
      _isDetectorActive.value = false
      _telemetry.value = DetectorTelemetry()
      unregisterCameraAvailabilityWatcher(appContext)
    }
    val providerFuture = ProcessCameraProvider.getInstance(appContext)
    providerFuture.addListener(
      {
        if (bindGeneration != unbindGen) return@addListener
        runCatching { providerFuture.get().unbindAll() }
      },
      ContextCompat.getMainExecutor(appContext),
    )
  }

  fun reportCameraError(message: String?) {
    _cameraError.value = message
  }

  fun shutdown(context: Context) {
    val appContext = context.applicationContext
    unbindCamera(appContext)
    unregisterCameraAvailabilityWatcher(appContext)
    cameraExecutor?.shutdown()
    cameraExecutor = null
  }

  private fun unregisterCameraAvailabilityWatcher(appContext: Context) {
    availabilityCallback?.let { cb ->
      val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
      runCatching { cm?.unregisterAvailabilityCallback(cb) }
    }
    availabilityCallback = null
  }

  private fun registerCameraAvailabilityWatcher(appContext: Context) {
    if (availabilityCallback != null) return
    val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
    frontCameraId =
      runCatching {
          cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
              CameraCharacteristics.LENS_FACING_FRONT
          }
        }
        .getOrNull()

    val targetId = frontCameraId ?: return
    val callback =
      object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
          if (cameraId == targetId && _isCameraYielded.value) {
            val owner = activeLifecycleOwner
            if (owner != null && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
              bindCamera(appContext, owner, includePreviewOnRebind)
            }
          }
        }
      }
    availabilityCallback = callback
    cameraManager.registerAvailabilityCallback(callback, Handler(Looper.getMainLooper()))
  }

  private fun resolveActionForGesture(gesture: GestureType): DeviceAction {
    val profile = activeAppProfile()
    val (enabled, action) = AppProfileMonitor.effectiveMapping(profile, gesture, currentMappings[gesture])
    return if (enabled) action else DeviceAction.NONE
  }

  private fun handleGestureDetection(context: Context, detection: RawGestureDetection) {
    val profile = activeAppProfile()
    val (enabled, action) =
      AppProfileMonitor.effectiveMapping(profile, detection.gesture, currentMappings[detection.gesture])
    if (!enabled || action == DeviceAction.NONE) return

    if (action == DeviceAction.TOGGLE_DETECTOR_PAUSE) {
      val paused = toggleUserSoftPause()
      DeviceActionExecutor.execute(
        context = context,
        gesture = detection.gesture,
        gestureLabel =
          if (paused) "${detection.gesture.displayName} (Pausado)"
          else "${detection.gesture.displayName} (Reactivado)",
        action = action,
        source = detection.source,
        confidence = detection.confidence,
        hapticEnabled = currentSettings.hapticFeedback,
        activeProfile = profile,
      )
      return
    }

    DeviceActionExecutor.execute(
      context = context,
      gesture = detection.gesture,
      gestureLabel = detection.gesture.displayName,
      action = action,
      source = detection.source,
      confidence = detection.confidence,
      hapticEnabled = currentSettings.hapticFeedback,
      activeProfile = profile,
    )
  }

  private fun handleCustomGestureDetection(
    context: Context,
    template: CustomGestureTemplate,
    confidence: Float,
  ) {
    if (!template.enabled || template.action == DeviceAction.NONE) return
    DeviceActionExecutor.execute(
      context = context,
      gesture = null,
      gestureLabel = "DTW: ${template.name}",
      action = template.action,
      source = DetectionSource.DTW_CUSTOM,
      confidence = confidence,
      hapticEnabled = currentSettings.hapticFeedback,
      activeProfile = activeAppProfile(),
    )
  }

  private fun detachCameraStateObserver() {
    val liveData = observedCameraState ?: return
    val observer = cameraStateObserver ?: return
    observedCameraState = null
    cameraStateObserver = null
    runCatching { liveData.removeObserver(observer) }
  }

  private fun pulseWakeFeedback(context: Context) {
    if (!currentSettings.hapticFeedback) return
    val vibrator: Vibrator? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
          ?.defaultVibrator
      } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
      }
    if (vibrator?.hasVibrator() == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      runCatching {
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 35L, 50L, 45L), -1))
      }
    }
  }
}
