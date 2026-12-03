package com.example.vision

import com.example.model.GestureType
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Kinematic 4-state finite state machine for hand/wrist gesture detection.
 * Features:
 * - Scale-normalized displacement & velocity (adapts to user distance from camera)
 * - Return-stroke suppression (blocks opposite rebound gesture right after a swipe)
 * - Raised palm hold progress tracking
 */
class GestureKinematicsFsm {
  enum class State {
    IDLE,
    TRACKING,
    REFRACTORY_RETURN,
  }

  data class Sample(
    val timeMs: Long,
    val x: Float,
    val y: Float,
  )

  data class KinematicsOutput(
    val detectedGesture: GestureType? = null,
    val confidence: Float = 0f,
    val holdProgress: Float = 0f,
    val peakVelocity: Float = 0f,
    val state: State = State.IDLE,
  )

  private val history = ArrayDeque<Sample>()
  private var state = State.IDLE
  private var lastTriggeredSwipe: GestureType? = null
  private var refractoryUntilMs = 0L

  private var holdAnchorX = 0f
  private var holdAnchorY = 0f
  private var holdStartMs = 0L
  private var holdFired = false
  private var hasHoldAnchor = false

  fun update(
    x: Float,
    y: Float,
    shoulderY: Float,
    bodyScale: Float,
    sensitivity: Float,
    holdDurationMs: Int,
    nowMs: Long,
    allowSwipes: Boolean = true,
  ): KinematicsOutput {
    // Check refractory exit
    if (state == State.REFRACTORY_RETURN && nowMs >= refractoryUntilMs) {
      state = State.TRACKING
      lastTriggeredSwipe = null
    }

    history.addLast(Sample(nowMs, x, y))
    while (history.isNotEmpty() && nowMs - history.first().timeMs > 380L) {
      history.removeFirst()
    }

    if (state == State.IDLE) {
      state = State.TRACKING
    }

    // Scale factor: typical normalized shoulder width is ~0.35.
    // Clamp so extreme close-ups or missing shoulders stay well-behaved.
    val safeScale = bodyScale.coerceIn(0.18f, 0.65f)
    val scaleFactor = safeScale / 0.35f

    // Normalized displacement threshold & minimum peak velocity
    val baseDisp = (0.24f - sensitivity * 0.10f) * scaleFactor
    val minPeakVelocity = (0.55f - sensitivity * 0.22f) * scaleFactor // normalized units / sec

    var peakVel = 0f
    if (history.size >= 2) {
      val prev = history.elementAt(history.size - 2)
      val curr = history.last()
      val dtSec = ((curr.timeMs - prev.timeMs) / 1000f).coerceAtLeast(0.016f)
      peakVel = hypot(curr.x - prev.x, curr.y - prev.y) / dtSec
    }

    if (allowSwipes && history.size >= 3) {
      val start = history.first()
      val end = history.last()
      val dtMs = end.timeMs - start.timeMs
      if (dtMs in 70L..380L) {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val absDx = abs(dx)
        val absDy = abs(dy)
        val avgVel = hypot(dx, dy) / (dtMs / 1000f)

        val candidateSwipe: GestureType? =
          when {
            absDx > baseDisp && absDx > absDy * 1.45f && avgVel > minPeakVelocity ->
              if (dx > 0f) GestureType.SWIPE_RIGHT else GestureType.SWIPE_LEFT
            absDy > baseDisp && absDy > absDx * 1.45f && avgVel > minPeakVelocity ->
              if (dy < 0f) GestureType.SWIPE_UP else GestureType.SWIPE_DOWN
            else -> null
          }

        if (candidateSwipe != null) {
          val isOppositeReturn =
            state == State.REFRACTORY_RETURN && isOpposite(candidateSwipe, lastTriggeredSwipe)
          if (!isOppositeReturn) {
            history.clear()
            resetHold()
            state = State.REFRACTORY_RETURN
            lastTriggeredSwipe = candidateSwipe
            // Block opposite return stroke for 520ms (or until hand settles)
            refractoryUntilMs = nowMs + 520L
            val conf = min(0.99f, 0.72f + (avgVel / (minPeakVelocity * 2.5f)) * 0.25f)
            return KinematicsOutput(
              detectedGesture = candidateSwipe,
              confidence = conf,
              holdProgress = 0f,
              peakVelocity = avgVel,
              state = state,
            )
          } else {
            // Suppress return-stroke rebound and keep refractory clean
            history.clear()
          }
        }
      }
    }

    // If hand has settled nearly still during refractory, allow early exit
    if (state == State.REFRACTORY_RETURN && peakVel < 0.14f && nowMs >= refractoryUntilMs - 220L) {
      state = State.TRACKING
      lastTriggeredSwipe = null
    }

    // Raised palm hold tracking (suppressed during active return refractory)
    val isRaised = y < min(0.76f, shoulderY + 0.06f)
    if (!isRaised || state == State.REFRACTORY_RETURN) {
      resetHold()
      return KinematicsOutput(peakVelocity = peakVel, state = state)
    }

    val holdRadius = 0.06f * scaleFactor
    if (!hasHoldAnchor || hypot(x - holdAnchorX, y - holdAnchorY) > holdRadius) {
      holdAnchorX = x
      holdAnchorY = y
      holdStartMs = nowMs
      holdFired = false
      hasHoldAnchor = true
      return KinematicsOutput(holdProgress = 0f, peakVelocity = peakVel, state = state)
    }

    val heldMs = nowMs - holdStartMs
    val targetMs = holdDurationMs.toFloat().coerceAtLeast(300f)
    val progress = (heldMs / targetMs).coerceIn(0f, 1f)

    if (!holdFired && heldMs >= holdDurationMs) {
      holdFired = true
      return KinematicsOutput(
        detectedGesture = GestureType.PALM_HOLD,
        confidence = 0.95f,
        holdProgress = 1f,
        peakVelocity = peakVel,
        state = state,
      )
    }

    return KinematicsOutput(holdProgress = progress, peakVelocity = peakVel, state = state)
  }

  fun reset() {
    history.clear()
    state = State.IDLE
    lastTriggeredSwipe = null
    refractoryUntilMs = 0L
    resetHold()
  }

  private fun resetHold() {
    hasHoldAnchor = false
    holdStartMs = 0L
    holdFired = false
  }

  private fun isOpposite(a: GestureType, b: GestureType?): Boolean =
    when (a) {
      GestureType.SWIPE_LEFT -> b == GestureType.SWIPE_RIGHT
      GestureType.SWIPE_RIGHT -> b == GestureType.SWIPE_LEFT
      GestureType.SWIPE_UP -> b == GestureType.SWIPE_DOWN
      GestureType.SWIPE_DOWN -> b == GestureType.SWIPE_UP
      else -> false
    }
}
