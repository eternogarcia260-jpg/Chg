package com.example.service

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

class GestureTileService : TileService() {

  override fun onStartListening() {
    super.onStartListening()
    syncTileState()
  }

  override fun onClick() {
    super.onClick()
    val hasCam =
      ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED

    if (!hasCam) {
      launchMainActivity(action = null)
      return
    }

    val isRunning = DetectorCoordinator.isBackgroundServiceRunning.value
    if (isRunning) {
      DetectorCoordinator.setUserStoppedDetector(true)
      GestureDetectorService.stop(this)
      syncTileState(overrideActive = false)
      return
    }

    unlockAndRun {
      // Android 14+ requires an Activity launch to grant while-in-use camera FGS eligibility
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        launchMainActivity(action = MainActivity.ACTION_START_FROM_TILE)
      } else {
        DetectorCoordinator.setUserStoppedDetector(false)
        if (GestureDetectorService.start(this)) {
          syncTileState(overrideActive = true)
        } else {
          launchMainActivity(action = MainActivity.ACTION_START_FROM_TILE)
        }
      }
    }
  }

  private fun launchMainActivity(action: String?) {
    val intent =
      Intent(this, MainActivity::class.java).apply {
        this.action = action
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      val pendingIntent =
        PendingIntent.getActivity(
          this,
          if (action == null) 0 else 1,
          intent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      startActivityAndCollapse(pendingIntent)
    } else {
      @Suppress("DEPRECATION")
      startActivityAndCollapse(intent)
    }
  }

  private fun syncTileState(overrideActive: Boolean? = null) {
    val tile = qsTile ?: return
    val active = overrideActive ?: DetectorCoordinator.isBackgroundServiceRunning.value
    tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
    tile.label = getString(R.string.qs_tile_label)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      tile.subtitle =
        if (active) getString(R.string.qs_tile_active) else getString(R.string.qs_tile_inactive)
    }
    tile.updateTile()
  }
}
