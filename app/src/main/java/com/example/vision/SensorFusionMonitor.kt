package com.example.vision

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import kotlin.math.sqrt

/**
 * Monitors device IMU (gyroscope for ego-motion compensation), hardware infrared proximity,
 * and thermal status so the vision analyzer avoids false positives when moving the phone
 * and throttles gracefully under thermal stress.
 */
class SensorFusionMonitor(context: Context) : SensorEventListener {
  private val appContext = context.applicationContext
  private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

  private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
  private val proximitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
  private val maxProximityRange: Float = proximitySensor?.maximumRange ?: 5f

  @Volatile var gyroAngularSpeedRadSec: Float = 0f
    private set

  @Volatile var isNearProximityHardware: Boolean = false
    private set

  @Volatile var isThermalThrottled: Boolean = false
    private set

  @Volatile private var started = false
  private var thermalListener: Any? = null

  fun start() {
    if (started) return
    started = true
    gyroSensor?.let {
      runCatching { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }
    proximitySensor?.let {
      runCatching { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    val pm = powerManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
      runCatching {
        updateThermalStatus(pm.currentThermalStatus)
        val listener =
          PowerManager.OnThermalStatusChangedListener { status -> updateThermalStatus(status) }
        thermalListener = listener
        pm.addThermalStatusListener(listener)
      }
    }
  }

  fun stop() {
    if (!started) return
    started = false
    runCatching { sensorManager?.unregisterListener(this) }
    val pm = powerManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
      (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let {
        runCatching { pm.removeThermalStatusListener(it) }
      }
    }
    thermalListener = null
    gyroAngularSpeedRadSec = 0f
    isNearProximityHardware = false
    isThermalThrottled = false
  }

  fun isScreenInteractive(): Boolean {
    return powerManager?.isInteractive ?: true
  }

  private fun updateThermalStatus(status: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      isThermalThrottled = status >= PowerManager.THERMAL_STATUS_MODERATE
    }
  }

  override fun onSensorChanged(event: SensorEvent?) {
    if (event == null) return
    when (event.sensor.type) {
      Sensor.TYPE_GYROSCOPE -> {
        val wx = event.values[0]
        val wy = event.values[1]
        val wz = event.values[2]
        val mag = sqrt(wx * wx + wy * wy + wz * wz)
        // Smooth exponential average to catch phone rotation bursts
        gyroAngularSpeedRadSec = gyroAngularSpeedRadSec * 0.55f + mag * 0.45f
      }
      Sensor.TYPE_PROXIMITY -> {
        val dist = event.values[0]
        isNearProximityHardware = dist < maxProximityRange && dist < 3.5f
      }
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
