package com.example.vision

import kotlin.math.PI
import kotlin.math.abs

/**
 * Adaptive 1€ (One-Euro) low-pass filter for real-time vision landmarks.
 * Smooths high-frequency jitter when the hand is steady while preserving
 * near-zero lag during fast intentional swipe gestures.
 */
class OneEuroFilter(
  private val minCutoff: Float = 1.4f,
  private val beta: Float = 3.5f,
  private val dCutoff: Float = 1.0f,
) {
  private var initialized = false
  private var lastTimeSec = 0.0
  private var prevRaw = 0f
  private var prevFiltered = 0f
  private var prevDeriv = 0f

  fun filter(value: Float, timestampMs: Long): Float {
    val timeSec = timestampMs / 1000.0
    if (!initialized) {
      initialized = true
      lastTimeSec = timeSec
      prevRaw = value
      prevFiltered = value
      prevDeriv = 0f
      return value
    }

    val dt = (timeSec - lastTimeSec).toFloat().coerceIn(0.005f, 0.25f)
    lastTimeSec = maxOf(lastTimeSec, timeSec)

    val rawDeriv = (value - prevRaw) / dt
    prevRaw = value

    val alphaD = smoothingFactor(dt, dCutoff)
    val filteredDeriv = exponentialSmooth(alphaD, rawDeriv, prevDeriv)
    prevDeriv = filteredDeriv

    val cutoff = minCutoff + beta * abs(filteredDeriv)
    val alpha = smoothingFactor(dt, cutoff)
    val filtered = exponentialSmooth(alpha, value, prevFiltered)
    prevFiltered = filtered
    return filtered
  }

  fun reset() {
    initialized = false
    prevRaw = 0f
    prevFiltered = 0f
    prevDeriv = 0f
  }

  private fun smoothingFactor(dt: Float, cutoff: Float): Float {
    val r = (2.0 * PI * cutoff * dt).toFloat()
    return r / (r + 1f)
  }

  private fun exponentialSmooth(alpha: Float, current: Float, previous: Float): Float {
    return alpha * current + (1f - alpha) * previous
  }
}
