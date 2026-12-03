package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

data class Landmark3D(val x: Float, val y: Float, val z: Float)

data class HandPoseAnalysis(
  val points21: List<NormalizedPoint>,
  val landmarks3d: List<Landmark3D>,
  val worldLandmarks3d: List<Landmark3D>,
  val bounds: NormalizedRect,
  val primaryIndexTip: NormalizedPoint,
  val pinchRatio: Float,
  val pinchDistanceCm: Float? = null,
  val isPinched: Boolean = false,
  val fingerCount: Int,
  val staticPose: GestureType?,
  val staticPoseLabel: String?,
  val wristAngleRad: Float,
  val wristAngleDeg: Float,
  val avgZ: Float,
  val palmSpan: Float,
  val primaryHandSide: String? = null,
)

data class MediaPipeFrameOutput(
  val analysis: HandPoseAnalysis,
  val secondaryHandPoints: List<NormalizedPoint>,
  val handsDetectedCount: Int,
  val primaryHandSide: String?,
  val stableStaticGesture: GestureType?,
  val airPushDetected: Boolean,
  val bimanualGesture: GestureType?,
)

/**
 * Per-landmark 21-point One-Euro filter bank to suppress joint jitter in HUD rendering and
 * index pointer tracking while preserving instant snap on rapid motion.
 */
class HandSkeletonSmoother(
  minCutoff: Float = 2.2f,
  beta: Float = 6.5f,
) {
  private val xFilters = Array(21) { OneEuroFilter(minCutoff = minCutoff, beta = beta) }
  private val yFilters = Array(21) { OneEuroFilter(minCutoff = minCutoff, beta = beta) }

  fun smooth(points: List<NormalizedPoint>, nowMs: Long): List<NormalizedPoint> {
    if (points.size != 21) return points
    return List(21) { i ->
      val p = points[i]
      NormalizedPoint(
        x = xFilters[i].filter(p.x, nowMs).coerceIn(0f, 1f),
        y = yFilters[i].filter(p.y, nowMs).coerceIn(0f, 1f),
      )
    }
  }

  fun reset() {
    for (i in 0 until 21) {
      xFilters[i].reset()
      yFilters[i].reset()
    }
  }
}

/**
 * MediaPipe HandLandmarker powered by async RunningMode.LIVE_STREAM + numHands = 2 + metric 3D
 * worldLandmarks + Left/Right handedness + 21-joint One-Euro skeleton smoothing.
 */
class MediaPipeHandEngine {
  private data class PendingAsyncRequest(
    val timestampMs: Long,
    val nowMs: Long,
    val enableBimanual: Boolean,
    val mirrorHorizontal: Boolean,
    val activeRoi: NormalizedRect?,
    val onComplete: (MediaPipeFrameOutput?) -> Unit,
    val onImageReleased: () -> Unit,
    val callbackInvoked: AtomicBoolean = AtomicBoolean(false),
    val imageReleased: AtomicBoolean = AtomicBoolean(false),
  ) {
    fun notifyCompleteOnce(output: MediaPipeFrameOutput?) {
      if (callbackInvoked.compareAndSet(false, true)) {
        onComplete(output)
      }
    }

    fun notifyImageReleasedOnce() {
      if (imageReleased.compareAndSet(false, true)) {
        onImageReleased()
      }
    }
  }

  private val detectorLock = Any()
  private val requestsLock = Any()
  @Volatile private var handLandmarker: HandLandmarker? = null
  @Volatile private var loadedGeneration = -1
  @Volatile private var missingModelGeneration = -1
  @Volatile private var failedInit = false
  @Volatile private var lastFailedInitMs = 0L
  @Volatile private var closed = false
  private var lastVideoTimestampMs = 0L
  private var lastInputW = 0
  private var lastInputH = 0

  private val inFlightRequests = LinkedHashMap<Long, PendingAsyncRequest>()
  private var latestSubmittedTimestampMs = 0L
  private val skeletonSmoother = HandSkeletonSmoother()

  // Dwell state for static 21-point gestures (prevents accidental triggers during transitions)
  private var candidatePose: GestureType? = null
  private var candidateSinceMs = 0L
  private var poseFired = false

  // Sliding history for Z-axis air push detection
  private data class DepthSample(val timeMs: Long, val palmSpan: Float, val avgZ: Float)
  private val depthHistory = ArrayDeque<DepthSample>()
  private var lastAirPushMs = 0L

  // Sliding history for bimanual 2-hand spread/pinch distance
  private data class BimanualSample(val timeMs: Long, val centerDist: Float)
  private val bimanualHistory = ArrayDeque<BimanualSample>()
  private var lastBimanualMs = 0L

  fun isReady(): Boolean =
    !closed && handLandmarker != null && loadedGeneration == HandModelManager.modelGeneration

  fun ensureLoaded(context: Context): Boolean {
    val drained = mutableListOf<PendingAsyncRequest>()
    val ready =
      synchronized(detectorLock) {
        ensureLoadedLocked(context, drained)
      }
    drained.forEach { req ->
      req.notifyImageReleasedOnce()
      req.notifyCompleteOnce(null)
    }
    return ready
  }

  private fun ensureLoadedLocked(
    context: Context,
    drainedOut: MutableList<PendingAsyncRequest>,
  ): Boolean {
    if (closed) return false
    val gen = HandModelManager.modelGeneration
    if (handLandmarker != null && loadedGeneration == gen) return true
    if (handLandmarker == null && missingModelGeneration == gen) return false
    val nowMs = SystemClock.elapsedRealtime()
    if (failedInit && loadedGeneration == gen && nowMs - lastFailedInitMs < FAILED_INIT_RETRY_MS) {
      return false
    }

    val buffer = HandModelManager.loadModelBuffer(context)
    if (buffer == null) {
      closeDetectorOnlyLocked(drainedOut)
      loadedGeneration = gen
      missingModelGeneration = gen
      failedInit = false
      lastVideoTimestampMs = 0L
      return false
    }
    missingModelGeneration = -1
    closeDetectorOnlyLocked(drainedOut)
    loadedGeneration = gen
    lastVideoTimestampMs = 0L

    val created =
      runCatching { buildLandmarker(context, buffer, Delegate.GPU) }.getOrNull()
        ?: runCatching {
            buffer.rewind()
            buildLandmarker(context, buffer, Delegate.CPU)
          }
          .getOrNull()

    return if (created != null) {
      handLandmarker = created
      failedInit = false
      true
    } else {
      failedInit = true
      lastFailedInitMs = nowMs
      false
    }
  }

  private fun buildLandmarker(
    context: Context,
    modelBuffer: java.nio.ByteBuffer,
    delegate: Delegate,
  ): HandLandmarker {
    val baseOptions =
      BaseOptions.builder()
        .setModelAssetBuffer(modelBuffer)
        .setDelegate(delegate)
        .build()

    val options =
      HandLandmarker.HandLandmarkerOptions.builder()
        .setBaseOptions(baseOptions)
        .setRunningMode(RunningMode.LIVE_STREAM)
        .setNumHands(2)
        .setMinHandDetectionConfidence(0.45f)
        .setMinHandPresenceConfidence(0.45f)
        .setMinTrackingConfidence(0.45f)
        .setResultListener { result, inputImage ->
          onLiveStreamResult(result, inputImage)
        }
        .setErrorListener { _ ->
          val target =
            synchronized(requestsLock) {
              inFlightRequests.entries.firstOrNull()?.also { inFlightRequests.remove(it.key) }?.value
            }
          target?.notifyImageReleasedOnce()
          target?.notifyCompleteOnce(null)
        }
        .build()

    return HandLandmarker.createFromOptions(context, options)
  }

  /**
   * Submits an upright frame asynchronously to MediaPipe LIVE_STREAM.
   * Returns true if submitted (callback [onComplete] and lease release [onImageReleased] are
   * guaranteed to fire once); returns false immediately without invoking [onComplete] or
   * [onImageReleased] if the engine is not loaded or already closed.
   */
  fun detectAsync(
    uprightBitmap: Bitmap,
    nowMs: Long,
    enableBimanual: Boolean,
    mirrorHorizontal: Boolean,
    activeRoi: NormalizedRect? = null,
    contextForReinit: Context? = null,
    onImageReleased: () -> Unit = {},
    onComplete: (MediaPipeFrameOutput?) -> Unit,
  ): Boolean {
    val drainedOnReinit = mutableListOf<PendingAsyncRequest>()
    val superseded = mutableListOf<PendingAsyncRequest>()
    var failedReq: PendingAsyncRequest? = null
    var submitted = false

    synchronized(detectorLock) {
      if (!closed && !uprightBitmap.isRecycled) {
        if (
          contextForReinit != null &&
            handLandmarker != null &&
            lastInputW != 0 &&
            (lastInputW != uprightBitmap.width || lastInputH != uprightBitmap.height)
        ) {
          closeDetectorOnlyLocked(drainedOnReinit)
          ensureLoadedLocked(contextForReinit, drainedOnReinit)
        }

        val detector = handLandmarker
        if (detector != null) {
          lastInputW = uprightBitmap.width
          lastInputH = uprightBitmap.height

          val monotonicTs =
            if (nowMs <= lastVideoTimestampMs) lastVideoTimestampMs + 1L else nowMs
          lastVideoTimestampMs = monotonicTs

          val req =
            PendingAsyncRequest(
              timestampMs = monotonicTs,
              nowMs = nowMs,
              enableBimanual = enableBimanual,
              mirrorHorizontal = mirrorHorizontal,
              activeRoi = activeRoi,
              onComplete = onComplete,
              onImageReleased = onImageReleased,
            )

          synchronized(requestsLock) {
            for (existing in inFlightRequests.values) {
              if (!existing.callbackInvoked.get()) {
                superseded.add(existing)
              }
            }
            latestSubmittedTimestampMs = monotonicTs
            inFlightRequests[monotonicTs] = req
          }

          var mpImage: MPImage? = null
          try {
            mpImage = BitmapImageBuilder(uprightBitmap).build()
            detector.detectAsync(mpImage, monotonicTs)
            submitted = true
          } catch (_: Throwable) {
            runCatching { mpImage?.close() }
            synchronized(requestsLock) {
              inFlightRequests.remove(monotonicTs)
            }
            failedReq = req
            submitted = true
          }
        }
      }
    }

    drainedOnReinit.forEach {
      it.notifyCompleteOnce(null)
      it.notifyImageReleasedOnce()
    }
    superseded.forEach { it.notifyCompleteOnce(null) }
    failedReq?.let {
      it.notifyCompleteOnce(null)
      it.notifyImageReleasedOnce()
    }
    return submitted
  }

  private fun onLiveStreamResult(result: HandLandmarkerResult, inputImage: MPImage) {
    runCatching { inputImage.close() }
    val resultTs = result.timestampMs()
    var req: PendingAsyncRequest? = null
    var isSuperseded = false
    synchronized(requestsLock) {
      req =
        inFlightRequests.remove(resultTs)
          ?: inFlightRequests.entries.firstOrNull()?.also { inFlightRequests.remove(it.key) }?.value
      val matched = req
      isSuperseded =
        matched == null ||
          matched.timestampMs != latestSubmittedTimestampMs ||
          matched.callbackInvoked.get()
    }
    val matchedReq = req ?: return
    matchedReq.notifyImageReleasedOnce()
    if (isSuperseded) {
      matchedReq.notifyCompleteOnce(null)
      return
    }
    val output =
      runCatching {
          processLandmarkerResult(
            result = result,
            nowMs = matchedReq.nowMs,
            enableBimanual = matchedReq.enableBimanual,
            mirrorHorizontal = matchedReq.mirrorHorizontal,
            activeRoi = matchedReq.activeRoi,
          )
        }
        .getOrNull()
    matchedReq.notifyCompleteOnce(output)
  }

  @Synchronized
  private fun processLandmarkerResult(
    result: HandLandmarkerResult,
    nowMs: Long,
    enableBimanual: Boolean,
    mirrorHorizontal: Boolean,
    activeRoi: NormalizedRect?,
  ): MediaPipeFrameOutput? {
    val allHands = result.landmarks()
    val firstHand = allHands.firstOrNull()
    if (firstHand == null || firstHand.size < 21) {
      resetTransientStates()
      return null
    }

    val rawHandedness =
      result.handedness().firstOrNull()?.firstOrNull()?.categoryName()
    val resolvedHandSide = mapHandednessLabel(rawHandedness, mirrorHorizontal)

    fun mapX(x: Float): Float {
      val clamped = x.coerceIn(0f, 1f)
      return if (activeRoi != null) (activeRoi.left + clamped * activeRoi.width).coerceIn(0f, 1f)
      else clamped
    }
    fun mapY(y: Float): Float {
      val clamped = y.coerceIn(0f, 1f)
      return if (activeRoi != null) (activeRoi.top + clamped * activeRoi.height).coerceIn(0f, 1f)
      else clamped
    }

    val zScale = activeRoi?.width ?: 1f
    val mapped3d =
      firstHand.map { lm ->
        Landmark3D(
          x = mapX(lm.x()),
          y = mapY(lm.y()),
          z = lm.z() * zScale,
        )
      }

    val worldFirst =
      result.worldLandmarks().firstOrNull()?.takeIf { it.size >= 21 }?.map { lm ->
        Landmark3D(lm.x(), lm.y(), lm.z())
      }

    val rawAnalysis =
      classify21Landmarks(
        landmarks3d = mapped3d,
        worldLandmarks3d = worldFirst,
        primaryHandSide = resolvedHandSide,
      )
    val smoothedPts = skeletonSmoother.smooth(rawAnalysis.points21, nowMs)
    val analysis =
      rawAnalysis.copy(
        points21 = smoothedPts,
        primaryIndexTip = smoothedPts.getOrElse(8) { rawAnalysis.primaryIndexTip },
      )

    // Secondary hand (if present) for HUD & bimanual gestures
    val secondHand = allHands.getOrNull(1)?.takeIf { it.size >= 21 }
    val secondaryPoints =
      secondHand?.map { lm -> NormalizedPoint(mapX(lm.x()), mapY(lm.y())) }
        ?: emptyList()

    var detectedBimanual: GestureType? = null
    if (enableBimanual && secondHand != null) {
      val h0CenterX = (mapped3d[0].x + mapped3d[9].x) * 0.5f
      val h0CenterY = (mapped3d[0].y + mapped3d[9].y) * 0.5f
      val h1CenterX = (mapX(secondHand[0].x()) + mapX(secondHand[9].x())) * 0.5f
      val h1CenterY = (mapY(secondHand[0].y()) + mapY(secondHand[9].y())) * 0.5f
      val centerDist = hypot(h0CenterX - h1CenterX, h0CenterY - h1CenterY)

      bimanualHistory.addLast(BimanualSample(nowMs, centerDist))
      while (bimanualHistory.isNotEmpty() && nowMs - bimanualHistory.first().timeMs > 420L) {
        bimanualHistory.removeFirst()
      }
      if (bimanualHistory.size >= 4 && nowMs - lastBimanualMs > 1100L) {
        val oldest = bimanualHistory.first()
        val delta = centerDist - oldest.centerDist
        val ratio = centerDist / oldest.centerDist.coerceAtLeast(0.08f)
        detectedBimanual =
          when {
            delta > 0.16f && ratio > 1.40f -> GestureType.BIMANUAL_SPREAD
            delta < -0.16f && ratio < 0.65f -> GestureType.BIMANUAL_PINCH
            else -> null
          }
        if (detectedBimanual != null) {
          lastBimanualMs = nowMs
          bimanualHistory.clear()
        }
      }
    } else {
      bimanualHistory.clear()
    }

    // Dwell filter for static 21-point gestures (~320 ms hold)
    var firedStatic: GestureType? = null
    val detectedStatic = analysis.staticPose
    if (detectedStatic != null && detectedStatic != GestureType.PALM_HOLD) {
      if (detectedStatic == candidatePose) {
        if (!poseFired && nowMs - candidateSinceMs >= 320L) {
          poseFired = true
          firedStatic = detectedStatic
        }
      } else {
        candidatePose = detectedStatic
        candidateSinceMs = nowMs
        poseFired = false
      }
    } else {
      candidatePose = null
      candidateSinceMs = 0L
      poseFired = false
    }

    // Z-axis air push detection (open hand suddenly expanding toward lens)
    var airPush = false
    depthHistory.addLast(DepthSample(nowMs, analysis.palmSpan, analysis.avgZ))
    while (depthHistory.isNotEmpty() && nowMs - depthHistory.first().timeMs > 280L) {
      depthHistory.removeFirst()
    }
    if (
      depthHistory.size >= 3 &&
        analysis.fingerCount >= 3 &&
        nowMs - lastAirPushMs > 900L
    ) {
      val oldest = depthHistory.first()
      val spanGrowth = analysis.palmSpan / oldest.palmSpan.coerceAtLeast(0.03f)
      val zDelta = analysis.avgZ - oldest.avgZ
      if (spanGrowth > 1.38f || (spanGrowth > 1.24f && zDelta < -0.025f)) {
        airPush = true
        lastAirPushMs = nowMs
        depthHistory.clear()
      }
    }

    return MediaPipeFrameOutput(
      analysis = analysis,
      secondaryHandPoints = secondaryPoints,
      handsDetectedCount = allHands.size,
      primaryHandSide = resolvedHandSide,
      stableStaticGesture = firedStatic,
      airPushDetected = airPush,
      bimanualGesture = detectedBimanual,
    )
  }

  @Synchronized
  fun resetTransientStates() {
    candidatePose = null
    candidateSinceMs = 0L
    poseFired = false
    depthHistory.clear()
    bimanualHistory.clear()
    skeletonSmoother.reset()
  }

  private fun closeDetectorOnlyLocked(drainedOut: MutableList<PendingAsyncRequest>) {
    runCatching { handLandmarker?.close() }
    handLandmarker = null
    synchronized(requestsLock) {
      drainedOut.addAll(inFlightRequests.values)
      inFlightRequests.clear()
      latestSubmittedTimestampMs = 0L
    }
  }

  fun close() {
    val drained = mutableListOf<PendingAsyncRequest>()
    synchronized(detectorLock) {
      closed = true
      closeDetectorOnlyLocked(drained)
      lastVideoTimestampMs = 0L
      lastInputW = 0
      lastInputH = 0
    }
    drained.forEach {
      it.notifyCompleteOnce(null)
      it.notifyImageReleasedOnce()
    }
    resetTransientStates()
  }

  companion object {
    private const val FAILED_INIT_RETRY_MS = 4000L
    const val METRIC_PINCH_THRESHOLD_CM = 3.2f

    /** Standard MediaPipe 21-point hand skeleton bone edges. */
    val HAND_CONNECTIONS: List<Pair<Int, Int>> =
      listOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4,         // Thumb
        0 to 5, 5 to 6, 6 to 7, 7 to 8,         // Index
        5 to 9, 9 to 10, 10 to 11, 11 to 12,    // Middle
        9 to 13, 13 to 14, 14 to 15, 15 to 16,  // Ring
        13 to 17, 17 to 18, 18 to 19, 19 to 20, // Pinky
        0 to 17,                                // Palm base
      )

    /**
     * MediaPipe HandLandmarker predicts handedness assuming a selfie/mirrored camera feed.
     * Invert labels only when [mirrorHorizontal] is false.
     */
    fun mapHandednessLabel(rawCategory: String?, mirrorHorizontal: Boolean): String? {
      if (rawCategory.isNullOrBlank()) return null
      val isLeftRaw = rawCategory.equals("Left", ignoreCase = true)
      val isRightRaw = rawCategory.equals("Right", ignoreCase = true)
      if (!isLeftRaw && !isRightRaw) return null
      val isLeftUser = if (mirrorHorizontal) isLeftRaw else !isLeftRaw
      return if (isLeftUser) "Izq." else "Der."
    }

    /**
     * 3D cosine alignment between bone segments (a->b) and (b->c).
     * Returns +1.0 for a straight finger, ~0.0 for 90 deg curl, < 0 for tight fist.
     */
    fun phalanxStraightnessCos3D(a: Landmark3D, b: Landmark3D, c: Landmark3D): Float {
      val v1x = b.x - a.x
      val v1y = b.y - a.y
      val v1z = b.z - a.z
      val v2x = c.x - b.x
      val v2y = c.y - b.y
      val v2z = c.z - b.z
      val m1 = sqrt(v1x * v1x + v1y * v1y + v1z * v1z)
      val m2 = sqrt(v2x * v2x + v2y * v2y + v2z * v2z)
      if (m1 < 1e-5f || m2 < 1e-5f) return 0f
      return ((v1x * v2x + v1y * v2y + v1z * v2z) / (m1 * m2)).coerceIn(-1f, 1f)
    }

    private fun dist3D(a: Landmark3D, b: Landmark3D): Float {
      val dx = a.x - b.x
      val dy = a.y - b.y
      val dz = a.z - b.z
      return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun dist2D(a: Landmark3D, b: Landmark3D): Float = hypot(a.x - b.x, a.y - b.y)

    /**
     * Orientation-invariant 3D 21-point hand classifier.
     * Uses metric `worldLandmarks3d` (meters) both for phalanx joint-angle straightness and
     * distance-invariant 3D pinch detection (`pinchDistanceCm`).
     */
    fun classify21Landmarks(
      landmarks3d: List<Landmark3D>,
      worldLandmarks3d: List<Landmark3D>? = null,
      primaryHandSide: String? = null,
    ): HandPoseAnalysis {
      val pts = landmarks3d.map { NormalizedPoint(it.x, it.y) }
      val wrist = landmarks3d[0]
      val middleMcp = landmarks3d[9]
      val indexTip = landmarks3d[8]

      var minX = 1f
      var minY = 1f
      var maxX = 0f
      var maxY = 0f
      var zSum = 0f
      for (lm in landmarks3d) {
        if (lm.x < minX) minX = lm.x
        if (lm.y < minY) minY = lm.y
        if (lm.x > maxX) maxX = lm.x
        if (lm.y > maxY) maxY = lm.y
        zSum += lm.z
      }
      val avgZ = zSum / landmarks3d.size.coerceAtLeast(1)
      val palmSpan = dist2D(wrist, middleMcp).coerceAtLeast(0.03f)

      val hasWorld = worldLandmarks3d != null && worldLandmarks3d.size >= 21
      val bio = if (hasWorld) worldLandmarks3d else landmarks3d
      val bWrist = bio[0]
      val bThumbCmc = bio[1]
      val bThumbMcp = bio[2]
      val bThumbIp = bio[3]
      val bThumbTip = bio[4]
      val bIndexMcp = bio[5]
      val bIndexPip = bio[6]
      val bIndexTip = bio[8]
      val bMiddleMcp = bio[9]
      val bMiddlePip = bio[10]
      val bMiddleTip = bio[12]
      val bRingMcp = bio[13]
      val bRingPip = bio[14]
      val bRingTip = bio[16]
      val bPinkyMcp = bio[17]
      val bPinkyPip = bio[18]
      val bPinkyTip = bio[20]
      val bioPalmSpan = dist3D(bWrist, bMiddleMcp).coerceAtLeast(0.02f)

      fun isFingerExtended(mcp: Landmark3D, pip: Landmark3D, tip: Landmark3D, tipMinSpanRatio: Float): Boolean {
        val straightness = phalanxStraightnessCos3D(mcp, pip, tip)
        val radialReach = dist3D(bWrist, tip) > dist3D(bWrist, pip) * 1.10f
        val spanReach = dist3D(mcp, tip) > bioPalmSpan * tipMinSpanRatio
        return (straightness > 0.56f && radialReach) && spanReach
      }

      val indexExtended = isFingerExtended(bIndexMcp, bIndexPip, bIndexTip, 0.50f)
      val middleExtended = isFingerExtended(bMiddleMcp, bMiddlePip, bMiddleTip, 0.50f)
      val ringExtended = isFingerExtended(bRingMcp, bRingPip, bRingTip, 0.46f)
      val pinkyExtended = isFingerExtended(bPinkyMcp, bPinkyPip, bPinkyTip, 0.42f)

      val thumbStraight = phalanxStraightnessCos3D(bThumbCmc, bThumbMcp, bThumbTip) > 0.52f
      val thumbExtended =
        thumbStraight &&
          dist3D(bThumbTip, bPinkyMcp) > dist3D(bThumbIp, bPinkyMcp) * 1.06f &&
          dist3D(bThumbTip, bIndexMcp) > bioPalmSpan * 0.48f

      val fingerCount =
        (if (thumbExtended) 1 else 0) +
          (if (indexExtended) 1 else 0) +
          (if (middleExtended) 1 else 0) +
          (if (ringExtended) 1 else 0) +
          (if (pinkyExtended) 1 else 0)

      val pinchDist = dist3D(bThumbTip, bIndexTip)
      val pinchRatio = (pinchDist / bioPalmSpan).coerceIn(0f, 2.2f)
      val pinchDistanceCm = if (hasWorld) pinchDist * 100f else null
      val isMetricPinched =
        if (pinchDistanceCm != null) {
          pinchDistanceCm < METRIC_PINCH_THRESHOLD_CM && pinchRatio < 0.46f
        } else {
          pinchRatio < 0.34f
        }

      // Wrist orientation in camera plane: angle of WRIST(0) -> MIDDLE_MCP(9) around vertical (-PI/2)
      val wristAngleRad = atan2(middleMcp.x - wrist.x, -(middleMcp.y - wrist.y))
      val wristAngleDeg = Math.toDegrees(wristAngleRad.toDouble()).toFloat()

      val thumbVertRatio = (bThumbTip.y - bThumbMcp.y) / bioPalmSpan
      val othersFolded = !indexExtended && !middleExtended && !ringExtended && !pinkyExtended
      val isThumbVerticalUp =
        othersFolded && thumbVertRatio < -0.42f && dist3D(bThumbTip, bThumbCmc) > bioPalmSpan * 0.55f
      val isThumbVerticalDown =
        othersFolded && thumbVertRatio > 0.42f && dist3D(bThumbTip, bThumbCmc) > bioPalmSpan * 0.55f

      val (staticPose, label) =
        when {
          isThumbVerticalUp -> GestureType.THUMBS_UP to "Pulgar ↑"
          isThumbVerticalDown -> GestureType.THUMBS_DOWN to "Pulgar ↓"
          isMetricPinched && middleExtended && ringExtended && pinkyExtended ->
            GestureType.OK_SIGN to "OK"
          !indexExtended && !middleExtended && !ringExtended && !pinkyExtended && !thumbExtended ->
            GestureType.FIST_GRAB to "Puño (0)"
          indexExtended && middleExtended && !ringExtended && !pinkyExtended ->
            GestureType.PEACE_V to "Paz (2)"
          indexExtended && middleExtended && ringExtended && !pinkyExtended ->
            GestureType.THREE_FINGERS to "3 Dedos"
          fingerCount >= 4 ->
            GestureType.PALM_HOLD to "Palma ($fingerCount)"
          indexExtended && !middleExtended && !ringExtended ->
            null to "Índice (1)"
          else -> null to "$fingerCount dedos"
        }

      return HandPoseAnalysis(
        points21 = pts,
        landmarks3d = landmarks3d,
        worldLandmarks3d = bio,
        bounds =
          NormalizedRect(
            left = minX.coerceIn(0f, 1f),
            top = minY.coerceIn(0f, 1f),
            right = maxX.coerceIn(0f, 1f),
            bottom = maxY.coerceIn(0f, 1f),
          ),
        primaryIndexTip = NormalizedPoint(indexTip.x, indexTip.y),
        pinchRatio = pinchRatio,
        pinchDistanceCm = pinchDistanceCm,
        isPinched = isMetricPinched,
        fingerCount = fingerCount,
        staticPose = staticPose,
        staticPoseLabel = label,
        wristAngleRad = wristAngleRad,
        wristAngleDeg = wristAngleDeg,
        avgZ = avgZ,
        palmSpan = palmSpan,
        primaryHandSide = primaryHandSide,
      )
    }
  }
}
