package com.example

import com.example.model.AppProfile
import com.example.model.CustomGestureTemplate
import com.example.model.DeviceAction
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.example.model.SpatioTemporalSample
import com.example.service.AppProfileMonitor
import com.example.vision.DtwGestureEngine
import com.example.vision.GestureKinematicsFsm
import com.example.vision.HandSkeletonSmoother
import com.example.vision.HybridGestureAnalyzer
import com.example.vision.KalmanFilter2D
import com.example.vision.KalmanRoiTracker
import com.example.vision.Landmark3D
import com.example.vision.MediaPipeHandEngine
import com.example.vision.OneEuroFilter
import com.example.vision.TemporalGestureClassifier
import com.example.vision.YuvHandSegmenter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorKinematicsTest {

  @Test
  fun `one euro filter smooths stationary jitter while tracking rapid motion`() {
    val filter = OneEuroFilter()
    val noisy = listOf(0.50f, 0.53f, 0.47f, 0.52f, 0.48f, 0.51f)
    var last = 0f
    noisy.forEachIndexed { idx, v -> last = filter.filter(v, idx * 40L) }
    assertTrue("Expected smoothed steady value near 0.50, got $last", abs(last - 0.50f) < 0.025f)

    val fast1 = filter.filter(0.72f, 280L)
    val fast2 = filter.filter(0.85f, 320L)
    assertTrue("Expected fast tracking above 0.72, got $fast2", fast2 > fast1 && fast2 > 0.75f)
  }

  @Test
  fun `kinematics fsm triggers swipe right and blocks immediate return rebound`() {
    val fsm = GestureKinematicsFsm()
    fsm.update(0.25f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 600, nowMs = 0L)
    fsm.update(0.40f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 600, nowMs = 80L)
    val trigger =
      fsm.update(0.58f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 600, nowMs = 160L)

    assertEquals(GestureType.SWIPE_RIGHT, trigger.detectedGesture)
    assertEquals(GestureKinematicsFsm.State.REFRACTORY_RETURN, trigger.state)

    fsm.update(0.55f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 600, nowMs = 240L)
    fsm.update(0.42f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 600, nowMs = 320L)
    val rebound =
      fsm.update(0.26f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 600, nowMs = 400L)

    assertNull("Return stroke should be suppressed during refractory", rebound.detectedGesture)
  }

  @Test
  fun `kinematics fsm triggers palm hold after configured hold duration`() {
    val fsm = GestureKinematicsFsm()
    val first =
      fsm.update(0.50f, 0.42f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1000L)
    assertNull(first.detectedGesture)

    val mid =
      fsm.update(0.51f, 0.42f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1300L)
    assertNull(mid.detectedGesture)
    assertTrue(mid.holdProgress in 0.4f..0.8f)

    val fired =
      fsm.update(0.505f, 0.425f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1550L)
    assertEquals(GestureType.PALM_HOLD, fired.detectedGesture)
  }

  @Test
  fun `dtw engine matches scaled and shifted circle while rejecting non gesture jitter`() {
    val circleTemplateRaw =
      (0..24).map { i ->
        val angle = (i / 24.0) * 2.0 * PI
        SpatioTemporalSample(
          x = 0.5f + 0.15f * cos(angle).toFloat(),
          y = 0.5f + 0.15f * sin(angle).toFloat(),
          pinchOpenness = 0.9f,
        )
      }
    val zShapeRaw =
      listOf(
        NormalizedPoint(0.2f, 0.2f),
        NormalizedPoint(0.5f, 0.2f),
        NormalizedPoint(0.8f, 0.2f),
        NormalizedPoint(0.5f, 0.5f),
        NormalizedPoint(0.2f, 0.8f),
        NormalizedPoint(0.5f, 0.8f),
        NormalizedPoint(0.8f, 0.8f),
      )

    val templates =
      listOf(
        CustomGestureTemplate(
          id = "circle",
          name = "Círculo",
          points = DtwGestureEngine.normalizeAndResample(circleTemplateRaw.map { NormalizedPoint(it.x, it.y) }),
          action = DeviceAction.GLOBAL_HOME,
          spatioTemporalSamples = DtwGestureEngine.normalizeSpatioTemporal(circleTemplateRaw),
        ),
        CustomGestureTemplate(
          id = "z",
          name = "Zeta",
          points = DtwGestureEngine.normalizeAndResample(zShapeRaw),
          action = DeviceAction.GLOBAL_BACK,
        ),
      )

    val shiftedLargerCircle =
      (0..18).map { i ->
        val angle = (i / 18.0) * 2.0 * PI
        SpatioTemporalSample(
          x = 0.32f + 0.24f * cos(angle).toFloat(),
          y = 0.62f + 0.24f * sin(angle).toFloat(),
          pinchOpenness = 0.85f,
        )
      }
    val match = DtwGestureEngine.matchSpatioTemporalTemplate(shiftedLargerCircle, templates, sensitivity = 0.65f)
    assertNotNull(match)
    assertEquals("Círculo", match?.template?.name)

    // Micro-jitter non-gesture should fail explicit rejection gate
    val jitter =
      (0..14).map { i ->
        val offset = if (i % 2 == 0) 0.015f else -0.015f
        SpatioTemporalSample(0.5f + offset, 0.5f - offset)
      }
    assertFalse(DtwGestureEngine.passesNonGestureGate(jitter))
    assertNull(DtwGestureEngine.matchSpatioTemporalTemplate(jitter, templates, sensitivity = 0.65f))
  }

  @Test
  fun `yuv hand segmenter isolates skin hand foreground while ignoring uniform luma shift`() {
    val cols = 32
    val rows = 24
    val n = cols * rows
    val seg = YuvHandSegmenter(cols, rows)

    // Background frame: cool blue/gray wall with checkerboard contrast so it's not covered
    val bgY = FloatArray(n) { i -> if ((i / cols + i % cols) % 2 == 0) 0.42f else 0.54f }
    val bgU = FloatArray(n) { 0.56f }
    val bgV = FloatArray(n) { 0.44f }
    seg.analyzeGrids(bgY, bgU, bgV, sensitivity = 0.6f, enableSkinMask = true, hardwareProximityNear = false, nowMs = 0L)

    // Frame 2: uniform room light increase (+0.12 luma everywhere) should NOT trigger false foreground
    val flickerY = FloatArray(n) { i -> (bgY[i] + 0.12f).coerceAtMost(1f) }
    val flickerRes =
      seg.analyzeGrids(flickerY, bgU, bgV, sensitivity = 0.6f, enableSkinMask = true, hardwareProximityNear = false, nowMs = 60L)
    assertNull("Ambient light flicker must not fabricate hand centroid", flickerRes.foregroundCentroid)

    // Frame 3: place skin-colored patch (U=0.41, V=0.61) around x in [18..24], y in [8..15]
    val handY = bgY.copyOf()
    val handU = bgU.copyOf()
    val handV = bgV.copyOf()
    for (gy in 8..15) {
      for (gx in 18..24) {
        val idx = gy * cols + gx
        handY[idx] = 0.64f
        handU[idx] = 0.41f
        handV[idx] = 0.61f
      }
    }
    val handRes =
      seg.analyzeGrids(handY, handU, handV, sensitivity = 0.65f, enableSkinMask = true, hardwareProximityNear = false, nowMs = 120L)
    assertNotNull(handRes.foregroundCentroid)
    assertTrue("Expected centroid on right half, got ${handRes.foregroundCentroid}", (handRes.foregroundCentroid?.x ?: 0f) > 0.55f)
    assertNotNull(handRes.foregroundBounds)
  }

  @Test
  fun `kalman filter 2d predicts trajectory and roi tracker un-crops normalized coordinates`() {
    val kf = KalmanFilter2D()
    kf.update(0.20f, 0.50f)
    kf.predict(0.05f)
    kf.update(0.28f, 0.50f)
    kf.predict(0.05f)
    kf.update(0.36f, 0.50f)

    val predicted = kf.predict(0.05f)
    assertTrue("Predicted X should lead forward past 0.36, got ${predicted.x}", predicted.x > 0.38f)

    val tracker = KalmanRoiTracker()
    tracker.observeHandBounds(NormalizedRect(0.25f, 0.30f, 0.45f, 0.55f), nowMs = 100L, isHighConfidence = true)
    val roi = tracker.predictNextRoi(nowMs = 160L)
    assertNotNull(roi)
    val uncropped = tracker.mapRoiPointToFrame(0.5f, 0.5f, roi)
    assertTrue(abs(uncropped.x - roi!!.centerX) < 0.02f)
    assertTrue(abs(uncropped.y - roi.centerY) < 0.02f)
  }

  @Test
  fun `mediapipe 21 landmark classifier detects peace_v, fist, ok_sign, and thumbs_up`() {
    fun baseHand(): MutableList<Landmark3D> =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0.50f, 0.80f, 0f)   // Wrist
          1 -> Landmark3D(0.45f, 0.74f, 0f)   // Thumb CMC
          2 -> Landmark3D(0.41f, 0.68f, 0f)   // Thumb MCP
          3 -> Landmark3D(0.44f, 0.65f, 0f)   // Thumb IP
          4 -> Landmark3D(0.48f, 0.66f, 0f)   // Thumb TIP (folded across palm)
          5 -> Landmark3D(0.44f, 0.60f, 0f)   // Index MCP
          6 -> Landmark3D(0.44f, 0.55f, 0f)   // Index PIP
          7 -> Landmark3D(0.44f, 0.63f, 0f)
          8 -> Landmark3D(0.44f, 0.67f, 0f)   // Index TIP (folded)
          9 -> Landmark3D(0.50f, 0.59f, 0f)   // Middle MCP
          10 -> Landmark3D(0.50f, 0.54f, 0f)  // Middle PIP
          11 -> Landmark3D(0.50f, 0.62f, 0f)
          12 -> Landmark3D(0.50f, 0.66f, 0f)  // Middle TIP (folded)
          13 -> Landmark3D(0.56f, 0.60f, 0f)  // Ring MCP
          14 -> Landmark3D(0.56f, 0.55f, 0f)  // Ring PIP
          15 -> Landmark3D(0.56f, 0.63f, 0f)
          16 -> Landmark3D(0.56f, 0.67f, 0f)  // Ring TIP (folded)
          17 -> Landmark3D(0.61f, 0.62f, 0f)  // Pinky MCP
          18 -> Landmark3D(0.61f, 0.58f, 0f)  // Pinky PIP
          19 -> Landmark3D(0.61f, 0.65f, 0f)
          20 -> Landmark3D(0.61f, 0.68f, 0f)  // Pinky TIP (folded)
          else -> Landmark3D(0.5f, 0.5f, 0f)
        }
      }

    // 1. Fist
    val fist = MediaPipeHandEngine.classify21Landmarks(baseHand())
    assertEquals(GestureType.FIST_GRAB, fist.staticPose)
    assertEquals(0, fist.fingerCount)

    // 2. Peace / V (extend Index 7,8 and Middle 11,12)
    val peacePts = baseHand().apply {
      this[7] = Landmark3D(0.43f, 0.44f, 0f)
      this[8] = Landmark3D(0.41f, 0.35f, 0f)
      this[11] = Landmark3D(0.52f, 0.43f, 0f)
      this[12] = Landmark3D(0.54f, 0.34f, 0f)
    }
    val peace = MediaPipeHandEngine.classify21Landmarks(peacePts)
    assertEquals(GestureType.PEACE_V, peace.staticPose)
    assertEquals(2, peace.fingerCount)

    // 3. OK Sign (pinch Thumb 4 + Index 8 while Middle, Ring, Pinky extended)
    val okPts = baseHand().apply {
      this[4] = Landmark3D(0.44f, 0.58f, 0f)
      this[8] = Landmark3D(0.445f, 0.585f, 0f)
      this[11] = Landmark3D(0.50f, 0.43f, 0f)
      this[12] = Landmark3D(0.50f, 0.34f, 0f)
      this[15] = Landmark3D(0.56f, 0.45f, 0f)
      this[16] = Landmark3D(0.56f, 0.36f, 0f)
      this[19] = Landmark3D(0.61f, 0.48f, 0f)
      this[20] = Landmark3D(0.61f, 0.40f, 0f)
    }
    val ok = MediaPipeHandEngine.classify21Landmarks(okPts)
    assertEquals(GestureType.OK_SIGN, ok.staticPose)

    // 4. Thumbs Up (all fingers folded, thumb extended high above thumb MCP)
    val thumbUpPts = baseHand().apply {
      this[3] = Landmark3D(0.39f, 0.56f, 0f)
      this[4] = Landmark3D(0.37f, 0.45f, 0f)
    }
    val thumbUp = MediaPipeHandEngine.classify21Landmarks(thumbUpPts)
    assertEquals(GestureType.THUMBS_UP, thumbUp.staticPose)
  }

  @Test
  fun `app profile monitor classifies short video, music, reader, and camera packages`() {
    assertEquals(AppProfile.SHORT_VIDEO, AppProfileMonitor.classifyPackage("com.zhiliaoapp.musically"))
    assertEquals(AppProfile.MUSIC, AppProfileMonitor.classifyPackage("com.spotify.music"))
    assertEquals(AppProfile.READER, AppProfileMonitor.classifyPackage("com.amazon.kindle"))
    assertEquals(AppProfile.CAMERA, AppProfileMonitor.classifyPackage("com.google.android.GoogleCamera"))
    assertEquals(
      DeviceAction.MEDIA_NEXT,
      AppProfileMonitor.profileActionFor(AppProfile.MUSIC, GestureType.SWIPE_RIGHT),
    )
    assertEquals(
      DeviceAction.GLOBAL_SCREENSHOT,
      AppProfileMonitor.profileActionFor(AppProfile.SHORT_VIDEO, GestureType.PEACE_V),
    )
  }

  @Test
  fun `temporal sequence classifier detects wave shake while rejecting slow drift`() {
    val waveX = listOf(0.50f, 0.36f, 0.34f, 0.52f, 0.68f, 0.54f, 0.35f, 0.50f, 0.67f)
    val waveFrames =
      waveX.mapIndexed { idx, x ->
        TemporalGestureClassifier.TemporalFrame(
          timeMs = idx * 55L,
          x = x,
          y = 0.45f,
          z = -0.02f,
          palmSpan = 0.22f,
          pinchRatio = 0.85f,
          wristAngleRad = 0f,
          fingerCount = 4,
        )
      }
    val waveResult = TemporalGestureClassifier.classifyWindow(waveFrames, sensitivity = 0.65f)
    assertEquals(GestureType.WAVE_SHAKE, waveResult.gesture)

    // Slow random drift should be rejected by the background gate
    val driftFrames =
      (0..9).map { idx ->
        TemporalGestureClassifier.TemporalFrame(
          timeMs = idx * 65L,
          x = 0.48f + (idx * 0.008f),
          y = 0.50f + (idx * 0.005f),
          z = 0f,
          palmSpan = 0.18f,
          pinchRatio = 0.6f,
          wristAngleRad = 0f,
          fingerCount = 3,
        )
      }
    val driftResult = TemporalGestureClassifier.classifyWindow(driftFrames, sensitivity = 0.65f)
    assertNull(driftResult.gesture)
  }

  @Test
  fun `yuv segmenter bt601 rgba converter distinguishes skin tone from cool background`() {
    val (sy, scb, scr) = YuvHandSegmenter.rgbaPixelToYCbCr(210, 150, 125)
    val skinLikelihood = YuvHandSegmenter.computeSkinLikelihood(sy, scb, scr)
    assertTrue("Expected skin RGB likelihood > 0.55, got $skinLikelihood", skinLikelihood > 0.55f)

    val (by, bcb, bcr) = YuvHandSegmenter.rgbaPixelToYCbCr(55, 110, 195)
    val blueLikelihood = YuvHandSegmenter.computeSkinLikelihood(by, bcb, bcr)
    assertTrue("Expected blue wall likelihood < 0.25, got $blueLikelihood", blueLikelihood < 0.25f)
  }

  @Test
  fun `mediapipe 3d world landmarks detect tilted peace_v via phalanx dot product`() {
    // World landmarks in meters where hand is pitched forward toward -Z so Y foreshortens
    val normPts =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0.50f, 0.72f, 0f)
          9 -> Landmark3D(0.50f, 0.58f, -0.04f)
          8 -> Landmark3D(0.45f, 0.49f, -0.08f)
          12 -> Landmark3D(0.54f, 0.48f, -0.08f)
          else -> Landmark3D(0.50f, 0.62f, 0f)
        }
      }
    val worldPts =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0.00f, 0.06f, 0.04f)   // Wrist
          1 -> Landmark3D(-0.02f, 0.04f, 0.03f)
          2 -> Landmark3D(-0.03f, 0.02f, 0.02f)
          3 -> Landmark3D(-0.01f, 0.01f, 0.01f)
          4 -> Landmark3D(0.01f, 0.02f, 0.01f)   // Thumb folded
          5 -> Landmark3D(-0.02f, 0.00f, 0.00f)  // Index MCP
          6 -> Landmark3D(-0.02f, -0.01f, -0.03f) // Extending toward -Z!
          8 -> Landmark3D(-0.025f, -0.02f, -0.07f)
          9 -> Landmark3D(0.00f, -0.005f, 0.00f) // Middle MCP
          10 -> Landmark3D(0.005f, -0.015f, -0.032f)
          12 -> Landmark3D(0.012f, -0.025f, -0.072f)
          13 -> Landmark3D(0.02f, 0.00f, 0.00f)
          14 -> Landmark3D(0.02f, -0.01f, 0.01f)
          16 -> Landmark3D(0.02f, 0.03f, 0.02f)  // Ring curled
          17 -> Landmark3D(0.04f, 0.01f, 0.01f)
          18 -> Landmark3D(0.04f, 0.00f, 0.02f)
          20 -> Landmark3D(0.04f, 0.035f, 0.03f) // Pinky curled
          else -> Landmark3D(0f, 0f, 0f)
        }
      }
    val analysis = MediaPipeHandEngine.classify21Landmarks(normPts, worldPts)
    assertEquals(GestureType.PEACE_V, analysis.staticPose)
    assertEquals(2, analysis.fingerCount)
  }

  @Test
  fun `metric 3d world pinch and handedness mirror mapping work accurately`() {
    val normPts = List(21) { Landmark3D(0.5f, 0.5f, 0f) }
    val worldPts =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0f, 0.08f, 0f)
          4 -> Landmark3D(0.01f, 0.0f, 0f)      // Thumb tip
          8 -> Landmark3D(0.022f, 0.008f, 0.01f) // ~1.72 cm from thumb tip (< 3.2 cm)
          9 -> Landmark3D(0f, 0f, 0f)
          12 -> Landmark3D(0f, -0.06f, 0f)
          else -> Landmark3D(0f, 0.02f, 0f)
        }
      }
    val pinchedAnalysis =
      MediaPipeHandEngine.classify21Landmarks(
        landmarks3d = normPts,
        worldLandmarks3d = worldPts,
        primaryHandSide = MediaPipeHandEngine.mapHandednessLabel("Right", mirrorHorizontal = true),
      )
    assertTrue("Expected metric 3D pinch", pinchedAnalysis.isPinched)
    assertNotNull(pinchedAnalysis.pinchDistanceCm)
    assertTrue((pinchedAnalysis.pinchDistanceCm ?: 99f) < 3.2f)
    assertEquals("Der.", pinchedAnalysis.primaryHandSide)
    assertEquals("Izq.", MediaPipeHandEngine.mapHandednessLabel("Right", mirrorHorizontal = false))
  }

  @Test
  fun `21-joint skeleton smoother dampens stationary tremor across all joints`() {
    val smoother = HandSkeletonSmoother()
    val base = List(21) { i -> NormalizedPoint(0.3f + i * 0.02f, 0.5f) }
    smoother.smooth(base, nowMs = 0L)
    val jittery = List(21) { i -> NormalizedPoint(0.3f + i * 0.02f + 0.04f, 0.54f) }
    val out = smoother.smooth(jittery, nowMs = 33L)
    assertEquals(21, out.size)
    assertTrue("Expected smoothed X < raw spike ${jittery[8].x}, got ${out[8].x}", out[8].x < jittery[8].x - 0.01f)
  }

  @Test
  fun `calibratable analog vertical range maps custom top and bottom bounds cleanly`() {
    val highLevel = HybridGestureAnalyzer.normalizeAnalogVerticalLevel(y = 0.25f, minY = 0.25f, maxY = 0.75f)
    val midLevel = HybridGestureAnalyzer.normalizeAnalogVerticalLevel(y = 0.50f, minY = 0.25f, maxY = 0.75f)
    val lowLevel = HybridGestureAnalyzer.normalizeAnalogVerticalLevel(y = 0.75f, minY = 0.25f, maxY = 0.75f)
    assertEquals(1.0f, highLevel, 0.001f)
    assertEquals(0.5f, midLevel, 0.001f)
    assertEquals(0.0f, lowLevel, 0.001f)
    assertFalse(DeviceAction.TOGGLE_DETECTOR_PAUSE.requiresAccessibility)
  }

  @Test
  fun `kalman roi tracker maps cropped bounding boxes back to full frame coordinates`() {
    val tracker = KalmanRoiTracker()
    val roi = NormalizedRect(0.20f, 0.30f, 0.60f, 0.70f)
    val uncropped =
      tracker.mapRoiRectToFrame(
        rect = NormalizedRect(0.25f, 0.50f, 0.75f, 1.0f),
        roi = roi,
      )
    assertEquals(0.30f, uncropped.left, 0.001f)
    assertEquals(0.50f, uncropped.top, 0.001f)
    assertEquals(0.50f, uncropped.right, 0.001f)
    assertEquals(0.70f, uncropped.bottom, 0.001f)
  }

  @Test
  fun `dtw engine rejects mismatched 2d trajectory even when pinch and wrist match template`() {
    val circleTemplateRaw =
      (0..24).map { i ->
        val angle = (i / 24.0) * 2.0 * PI
        SpatioTemporalSample(
          x = 0.5f + 0.18f * cos(angle).toFloat(),
          y = 0.5f + 0.18f * sin(angle).toFloat(),
          z = -0.05f,
          pinchOpenness = 0.85f,
          wristAngleRad = 0.1f,
          velocity = 0.4f,
        )
      }
    val templates =
      listOf(
        CustomGestureTemplate(
          id = "circle",
          name = "Círculo",
          points = DtwGestureEngine.normalizeAndResample(circleTemplateRaw.map { NormalizedPoint(it.x, it.y) }),
          action = DeviceAction.GLOBAL_HOME,
          spatioTemporalSamples = DtwGestureEngine.normalizeSpatioTemporal(circleTemplateRaw),
        )
      )
    val straightLineSameSecondaryChannels =
      (0..18).map { i ->
        val t = i / 18f
        SpatioTemporalSample(
          x = 0.2f + 0.5f * t,
          y = 0.2f + 0.5f * t,
          z = -0.05f,
          pinchOpenness = 0.85f,
          wristAngleRad = 0.1f,
          velocity = 0.4f,
        )
      }
    val match =
      DtwGestureEngine.matchSpatioTemporalTemplate(
        rawSamples = straightLineSameSecondaryChannels,
        templates = templates,
        sensitivity = 0.80f,
      )
    assertNull("Straight diagonal line must not match circle template", match)
  }

  @Test
  fun `yuv segmenter adapts out of prolonged dark room cover without hardware proximity`() {
    val cols = 32
    val rows = 24
    val n = cols * rows
    val seg = YuvHandSegmenter(cols, rows)

    // Establish bright lit background
    val litY = FloatArray(n) { i -> if ((i / cols + i % cols) % 2 == 0) 0.50f else 0.70f }
    val neutral = FloatArray(n) { 0.50f }
    seg.analyzeGrids(litY, neutral, neutral, sensitivity = 0.6f, enableSkinMask = true, hardwareProximityNear = false, nowMs = 0L)

    // Sudden low-contrast dark frame triggers optical cover initially
    val darkY = FloatArray(n) { 0.08f }
    val coveredRes =
      seg.analyzeGrids(darkY, neutral, neutral, sensitivity = 0.6f, enableSkinMask = true, hardwareProximityNear = false, nowMs = 200L)
    assertTrue("Immediate darkness should report optical cover initially", coveredRes.isCovered)

    // Holding in dark room beyond 2.5s without proximity sensor should gracefully adapt EMA and clear cover
    var lastRes = coveredRes
    for (step in 1..40) {
      lastRes =
        seg.analyzeGrids(
          darkY,
          neutral,
          neutral,
          sensitivity = 0.6f,
          enableSkinMask = true,
          hardwareProximityNear = false,
          nowMs = 200L + step * 150L,
        )
    }
    assertFalse("Prolonged dark room without hardware proximity should recover from cover", lastRes.isCovered)
  }

  @Test
  fun `app profile monitor ignores transient overlays and enables profile gestures cleanly`() {
    AppProfileMonitor.onForegroundPackageChanged("com.spotify.music")
    assertEquals(AppProfile.MUSIC, AppProfileMonitor.detectedProfile.value)

    AppProfileMonitor.onForegroundPackageChanged("com.google.android.inputmethod.latin")
    AppProfileMonitor.onForegroundPackageChanged("com.android.permissioncontroller")
    AppProfileMonitor.onForegroundPackageChanged("android")
    AppProfileMonitor.onForegroundPackageChanged("com.aistudio.gestocam.vnxrkq")
    assertEquals(AppProfile.MUSIC, AppProfileMonitor.detectedProfile.value)

    val defaultDisabledWink =
      com.example.model.GestureMappingConfig(
        gesture = GestureType.BLINK_WINK,
        action = DeviceAction.GLOBAL_NOTIFICATIONS,
        enabled = false,
        hasExplicitEnabledOverride = false,
      )
    val (readerEnabled, readerAction) =
      AppProfileMonitor.effectiveMapping(AppProfile.READER, GestureType.BLINK_WINK, defaultDisabledWink)
    assertTrue("Reader profile should auto-enable wink without explicit user override", readerEnabled)
    assertEquals(DeviceAction.TOUCH_SCROLL_DOWN, readerAction)

    val userDisabledWink = defaultDisabledWink.copy(hasExplicitEnabledOverride = true)
    val (overriddenEnabled, _) =
      AppProfileMonitor.effectiveMapping(AppProfile.READER, GestureType.BLINK_WINK, userDisabledWink)
    assertFalse("Explicit user disable override must take precedence over profile", overriddenEnabled)
  }

  @Test
  fun `kinematics fsm suppresses swipes when allowSwipes is false while keeping palm hold active`() {
    val fsm = GestureKinematicsFsm()
    fsm.update(0.25f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 0L, allowSwipes = false)
    fsm.update(0.45f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 70L, allowSwipes = false)
    val suppressedSwipe =
      fsm.update(0.68f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 140L, allowSwipes = false)
    assertNull("Swipes must be suppressed when allowSwipes is false", suppressedSwipe.detectedGesture)

    val holdStart =
      fsm.update(0.68f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 300L, allowSwipes = false)
    assertNull(holdStart.detectedGesture)
    val holdFire =
      fsm.update(0.682f, 0.502f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 850L, allowSwipes = false)
    assertEquals(GestureType.PALM_HOLD, holdFire.detectedGesture)
  }

  @Test
  fun `app profile none override still allows explicit user enable toggle`() {
    val baseConfig =
      com.example.model.GestureMappingConfig(
        gesture = GestureType.BLINK_WINK,
        action = DeviceAction.GLOBAL_NOTIFICATIONS,
        enabled = false,
        hasExplicitEnabledOverride = false,
      )
    val (shortVideoDefaultEnabled, shortVideoDefaultAction) =
      AppProfileMonitor.effectiveMapping(AppProfile.SHORT_VIDEO, GestureType.BLINK_WINK, baseConfig)
    assertFalse(shortVideoDefaultEnabled)
    assertEquals(DeviceAction.NONE, shortVideoDefaultAction)

    val userEnabledConfig =
      baseConfig.copy(enabled = true, hasExplicitEnabledOverride = true)
    val (shortVideoUserEnabled, shortVideoUserAction) =
      AppProfileMonitor.effectiveMapping(AppProfile.SHORT_VIDEO, GestureType.BLINK_WINK, userEnabledConfig)
    assertTrue("Explicit user ON toggle must stay enabled even when profile maps gesture to NONE", shortVideoUserEnabled)
    assertEquals(DeviceAction.GLOBAL_NOTIFICATIONS, shortVideoUserAction)

    val musicUserEnabledNoneAction =
      userEnabledConfig.copy(action = DeviceAction.NONE)
    val (musicFallbackEnabled, musicFallbackAction) =
      AppProfileMonitor.effectiveMapping(AppProfile.MUSIC, GestureType.BLINK_WINK, musicUserEnabledNoneAction)
    assertTrue(musicFallbackEnabled)
    assertEquals(DeviceAction.GLOBAL_NOTIFICATIONS, musicFallbackAction)
  }

  @Test
  fun `one euro filter stays finite and monotonic when timestamps arrive out of order`() {
    val filter = OneEuroFilter()
    val first = filter.filter(0.50f, 1000L)
    val outOfOrder = filter.filter(0.60f, 950L)
    val next = filter.filter(0.62f, 1040L)
    assertFalse(outOfOrder.isNaN())
    assertFalse(next.isNaN())
    assertTrue(outOfOrder > first && next >= outOfOrder)
  }

  @Test
  fun `dtw non gesture gate measures span accurately for all negative coordinates`() {
    val negativeSpanGesture =
      (0..10).map { i ->
        val t = i / 10f
        SpatioTemporalSample(x = -0.60f + 0.25f * t, y = -0.55f + 0.20f * t)
      }
    assertTrue(DtwGestureEngine.passesNonGestureGate(negativeSpanGesture))

    val negativeJitter =
      (0..10).map { i ->
        val offset = if (i % 2 == 0) 0.01f else -0.01f
        SpatioTemporalSample(x = -0.50f + offset, y = -0.50f - offset)
      }
    assertFalse(DtwGestureEngine.passesNonGestureGate(negativeJitter))
  }

  @Test
  fun `yuv hand segmenter tracks moving hand continuously across consecutive frames with reused buffers`() {
    val cols = 32
    val rows = 24
    val n = cols * rows
    val seg = YuvHandSegmenter(cols, rows)

    val bgY = FloatArray(n) { 0.45f }
    val bgU = FloatArray(n) { 0.56f }
    val bgV = FloatArray(n) { 0.44f }
    seg.analyzeGrids(bgY, bgU, bgV, sensitivity = 0.6f, enableSkinMask = true, hardwareProximityNear = false, nowMs = 0L)

    var lastCentroidX = 0f
    for (step in 1..4) {
      val fy = bgY.copyOf()
      val fu = bgU.copyOf()
      val fv = bgV.copyOf()
      val xStart = 4 + step * 4
      for (gy in 8..15) {
        for (gx in xStart..(xStart + 5).coerceAtMost(cols - 1)) {
          val idx = gy * cols + gx
          fy[idx] = 0.65f
          fu[idx] = 0.41f
          fv[idx] = 0.61f
        }
      }
      val res =
        seg.analyzeGrids(fy, fu, fv, sensitivity = 0.65f, enableSkinMask = true, hardwareProximityNear = false, nowMs = step * 50L)
      val centroid = res.foregroundCentroid
      assertNotNull("Expected hand centroid at step $step", centroid)
      assertTrue("Centroid should track rightward across steps", centroid!!.x > lastCentroidX)
      lastCentroidX = centroid.x
    }
  }

  @Test
  fun `temporal gesture classifier handles concurrent updates and resets safely`() {
    val classifier = TemporalGestureClassifier()
    val workers =
      (0 until 4).map { threadIdx ->
        Thread {
          for (i in 0..80) {
            if (i % 17 == 0 && threadIdx == 0) {
              classifier.reset()
            } else {
              classifier.update(
                frame =
                  TemporalGestureClassifier.TemporalFrame(
                    timeMs = (i * 33L) + threadIdx,
                    x = 0.2f + (i % 10) * 0.05f,
                    y = 0.5f,
                    z = -0.1f,
                    palmSpan = 0.2f,
                    pinchRatio = 0.8f,
                    wristAngleRad = 0.0f,
                    fingerCount = 5,
                  ),
                sensitivity = 0.6f,
              )
            }
          }
        }.apply { start() }
      }
    workers.forEach { it.join() }
  }

  @Test
  fun `kalman roi tracker clears roi after consecutive missed frames`() {
    val tracker = KalmanRoiTracker()
    tracker.observeHandBounds(NormalizedRect(0.4f, 0.4f, 0.6f, 0.6f), 100L, isHighConfidence = true)
    assertNotNull(tracker.predictNextRoi(140L))
    repeat(7) { tracker.onHandMissed() }
    assertNull("Kalman ROI must clear after exceeding MAX_MISSED_FRAMES", tracker.predictNextRoi(300L))
  }
}
