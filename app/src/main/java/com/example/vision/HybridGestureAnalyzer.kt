package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.example.model.AnalogControlMode
import com.example.model.CalibrationSettings
import com.example.model.CustomGestureTemplate
import com.example.model.DetectionSource
import com.example.model.DetectorTelemetry
import com.example.model.DeviceAction
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.example.model.PipelineStage
import com.example.model.PointerMode
import com.example.model.SpatioTemporalSample
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class RawGestureDetection(
  val gesture: GestureType,
  val source: DetectionSource,
  val confidence: Float,
)

class HybridGestureAnalyzer(
  context: Context,
  private val sensorFusion: SensorFusionMonitor,
  private val lowLightController: LowLightController,
  private val settingsProvider: () -> CalibrationSettings,
  private val customTemplatesProvider: () -> List<CustomGestureTemplate>,
  private val actionForGestureProvider: (GestureType) -> DeviceAction = { DeviceAction.NONE },
  private val onTelemetry: (DetectorTelemetry) -> Unit,
  private val onGestureDetected: (RawGestureDetection) -> Unit,
  private val onCustomGestureDetected: (CustomGestureTemplate, Float) -> Unit,
  private val onAnalogLevelChanged: (AnalogControlMode, Float) -> Unit,
  private val onPointerPositionUpdated: (NormalizedPoint?, PointerMode, Boolean, Boolean) -> Unit =
    { _, _, _, _ -> },
  private val onPointerTap: (NormalizedPoint, PointerMode) -> Unit,
  private val onPointerDragStart: (NormalizedPoint, PointerMode) -> Unit = { _, _ -> },
  private val onPointerDragMove: (NormalizedPoint, PointerMode) -> Unit = { _, _ -> },
  private val onPointerDragEnd: (NormalizedPoint, PointerMode) -> Unit = { _, _ -> },
  private val onLuminanceSampled: (Float) -> Unit,
  private val onRecordingPointsUpdated: (List<NormalizedPoint>, List<SpatioTemporalSample>) -> Unit,
  private val onWakeUnlocked: () -> Unit = {},
) : ImageAnalysis.Analyzer {

  companion object {
    private const val WATCHDOG_INTERVAL_MS = 260L
    private const val WATCHDOG_IDLE_TIMEOUT_MS = 5500L
    private const val WAKE_WINDOW_DURATION_MS = 8500L
    private const val GYRO_SUPPRESSION_RAD_SEC = 0.85f
    private const val PIPELINE_STALL_TIMEOUT_MS = 1200L

    fun normalizeAnalogVerticalLevel(y: Float, minY: Float, maxY: Float): Float {
      val clampedMin = minY.coerceIn(0.05f, 0.55f)
      val clampedMax = maxY.coerceIn(clampedMin + 0.18f, 0.95f)
      val span = (clampedMax - clampedMin).coerceAtLeast(0.18f)
      return (1f - ((y - clampedMin) / span)).coerceIn(0f, 1f)
    }
  }

  private val appContext = context.applicationContext

  private val mediaPipeEngine = MediaPipeHandEngine()
  private val yuvSegmenter = YuvHandSegmenter()
  private val kalmanTracker = KalmanRoiTracker()
  private val uprightExtractor = PooledUprightExtractor()
  private val temporalClassifier = TemporalGestureClassifier()

  private val poseDetector =
    PoseDetection.getClient(
      PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.STREAM_MODE).build()
    )

  private val faceDetector =
    FaceDetection.getClient(
      FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .build()
    )

  private val stateLock = Any()
  private val lifecycleLock = Any()
  private val activeFrameToken = AtomicLong(0L)
  private val frameSequence = AtomicLong(0L)
  @Volatile private var activeFrameStartedAtMs = 0L
  private val inFlightFramesCount = AtomicInteger(0)
  @Volatile private var isClosed = false
  private val detectorsDisposed = AtomicBoolean(false)

  private val handXFilter = OneEuroFilter(minCutoff = 1.4f, beta = 3.5f)
  private val handYFilter = OneEuroFilter(minCutoff = 1.4f, beta = 3.5f)
  private val faceYawFilter = OneEuroFilter(minCutoff = 1.2f, beta = 0.08f)
  private val facePitchFilter = OneEuroFilter(minCutoff = 1.2f, beta = 0.08f)
  private val analogFilter = OneEuroFilter(minCutoff = 1.1f, beta = 2.0f)

  private val kinematicsFsm = GestureKinematicsFsm()

  private var lastAnalyzedAtMs = 0L
  private var fpsWindowStartMs = SystemClock.elapsedRealtime()
  private var fpsFrameCount = 0
  private var currentFps = 0

  @Volatile private var lastPresenceActivityMs = SystemClock.elapsedRealtime()
  @Volatile private var currentStage = PipelineStage.ACTIVE_TRACKING

  private var lastTriggerAtMs = 0L
  private val perGestureLastTriggerMs = mutableMapOf<GestureType, Long>()
  private var lastCustomTriggerAtMs = 0L

  // Soft-pause (quick mute gestures without dropping camera/service)
  @Volatile private var isUserSoftPaused = false

  // Cover & YUV/Optical fallback wave state
  private var coverStartMs = 0L
  private var coverArmed = true
  private var opticalRefractoryUntilMs = 0L
  private var lastOpticalGesture: GestureType? = null

  // Pinch, Drag & Analog state
  private var pinchWasOpen = false
  private var pinchClosedStartMs = 0L
  private var pinchFired = false
  private var isPointerDragging = false
  private var isPinchClosedVisual = false
  private var latestAnalogLevel = 0.5f
  private var latestAnalogEngaged = false
  private var lastAnalogMode = AnalogControlMode.OFF
  private var lastRoiMissed = false

  // Air Pointer / Head-Pointer / XR Fusion state
  private var latestPointerPos: NormalizedPoint? = null

  // Multi-Feature DTW custom trail buffer & recording state
  private val dtwSampleBuffer = ArrayList<SpatioTemporalSample>(48)
  private var dtwTrailLastMoveMs = 0L
  @Volatile private var isRecordingTrail = false
  private val recordingSampleBuffer = ArrayList<SpatioTemporalSample>(90)

  // Face tracking state
  private var headTurnState = 0
  private var winkStartMs = 0L
  private var winkFired = false

  // Shoulder baseline (from Pose when visible, used to anchor vertical gestures)
  @Volatile private var latestShoulderY = 0.78f
  @Volatile private var latestBodyScale = 0.35f
  @Volatile private var lastPoseBaselineMs = 0L

  // Wake-gesture window
  @Volatile private var wakeUnlockedUntilMs = 0L

  // Telemetry snapshot fields
  @Volatile private var latestHandPoints: List<NormalizedPoint> = emptyList()
  @Volatile private var latestSecondaryHandPoints: List<NormalizedPoint> = emptyList()
  @Volatile private var latestHandsDetectedCount: Int = 0
  @Volatile private var latestPrimaryHandSide: String? = null
  @Volatile private var latestHandConnections: List<Pair<Int, Int>> = emptyList()
  @Volatile private var latestIsMediaPipeActive = false
  @Volatile private var latestPredictedRoi: NormalizedRect? = null
  @Volatile private var latestYuvCentroid: NormalizedPoint? = null
  @Volatile private var latestYuvFgRatio = 0f
  @Volatile private var latestStaticPoseLabel: String? = null
  @Volatile private var latestTemporalLabel: String? = null
  @Volatile private var latestFingerCount: Int? = null
  @Volatile private var latestWristAngleDeg = 0f
  @Volatile private var latestHandDepthZ = 0f
  @Volatile private var latestFaceCenter: NormalizedPoint? = null
  @Volatile private var latestFaceYaw = 0f
  @Volatile private var latestFacePitch = 0f
  @Volatile private var latestFaceRoll = 0f
  @Volatile private var latestLeftEye: Float? = null
  @Volatile private var latestRightEye: Float? = null
  @Volatile private var latestHoldProgress = 0f
  @Volatile private var latestPinchRatio = 1f
  @Volatile private var latestPinchDistanceCm: Float? = null
  @Volatile private var latestPeakVelocity = 0f
  @Volatile private var latestMeanLuma = 0.5f
  @Volatile private var latestEgoSuppressed = false
  @Volatile private var lastDetectedGesture: GestureType? = null
  @Volatile private var lastCustomName: String? = null
  @Volatile private var lastDetectedTimestamp = 0L

  fun setUserSoftPaused(paused: Boolean) {
    val dragEndCallback: (() -> Unit)?
    val settings = settingsProvider()
    val nowMs = SystemClock.elapsedRealtime()
    synchronized(stateLock) {
      isUserSoftPaused = paused
      if (paused) {
        dragEndCallback = prepareEndActivePointerDragLocked(settings.pointerMode)
        currentStage = PipelineStage.SLEEP_USER_PAUSED
        latestPointerPos = null
        isPinchClosedVisual = false
      } else {
        dragEndCallback = null
        currentStage = PipelineStage.ACTIVE_TRACKING
      }
    }
    dragEndCallback?.invoke()
    if (paused) {
      onPointerPositionUpdated(null, PointerMode.OFF, false, false)
    }
    if (!isClosed) {
      emitTelemetry(0f, 0f, 0f, 0f, settings, nowMs)
    }
  }

  fun toggleUserSoftPause(): Boolean {
    val next: Boolean
    val dragEndCallback: (() -> Unit)?
    val settings = settingsProvider()
    val nowMs = SystemClock.elapsedRealtime()
    synchronized(stateLock) {
      next = !isUserSoftPaused
      isUserSoftPaused = next
      if (next) {
        dragEndCallback = prepareEndActivePointerDragLocked(settings.pointerMode)
        currentStage = PipelineStage.SLEEP_USER_PAUSED
        latestPointerPos = null
        isPinchClosedVisual = false
      } else {
        dragEndCallback = null
        currentStage = PipelineStage.ACTIVE_TRACKING
      }
    }
    dragEndCallback?.invoke()
    if (next) {
      onPointerPositionUpdated(null, PointerMode.OFF, false, false)
    }
    if (!isClosed) {
      emitTelemetry(0f, 0f, 0f, 0f, settings, nowMs)
    }
    return next
  }

  fun isSoftPaused(): Boolean = isUserSoftPaused

  fun endActivePointerDrag() {
    val modeSnapshot = settingsProvider().pointerMode
    val dragEndCallback =
      synchronized(stateLock) {
        isPinchClosedVisual = false
        prepareEndActivePointerDragLocked(modeSnapshot)
      }
    dragEndCallback?.invoke()
    if (!isClosed) {
      onPointerPositionUpdated(null, PointerMode.OFF, false, false)
    }
  }

  fun cancelActivePointerDrag() {
    val posSnapshot: NormalizedPoint?
    val modeSnapshot = settingsProvider().pointerMode
    val pinching: Boolean
    synchronized(stateLock) {
      isPointerDragging = false
      pinchClosedStartMs = 0L
      pinchFired = false
      posSnapshot = latestPointerPos
      pinching = isPinchClosedVisual
    }
    if (!isClosed) {
      onPointerPositionUpdated(posSnapshot, modeSnapshot, pinching, false)
    }
  }

  fun setRecordingMode(recording: Boolean) {
    synchronized(stateLock) {
      isRecordingTrail = recording
      if (recording) {
        recordingSampleBuffer.clear()
      }
    }
    if (recording) {
      onRecordingPointsUpdated(emptyList(), emptyList())
    }
  }

  fun getRecordedTrajectory(): Pair<List<NormalizedPoint>, List<SpatioTemporalSample>> {
    val samples = synchronized(stateLock) { recordingSampleBuffer.toList() }
    return samples.map { NormalizedPoint(it.x, it.y) } to samples
  }

  @OptIn(ExperimentalGetImage::class)
  override fun analyze(imageProxy: ImageProxy) {
    if (isClosed) {
      imageProxy.close()
      return
    }

    val nowMs = SystemClock.elapsedRealtime()
    val settings = settingsProvider()

    if (!sensorFusion.isScreenInteractive()) {
      val dragEnd: (() -> Unit)?
      val shouldUpdate: Boolean
      synchronized(stateLock) {
        val enteringSleep = currentStage != PipelineStage.SLEEP_SCREEN_OFF
        currentStage = PipelineStage.SLEEP_SCREEN_OFF
        latestPointerPos = null
        isPinchClosedVisual = false
        dragEnd = prepareEndActivePointerDragLocked(settings.pointerMode)
        shouldUpdate = enteringSleep || (nowMs - lastAnalyzedAtMs >= WATCHDOG_INTERVAL_MS)
        if (shouldUpdate) {
          lastAnalyzedAtMs = nowMs
        }
      }
      dragEnd?.invoke()
      if (shouldUpdate) {
        onPointerPositionUpdated(null, PointerMode.OFF, false, false)
        emitTelemetry(0f, 0f, 0f, 0f, settings, nowMs)
      }
      imageProxy.close()
      return
    }

    // Safety guard in case an async driver callback stalls: only supersede active token cleanly
    val existingToken = activeFrameToken.get()
    if (existingToken != 0L && nowMs - activeFrameStartedAtMs > PIPELINE_STALL_TIMEOUT_MS) {
      activeFrameToken.compareAndSet(existingToken, 0L)
    }

    val thermalFloor = if (sensorFusion.isThermalThrottled) 105L else 0L
    val targetIntervalMs =
      when {
        isRecordingTrail -> min(settings.fpsMode.intervalMs, 50L)
        isUserSoftPaused -> max(WATCHDOG_INTERVAL_MS, thermalFloor)
        settings.adaptivePowerWatchdog && currentStage == PipelineStage.STANDBY_WATCHDOG ->
          max(WATCHDOG_INTERVAL_MS, thermalFloor)
        else -> max(settings.fpsMode.intervalMs, thermalFloor)
      }

    if (nowMs - lastAnalyzedAtMs < targetIntervalMs) {
      imageProxy.close()
      return
    }
    lastAnalyzedAtMs = nowMs

    fpsFrameCount++
    if (nowMs - fpsWindowStartMs >= 1000L) {
      currentFps = fpsFrameCount
      fpsFrameCount = 0
      fpsWindowStartMs = nowMs
    }

    val egoSuppressed =
      settings.imuCompensationEnabled &&
        sensorFusion.gyroAngularSpeedRadSec > GYRO_SUPPRESSION_RAD_SEC
    latestEgoSuppressed = egoSuppressed

    val rotation = imageProxy.imageInfo.rotationDegrees

    // 1. Chromatic Skin Mask + Adaptive Background Subtraction (RGBA_8888 & YUV_420_888)
    val yuvResult =
      if (
        settings.enableYuvSegmentation ||
          settings.enableOpticalEngine ||
          settings.adaptivePowerWatchdog ||
          settings.adaptiveLowLightEnabled
      ) {
        yuvSegmenter.analyzeImageProxy(
          imageProxy = imageProxy,
          rotationDegrees = rotation,
          mirrorHorizontal = settings.mirrorHorizontal,
          sensitivity = settings.sensitivity,
          enableSkinMask = settings.enableYuvSegmentation,
          hardwareProximityNear = sensorFusion.isNearProximityHardware,
          nowMs = nowMs,
        )
      } else {
        null
      }

    val meanLuma = yuvResult?.meanLuma ?: latestMeanLuma
    latestMeanLuma = meanLuma
    latestYuvCentroid = yuvResult?.foregroundCentroid
    latestYuvFgRatio = yuvResult?.foregroundRatio ?: 0f
    onLuminanceSampled(meanLuma)

    // Proximity cover detection
    var proximityRatio = 0f
    if (yuvResult?.isCovered == true && settings.enableOpticalEngine && !isRecordingTrail) {
      if (coverStartMs == 0L) coverStartMs = nowMs
      val elapsed = nowMs - coverStartMs
      proximityRatio = (elapsed / 300f).coerceIn(0f, 1f)
      if (coverArmed && elapsed >= 260L) {
        coverArmed = false
        tryEmitGesture(
          RawGestureDetection(
            gesture = GestureType.PROXIMITY_COVER,
            source = DetectionSource.YUV_CHROMA,
            confidence = if (sensorFusion.isNearProximityHardware) 0.98f else 0.92f,
          ),
          settings,
          nowMs,
        )
      }
    } else {
      coverStartMs = 0L
      coverArmed = true
    }

    // YUV/Optical wave fallback when neural skeleton does not hold a hand
    if (
      !isUserSoftPaused &&
        !isWakeLocked(settings, nowMs) &&
        yuvResult != null &&
        !yuvResult.isCovered &&
        !egoSuppressed &&
        settings.enableOpticalEngine &&
        !isRecordingTrail &&
        yuvResult.rawCentroidMoved &&
        latestHandPoints.isEmpty() &&
        settings.pointerMode == PointerMode.OFF &&
        yuvResult.motionEnergy > 0.19f
    ) {
      val dx = yuvResult.motionDx
      val dy = yuvResult.motionDy
      val absDx = abs(dx)
      val absDy = abs(dy)
      val waveThreshold = 0.32f - (settings.sensitivity * 0.14f)
      val candidate =
        when {
          absDx > waveThreshold && absDx > absDy * 1.38f ->
            if (dx > 0f) GestureType.SWIPE_RIGHT else GestureType.SWIPE_LEFT
          absDy > waveThreshold && absDy > absDx * 1.38f ->
            if (dy < 0f) GestureType.SWIPE_UP else GestureType.SWIPE_DOWN
          else -> null
        }

      if (candidate != null) {
        val isOppositeReturn =
          nowMs < opticalRefractoryUntilMs && isOppositeGesture(candidate, lastOpticalGesture)
        yuvSegmenter.clearMotionTrail()
        if (!isOppositeReturn) {
          val dispMag = max(absDx, absDy)
          val source =
            if (settings.enableYuvSegmentation) DetectionSource.YUV_CHROMA
            else DetectionSource.OPTICAL_FLOW
          val emitted =
            tryEmitGesture(
              RawGestureDetection(
                gesture = candidate,
                source = source,
                confidence = min(0.96f, 0.68f + dispMag),
              ),
              settings,
              nowMs,
            )
          if (emitted) {
            lastOpticalGesture = candidate
            opticalRefractoryUntilMs = nowMs + 500L
          }
        }
      }
    }

    val optDx = yuvResult?.motionDx ?: 0f
    val optDy = yuvResult?.motionDy ?: 0f
    val optEnergy = yuvResult?.motionEnergy ?: 0f

    val hasMotionSignal =
      isRecordingTrail ||
        settings.pointerMode != PointerMode.OFF ||
        settings.analogControlMode != AnalogControlMode.OFF ||
        optEnergy > 0.14f ||
        (yuvResult?.foregroundRatio ?: 0f) > 0.03f ||
        proximityRatio > 0.1f ||
        sensorFusion.isNearProximityHardware

    synchronized(stateLock) {
      if (!isUserSoftPaused) {
        if (hasMotionSignal) {
          lastPresenceActivityMs = nowMs
          if (currentStage == PipelineStage.STANDBY_WATCHDOG || currentStage == PipelineStage.SLEEP_USER_PAUSED) {
            currentStage = PipelineStage.ACTIVE_TRACKING
          }
        } else if (
          settings.adaptivePowerWatchdog &&
            latestHandPoints.isEmpty() &&
            latestFaceCenter == null &&
            nowMs - lastPresenceActivityMs > WATCHDOG_IDLE_TIMEOUT_MS
        ) {
          currentStage = PipelineStage.STANDBY_WATCHDOG
        } else if (!settings.adaptivePowerWatchdog && currentStage == PipelineStage.STANDBY_WATCHDOG) {
          currentStage = PipelineStage.ACTIVE_TRACKING
        }
      } else {
        currentStage = PipelineStage.SLEEP_USER_PAUSED
      }
    }

    val acquiredInFlight =
      synchronized(lifecycleLock) {
        if (isClosed) {
          false
        } else {
          inFlightFramesCount.incrementAndGet()
          true
        }
      }
    if (!acquiredInFlight) {
      imageProxy.close()
      return
    }

    fun releaseInFlightFrame() {
      val shouldDispose =
        synchronized(lifecycleLock) {
          inFlightFramesCount.decrementAndGet() == 0 && isClosed
        }
      if (shouldDispose) {
        disposeDetectorsIfClosed()
      }
    }

    val mpLoaded = settings.enableMediaPipeEngine && mediaPipeEngine.ensureLoaded(appContext)
    latestIsMediaPipeActive = mpLoaded

    val shouldRunNeural =
      (isUserSoftPaused || currentStage != PipelineStage.STANDBY_WATCHDOG) &&
        (mpLoaded || settings.enablePoseEngine || settings.enableFaceEngine || isRecordingTrail)

    val frameToken = frameSequence.incrementAndGet()
    if (!shouldRunNeural || isClosed || !activeFrameToken.compareAndSet(0L, frameToken)) {
      if (!isClosed) {
        emitTelemetry(optDx, optDy, optEnergy, proximityRatio, settings, nowMs)
      }
      imageProxy.close()
      releaseInFlightFrame()
      return
    }
    activeFrameStartedAtMs = nowMs

    // 2. Lease-pooled Upright Bitmap & IMMEDIATE ImageProxy close (frees CameraX queue right away!)
    val uprightBitmap =
      uprightExtractor.acquireUprightBitmap(
        imageProxy = imageProxy,
        rotationDegrees = rotation,
        mirrorHorizontal = settings.mirrorHorizontal,
      )
    imageProxy.close()

    if (uprightBitmap == null || isClosed) {
      uprightExtractor.releaseUprightBitmap(uprightBitmap)
      activeFrameToken.compareAndSet(frameToken, 0L)
      if (!isClosed) {
        emitTelemetry(optDx, optDy, optEnergy, proximityRatio, settings, nowMs)
      }
      releaseInFlightFrame()
      return
    }

    val bitmapInput = InputImage.fromBitmap(uprightBitmap, 0)
    val bmpW = uprightBitmap.width.toFloat()
    val bmpH = uprightBitmap.height.toFloat()

    val hasFacePauseToggle =
      actionForGestureProvider(GestureType.BLINK_WINK) == DeviceAction.TOGGLE_DETECTOR_PAUSE ||
        actionForGestureProvider(GestureType.HEAD_TURN_LEFT) == DeviceAction.TOGGLE_DETECTOR_PAUSE ||
        actionForGestureProvider(GestureType.HEAD_TURN_RIGHT) == DeviceAction.TOGGLE_DETECTOR_PAUSE

    val runFace =
      if (isUserSoftPaused) {
        settings.enableFaceEngine && hasFacePauseToggle
      } else {
        settings.enableFaceEngine ||
          settings.pointerMode == PointerMode.HEAD_POINTER ||
          settings.pointerMode == PointerMode.HEAD_HAND_FUSION
      }

    // Allow Pose fallback even in SoftPause when MediaPipe isn't loaded so PALM_HOLD can still unpause
    val runPoseWhenMpMisses =
      if (isUserSoftPaused) {
        !mpLoaded &&
          (settings.enablePoseEngine ||
            actionForGestureProvider(GestureType.PALM_HOLD) == DeviceAction.TOGGLE_DETECTOR_PAUSE)
      } else {
        settings.enablePoseEngine || (isRecordingTrail && !mpLoaded)
      }

    val predictedRoi =
      if (settings.enableKalmanRoi) {
        kalmanTracker.predictNextRoi(nowMs)
      } else {
        null
      }

    if (mpLoaded) {
      latestPredictedRoi = predictedRoi
    } else {
      latestSecondaryHandPoints = emptyList()
      latestHandsDetectedCount = 0
      latestPrimaryHandSide = null
      latestTemporalLabel = null
      latestPredictedRoi = predictedRoi
      latestStaticPoseLabel = null
      latestFingerCount = null
      latestPinchDistanceCm = null
      temporalClassifier.reset()
      mediaPipeEngine.resetTransientStates()
    }

    // Acquire optional zoomed ROI bitmap when tracking <=1 hand; periodically probe full-frame
    // in bimanual mode so a second entering hand outside the ROI is still discovered quickly.
    val allowZoomedRoiForFrame =
      !settings.enableBimanualGestures ||
        (latestHandsDetectedCount <= 1 && frameToken % 8L != 0L)
    val roiPair: Pair<Bitmap, NormalizedRect>? =
      if (
        mpLoaded &&
          settings.enableKalmanRoi &&
          allowZoomedRoiForFrame &&
          !lastRoiMissed &&
          predictedRoi != null
      ) {
        uprightExtractor.acquireZoomedRoiBitmap(uprightBitmap, predictedRoi)
      } else {
        null
      }
    val mpBitmap = roiPair?.first ?: uprightBitmap
    val activeRoi = roiPair?.second

    // Ref-count uprightBitmap separately when shared with MediaPipe LIVE_STREAM so a stalled frame
    // never returns its Bitmap to PooledUprightExtractor while native MPImage is still reading it.
    val uprightRefs = AtomicInteger(1)
    fun releaseUprightRef() {
      if (uprightRefs.decrementAndGet() == 0) {
        uprightExtractor.releaseUprightBitmap(uprightBitmap)
      }
    }

    // Async barrier coordinating MediaPipe LIVE_STREAM + optional Face + optional Pose fallback
    val pendingCount = AtomicInteger(1 + (if (runFace) 1 else 0))

    fun finishStep() {
      if (pendingCount.decrementAndGet() == 0) {
        releaseUprightRef()

        val isOwnerFrame = activeFrameToken.compareAndSet(frameToken, 0L)
        if (isOwnerFrame && !isClosed) {
          val currentSettings = settingsProvider()
          val finishMs = SystemClock.elapsedRealtime()
          if (latestHandPoints.isNotEmpty() || latestFaceCenter != null) {
            lastPresenceActivityMs = finishMs
          }
          val pointerVisible =
            !isUserSoftPaused &&
              !isWakeLocked(currentSettings, finishMs) &&
              currentSettings.pointerMode != PointerMode.OFF
          val pointerSnapshot: NormalizedPoint?
          val pinchingSnapshot: Boolean
          val draggingSnapshot: Boolean
          synchronized(stateLock) {
            pointerSnapshot = latestPointerPos
            pinchingSnapshot = isPinchClosedVisual
            draggingSnapshot = isPointerDragging
          }
          onPointerPositionUpdated(
            if (pointerVisible) pointerSnapshot else null,
            currentSettings.pointerMode,
            pinchingSnapshot,
            draggingSnapshot,
          )
          emitTelemetry(optDx, optDy, optEnergy, proximityRatio, currentSettings, finishMs)
        }

        releaseInFlightFrame()
      }
    }

    fun trySchedulePoseFallback(onSkippedOrFailed: () -> Unit) {
      val scheduled =
        synchronized(lifecycleLock) {
          if (isClosed) {
            false
          } else {
            try {
              poseDetector.process(bitmapInput).addOnCompleteListener { poseTask ->
                if (poseTask.isSuccessful && !isClosed && activeFrameToken.get() == frameToken) {
                  val s2 = settingsProvider()
                  processPoseResult(
                    pose = poseTask.result,
                    width = bmpW,
                    height = bmpH,
                    preMirrored = s2.mirrorHorizontal,
                    settings = s2,
                    nowMs = SystemClock.elapsedRealtime(),
                  )
                }
                finishStep()
              }
              true
            } catch (_: Throwable) {
              false
            }
          }
        }
      if (!scheduled) {
        onSkippedOrFailed()
      }
    }

    if (runFace) {
      val faceScheduled =
        synchronized(lifecycleLock) {
          if (isClosed) {
            false
          } else {
            try {
              faceDetector.process(bitmapInput).addOnCompleteListener { task ->
                if (task.isSuccessful && !isClosed && activeFrameToken.get() == frameToken) {
                  val curSettings = settingsProvider()
                  processFaceResult(
                    faces = task.result,
                    width = bmpW,
                    height = bmpH,
                    preMirrored = curSettings.mirrorHorizontal,
                    settings = curSettings,
                    nowMs = SystemClock.elapsedRealtime(),
                  )
                }
                finishStep()
              }
              true
            } catch (_: Throwable) {
              false
            }
          }
        }
      if (!faceScheduled) {
        finishStep()
      }
    }

    val submittedMp =
      if (mpLoaded && !isClosed) {
        if (roiPair == null) {
          uprightRefs.incrementAndGet()
        }
        val mpImageRelease: () -> Unit =
          if (roiPair != null) {
            { uprightExtractor.releaseRoiBitmap(roiPair.first) }
          } else {
            { releaseUprightRef() }
          }
        val accepted =
          mediaPipeEngine.detectAsync(
            uprightBitmap = mpBitmap,
            nowMs = nowMs,
            enableBimanual = settings.enableBimanualGestures,
            mirrorHorizontal = settings.mirrorHorizontal,
            activeRoi = activeRoi,
            contextForReinit = appContext,
            onImageReleased = mpImageRelease,
          ) { mpOutput ->
            if (isClosed || activeFrameToken.get() != frameToken) {
              finishStep()
              return@detectAsync
            }
            val curSettings = settingsProvider()
            val cbMs = SystemClock.elapsedRealtime()
            if (mpOutput != null) {
              lastRoiMissed = false
              lastPresenceActivityMs = cbMs
              if (curSettings.enableKalmanRoi) {
                kalmanTracker.observeHandBounds(mpOutput.analysis.bounds, cbMs, isHighConfidence = true)
                latestPredictedRoi = mpOutput.analysis.bounds
              }
              handleMediaPipeHandOutput(mpOutput, curSettings, cbMs)
              finishStep()
            } else {
              lastRoiMissed = true
              latestSecondaryHandPoints = emptyList()
              latestHandsDetectedCount = 0
              latestPrimaryHandSide = null
              latestTemporalLabel = null
              latestPinchDistanceCm = null
              temporalClassifier.reset()
              if (curSettings.enableKalmanRoi) {
                kalmanTracker.onHandMissed()
              }
              latestStaticPoseLabel = null
              latestFingerCount = null

              if (runPoseWhenMpMisses && !isClosed) {
                trySchedulePoseFallback { finishStep() }
              } else {
                resetHandTrackingOutputs(curSettings, cbMs)
                finishStep()
              }
            }
          }
        if (!accepted) {
          mpImageRelease()
        }
        accepted
      } else {
        uprightExtractor.releaseRoiBitmap(roiPair?.first)
        false
      }

    if (!submittedMp) {
      if (runPoseWhenMpMisses && !isClosed) {
        trySchedulePoseFallback { finishStep() }
      } else {
        if (!isClosed && activeFrameToken.get() == frameToken) {
          if (settings.enableKalmanRoi) {
            kalmanTracker.onHandMissed()
          }
          resetHandTrackingOutputs(settings, nowMs)
        }
        finishStep()
      }
    }
  }

  private fun resetHandTrackingOutputs(settings: CalibrationSettings, nowMs: Long) {
    var pendingDtwMatch: Pair<CustomGestureTemplate, Float>? = null
    val dragEndCallback: (() -> Unit)?
    synchronized(stateLock) {
      latestHandPoints = emptyList()
      latestSecondaryHandPoints = emptyList()
      latestHandsDetectedCount = 0
      latestPrimaryHandSide = null
      latestHandConnections = emptyList()
      latestPinchDistanceCm = null
      isPinchClosedVisual = false
      latestAnalogEngaged = false
      analogFilter.reset()
      handXFilter.reset()
      handYFilter.reset()

      // Evaluate any pending completed DTW trail before hand exited the frame
      val templates = customTemplatesProvider()
      if (
        !isUserSoftPaused &&
          !isWakeLocked(settings, nowMs) &&
          templates.any { it.enabled } &&
          dtwSampleBuffer.size >= 12 &&
          isCurvedCustomShape(dtwSampleBuffer.map { NormalizedPoint(it.x, it.y) }) &&
          nowMs - lastCustomTriggerAtMs > settings.cooldownMs
      ) {
        val match =
          DtwGestureEngine.matchSpatioTemporalTemplate(
            dtwSampleBuffer,
            templates,
            settings.dtwSensitivity,
          )
        if (match != null) {
          lastCustomTriggerAtMs = nowMs
          lastTriggerAtMs = nowMs
          lastDetectedGesture = null
          lastCustomName = match.template.name
          lastDetectedTimestamp = System.currentTimeMillis()
          refreshWakeWindowLocked(settings, nowMs)
          pendingDtwMatch = match.template to match.confidence
        }
      }
      dtwSampleBuffer.clear()

      dragEndCallback = prepareEndActivePointerDragLocked(settings.pointerMode)
      if (settings.pointerMode == PointerMode.HAND_POINTER || settings.pointerMode == PointerMode.OFF) {
        latestPointerPos = null
      }
    }
    dragEndCallback?.invoke()
    pendingDtwMatch?.let { (tpl, conf) -> onCustomGestureDetected(tpl, conf) }
  }

  private fun handleMediaPipeHandOutput(
    output: MediaPipeFrameOutput,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    val analysis = output.analysis
    latestHandPoints = analysis.points21
    latestSecondaryHandPoints = output.secondaryHandPoints
    latestHandsDetectedCount = output.handsDetectedCount
    latestPrimaryHandSide = output.primaryHandSide
    latestHandConnections = MediaPipeHandEngine.HAND_CONNECTIONS
    latestStaticPoseLabel = analysis.staticPoseLabel
    latestFingerCount = analysis.fingerCount
    latestWristAngleDeg = analysis.wristAngleDeg
    latestHandDepthZ = analysis.avgZ
    latestPinchRatio = analysis.pinchRatio
    latestPinchDistanceCm = analysis.pinchDistanceCm

    // HandSkeletonSmoother in MediaPipeHandEngine already One-Euro smoothed all 21 joints.
    // Keep Pose fallback filters warm and expire stale shoulder baseline when Pose isn't running.
    val smoothX = analysis.primaryIndexTip.x
    val smoothY = analysis.primaryIndexTip.y
    synchronized(stateLock) {
      handXFilter.filter(smoothX, nowMs)
      handYFilter.filter(smoothY, nowMs)
      if (lastPoseBaselineMs > 0L && nowMs - lastPoseBaselineMs > 4000L) {
        latestShoulderY = 0.78f
        latestBodyScale = 0.35f
        lastPoseBaselineMs = 0L
      }
    }
    val (vx, vy) = kalmanTracker.currentVelocity()
    val speed = hypot(vx, vy)
    latestPeakVelocity = max(latestPeakVelocity * 0.6f, speed)

    val sample =
      SpatioTemporalSample(
        x = smoothX,
        y = smoothY,
        z = analysis.avgZ,
        pinchOpenness = analysis.pinchRatio,
        wristAngleRad = analysis.wristAngleRad,
        velocity = speed,
      )

    if (isRecordingTrail) {
      var recordingSnapshot: Pair<List<NormalizedPoint>, List<SpatioTemporalSample>>? = null
      synchronized(stateLock) {
        val prevRec = recordingSampleBuffer.lastOrNull()
        if (prevRec == null || hypot(smoothX - prevRec.x, smoothY - prevRec.y) > 0.012f) {
          if (recordingSampleBuffer.size < 90) {
            recordingSampleBuffer.add(sample)
            recordingSnapshot =
              recordingSampleBuffer.map { NormalizedPoint(it.x, it.y) } to
                recordingSampleBuffer.toList()
          }
        }
      }
      recordingSnapshot?.let { (pts, samples) -> onRecordingPointsUpdated(pts, samples) }
      return
    }

    // Soft-Pause: only permit static/palm gesture if mapped to TOGGLE_DETECTOR_PAUSE
    if (isUserSoftPaused) {
      output.stableStaticGesture?.let { st ->
        if (actionForGestureProvider(st) == DeviceAction.TOGGLE_DETECTOR_PAUSE) {
          tryEmitGesture(
            RawGestureDetection(st, DetectionSource.MEDIAPIPE_21, 0.95f),
            settings,
            nowMs,
          )
        }
      }
      if (actionForGestureProvider(GestureType.PALM_HOLD) == DeviceAction.TOGGLE_DETECTOR_PAUSE) {
        val fsmOut =
          synchronized(stateLock) {
            kinematicsFsm.update(
              x = smoothX,
              y = smoothY,
              shoulderY = latestShoulderY,
              bodyScale = latestBodyScale,
              sensitivity = settings.sensitivity,
              holdDurationMs = settings.holdDurationMs,
              nowMs = nowMs,
              allowSwipes = false,
            )
          }
        latestHoldProgress = if (analysis.fingerCount >= 3) fsmOut.holdProgress else 0f
        if (fsmOut.detectedGesture == GestureType.PALM_HOLD && analysis.fingerCount >= 3) {
          tryEmitGesture(
            RawGestureDetection(GestureType.PALM_HOLD, DetectionSource.MEDIAPIPE_21, fsmOut.confidence),
            settings,
            nowMs,
          )
        }
      } else {
        latestHoldProgress = 0f
      }
      return
    }

    val wakeLocked = isWakeLocked(settings, nowMs)

    // XR Gaze + Pinch Fusion Mode & Direct Hand Air Pointer Mode (require wake unlock when guard enabled)
    if (
      !wakeLocked &&
        (settings.pointerMode == PointerMode.HEAD_HAND_FUSION ||
          settings.pointerMode == PointerMode.HAND_POINTER)
    ) {
      val mode = settings.pointerMode
      val cursor =
        if (mode == PointerMode.HAND_POINTER) {
          val cursorX = ((smoothX - 0.5f) * 1.8f + 0.5f).coerceIn(0.02f, 0.98f)
          val cursorY = ((smoothY - 0.45f) * 1.8f + 0.5f).coerceIn(0.02f, 0.98f)
          NormalizedPoint(cursorX, cursorY).also { newCursor ->
            synchronized(stateLock) {
              val prev = latestPointerPos
              if (prev == null || hypot(newCursor.x - prev.x, newCursor.y - prev.y) > 0.015f) {
                refreshWakeWindowLocked(settings, nowMs)
              }
              latestPointerPos = newCursor
            }
          }
        } else {
          synchronized(stateLock) { latestPointerPos } ?: NormalizedPoint(0.5f, 0.5f)
        }

      val isClosedPinch = analysis.isPinched || analysis.pinchRatio < 0.34f
      val isOpenPinch = !analysis.isPinched && analysis.pinchRatio > 0.48f
      updatePointerPinchInteraction(cursor, mode, isClosedPinch, isOpenPinch, settings, nowMs)
      return
    } else {
      val dragEndCallback =
        synchronized(stateLock) {
          isPinchClosedVisual = false
          if (settings.pointerMode == PointerMode.OFF || wakeLocked) {
            if (settings.pointerMode == PointerMode.OFF || settings.pointerMode == PointerMode.HAND_POINTER) {
              latestPointerPos = null
            }
          }
          prepareEndActivePointerDragLocked(settings.pointerMode)
        }
      dragEndCallback?.invoke()
      if (!wakeLocked && settings.pointerMode == PointerMode.HEAD_POINTER) {
        return
      }
    }

    // Continuous Analog Modes (gated by Wake Guard when locked; reset filter on disengage/mode switch)
    if (lastAnalogMode != settings.analogControlMode) {
      synchronized(stateLock) {
        analogFilter.reset()
        lastAnalogMode = settings.analogControlMode
      }
    }
    if (!wakeLocked) {
      when (settings.analogControlMode) {
        AnalogControlMode.ROTARY_VOLUME -> {
          if (analysis.fingerCount >= 2 || analysis.isPinched) {
            val smoothedKnob =
              synchronized(stateLock) {
                latestAnalogEngaged = true
                refreshWakeWindowLocked(settings, nowMs)
                val rawKnob = ((analysis.wristAngleDeg + 55f) / 110f).coerceIn(0f, 1f)
                analogFilter.filter(rawKnob, nowMs).coerceIn(0f, 1f).also {
                  latestAnalogLevel = it
                }
              }
            onAnalogLevelChanged(AnalogControlMode.VOLUME, smoothedKnob)
            if (analysis.isPinched) {
              synchronized(stateLock) { kinematicsFsm.reset() }
              return
            }
          } else {
            synchronized(stateLock) {
              if (latestAnalogEngaged) analogFilter.reset()
              latestAnalogEngaged = false
            }
          }
        }
        AnalogControlMode.VOLUME,
        AnalogControlMode.BRIGHTNESS -> {
          val inPosture = analysis.isPinched || smoothY < latestShoulderY - 0.08f
          if (inPosture) {
            val smoothedLevel =
              synchronized(stateLock) {
                latestAnalogEngaged = true
                refreshWakeWindowLocked(settings, nowMs)
                val rawLevel =
                  normalizeAnalogVerticalLevel(smoothY, settings.analogMinY, settings.analogMaxY)
                analogFilter.filter(rawLevel, nowMs).coerceIn(0f, 1f).also {
                  latestAnalogLevel = it
                }
              }
            onAnalogLevelChanged(settings.analogControlMode, smoothedLevel)
            if (analysis.isPinched) {
              synchronized(stateLock) { kinematicsFsm.reset() }
              return
            }
          } else {
            synchronized(stateLock) {
              if (latestAnalogEngaged) analogFilter.reset()
              latestAnalogEngaged = false
            }
          }
        }
        AnalogControlMode.OFF -> {
          synchronized(stateLock) {
            if (latestAnalogEngaged) analogFilter.reset()
            latestAnalogEngaged = false
          }
        }
      }
    } else {
      synchronized(stateLock) {
        if (latestAnalogEngaged) analogFilter.reset()
        latestAnalogEngaged = false
      }
    }

    // Bimanual 2-Hand Gestures (Spread / Pinch)
    if (output.bimanualGesture != null && settings.enableBimanualGestures) {
      val emitted =
        tryEmitGesture(
          RawGestureDetection(
            gesture = output.bimanualGesture,
            source = DetectionSource.BIMANUAL_21,
            confidence = 0.94f,
          ),
          settings,
          nowMs,
        )
      if (emitted) {
        synchronized(stateLock) {
          temporalClassifier.reset()
          kinematicsFsm.reset()
        }
        return
      }
    }

    // Pure-Kotlin Temporal Sequence Classifier (WAVE_SHAKE & noise rejection)
    if (settings.enableTemporalClassifier) {
      val temporalResult =
        synchronized(stateLock) {
          temporalClassifier.update(
            TemporalGestureClassifier.TemporalFrame(
              timeMs = nowMs,
              x = smoothX,
              y = smoothY,
              z = analysis.avgZ,
              palmSpan = analysis.palmSpan,
              pinchRatio = analysis.pinchRatio,
              wristAngleRad = analysis.wristAngleRad,
              fingerCount = analysis.fingerCount,
            ),
            sensitivity = settings.sensitivity,
          )
        }
      latestTemporalLabel = temporalResult.label
      if (temporalResult.gesture != null) {
        val emitted =
          tryEmitGesture(
            RawGestureDetection(
              gesture = temporalResult.gesture,
              source = DetectionSource.TEMPORAL_SEQ,
              confidence = temporalResult.confidence,
            ),
            settings,
            nowMs,
          )
        if (emitted) {
          synchronized(stateLock) {
            kinematicsFsm.reset()
            dtwSampleBuffer.clear()
          }
          return
        }
      }
    } else {
      latestTemporalLabel = null
    }

    // Z-Axis Air Push trigger
    if (output.airPushDetected) {
      val emitted =
        tryEmitGesture(
          RawGestureDetection(
            gesture = GestureType.AIR_PUSH,
            source = DetectionSource.MEDIAPIPE_21,
            confidence = 0.93f,
          ),
          settings,
          nowMs,
        )
      if (emitted) return
    }

    // Static 21-point 3D micro-gestures (Fist, Peace V, 3 Fingers, OK, Thumbs Up/Down)
    if (output.stableStaticGesture != null && speed < 0.7f) {
      val emitted =
        tryEmitGesture(
          RawGestureDetection(
            gesture = output.stableStaticGesture,
            source = DetectionSource.MEDIAPIPE_21,
            confidence = 0.95f,
          ),
          settings,
          nowMs,
        )
      if (emitted) return
    }

    // Multi-Feature Spatio-Temporal DTW buffer (gated by Wake Guard when locked)
    val templates = customTemplatesProvider()
    val hasActiveTemplates = !wakeLocked && templates.any { it.enabled }
    var dtwMatch: Pair<CustomGestureTemplate, Float>? = null
    synchronized(stateLock) {
      if (hasActiveTemplates) {
        val prevSample = dtwSampleBuffer.lastOrNull()
        val moved = prevSample == null || hypot(smoothX - prevSample.x, smoothY - prevSample.y) > 0.014f
        if (moved) {
          dtwSampleBuffer.add(sample)
          if (dtwSampleBuffer.size > 48) dtwSampleBuffer.removeAt(0)
          dtwTrailLastMoveMs = nowMs
        } else if (dtwSampleBuffer.size >= 12 && nowMs - dtwTrailLastMoveMs > 190L) {
          if (
            isCurvedCustomShape(dtwSampleBuffer.map { NormalizedPoint(it.x, it.y) }) &&
              nowMs - lastCustomTriggerAtMs > settings.cooldownMs
          ) {
            val match =
              DtwGestureEngine.matchSpatioTemporalTemplate(
                dtwSampleBuffer,
                templates,
                settings.dtwSensitivity,
              )
            if (match != null) {
              dtwSampleBuffer.clear()
              kinematicsFsm.reset()
              lastCustomTriggerAtMs = nowMs
              lastTriggerAtMs = nowMs
              lastDetectedGesture = null
              lastCustomName = match.template.name
              lastDetectedTimestamp = System.currentTimeMillis()
              refreshWakeWindowLocked(settings, nowMs)
              dtwMatch = match.template to match.confidence
            }
          }
          if (dtwMatch == null) {
            dtwSampleBuffer.clear()
          }
        }
      } else if (dtwSampleBuffer.isNotEmpty()) {
        dtwSampleBuffer.clear()
      }
    }
    dtwMatch?.let { (tpl, conf) ->
      onCustomGestureDetected(tpl, conf)
      return
    }

    // Kinematic FSM for fast directional swipes & open palm hold
    val fsmOutput =
      synchronized(stateLock) {
        kinematicsFsm.update(
          x = smoothX,
          y = smoothY,
          shoulderY = latestShoulderY,
          bodyScale = latestBodyScale,
          sensitivity = settings.sensitivity,
          holdDurationMs = settings.holdDurationMs,
          nowMs = nowMs,
        )
      }

    latestHoldProgress = if (analysis.fingerCount >= 3) fsmOutput.holdProgress else 0f
    latestPeakVelocity = fsmOutput.peakVelocity
    currentStage =
      when (fsmOutput.state) {
        GestureKinematicsFsm.State.REFRACTORY_RETURN -> PipelineStage.REFRACTORY
        else -> PipelineStage.ACTIVE_TRACKING
      }

    if (fsmOutput.detectedGesture != null) {
      if (fsmOutput.detectedGesture == GestureType.PALM_HOLD && analysis.fingerCount < 3) {
        // Static Fist / Thumbs gestures handle closed-hand holds cleanly
      } else {
        // Preserve in-progress curved DTW trails from being wiped out mid-arc by a swipe leg
        val isBuildingCurve =
          synchronized(stateLock) {
            hasActiveTemplates &&
              dtwSampleBuffer.size >= 8 &&
              isCurvedCustomShape(dtwSampleBuffer.map { NormalizedPoint(it.x, it.y) })
          }
        if (!isBuildingCurve) {
          val emitted =
            tryEmitGesture(
              RawGestureDetection(
                gesture = fsmOutput.detectedGesture,
                source = DetectionSource.MEDIAPIPE_21,
                confidence = fsmOutput.confidence,
              ),
              settings,
              nowMs,
            )
          if (emitted) {
            synchronized(stateLock) { dtwSampleBuffer.clear() }
            return
          }
        }
      }
    }

    // Discrete Metric 3D Pinch Tap (defer while holding an active OK_SIGN so 320ms dwell isn't hijacked)
    val deferPinchForOkSign =
      analysis.staticPose == GestureType.OK_SIGN &&
        actionForGestureProvider(GestureType.OK_SIGN) != DeviceAction.NONE
    if (fsmOutput.peakVelocity < 0.7f && !deferPinchForOkSign) {
      val shouldEmitPinch =
        synchronized(stateLock) {
          if (!analysis.isPinched && analysis.pinchRatio > 0.50f) {
            pinchWasOpen = true
            pinchClosedStartMs = 0L
            pinchFired = false
            false
          } else if (pinchWasOpen && analysis.isPinched) {
            if (pinchClosedStartMs == 0L) pinchClosedStartMs = nowMs
            if (!pinchFired && nowMs - pinchClosedStartMs in 75L..480L) {
              pinchFired = true
              pinchWasOpen = false
              true
            } else {
              false
            }
          } else {
            false
          }
        }
      if (shouldEmitPinch) {
        tryEmitGesture(
          RawGestureDetection(
            gesture = GestureType.PINCH_TAP,
            source = DetectionSource.MEDIAPIPE_21,
            confidence = if (analysis.pinchDistanceCm != null) 0.96f else 0.94f,
          ),
          settings,
          nowMs,
        )
      }
    } else if (deferPinchForOkSign) {
      synchronized(stateLock) {
        pinchClosedStartMs = 0L
        pinchFired = false
      }
    }
  }

  private fun updatePointerPinchInteraction(
    cursor: NormalizedPoint,
    pointerMode: PointerMode,
    isClosedPinch: Boolean,
    isOpenPinch: Boolean,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    var actionToInvoke: (() -> Unit)? = null
    synchronized(stateLock) {
      isPinchClosedVisual = isClosedPinch
      if (isOpenPinch) {
        if (isPointerDragging) {
          isPointerDragging = false
          refreshWakeWindowLocked(settings, nowMs)
          actionToInvoke = { onPointerDragEnd(cursor, pointerMode) }
        } else if (
          pinchWasOpen &&
            pinchClosedStartMs > 0L &&
            !pinchFired &&
            nowMs - pinchClosedStartMs in 60L..350L
        ) {
          pinchFired = true
          refreshWakeWindowLocked(settings, nowMs)
          actionToInvoke = { onPointerTap(cursor, pointerMode) }
        }
        pinchWasOpen = true
        pinchClosedStartMs = 0L
        pinchFired = false
      } else if (isClosedPinch && pinchWasOpen) {
        if (pinchClosedStartMs == 0L) {
          pinchClosedStartMs = nowMs
        } else if (!isPointerDragging && nowMs - pinchClosedStartMs >= 360L) {
          isPointerDragging = true
          pinchFired = true
          refreshWakeWindowLocked(settings, nowMs)
          actionToInvoke = { onPointerDragStart(cursor, pointerMode) }
        } else if (isPointerDragging) {
          refreshWakeWindowLocked(settings, nowMs)
          actionToInvoke = { onPointerDragMove(cursor, pointerMode) }
        }
      } else if (isPointerDragging && isClosedPinch) {
        refreshWakeWindowLocked(settings, nowMs)
        actionToInvoke = { onPointerDragMove(cursor, pointerMode) }
      }
    }
    actionToInvoke?.invoke()
  }

  private fun prepareEndActivePointerDragLocked(pointerMode: PointerMode): (() -> Unit)? {
    val callback =
      if (isPointerDragging) {
        isPointerDragging = false
        val cursor = latestPointerPos ?: NormalizedPoint(0.5f, 0.5f)
        val action: () -> Unit = { onPointerDragEnd(cursor, pointerMode) }
        action
      } else {
        null
      }
    pinchClosedStartMs = 0L
    pinchFired = false
    return callback
  }

  private fun processPoseResult(
    pose: Pose,
    width: Float,
    height: Float,
    preMirrored: Boolean,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    fun norm(landmark: PoseLandmark?): NormalizedPoint? {
      if (landmark == null || landmark.inFrameLikelihood < 0.45f) return null
      val rawX = (landmark.position.x / width).coerceIn(0f, 1f)
      val x = if (preMirrored) rawX else if (settings.mirrorHorizontal) 1f - rawX else rawX
      val y = (landmark.position.y / height).coerceIn(0f, 1f)
      return NormalizedPoint(x, y)
    }

    val leftShoulder = norm(pose.getPoseLandmark(PoseLandmark.LEFT_SHOULDER))
    val rightShoulder = norm(pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER))
    if (leftShoulder != null && rightShoulder != null) {
      latestBodyScale = hypot(leftShoulder.x - rightShoulder.x, leftShoulder.y - rightShoulder.y)
      lastPoseBaselineMs = nowMs
    }
    listOfNotNull(leftShoulder?.y, rightShoulder?.y).minOrNull()?.let {
      latestShoulderY = it
      lastPoseBaselineMs = nowMs
    }

    val landmarkIds =
      listOf(
        PoseLandmark.LEFT_SHOULDER,
        PoseLandmark.LEFT_ELBOW,
        PoseLandmark.LEFT_WRIST,
        PoseLandmark.LEFT_THUMB,
        PoseLandmark.LEFT_INDEX,
        PoseLandmark.LEFT_PINKY,
        PoseLandmark.RIGHT_SHOULDER,
        PoseLandmark.RIGHT_ELBOW,
        PoseLandmark.RIGHT_WRIST,
        PoseLandmark.RIGHT_THUMB,
        PoseLandmark.RIGHT_INDEX,
        PoseLandmark.RIGHT_PINKY,
      )

    val points = mutableListOf<NormalizedPoint>()
    val indexByType = mutableMapOf<Int, Int>()
    for (id in landmarkIds) {
      val pt = norm(pose.getPoseLandmark(id))
      if (pt != null) {
        indexByType[id] = points.size
        points.add(pt)
      }
    }

    val connectionPairs =
      listOf(
        PoseLandmark.LEFT_SHOULDER to PoseLandmark.LEFT_ELBOW,
        PoseLandmark.LEFT_ELBOW to PoseLandmark.LEFT_WRIST,
        PoseLandmark.LEFT_WRIST to PoseLandmark.LEFT_THUMB,
        PoseLandmark.LEFT_WRIST to PoseLandmark.LEFT_INDEX,
        PoseLandmark.LEFT_WRIST to PoseLandmark.LEFT_PINKY,
        PoseLandmark.RIGHT_SHOULDER to PoseLandmark.RIGHT_ELBOW,
        PoseLandmark.RIGHT_ELBOW to PoseLandmark.RIGHT_WRIST,
        PoseLandmark.RIGHT_WRIST to PoseLandmark.RIGHT_THUMB,
        PoseLandmark.RIGHT_WRIST to PoseLandmark.RIGHT_INDEX,
        PoseLandmark.RIGHT_WRIST to PoseLandmark.RIGHT_PINKY,
      )

    val resolvedConnections =
      connectionPairs.mapNotNull { (a, b) ->
        val ia = indexByType[a]
        val ib = indexByType[b]
        if (ia != null && ib != null) ia to ib else null
      }

    latestHandPoints = points
    latestHandConnections = resolvedConnections

    val leftActive =
      pose.getPoseLandmark(PoseLandmark.LEFT_INDEX)?.takeIf { it.inFrameLikelihood >= 0.55f }
        ?: pose.getPoseLandmark(PoseLandmark.LEFT_WRIST)?.takeIf { it.inFrameLikelihood >= 0.55f }
    val rightActive =
      pose.getPoseLandmark(PoseLandmark.RIGHT_INDEX)?.takeIf { it.inFrameLikelihood >= 0.55f }
        ?: pose.getPoseLandmark(PoseLandmark.RIGHT_WRIST)?.takeIf { it.inFrameLikelihood >= 0.55f }

    val useLeft =
      when {
        leftActive != null && rightActive != null -> leftActive.position.y < rightActive.position.y
        leftActive != null -> true
        else -> false
      }
    val primaryLandmark = if (useLeft) leftActive else rightActive

    if (primaryLandmark == null) {
      if (settings.enableKalmanRoi && !latestIsMediaPipeActive) {
        kalmanTracker.onHandMissed()
      }
      resetHandTrackingOutputs(settings, nowMs)
      synchronized(stateLock) {
        kinematicsFsm.reset()
        latestHoldProgress = 0f
        latestPeakVelocity = 0f
        latestPinchRatio = 1f
        pinchWasOpen = false
        if (currentStage == PipelineStage.REFRACTORY) {
          currentStage = PipelineStage.ACTIVE_TRACKING
        }
      }
      return
    }

    val rawPt = norm(primaryLandmark) ?: return
    val (smoothX, smoothY) =
      synchronized(stateLock) {
        handXFilter.filter(rawPt.x, nowMs) to handYFilter.filter(rawPt.y, nowMs)
      }

    val thumbPt =
      norm(pose.getPoseLandmark(if (useLeft) PoseLandmark.LEFT_THUMB else PoseLandmark.RIGHT_THUMB))
    val indexPt =
      norm(pose.getPoseLandmark(if (useLeft) PoseLandmark.LEFT_INDEX else PoseLandmark.RIGHT_INDEX))
    val wristPt =
      norm(pose.getPoseLandmark(if (useLeft) PoseLandmark.LEFT_WRIST else PoseLandmark.RIGHT_WRIST))

    var currentPinchRatio = 1f
    if (thumbPt != null && indexPt != null && wristPt != null) {
      val palmSpan = hypot(wristPt.x - indexPt.x, wristPt.y - indexPt.y).coerceAtLeast(0.045f)
      val thumbIndexDist = hypot(thumbPt.x - indexPt.x, thumbPt.y - indexPt.y)
      currentPinchRatio = (thumbIndexDist / palmSpan).coerceIn(0f, 2f)

      if (settings.enableKalmanRoi) {
        val halfSpan = max(0.10f, palmSpan * 1.15f)
        kalmanTracker.observeHandBounds(
          NormalizedRect(
            left = (smoothX - halfSpan).coerceIn(0f, 1f),
            top = (smoothY - halfSpan).coerceIn(0f, 1f),
            right = (smoothX + halfSpan).coerceIn(0f, 1f),
            bottom = (smoothY + halfSpan).coerceIn(0f, 1f),
          ),
          nowMs = nowMs,
          isHighConfidence = false,
        )
      }
    }
    latestPinchRatio = currentPinchRatio

    val sample = SpatioTemporalSample(x = smoothX, y = smoothY, pinchOpenness = currentPinchRatio)

    if (isRecordingTrail) {
      var recordingSnapshot: Pair<List<NormalizedPoint>, List<SpatioTemporalSample>>? = null
      synchronized(stateLock) {
        val prevRec = recordingSampleBuffer.lastOrNull()
        if (prevRec == null || hypot(smoothX - prevRec.x, smoothY - prevRec.y) > 0.012f) {
          if (recordingSampleBuffer.size < 90) {
            recordingSampleBuffer.add(sample)
            recordingSnapshot =
              recordingSampleBuffer.map { NormalizedPoint(it.x, it.y) } to
                recordingSampleBuffer.toList()
          }
        }
      }
      recordingSnapshot?.let { (pts, samples) -> onRecordingPointsUpdated(pts, samples) }
      return
    }

    if (isUserSoftPaused) {
      if (actionForGestureProvider(GestureType.PALM_HOLD) == DeviceAction.TOGGLE_DETECTOR_PAUSE) {
        val fsmOut =
          synchronized(stateLock) {
            kinematicsFsm.update(
              x = smoothX,
              y = smoothY,
              shoulderY = latestShoulderY,
              bodyScale = latestBodyScale,
              sensitivity = settings.sensitivity,
              holdDurationMs = settings.holdDurationMs,
              nowMs = nowMs,
              allowSwipes = false,
            )
          }
        latestHoldProgress = fsmOut.holdProgress
        if (fsmOut.detectedGesture == GestureType.PALM_HOLD) {
          tryEmitGesture(
            RawGestureDetection(GestureType.PALM_HOLD, DetectionSource.POSE_HAND, fsmOut.confidence),
            settings,
            nowMs,
          )
        }
      } else {
        latestHoldProgress = 0f
      }
      return
    }

    val wakeLocked = isWakeLocked(settings, nowMs)

    if (!wakeLocked && settings.pointerMode == PointerMode.HAND_POINTER) {
      val cursorX = ((smoothX - 0.5f) * 1.8f + 0.5f).coerceIn(0.02f, 0.98f)
      val cursorY = ((smoothY - 0.45f) * 1.8f + 0.5f).coerceIn(0.02f, 0.98f)
      val cursor = NormalizedPoint(cursorX, cursorY)
      synchronized(stateLock) {
        val prev = latestPointerPos
        if (prev == null || hypot(cursor.x - prev.x, cursor.y - prev.y) > 0.015f) {
          refreshWakeWindowLocked(settings, nowMs)
        }
        latestPointerPos = cursor
      }
      updatePointerPinchInteraction(
        cursor = cursor,
        pointerMode = PointerMode.HAND_POINTER,
        isClosedPinch = currentPinchRatio < 0.36f,
        isOpenPinch = currentPinchRatio > 0.52f,
        settings = settings,
        nowMs = nowMs,
      )
      return
    } else if (!wakeLocked && settings.pointerMode == PointerMode.HEAD_HAND_FUSION) {
      val cursor = synchronized(stateLock) { latestPointerPos } ?: NormalizedPoint(0.5f, 0.5f)
      if (thumbPt != null && indexPt != null && wristPt != null) {
        updatePointerPinchInteraction(
          cursor = cursor,
          pointerMode = PointerMode.HEAD_HAND_FUSION,
          isClosedPinch = currentPinchRatio < 0.36f,
          isOpenPinch = currentPinchRatio > 0.52f,
          settings = settings,
          nowMs = nowMs,
        )
      } else {
        val dragEndCallback =
          synchronized(stateLock) {
            isPinchClosedVisual = false
            prepareEndActivePointerDragLocked(PointerMode.HEAD_HAND_FUSION)
          }
        dragEndCallback?.invoke()
      }
      return
    } else {
      val dragEndCallback =
        synchronized(stateLock) {
          isPinchClosedVisual = false
          if (settings.pointerMode == PointerMode.OFF || settings.pointerMode == PointerMode.HAND_POINTER) {
            latestPointerPos = null
          }
          prepareEndActivePointerDragLocked(settings.pointerMode)
        }
      dragEndCallback?.invoke()
      if (!wakeLocked && settings.pointerMode == PointerMode.HEAD_POINTER) {
        return
      }
    }

    if (lastAnalogMode != settings.analogControlMode) {
      synchronized(stateLock) {
        analogFilter.reset()
        lastAnalogMode = settings.analogControlMode
      }
    }
    if (
      !wakeLocked &&
        (settings.analogControlMode == AnalogControlMode.VOLUME ||
          settings.analogControlMode == AnalogControlMode.BRIGHTNESS)
    ) {
      val inAnalogPosture = currentPinchRatio < 0.40f || smoothY < latestShoulderY - 0.08f
      if (inAnalogPosture) {
        val smoothedLevel =
          synchronized(stateLock) {
            latestAnalogEngaged = true
            refreshWakeWindowLocked(settings, nowMs)
            val rawLevel =
              normalizeAnalogVerticalLevel(smoothY, settings.analogMinY, settings.analogMaxY)
            analogFilter.filter(rawLevel, nowMs).coerceIn(0f, 1f).also {
              latestAnalogLevel = it
            }
          }
        onAnalogLevelChanged(settings.analogControlMode, smoothedLevel)
        if (currentPinchRatio < 0.40f) {
          synchronized(stateLock) { kinematicsFsm.reset() }
          return
        }
      } else {
        synchronized(stateLock) {
          if (latestAnalogEngaged) analogFilter.reset()
          latestAnalogEngaged = false
        }
      }
    } else {
      synchronized(stateLock) {
        if (latestAnalogEngaged) analogFilter.reset()
        latestAnalogEngaged = false
      }
    }

    val templates = customTemplatesProvider()
    val hasActiveTemplates = !wakeLocked && templates.any { it.enabled }
    var dtwMatch: Pair<CustomGestureTemplate, Float>? = null
    synchronized(stateLock) {
      if (hasActiveTemplates) {
        val prevTrail = dtwSampleBuffer.lastOrNull()
        val moved = prevTrail == null || hypot(smoothX - prevTrail.x, smoothY - prevTrail.y) > 0.014f
        if (moved) {
          dtwSampleBuffer.add(sample)
          if (dtwSampleBuffer.size > 48) dtwSampleBuffer.removeAt(0)
          dtwTrailLastMoveMs = nowMs
        } else if (dtwSampleBuffer.size >= 12 && nowMs - dtwTrailLastMoveMs > 190L) {
          if (
            isCurvedCustomShape(dtwSampleBuffer.map { NormalizedPoint(it.x, it.y) }) &&
              nowMs - lastCustomTriggerAtMs > settings.cooldownMs
          ) {
            val match =
              DtwGestureEngine.matchSpatioTemporalTemplate(
                dtwSampleBuffer,
                templates,
                settings.dtwSensitivity,
              )
            if (match != null) {
              dtwSampleBuffer.clear()
              kinematicsFsm.reset()
              lastCustomTriggerAtMs = nowMs
              lastTriggerAtMs = nowMs
              lastDetectedGesture = null
              lastCustomName = match.template.name
              lastDetectedTimestamp = System.currentTimeMillis()
              refreshWakeWindowLocked(settings, nowMs)
              dtwMatch = match.template to match.confidence
            }
          }
          if (dtwMatch == null) {
            dtwSampleBuffer.clear()
          }
        }
      } else if (dtwSampleBuffer.isNotEmpty()) {
        dtwSampleBuffer.clear()
      }
    }
    dtwMatch?.let { (tpl, conf) ->
      onCustomGestureDetected(tpl, conf)
      return
    }

    val fsmOutput =
      synchronized(stateLock) {
        kinematicsFsm.update(
          x = smoothX,
          y = smoothY,
          shoulderY = latestShoulderY,
          bodyScale = latestBodyScale,
          sensitivity = settings.sensitivity,
          holdDurationMs = settings.holdDurationMs,
          nowMs = nowMs,
        )
      }

    latestHoldProgress = fsmOutput.holdProgress
    latestPeakVelocity = fsmOutput.peakVelocity
    currentStage =
      when (fsmOutput.state) {
        GestureKinematicsFsm.State.REFRACTORY_RETURN -> PipelineStage.REFRACTORY
        else -> PipelineStage.ACTIVE_TRACKING
      }

    if (fsmOutput.detectedGesture != null) {
      val isBuildingCurve =
        synchronized(stateLock) {
          hasActiveTemplates &&
            dtwSampleBuffer.size >= 8 &&
            isCurvedCustomShape(dtwSampleBuffer.map { NormalizedPoint(it.x, it.y) })
        }
      if (!isBuildingCurve) {
        val emitted =
          tryEmitGesture(
            RawGestureDetection(
              gesture = fsmOutput.detectedGesture,
              source = DetectionSource.POSE_HAND,
              confidence = fsmOutput.confidence,
            ),
            settings,
            nowMs,
          )
        if (emitted) {
          synchronized(stateLock) { dtwSampleBuffer.clear() }
          return
        }
      }
    }

    if (thumbPt != null && indexPt != null && wristPt != null && fsmOutput.peakVelocity < 0.7f) {
      val shouldEmitPinch =
        synchronized(stateLock) {
          if (currentPinchRatio > 0.56f) {
            pinchWasOpen = true
            pinchClosedStartMs = 0L
            pinchFired = false
            false
          } else if (pinchWasOpen && currentPinchRatio < 0.34f) {
            if (pinchClosedStartMs == 0L) pinchClosedStartMs = nowMs
            if (!pinchFired && nowMs - pinchClosedStartMs in 85L..500L) {
              pinchFired = true
              pinchWasOpen = false
              true
            } else {
              false
            }
          } else {
            false
          }
        }
      if (shouldEmitPinch) {
        tryEmitGesture(
          RawGestureDetection(
            gesture = GestureType.PINCH_TAP,
            source = DetectionSource.POSE_HAND,
            confidence = 0.88f,
          ),
          settings,
          nowMs,
        )
      }
    }
  }

  private fun isCurvedCustomShape(points: List<NormalizedPoint>): Boolean {
    if (points.size < 10) return false
    var arcLen = 0f
    for (i in 1 until points.size) {
      arcLen += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
    }
    val chord = hypot(points.last().x - points.first().x, points.last().y - points.first().y)
      .coerceAtLeast(0.03f)
    return arcLen >= 0.35f && arcLen / chord >= 1.55f
  }

  private fun processFaceResult(
    faces: List<Face>,
    width: Float,
    height: Float,
    preMirrored: Boolean,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
    if (face == null) {
      synchronized(stateLock) {
        latestFaceCenter = null
        latestFaceYaw = 0f
        latestFacePitch = 0f
        latestFaceRoll = 0f
        latestLeftEye = null
        latestRightEye = null
        headTurnState = 0
        winkStartMs = 0L
        winkFired = false
        faceYawFilter.reset()
        facePitchFilter.reset()
        if (
          settings.pointerMode == PointerMode.HEAD_POINTER ||
            settings.pointerMode == PointerMode.HEAD_HAND_FUSION
        ) {
          latestPointerPos = null
        }
      }
      return
    }

    val rawCx = (face.boundingBox.centerX() / width).coerceIn(0f, 1f)
    val cx = if (preMirrored) rawCx else if (settings.mirrorHorizontal) 1f - rawCx else rawCx
    val cy = (face.boundingBox.centerY() / height).coerceIn(0f, 1f)
    latestFaceCenter = NormalizedPoint(cx, cy)

    // uprightBitmap is already horizontally mirrored when preMirrored == settings.mirrorHorizontal,
    // so ML Kit's headEulerAngleY (+ = right edge of input bitmap) must NOT be negated again.
    val rawYaw =
      if (preMirrored || !settings.mirrorHorizontal) face.headEulerAngleY else -face.headEulerAngleY
    val (yaw, pitch) =
      synchronized(stateLock) {
        faceYawFilter.filter(rawYaw, nowMs) to facePitchFilter.filter(face.headEulerAngleX, nowMs)
      }
    latestFaceYaw = yaw
    latestFacePitch = pitch
    latestFaceRoll = face.headEulerAngleZ

    val leftEye = face.leftEyeOpenProbability
    val rightEye = face.rightEyeOpenProbability
    latestLeftEye = leftEye
    latestRightEye = rightEye

    val wakeLocked = isWakeLocked(settings, nowMs)

    if (
      !isUserSoftPaused &&
        !wakeLocked &&
        (settings.pointerMode == PointerMode.HEAD_POINTER ||
          settings.pointerMode == PointerMode.HEAD_HAND_FUSION)
    ) {
      val cursorX = (0.5f + (yaw / 22f) * 0.48f).coerceIn(0.02f, 0.98f)
      val cursorY = (0.5f - (pitch / 16f) * 0.48f).coerceIn(0.02f, 0.98f)
      val cursor = NormalizedPoint(cursorX, cursorY)
      synchronized(stateLock) {
        val prev = latestPointerPos
        if (prev == null || hypot(cursor.x - prev.x, cursor.y - prev.y) > 0.015f) {
          refreshWakeWindowLocked(settings, nowMs)
        }
        latestPointerPos = cursor
      }

      if (settings.pointerMode == PointerMode.HEAD_POINTER && leftEye != null && rightEye != null) {
        val isWinking =
          (leftEye < 0.24f && rightEye > 0.60f) || (rightEye < 0.24f && leftEye > 0.60f)
        val fireTap =
          synchronized(stateLock) {
            if (isWinking) {
              if (winkStartMs == 0L) winkStartMs = nowMs
              if (!winkFired && nowMs - winkStartMs >= 240L) {
                winkFired = true
                refreshWakeWindowLocked(settings, nowMs)
                true
              } else {
                false
              }
            } else {
              winkStartMs = 0L
              winkFired = false
              false
            }
          }
        if (fireTap) {
          onPointerTap(cursor, PointerMode.HEAD_POINTER)
        }
      }
      return
    }

    if (!settings.enableFaceEngine) return

    val yawThreshold = 30f - (settings.sensitivity * 12f)
    val turnGesture: GestureType? =
      synchronized(stateLock) {
        if (abs(yaw) < yawThreshold * 0.45f) {
          headTurnState = 0
          null
        } else if (headTurnState == 0 && yaw > yawThreshold) {
          headTurnState = 1
          GestureType.HEAD_TURN_RIGHT
        } else if (headTurnState == 0 && yaw < -yawThreshold) {
          headTurnState = -1
          GestureType.HEAD_TURN_LEFT
        } else {
          null
        }
      }
    if (turnGesture != null) {
      tryEmitGesture(
        RawGestureDetection(
          gesture = turnGesture,
          source = DetectionSource.FACE_HEAD,
          confidence = 0.90f,
        ),
        settings,
        nowMs,
      )
    }

    if (leftEye != null && rightEye != null) {
      val isWinking =
        (leftEye < 0.24f && rightEye > 0.62f) || (rightEye < 0.24f && leftEye > 0.62f)
      val fireWink =
        synchronized(stateLock) {
          if (isWinking) {
            if (winkStartMs == 0L) winkStartMs = nowMs
            if (!winkFired && nowMs - winkStartMs >= 260L) {
              winkFired = true
              true
            } else {
              false
            }
          } else {
            winkStartMs = 0L
            winkFired = false
            false
          }
        }
      if (fireWink) {
        tryEmitGesture(
          RawGestureDetection(
            gesture = GestureType.BLINK_WINK,
            source = DetectionSource.FACE_HEAD,
            confidence = 0.89f,
          ),
          settings,
          nowMs,
        )
      }
    }
  }

  private fun isWakeLocked(settings: CalibrationSettings, nowMs: Long): Boolean =
    settings.wakeGestureGuardEnabled && nowMs >= wakeUnlockedUntilMs

  private fun refreshWakeWindowLocked(settings: CalibrationSettings, nowMs: Long) {
    if (settings.wakeGestureGuardEnabled) {
      wakeUnlockedUntilMs = nowMs + WAKE_WINDOW_DURATION_MS
    }
  }

  /**
   * Returns `true` if [detection] is enabled/mapped (even if throttled by cooldown),
   * or `false` if disabled/NONE/blocked by soft-pause or wake-guard lock so lower-priority
   * detectors (DTW, FSM swipes, pinch) are not blocked by unmapped poses.
   */
  private fun tryEmitGesture(
    detection: RawGestureDetection,
    settings: CalibrationSettings,
    nowMs: Long,
  ): Boolean {
    val resolvedAction = actionForGestureProvider(detection.gesture)
    val isPauseToggle = resolvedAction == DeviceAction.TOGGLE_DETECTOR_PAUSE

    if (isUserSoftPaused && !isPauseToggle) {
      return false
    }
    val canUnlockWakeWithPalm =
      settings.wakeGestureGuardEnabled &&
        !isPauseToggle &&
        detection.gesture == GestureType.PALM_HOLD &&
        nowMs >= wakeUnlockedUntilMs
    if (resolvedAction == DeviceAction.NONE && !canUnlockWakeWithPalm) {
      return false
    }

    var shouldInvokeGesture = false
    var shouldInvokeWakeUnlock = false
    var shouldBlockLowerPriority = true

    synchronized(stateLock) {
      val cooldownFloor = if (isPauseToggle) max(settings.cooldownMs, 1400) else settings.cooldownMs
      val globalElapsed = nowMs - lastTriggerAtMs
      if (globalElapsed < cooldownFloor) {
        return true
      }

      val lastForGesture = perGestureLastTriggerMs[detection.gesture] ?: 0L
      if (nowMs - lastForGesture < cooldownFloor) {
        return true
      }

      if (settings.wakeGestureGuardEnabled && !isPauseToggle && !isUserSoftPaused) {
        val isUnlocked = nowMs < wakeUnlockedUntilMs
        if (!isUnlocked) {
          if (detection.gesture == GestureType.PALM_HOLD) {
            lastTriggerAtMs = nowMs
            perGestureLastTriggerMs[detection.gesture] = nowMs
            wakeUnlockedUntilMs = nowMs + WAKE_WINDOW_DURATION_MS
            lastDetectedGesture = GestureType.PALM_HOLD
            lastCustomName = null
            lastDetectedTimestamp = System.currentTimeMillis()
            shouldInvokeWakeUnlock = true
            shouldBlockLowerPriority = true
          } else {
            shouldBlockLowerPriority = false
          }
        } else {
          wakeUnlockedUntilMs = nowMs + WAKE_WINDOW_DURATION_MS
          shouldInvokeGesture = true
        }
      } else {
        shouldInvokeGesture = true
      }

      if (shouldInvokeGesture) {
        lastTriggerAtMs = nowMs
        perGestureLastTriggerMs[detection.gesture] = nowMs
        lastDetectedGesture = detection.gesture
        lastCustomName = null
        lastDetectedTimestamp = System.currentTimeMillis()
      }
    }

    if (shouldInvokeWakeUnlock) {
      onWakeUnlocked()
      return true
    }
    if (shouldInvokeGesture) {
      onGestureDetected(detection)
      return true
    }
    return shouldBlockLowerPriority
  }

  private fun isOppositeGesture(a: GestureType, b: GestureType?): Boolean =
    when (a) {
      GestureType.SWIPE_LEFT -> b == GestureType.SWIPE_RIGHT
      GestureType.SWIPE_RIGHT -> b == GestureType.SWIPE_LEFT
      GestureType.SWIPE_UP -> b == GestureType.SWIPE_DOWN
      GestureType.SWIPE_DOWN -> b == GestureType.SWIPE_UP
      else -> false
    }

  private fun emitTelemetry(
    optDx: Float,
    optDy: Float,
    optEnergy: Float,
    proximityRatio: Float,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    val wakeRemaining =
      if (settings.wakeGestureGuardEnabled) {
        max(0L, wakeUnlockedUntilMs - nowMs)
      } else {
        0L
      }
    val wakeLocked = settings.wakeGestureGuardEnabled && wakeRemaining <= 0L
    val snapshotPointer: NormalizedPoint?
    val snapshotDragging: Boolean
    val snapshotPinching: Boolean
    val snapshotAnalogLevel: Float
    val snapshotAnalogEngaged: Boolean
    val snapshotTrail: List<NormalizedPoint>
    val snapshotStage: PipelineStage
    synchronized(stateLock) {
      snapshotPointer = if (wakeLocked || isUserSoftPaused) null else latestPointerPos
      snapshotDragging = isPointerDragging
      snapshotPinching = isPinchClosedVisual
      snapshotAnalogLevel = latestAnalogLevel
      snapshotAnalogEngaged = latestAnalogEngaged
      snapshotTrail =
        if (isRecordingTrail) recordingSampleBuffer.map { NormalizedPoint(it.x, it.y) }
        else dtwSampleBuffer.map { NormalizedPoint(it.x, it.y) }
      snapshotStage = if (isUserSoftPaused) PipelineStage.SLEEP_USER_PAUSED else currentStage
    }

    onTelemetry(
      DetectorTelemetry(
        fps = currentFps,
        handPoints = latestHandPoints,
        secondaryHandPoints = latestSecondaryHandPoints,
        handConnections = latestHandConnections,
        handPoints3dCount = if (latestIsMediaPipeActive && latestHandPoints.size == 21) 21 else 0,
        handsDetectedCount = latestHandsDetectedCount,
        primaryHandSide = latestPrimaryHandSide,
        isMediaPipeActive = latestIsMediaPipeActive,
        predictedRoi = latestPredictedRoi,
        yuvForegroundCentroid = latestYuvCentroid,
        yuvForegroundRatio = latestYuvFgRatio,
        activeStaticHandPose = latestStaticPoseLabel,
        temporalSequenceLabel = latestTemporalLabel,
        fingerCount = latestFingerCount,
        wristAngleDeg = latestWristAngleDeg,
        handDepthZ = latestHandDepthZ,
        faceCenter = latestFaceCenter,
        faceYaw = latestFaceYaw,
        facePitch = latestFacePitch,
        faceRoll = latestFaceRoll,
        leftEyeOpen = latestLeftEye,
        rightEyeOpen = latestRightEye,
        opticalMotionDx = optDx,
        opticalMotionDy = optDy,
        opticalEnergy = optEnergy,
        proximityRatio = proximityRatio,
        holdProgress = latestHoldProgress,
        pinchRatio = latestPinchRatio,
        pinchDistanceCm = latestPinchDistanceCm,
        peakVelocity = latestPeakVelocity,
        meanLuma = latestMeanLuma,
        exposureEv = lowLightController.currentEvIndex,
        isLowLightBoostActive = lowLightController.isLowLightBoostActive,
        pipelineStage = snapshotStage,
        egoMotionSuppressed = latestEgoSuppressed,
        thermalThrottled = sensorFusion.isThermalThrottled,
        isWakeLocked = wakeLocked,
        wakeWindowRemainingMs = wakeRemaining,
        isUserSoftPaused = isUserSoftPaused,
        analogLevel = snapshotAnalogLevel,
        isAnalogEngaged = snapshotAnalogEngaged,
        pointerPosition = snapshotPointer,
        isPointerDragging = snapshotDragging || snapshotPinching,
        activeTrail = snapshotTrail,
        lastDetectedGesture = lastDetectedGesture,
        lastCustomGestureName = lastCustomName,
        lastDetectionTimestamp = lastDetectedTimestamp,
      )
    )
  }

  private fun disposeDetectorsIfClosed() {
    if (isClosed && detectorsDisposed.compareAndSet(false, true)) {
      runCatching { mediaPipeEngine.close() }
      runCatching { uprightExtractor.recycle() }
      runCatching { poseDetector.close() }
      runCatching { faceDetector.close() }
    }
  }

  fun close() {
    val shouldDisposeNow =
      synchronized(lifecycleLock) {
        isClosed = true
        inFlightFramesCount.get() == 0
      }
    val dragEndCallback =
      synchronized(stateLock) {
        latestPointerPos = null
        isPinchClosedVisual = false
        prepareEndActivePointerDragLocked(settingsProvider().pointerMode)
      }
    dragEndCallback?.invoke()
    onPointerPositionUpdated(null, PointerMode.OFF, false, false)
    if (shouldDisposeNow) {
      disposeDetectorsIfClosed()
    }
  }
}
