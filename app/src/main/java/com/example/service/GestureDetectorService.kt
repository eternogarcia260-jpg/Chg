package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.example.MainActivity
import com.example.R

class GestureDetectorService : LifecycleService() {

  companion object {
    const val CHANNEL_ID = "gestocam_detector_channel"
    const val NOTIFICATION_ID = 1042
    const val ACTION_START = "com.example.action.START_DETECTOR"
    const val ACTION_STOP = "com.example.action.STOP_DETECTOR"

    fun start(context: Context): Boolean {
      val intent = Intent(context, GestureDetectorService::class.java).apply { action = ACTION_START }
      return try {
        ContextCompat.startForegroundService(context, intent)
        true
      } catch (_: Throwable) {
        false
      }
    }

    fun stop(context: Context) {
      val intent = Intent(context, GestureDetectorService::class.java)
      context.stopService(intent)
    }
  }

  private var screenStateReceiver: BroadcastReceiver? = null
  private var isCameraSuspendedForScreenOff = false

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
    DetectorCoordinator.ensureInitialized(this)
    registerScreenStateReceiver()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    if (intent?.action == ACTION_STOP) {
      isCameraSuspendedForScreenOff = false
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.setBackgroundServiceRunning(false)
      DetectorCoordinator.unbindCamera(this, this)
      requestTileSync()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }

    try {
      startForeground(NOTIFICATION_ID, buildNotification())
    } catch (_: Throwable) {
      DetectorCoordinator.setBackgroundServiceRunning(false)
      DetectorCoordinator.reportCameraError("No se pudo iniciar la cámara en segundo plano")
      requestTileSync()
      stopSelf()
      return START_NOT_STICKY
    }
    isCameraSuspendedForScreenOff = false
    DetectorCoordinator.setBackgroundServiceRunning(true)
    requestTileSync()
    val powerManager = getSystemService(PowerManager::class.java)
    if (powerManager?.isInteractive != false) {
      DetectorCoordinator.bindCamera(
        context = this,
        lifecycleOwner = this,
        includePreview = DetectorCoordinator.hasAttachedPreviewSurface(),
      )
    } else {
      isCameraSuspendedForScreenOff = true
      DetectorCoordinator.onScreenOffHardwareSleep(this, this)
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    unregisterScreenStateReceiver()
    isCameraSuspendedForScreenOff = false
    DetectorCoordinator.setBackgroundServiceRunning(false)
    DetectorCoordinator.unbindCamera(this, this)
    requestTileSync()
    super.onDestroy()
  }

  private fun requestTileSync() {
    runCatching {
      TileService.requestListeningState(this, ComponentName(this, GestureTileService::class.java))
    }
  }

  private fun registerScreenStateReceiver() {
    if (screenStateReceiver != null) return
    val receiver =
      object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
          when (intent?.action) {
            Intent.ACTION_SCREEN_OFF -> {
              if (DetectorCoordinator.isBackgroundServiceRunning.value) {
                isCameraSuspendedForScreenOff = true
                DetectorCoordinator.onScreenOffHardwareSleep(
                  this@GestureDetectorService,
                  this@GestureDetectorService,
                )
              }
            }
            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_USER_PRESENT -> {
              val powerManager = getSystemService(PowerManager::class.java)
              if (
                DetectorCoordinator.isBackgroundServiceRunning.value &&
                  isCameraSuspendedForScreenOff &&
                  powerManager?.isInteractive != false
              ) {
                isCameraSuspendedForScreenOff = false
                DetectorCoordinator.bindCamera(
                  context = this@GestureDetectorService,
                  lifecycleOwner = this@GestureDetectorService,
                  includePreview = DetectorCoordinator.hasAttachedPreviewSurface(),
                )
              }
            }
          }
        }
      }
    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_USER_PRESENT)
      }
    ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    screenStateReceiver = receiver
  }

  private fun unregisterScreenStateReceiver() {
    screenStateReceiver?.let { runCatching { unregisterReceiver(it) } }
    screenStateReceiver = null
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(NotificationManager::class.java) ?: return
      val channel =
        NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW,
          )
          .apply {
            description = getString(R.string.fgs_channel_desc)
            setShowBadge(false)
          }
      manager.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(): Notification {
    val openIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openPendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent =
      Intent(this, GestureDetectorService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        1,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_stat_gestocam)
      .setContentTitle(getString(R.string.fgs_notification_title))
      .setContentText(getString(R.string.fgs_notification_text))
      .setOngoing(true)
      .setContentIntent(openPendingIntent)
      .addAction(0, getString(R.string.fgs_action_stop), stopPendingIntent)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .build()
  }
}
