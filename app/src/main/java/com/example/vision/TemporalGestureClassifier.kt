package com.example.vision

import com.example.model.GestureType
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

data class TemporalClassification(
  val gesture: GestureType?,
  val confidence: Float,
  val label: String?,
)

/**
 * Pure-Kotlin sliding-window temporal sequence classifier with explicit background-noise
 * rejection. Complements discrete directional swipes (FSM) and spatial paths (DTW) by
 * recognizing multi-reversal oscillatory air gestures (WAVE_SHAKE) over 3D hand telemetry.
 */
class TemporalGestureClassifier {

  data class TemporalFrame(
    val timeMs: Long,
    val x: Float,
    val y: Float,
    val z: Float,
    val palmSpan: Float,
    val pinchRatio: Float,
    val wristAngleRad: Float,
    val fingerCount: Int,
  )

  private val window = ArrayDeque<TemporalFrame>(28)
  private var lastTriggerMs = 0L

  @Synchronized
  fun reset() {
    window.clear()
  }

  @Synchronized
  fun update(
    frame: TemporalFrame,
    sensitivity: Float,
  ): TemporalClassification {
    window.addLast(frame)
    while (window.isNotEmpty() && frame.timeMs - window.first().timeMs > 680L) {
      window.removeFirst()
    }

    val result = classifyWindow(window.toList(), sensitivity)
    if (result.gesture != null) {
      if (frame.timeMs - lastTriggerMs < 950L) {
        return TemporalClassification(gesture = null, confidence = 0f, label = result.label)
      }
      lastTriggerMs = frame.timeMs
      window.clear()
    }
    return result
  }

  companion object {
    /**
     * Cosine-prototype temporal sequence evaluation over a causal ~680ms sliding window.
     * Explicit background-noise gate filters out slow idle drift, single-direction swipes,
     * and high-frequency random jitter.
     */
    fun classifyWindow(
      frames: List<TemporalFrame>,
      sensitivity: Float,
    ): TemporalClassification {
      if (frames.size < 7) return TemporalClassification(null, 0f, null)
      val spanMs = frames.last().timeMs - frames.first().timeMs
      if (spanMs < 240L) return TemporalClassification(null, 0f, null)

      var minX = 1f
      var maxX = 0f
      var minY = 1f
      var maxY = 0f
      var arcX = 0f
      var arcTotal = 0f
      var fingerSum = 0f

      // Track horizontal velocity sign reversals with spatial hysteresis
      var lastExtremumX = frames.first().x
      var dir = 0 // +1 right, -1 left
      var xReversals = 0
      val stepMin = 0.048f - sensitivity.coerceIn(0f, 1f) * 0.015f

      for (i in frames.indices) {
        val f = frames[i]
        if (f.x < minX) minX = f.x
        if (f.x > maxX) maxX = f.x
        if (f.y < minY) minY = f.y
        if (f.y > maxY) maxY = f.y
        fingerSum += f.fingerCount

        if (i > 0) {
          val dx = f.x - frames[i - 1].x
          val dy = f.y - frames[i - 1].y
          arcX += abs(dx)
          arcTotal += hypot(dx, dy)
        }

        val deltaFromExt = f.x - lastExtremumX
        when {
          dir == 0 && abs(deltaFromExt) >= stepMin -> {
            dir = if (deltaFromExt > 0f) 1 else -1
            lastExtremumX = f.x
          }
          dir == 1 -> {
            if (f.x > lastExtremumX) {
              lastExtremumX = f.x
            } else if (lastExtremumX - f.x >= stepMin) {
              xReversals++
              dir = -1
              lastExtremumX = f.x
            }
          }
          dir == -1 -> {
            if (f.x < lastExtremumX) {
              lastExtremumX = f.x
            } else if (f.x - lastExtremumX >= stepMin) {
              xReversals++
              dir = 1
              lastExtremumX = f.x
            }
          }
        }
      }

      val xSpan = maxX - minX
      val ySpan = maxY - minY
      val meanFingers = fingerSum / frames.size
      val dtSec = (spanMs / 1000f).coerceAtLeast(0.15f)
      val meanSpeed = arcTotal / dtSec

      // Explicit background-noise & single-swipe rejection gate:
      // 1) Must have meaningful horizontal excursion and kinetic speed
      // 2) Must be predominantly horizontal rather than vertical bobbing
      // 3) Must have open fingers (not a closed fidgeting fist)
      if (xSpan < 0.13f || arcX < 0.28f || meanSpeed < 0.55f || meanFingers < 2.2f) {
        return TemporalClassification(null, 0f, null)
      }
      if (ySpan > max(0.12f, xSpan * 0.85f)) {
        return TemporalClassification(null, 0f, null)
      }

      // 4-feature normalized temporal embedding compared against WAVE_SHAKE prototype
      val fReversals = (xReversals / 2.5f).coerceIn(0f, 1.2f)
      val fOscRatio = ((arcX / xSpan.coerceAtLeast(0.05f)) / 2.6f).coerceIn(0f, 1.2f)
      val fFlatness = (1f - (ySpan / xSpan.coerceAtLeast(0.05f))).coerceIn(0f, 1f)
      val fOpenness = (meanFingers / 4.2f).coerceIn(0f, 1f)

      val featNorm =
        sqrt(
          fReversals * fReversals +
            fOscRatio * fOscRatio +
            fFlatness * fFlatness +
            fOpenness * fOpenness
        )
      // Normalized WAVE_SHAKE prototype vector: [0.95, 0.90, 0.78, 0.85]
      val protoNorm = sqrt(0.95f * 0.95f + 0.90f * 0.90f + 0.78f * 0.78f + 0.85f * 0.85f)
      val dot =
        fReversals * 0.95f + fOscRatio * 0.90f + fFlatness * 0.78f + fOpenness * 0.85f
      val cosineSim = if (featNorm > 1e-4f) dot / (featNorm * protoNorm) else 0f

      val minSimilarity = 0.88f - sensitivity.coerceIn(0f, 1f) * 0.08f
      return if (xReversals >= 2 && cosineSim >= minSimilarity) {
        TemporalClassification(
          gesture = GestureType.WAVE_SHAKE,
          confidence = cosineSim.coerceIn(0.70f, 0.97f),
          label = "Agitar (${xReversals + 1}x)",
        )
      } else {
        TemporalClassification(null, 0f, if (xReversals >= 1) "Oscilación..." else null)
      }
    }
  }
}
