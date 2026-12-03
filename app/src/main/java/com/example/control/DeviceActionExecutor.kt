package com.example.control

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.KeyEvent
import com.example.model.AppProfile
import com.example.model.DetectionSource
import com.example.model.DeviceAction
import com.example.model.GestureEvent
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.model.PointerMode
import com.example.service.GestureControlAccessibilityService
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

object DeviceActionExecutor {
  private val eventIdCounter = AtomicLong(1L)

  private val _events = MutableSharedFlow<GestureEvent>(extraBufferCapacity = 32)
  val events: SharedFlow<GestureEvent> = _events.asSharedFlow()

  private val _inAppBrightness = MutableStateFlow<Float?>(null)
  val inAppBrightness: StateFlow<Float?> = _inAppBrightness.asStateFlow()

  private val _analogVolumeLive = MutableStateFlow<Int?>(null)
  val analogVolumeLive: StateFlow<Int?> = _analogVolumeLive.asStateFlow()

  private val stateLock = Any()
  private var lastAppliedVolumeStep = -1
  private var lastAppliedBrightnessByte = -1

  fun setDragCancelledHandler(handler: (() -> Unit)?) {
    GestureControlAccessibilityService.onDragCancelledListener = handler
  }

  fun clearInAppBrightness() {
    synchronized(stateLock) {
      lastAppliedBrightnessByte = -1
      lastAppliedVolumeStep = -1
    }
    _inAppBrightness.value = null
  }

  fun execute(
    context: Context,
    gesture: GestureType?,
    gestureLabel: String = gesture?.displayName ?: "Gesto",
    action: DeviceAction,
    source: DetectionSource,
    confidence: Float,
    hapticEnabled: Boolean,
    activeProfile: AppProfile = AppProfile.GENERAL,
  ): GestureEvent {
    if (hapticEnabled) {
      triggerHaptic(context)
    }

    val (executedGlobally, statusMsg) =
      when (action) {
        DeviceAction.NONE -> false to "Sin acción asignada"
        DeviceAction.MEDIA_PLAY_PAUSE -> {
          dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
          true to "Multimedia: Play / Pausa"
        }
        DeviceAction.MEDIA_NEXT -> {
          dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
          true to "Multimedia: Siguiente pista"
        }
        DeviceAction.MEDIA_PREVIOUS -> {
          dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
          true to "Multimedia: Pista anterior"
        }
        DeviceAction.VOLUME_UP -> {
          adjustVolume(context, AudioManager.ADJUST_RAISE)
          true to "Volumen +1"
        }
        DeviceAction.VOLUME_DOWN -> {
          adjustVolume(context, AudioManager.ADJUST_LOWER)
          true to "Volumen -1"
        }
        DeviceAction.VOLUME_MUTE -> {
          adjustVolume(context, AudioManager.ADJUST_TOGGLE_MUTE)
          true to "Audio silenciado / restaurado"
        }
        DeviceAction.TOGGLE_DETECTOR_PAUSE -> {
          true to "Estado de pausa alternado"
        }
        else -> {
          val service = GestureControlAccessibilityService.instance
          if (service != null) {
            val ok = service.executeAction(action)
            if (ok) {
              true to "Ejecutado globalmente: ${action.displayName}"
            } else {
              false to "No soportado por la versión del sistema"
            }
          } else {
            false to "Modo prueba en app (activa Accesibilidad para control global)"
          }
        }
      }

    val event =
      GestureEvent(
        id = eventIdCounter.getAndIncrement(),
        gestureLabel = gestureLabel,
        gestureType = gesture,
        action = action,
        source = source,
        confidence = confidence,
        timestampMs = System.currentTimeMillis(),
        executedGlobally = executedGlobally,
        statusMessage = statusMsg,
        activeProfile = activeProfile,
      )
    _events.tryEmit(event)
    return event
  }

  fun executePointerTap(
    context: Context,
    normalizedX: Float,
    normalizedY: Float,
    pointerMode: PointerMode,
    hapticEnabled: Boolean,
    activeProfile: AppProfile,
  ) {
    if (hapticEnabled) triggerHaptic(context)
    val service = GestureControlAccessibilityService.instance
    val ok = service?.dispatchTapAt(normalizedX, normalizedY) == true
    val xPct = (normalizedX * 100).roundToInt()
    val yPct = (normalizedY * 100).roundToInt()
    _events.tryEmit(
      GestureEvent(
        id = eventIdCounter.getAndIncrement(),
        gestureLabel = "${pointerMode.shortLabel} ($xPct%, $yPct%)",
        gestureType = null,
        action = DeviceAction.TOUCH_CENTER_TAP,
        source =
          if (pointerMode == PointerMode.HEAD_POINTER) DetectionSource.FACE_HEAD
          else DetectionSource.POSE_HAND,
        confidence = 0.94f,
        timestampMs = System.currentTimeMillis(),
        executedGlobally = ok,
        statusMessage =
          if (ok) "Toque aéreo en ($xPct%, $yPct%)"
          else "Cursor en ($xPct%, $yPct%) • Activa Accesibilidad para tap global",
        activeProfile = activeProfile,
      )
    )
  }

  fun updateSystemPointerOverlay(
    pos: NormalizedPoint?,
    pointerMode: PointerMode,
    isPinching: Boolean,
    isDragging: Boolean,
  ) {
    GestureControlAccessibilityService.instance?.updateFloatingPointer(
      normalizedX = pos?.x,
      normalizedY = pos?.y,
      pointerMode = pointerMode,
      isPinching = isPinching,
      isDragging = isDragging,
    )
  }

  fun startPointerDrag(
    context: Context,
    pos: NormalizedPoint,
    pointerMode: PointerMode,
    hapticEnabled: Boolean,
    activeProfile: AppProfile,
  ) {
    if (hapticEnabled) triggerHaptic(context)
    val service = GestureControlAccessibilityService.instance
    service?.startPointerDrag(pos.x, pos.y)
    val xPct = (pos.x * 100).roundToInt()
    val yPct = (pos.y * 100).roundToInt()
    _events.tryEmit(
      GestureEvent(
        id = eventIdCounter.getAndIncrement(),
        gestureLabel = "${pointerMode.shortLabel} Arrastre ($xPct%, $yPct%)",
        gestureType = null,
        action = DeviceAction.TOUCH_SCROLL_DOWN,
        source = DetectionSource.MEDIAPIPE_21,
        confidence = 0.94f,
        timestampMs = System.currentTimeMillis(),
        executedGlobally = service != null,
        statusMessage = "Arrastre aéreo iniciado",
        activeProfile = activeProfile,
        countsTowardSandboxNav = false,
      )
    )
  }

  fun movePointerDrag(pos: NormalizedPoint) {
    GestureControlAccessibilityService.instance?.movePointerDrag(pos.x, pos.y)
  }

  fun endPointerDrag(pos: NormalizedPoint) {
    GestureControlAccessibilityService.instance?.endPointerDrag(pos.x, pos.y)
  }

  fun applyContinuousVolume(context: Context, level01: Float) {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val targetStep = (level01.coerceIn(0f, 1f) * maxVol).roundToInt().coerceIn(0, maxVol)
    val shouldApply =
      synchronized(stateLock) {
        if (targetStep != lastAppliedVolumeStep) {
          lastAppliedVolumeStep = targetStep
          true
        } else {
          false
        }
      }
    if (shouldApply) {
      runCatching {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, AudioManager.FLAG_SHOW_UI)
      }.onSuccess {
        _analogVolumeLive.value = ((targetStep * 100f) / maxVol).roundToInt()
      }
    }
  }

  fun applyContinuousBrightness(context: Context, level01: Float) {
    val clamped = level01.coerceIn(0.05f, 1f)
    _inAppBrightness.value = clamped
    if (Settings.System.canWrite(context)) {
      val byteVal = (clamped * 255f).roundToInt().coerceIn(12, 255)
      val shouldApply =
        synchronized(stateLock) {
          if (kotlin.math.abs(byteVal - lastAppliedBrightnessByte) >= 4) {
            lastAppliedBrightnessByte = byteVal
            true
          } else {
            false
          }
        }
      if (shouldApply) {
        runCatching {
          Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
          )
          Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS,
            byteVal,
          )
        }
      }
    }
  }

  private fun dispatchMediaKey(context: Context, keyCode: Int) {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    val eventTime = SystemClock.uptimeMillis()
    val downEvent = KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0)
    val upEvent = KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0)
    runCatching {
      audioManager.dispatchMediaKeyEvent(downEvent)
      audioManager.dispatchMediaKeyEvent(upEvent)
    }
  }

  private fun adjustVolume(context: Context, direction: Int) {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    runCatching {
      audioManager.adjustStreamVolume(
        AudioManager.STREAM_MUSIC,
        direction,
        AudioManager.FLAG_SHOW_UI,
      )
    }
  }

  private fun triggerHaptic(context: Context) {
    val vibrator: Vibrator? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
      } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
      }
    if (vibrator?.hasVibrator() == true) {
      runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          vibrator.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
          @Suppress("DEPRECATION")
          vibrator.vibrate(45L)
        }
      }
    }
  }
}
