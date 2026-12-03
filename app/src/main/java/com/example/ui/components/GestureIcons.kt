package com.example.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.BackHand
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Filter2
import androidx.compose.material.icons.rounded.Filter3
import androidx.compose.material.icons.rounded.FrontHand
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Pinch
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwipeDown
import androidx.compose.material.icons.rounded.SwipeLeft
import androidx.compose.material.icons.rounded.SwipeRight
import androidx.compose.material.icons.rounded.SwipeUp
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material.icons.rounded.ZoomInMap
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.model.DeviceAction
import com.example.model.GestureType

fun GestureType.icon(): ImageVector =
  when (this) {
    GestureType.SWIPE_LEFT -> Icons.Rounded.SwipeLeft
    GestureType.SWIPE_RIGHT -> Icons.Rounded.SwipeRight
    GestureType.SWIPE_UP -> Icons.Rounded.SwipeUp
    GestureType.SWIPE_DOWN -> Icons.Rounded.SwipeDown
    GestureType.PALM_HOLD -> Icons.Rounded.PanTool
    GestureType.PINCH_TAP -> Icons.Rounded.Pinch
    GestureType.FIST_GRAB -> Icons.Rounded.BackHand
    GestureType.PEACE_V -> Icons.Rounded.Filter2
    GestureType.THREE_FINGERS -> Icons.Rounded.Filter3
    GestureType.OK_SIGN -> Icons.Rounded.CheckCircleOutline
    GestureType.THUMBS_UP -> Icons.Rounded.ThumbUp
    GestureType.THUMBS_DOWN -> Icons.Rounded.ThumbDown
    GestureType.AIR_PUSH -> Icons.Rounded.ZoomOutMap
    GestureType.WAVE_SHAKE -> Icons.Rounded.WavingHand
    GestureType.BIMANUAL_SPREAD -> Icons.Rounded.ZoomOutMap
    GestureType.BIMANUAL_PINCH -> Icons.Rounded.ZoomInMap
    GestureType.PROXIMITY_COVER -> Icons.Rounded.FrontHand
    GestureType.HEAD_TURN_LEFT -> Icons.AutoMirrored.Rounded.KeyboardArrowLeft
    GestureType.HEAD_TURN_RIGHT -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
    GestureType.BLINK_WINK -> Icons.Rounded.Visibility
  }

fun DeviceAction.icon(): ImageVector =
  when (this) {
    DeviceAction.NONE -> Icons.Rounded.Block
    DeviceAction.MEDIA_PLAY_PAUSE -> Icons.Rounded.PlayArrow
    DeviceAction.MEDIA_NEXT -> Icons.Rounded.SkipNext
    DeviceAction.MEDIA_PREVIOUS -> Icons.Rounded.SkipPrevious
    DeviceAction.VOLUME_UP -> Icons.AutoMirrored.Rounded.VolumeUp
    DeviceAction.VOLUME_DOWN -> Icons.AutoMirrored.Rounded.VolumeDown
    DeviceAction.VOLUME_MUTE -> Icons.AutoMirrored.Rounded.VolumeOff
    DeviceAction.GLOBAL_BACK -> Icons.AutoMirrored.Rounded.ArrowBack
    DeviceAction.GLOBAL_HOME -> Icons.Rounded.Home
    DeviceAction.GLOBAL_RECENTS -> Icons.Rounded.Apps
    DeviceAction.GLOBAL_NOTIFICATIONS -> Icons.Rounded.Notifications
    DeviceAction.GLOBAL_QUICK_SETTINGS -> Icons.Rounded.Tune
    DeviceAction.GLOBAL_LOCK_SCREEN -> Icons.Rounded.Lock
    DeviceAction.GLOBAL_SCREENSHOT -> Icons.Rounded.Screenshot
    DeviceAction.TOUCH_SCROLL_DOWN -> Icons.Rounded.ArrowDownward
    DeviceAction.TOUCH_SCROLL_UP -> Icons.Rounded.ArrowUpward
    DeviceAction.TOUCH_SWIPE_LEFT -> Icons.AutoMirrored.Rounded.ArrowBack
    DeviceAction.TOUCH_SWIPE_RIGHT -> Icons.AutoMirrored.Rounded.ArrowForward
    DeviceAction.TOUCH_CENTER_TAP -> Icons.Rounded.TouchApp
    DeviceAction.TOGGLE_DETECTOR_PAUSE -> Icons.Rounded.PauseCircleOutline
  }

fun engineBadgeIcon(): ImageVector = Icons.Rounded.Sensors
