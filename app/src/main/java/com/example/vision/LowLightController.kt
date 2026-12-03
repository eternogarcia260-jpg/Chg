package com.example.vision

import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.util.concurrent.Executor

/**
 * Adaptive low-light exposure controller using Camera2Interop + CameraX LowLightBoost (API 35+).
 * Dynamically adjusts exposure compensation EV when scene luminance drops and enables hardware
 * Low Light Boost when supported, while avoiding frame-rate stalls in bright scenes.
 */
class LowLightController {
  private val stateLock = Any()
  private val mainHandler = Handler(Looper.getMainLooper())
  private var lastAdjustMs = 0L
  private var observedBoostState: LiveData<Int>? = null
  private var boostObserver: Observer<Int>? = null

  @Volatile var currentEvIndex: Int = 0
    private set
  @Volatile var isLowLightBoostActive: Boolean = false
    private set

  @OptIn(ExperimentalCamera2Interop::class)
  fun configureImageAnalysisExtender(builder: ImageAnalysis.Builder, enabled: Boolean) {
    if (!enabled) return
    val extender = Camera2Interop.Extender(builder)
    extender.setCaptureRequestOption(
      CaptureRequest.CONTROL_AE_MODE,
      CaptureRequest.CONTROL_AE_MODE_ON,
    )
    extender.setCaptureRequestOption(
      CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
      Range(12, 30),
    )
  }

  fun attachCamera(
    camera: Camera,
    lifecycleOwner: LifecycleOwner,
    executor: Executor,
    enabled: Boolean,
  ) {
    detachObserver()
    synchronized(stateLock) {
      lastAdjustMs = 0L
      currentEvIndex = 0
      isLowLightBoostActive = false
    }
    if (!enabled) return

    if (camera.cameraInfo.isLowLightBoostSupported) {
      runCatching {
        camera.cameraControl.enableLowLightBoostAsync(true)
        val liveData = camera.cameraInfo.lowLightBoostState
        val observer = Observer<Int> { state ->
          isLowLightBoostActive = (state == androidx.camera.core.LowLightBoostState.ACTIVE)
        }
        observedBoostState = liveData
        boostObserver = observer
        liveData.observe(lifecycleOwner, observer)
      }
    }
  }

  fun updateLuminance(camera: Camera?, meanLuma: Float, enabled: Boolean) {
    if (camera == null) return
    if (!enabled) {
      val needsReset =
        synchronized(stateLock) {
          val dirty = currentEvIndex != 0 || isLowLightBoostActive
          if (dirty) {
            currentEvIndex = 0
            isLowLightBoostActive = false
            lastAdjustMs = 0L
          }
          dirty
        }
      if (needsReset) {
        if (camera.cameraInfo.exposureState.isExposureCompensationSupported) {
          runCatching { camera.cameraControl.setExposureCompensationIndex(0) }
        }
        if (camera.cameraInfo.isLowLightBoostSupported) {
          runCatching { camera.cameraControl.enableLowLightBoostAsync(false) }
        }
      }
      return
    }

    val expState = camera.cameraInfo.exposureState
    if (!expState.isExposureCompensationSupported) return
    val range = expState.exposureCompensationRange
    val maxEv = range.upper.coerceAtMost(6)
    val now = SystemClock.elapsedRealtime()

    val evToApply: Int? =
      synchronized(stateLock) {
        if (now - lastAdjustMs < 900L) return@synchronized null
        val desiredEv =
          when {
            meanLuma < 0.17f -> maxEv
            meanLuma < 0.27f -> (maxEv / 2).coerceAtLeast(1)
            meanLuma > 0.44f -> 0
            else -> currentEvIndex
          }
        if (desiredEv != currentEvIndex && desiredEv in range) {
          lastAdjustMs = now
          currentEvIndex = desiredEv
          desiredEv
        } else {
          null
        }
      }

    if (evToApply != null) {
      runCatching { camera.cameraControl.setExposureCompensationIndex(evToApply) }
    }
  }

  fun reset() {
    detachObserver()
    synchronized(stateLock) {
      lastAdjustMs = 0L
      currentEvIndex = 0
      isLowLightBoostActive = false
    }
  }

  private fun detachObserver() {
    val liveData = observedBoostState ?: return
    val observer = boostObserver ?: return
    observedBoostState = null
    boostObserver = null
    if (Looper.myLooper() == Looper.getMainLooper()) {
      runCatching { liveData.removeObserver(observer) }
    } else {
      mainHandler.post { runCatching { liveData.removeObserver(observer) } }
    }
  }
}
