package com.example.vision

import com.example.model.CustomGestureTemplate
import com.example.model.NormalizedPoint
import com.example.model.SpatioTemporalSample
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Multi-Feature Spatio-Temporal Dynamic Time Warping (DTW) engine.
 * Supports 2D spatial trajectories plus multi-channel hand articulation (3D depth Z,
 * pinch openness, wrist twist angle, and normalized kinetic velocity) with an explicit
 * background / non-gesture rejection gate.
 */
object DtwGestureEngine {
  const val RESAMPLE_COUNT = 24

  fun normalizeAndResample(
    points: List<NormalizedPoint>,
    targetCount: Int = RESAMPLE_COUNT,
  ): List<NormalizedPoint> {
    if (points.size < 4) return emptyList()

    val cumDist = FloatArray(points.size)
    var totalLen = 0f
    for (i in 1 until points.size) {
      val seg = hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
      totalLen += seg
      cumDist[i] = totalLen
    }
    if (totalLen < 0.08f) return emptyList()

    val resampled = ArrayList<NormalizedPoint>(targetCount)
    resampled.add(points.first())
    var srcIdx = 1
    for (k in 1 until targetCount - 1) {
      val targetDist = (k.toFloat() / (targetCount - 1)) * totalLen
      while (srcIdx < points.size - 1 && cumDist[srcIdx] < targetDist) {
        srcIdx++
      }
      val prevDist = cumDist[srcIdx - 1]
      val nextDist = cumDist[srcIdx]
      val span = (nextDist - prevDist).coerceAtLeast(1e-5f)
      val t = ((targetDist - prevDist) / span).coerceIn(0f, 1f)
      val p0 = points[srcIdx - 1]
      val p1 = points[srcIdx]
      resampled.add(
        NormalizedPoint(
          x = p0.x + (p1.x - p0.x) * t,
          y = p0.y + (p1.y - p0.y) * t,
        )
      )
    }
    resampled.add(points.last())

    val meanX = resampled.sumOf { it.x.toDouble() }.toFloat() / resampled.size
    val meanY = resampled.sumOf { it.y.toDouble() }.toFloat() / resampled.size
    val centered = resampled.map { NormalizedPoint(it.x - meanX, it.y - meanY) }

    val rms =
      sqrt(centered.sumOf { (it.x * it.x + it.y * it.y).toDouble() }.toFloat() / centered.size)
        .coerceAtLeast(0.03f)

    return centered.map { NormalizedPoint(it.x / rms, it.y / rms) }
  }

  fun normalizeSpatioTemporal(
    samples: List<SpatioTemporalSample>,
    targetCount: Int = RESAMPLE_COUNT,
  ): List<SpatioTemporalSample> {
    if (samples.size < 4) return emptyList()

    val cumDist = FloatArray(samples.size)
    var totalLen = 0f
    for (i in 1 until samples.size) {
      val seg = hypot(samples[i].x - samples[i - 1].x, samples[i].y - samples[i - 1].y)
      totalLen += seg
      cumDist[i] = totalLen
    }
    if (totalLen < 0.08f) return emptyList()

    val resampled = ArrayList<SpatioTemporalSample>(targetCount)
    resampled.add(samples.first())
    var srcIdx = 1
    for (k in 1 until targetCount - 1) {
      val targetDist = (k.toFloat() / (targetCount - 1)) * totalLen
      while (srcIdx < samples.size - 1 && cumDist[srcIdx] < targetDist) {
        srcIdx++
      }
      val prevDist = cumDist[srcIdx - 1]
      val nextDist = cumDist[srcIdx]
      val span = (nextDist - prevDist).coerceAtLeast(1e-5f)
      val t = ((targetDist - prevDist) / span).coerceIn(0f, 1f)
      val a = samples[srcIdx - 1]
      val b = samples[srcIdx]
      resampled.add(
        SpatioTemporalSample(
          x = a.x + (b.x - a.x) * t,
          y = a.y + (b.y - a.y) * t,
          z = a.z + (b.z - a.z) * t,
          pinchOpenness = a.pinchOpenness + (b.pinchOpenness - a.pinchOpenness) * t,
          wristAngleRad = a.wristAngleRad + (b.wristAngleRad - a.wristAngleRad) * t,
          velocity = a.velocity + (b.velocity - a.velocity) * t,
        )
      )
    }
    resampled.add(samples.last())

    val n = resampled.size.toFloat()
    val meanX = resampled.sumOf { it.x.toDouble() }.toFloat() / n
    val meanY = resampled.sumOf { it.y.toDouble() }.toFloat() / n
    val meanZ = resampled.sumOf { it.z.toDouble() }.toFloat() / n
    val meanAngle = resampled.sumOf { it.wristAngleRad.toDouble() }.toFloat() / n
    val maxVel = resampled.maxOfOrNull { it.velocity }?.coerceAtLeast(0.1f) ?: 1f

    val rms =
      sqrt(
          resampled
            .sumOf { ((it.x - meanX) * (it.x - meanX) + (it.y - meanY) * (it.y - meanY)).toDouble() }
            .toFloat() / n
        )
        .coerceAtLeast(0.03f)

    return resampled.map { s ->
      SpatioTemporalSample(
        x = (s.x - meanX) / rms,
        y = (s.y - meanY) / rms,
        z = (s.z - meanZ) / rms,
        pinchOpenness = s.pinchOpenness.coerceIn(0f, 1.5f),
        wristAngleRad = (s.wristAngleRad - meanAngle).coerceIn(-2f, 2f),
        velocity = (s.velocity / maxVel).coerceIn(0f, 1.5f),
      )
    }
  }

  /**
   * Explicit non-gesture / idle-noise rejection gate.
   * Rejects micro-jitter, degenerate tiny scribbles, and random non-coherent background wandering.
   */
  fun passesNonGestureGate(samples: List<SpatioTemporalSample>): Boolean {
    if (samples.size < 8) return false

    var minX = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var arcLen = 0f
    var reversals = 0
    var prevDx = 0f
    var prevDy = 0f
    var activeVelCount = 0

    for (i in samples.indices) {
      val s = samples[i]
      if (s.x < minX) minX = s.x
      if (s.x > maxX) maxX = s.x
      if (s.y < minY) minY = s.y
      if (s.y > maxY) maxY = s.y
      if (s.velocity > 0.25f) activeVelCount++

      if (i > 0) {
        val dx = s.x - samples[i - 1].x
        val dy = s.y - samples[i - 1].y
        val seg = hypot(dx, dy)
        arcLen += seg
        if (i >= 2 && seg > 0.008f) {
          val dot = dx * prevDx + dy * prevDy
          if (dot < -0.0001f) reversals++
        }
        if (seg > 0.005f) {
          prevDx = dx
          prevDy = dy
        }
      }
    }

    val bboxDiag = hypot(maxX - minX, maxY - minY)
    // Must span meaningful spatial amplitude and path length
    if (bboxDiag < 0.14f || arcLen < 0.28f) return false
    // Excessive rapid jitter reversals relative to length indicate random noise / fidgeting
    val reversalRatio = reversals.toFloat() / samples.size
    if (reversalRatio > 0.42f) return false
    // If velocity telemetry exists, require at least some deliberate stroke impulse
    val hasVelTelemetry = samples.any { it.velocity > 0.01f }
    if (hasVelTelemetry && activeVelCount < 2) return false

    return true
  }

  fun computeDtwDistance(
    seqA: List<NormalizedPoint>,
    seqB: List<NormalizedPoint>,
    bandRadius: Int = 5,
  ): Float {
    val n = seqA.size
    val m = seqB.size
    if (n == 0 || m == 0) return Float.MAX_VALUE

    val inf = 1e9f
    val dp = Array(n + 1) { FloatArray(m + 1) { inf } }
    dp[0][0] = 0f

    val effBand = max(bandRadius, abs(n - m) + 1)
    for (i in 1..n) {
      val jStart = max(1, i - effBand)
      val jEnd = min(m, i + effBand)
      val pa = seqA[i - 1]
      for (j in jStart..jEnd) {
        val pb = seqB[j - 1]
        val cost = hypot(pa.x - pb.x, pa.y - pb.y)
        val bestPrev = min(dp[i - 1][j], min(dp[i][j - 1], dp[i - 1][j - 1]))
        dp[i][j] = cost + bestPrev
      }
    }

    return dp[n][m] / max(n, m).toFloat()
  }

  fun computeMultiFeatureDtwDistance(
    seqA: List<SpatioTemporalSample>,
    seqB: List<SpatioTemporalSample>,
    bandRadius: Int = 5,
  ): Float {
    val n = seqA.size
    val m = seqB.size
    if (n == 0 || m == 0) return Float.MAX_VALUE

    val inf = 1e9f
    val dp = Array(n + 1) { FloatArray(m + 1) { inf } }
    dp[0][0] = 0f

    val effBand = max(bandRadius, abs(n - m) + 1)
    for (i in 1..n) {
      val jStart = max(1, i - effBand)
      val jEnd = min(m, i + effBand)
      val a = seqA[i - 1]
      for (j in jStart..jEnd) {
        val b = seqB[j - 1]
        val spatialCost = hypot(a.x - b.x, a.y - b.y)
        val depthCost = abs(a.z - b.z)
        val pinchCost = abs(a.pinchOpenness - b.pinchOpenness)
        val wristCost = abs(a.wristAngleRad - b.wristAngleRad)
        val velCost = abs(a.velocity - b.velocity)
        val cost =
          spatialCost * 0.85f +
            depthCost * 0.08f +
            pinchCost * 0.14f +
            wristCost * 0.06f +
            velCost * 0.05f
        val bestPrev = min(dp[i - 1][j], min(dp[i][j - 1], dp[i - 1][j - 1]))
        dp[i][j] = cost + bestPrev
      }
    }

    return dp[n][m] / max(n, m).toFloat()
  }

  data class MatchResult(
    val template: CustomGestureTemplate,
    val distance: Float,
    val confidence: Float,
  )

  fun matchTemplate(
    rawTrajectory: List<NormalizedPoint>,
    templates: List<CustomGestureTemplate>,
    sensitivity: Float,
  ): MatchResult? {
    val samples = rawTrajectory.map { SpatioTemporalSample(x = it.x, y = it.y) }
    return matchSpatioTemporalTemplate(samples, templates, sensitivity)
  }

  fun matchSpatioTemporalTemplate(
    rawSamples: List<SpatioTemporalSample>,
    templates: List<CustomGestureTemplate>,
    sensitivity: Float,
  ): MatchResult? {
    val active = templates.filter { it.enabled && (it.points.size >= 8 || it.spatioTemporalSamples.size >= 8) }
    if (active.isEmpty()) return null
    if (!passesNonGestureGate(rawSamples)) return null

    val rawPoints = rawSamples.map { NormalizedPoint(it.x, it.y) }
    val normalized2d = normalizeAndResample(rawPoints)
    val normalizedMulti = normalizeSpatioTemporal(rawSamples)
    if (normalized2d.isEmpty() || normalizedMulti.isEmpty()) return null

    // Sensitivity 0.2..1.0 maps to max allowed mean distance 0.42..0.72
    val maxDistThreshold = 0.40f + sensitivity.coerceIn(0f, 1f) * 0.34f

    var best: MatchResult? = null
    for (tpl in active) {
      val useMultiChannel =
        tpl.spatioTemporalSamples.isNotEmpty() &&
          rawSamples.any { it.pinchOpenness != 0.5f || it.z != 0f || it.wristAngleRad != 0f }

      val dist =
        if (useMultiChannel) {
          val normTplMulti =
            if (tpl.spatioTemporalSamples.size == RESAMPLE_COUNT) tpl.spatioTemporalSamples
            else normalizeSpatioTemporal(tpl.spatioTemporalSamples)
          if (normTplMulti.isEmpty()) continue
          // Spatial sanity check ensures articulation channels cannot mask a completely wrong 2D shape
          if (tpl.points.isNotEmpty()) {
            val normTpl2d =
              if (tpl.points.size == RESAMPLE_COUNT) tpl.points else normalizeAndResample(tpl.points)
            if (normTpl2d.isNotEmpty() && computeDtwDistance(normalized2d, normTpl2d) > maxDistThreshold * 1.15f) {
              continue
            }
          }
          computeMultiFeatureDtwDistance(normalizedMulti, normTplMulti)
        } else {
          val normTpl2d =
            if (tpl.points.size == RESAMPLE_COUNT) tpl.points
            else normalizeAndResample(tpl.points)
          if (normTpl2d.isEmpty()) continue
          computeDtwDistance(normalized2d, normTpl2d)
        }

      if (dist <= maxDistThreshold && (best == null || dist < best.distance)) {
        val conf = (1f - (dist / (maxDistThreshold * 1.35f))).coerceIn(0.60f, 0.98f)
        best = MatchResult(template = tpl, distance = dist, confidence = conf)
      }
    }
    return best
  }
}
