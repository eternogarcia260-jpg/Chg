package com.example.ui.components

import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.model.AnalogControlMode
import com.example.model.AppProfile
import com.example.model.DetectorTelemetry
import com.example.model.GestureType
import com.example.model.PipelineStage
import com.example.model.PointerMode
import com.example.service.DetectorCoordinator
import com.example.ui.theme.LocalGestoColors
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun CameraHudView(
  isDetectorActive: Boolean,
  hasCameraPermission: Boolean,
  isBackgroundRunning: Boolean,
  wakeGuardEnabled: Boolean,
  activeProfile: AppProfile,
  analogMode: AnalogControlMode,
  pointerMode: PointerMode,
  telemetry: DetectorTelemetry,
  cameraError: String?,
  modifier: Modifier = Modifier,
) {
  val gestoColors = LocalGestoColors.current
  val primaryColor = MaterialTheme.colorScheme.primary
  val secondaryColor = gestoColors.signalGreen
  val amberColor = gestoColors.amberPulse

  var showGestureBanner by remember { mutableStateOf(false) }
  var bannerLabel by remember { mutableStateOf<String?>(null) }
  var bannerGesture by remember { mutableStateOf<GestureType?>(null) }

  LaunchedEffect(telemetry.lastDetectionTimestamp) {
    val detected = telemetry.lastDetectedGesture
    val customName = telemetry.lastCustomGestureName
    if ((detected != null || customName != null) && telemetry.lastDetectionTimestamp > 0L) {
      bannerGesture = detected
      bannerLabel = customName ?: detected?.displayName
      showGestureBanner = true
      delay(1300L)
      showGestureBanner = false
    }
  }

  val animatedHold by
    animateFloatAsState(
      targetValue = telemetry.holdProgress,
      animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
      label = "holdProgress",
    )

  val animatedEnergy by
    animateFloatAsState(
      targetValue = telemetry.opticalEnergy,
      animationSpec = spring(stiffness = Spring.StiffnessMedium),
      label = "opticalEnergy",
    )

  val animatedAnalog by
    animateFloatAsState(
      targetValue = telemetry.analogLevel,
      animationSpec = spring(stiffness = Spring.StiffnessMedium),
      label = "analogLevel",
    )

  val statusDotColor =
    when {
      !isDetectorActive -> Color(0xFF6B7785)
      telemetry.isUserSoftPaused -> amberColor
      telemetry.pipelineStage == PipelineStage.STANDBY_WATCHDOG -> amberColor
      telemetry.pipelineStage == PipelineStage.REFRACTORY -> primaryColor
      else -> secondaryColor
    }

  Box(
    modifier =
      modifier
        .clip(RoundedCornerShape(24.dp))
        .background(Color(0xFF060A0F))
        .border(
          width = 1.5.dp,
          brush =
            Brush.linearGradient(
              colors =
                if (isDetectorActive) {
                  listOf(primaryColor.copy(alpha = 0.7f), secondaryColor.copy(alpha = 0.45f))
                } else {
                  listOf(gestoColors.hudBorder, gestoColors.hudBorder.copy(alpha = 0.5f))
                }
            ),
          shape = RoundedCornerShape(24.dp),
        )
  ) {
    if (hasCameraPermission && isDetectorActive && cameraError == null) {
      val lifecycleOwner = LocalLifecycleOwner.current
      var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

      AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
          PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            previewViewRef = this
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
              DetectorCoordinator.attachPreviewSurface(surfaceProvider)
            }
          }
        },
        update = { previewView ->
          previewViewRef = previewView
          if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            DetectorCoordinator.attachPreviewSurface(previewView.surfaceProvider)
          }
        },
      )

      DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
          when (event) {
            Lifecycle.Event.ON_START -> {
              previewViewRef?.let { view ->
                DetectorCoordinator.attachPreviewSurface(view.surfaceProvider)
              }
            }
            Lifecycle.Event.ON_STOP -> {
              DetectorCoordinator.attachPreviewSurface(null)
            }
            else -> Unit
          }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
          lifecycleOwner.lifecycle.removeObserver(observer)
          DetectorCoordinator.attachPreviewSurface(null)
        }
      }

      Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        // Corner optical reticle brackets
        val bracketLen = 28.dp.toPx()
        val inset = 14.dp.toPx()
        val bracketColor = primaryColor.copy(alpha = 0.75f)
        val strokeW = 2.5.dp.toPx()
        drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), strokeW)
        drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + bracketLen), strokeW)
        drawLine(bracketColor, Offset(w - inset, inset), Offset(w - inset - bracketLen, inset), strokeW)
        drawLine(bracketColor, Offset(w - inset, inset), Offset(w - inset, inset + bracketLen), strokeW)
        drawLine(bracketColor, Offset(inset, h - inset), Offset(inset + bracketLen, h - inset), strokeW)
        drawLine(bracketColor, Offset(inset, h - inset), Offset(inset, h - inset - bracketLen), strokeW)
        drawLine(
          bracketColor,
          Offset(w - inset, h - inset),
          Offset(w - inset - bracketLen, h - inset),
          strokeW,
        )
        drawLine(
          bracketColor,
          Offset(w - inset, h - inset),
          Offset(w - inset, h - inset - bracketLen),
          strokeW,
        )

        // Predictive Kalman Filter ROI bounding box
        telemetry.predictedRoi?.let { roi ->
          val rx = roi.left * w
          val ry = roi.top * h
          val rw = roi.width * w
          val rh = roi.height * h
          drawRoundRect(
            color = primaryColor.copy(alpha = 0.68f),
            topLeft = Offset(rx, ry),
            size = Size(rw, rh),
            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
            style =
              Stroke(
                width = 1.8.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
              ),
          )
        }

        // YUV+Chroma foreground centroid marker (visible when neural skeleton isn't drawn)
        if (telemetry.handPoints.isEmpty()) {
          telemetry.yuvForegroundCentroid?.let { yc ->
            val pos = Offset(yc.x * w, yc.y * h)
            drawCircle(
              color = amberColor.copy(alpha = 0.25f),
              radius = 18.dp.toPx(),
              center = pos,
            )
            drawCircle(
              color = amberColor.copy(alpha = 0.9f),
              radius = 5.dp.toPx(),
              center = pos,
            )
          }
        }

        // Secondary Hand Skeleton (Bimanual tracking)
        val pts2 = telemetry.secondaryHandPoints
        if (pts2.size == 21) {
          for ((a, b) in telemetry.handConnections) {
            if (a in pts2.indices && b in pts2.indices) {
              drawLine(
                color = amberColor.copy(alpha = 0.78f),
                start = Offset(pts2[a].x * w, pts2[a].y * h),
                end = Offset(pts2[b].x * w, pts2[b].y * h),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
              )
            }
          }
          pts2.forEach { pt ->
            drawCircle(
              color = amberColor.copy(alpha = 0.9f),
              radius = 3.2.dp.toPx(),
              center = Offset(pt.x * w, pt.y * h),
            )
          }
        }

        // Primary Hand Skeleton Overlay (21-point 3D MediaPipe or ML Kit Pose fallback)
        val pts = telemetry.handPoints
        val is21 = telemetry.handPoints3dCount == 21
        for ((a, b) in telemetry.handConnections) {
          if (a in pts.indices && b in pts.indices) {
            val pa = Offset(pts[a].x * w, pts[a].y * h)
            val pb = Offset(pts[b].x * w, pts[b].y * h)
            drawLine(
              color = (if (is21) secondaryColor else primaryColor).copy(alpha = 0.86f),
              start = pa,
              end = pb,
              strokeWidth = (if (is21) 2.5f else 3f).dp.toPx(),
              cap = StrokeCap.Round,
            )
          }
        }
        pts.forEachIndexed { idx, pt ->
          val pos = Offset(pt.x * w, pt.y * h)
          val isTip = is21 && (idx == 4 || idx == 8 || idx == 12 || idx == 16 || idx == 20)
          val jointColor =
            when {
              is21 && idx == 0 -> amberColor
              isTip -> primaryColor
              else -> secondaryColor
            }
          drawCircle(
            color = Color.White,
            radius = (if (isTip) 5f else 3.8f).dp.toPx(),
            center = pos,
          )
          drawCircle(
            color = jointColor,
            radius = (if (isTip) 3.6f else 2.6f).dp.toPx(),
            center = pos,
          )
        }

        // Live DTW Hand Trail
        val trail = telemetry.activeTrail
        if (trail.size >= 2) {
          val path = Path()
          path.moveTo(trail.first().x * w, trail.first().y * h)
          for (i in 1 until trail.size) {
            path.lineTo(trail[i].x * w, trail[i].y * h)
          }
          drawPath(
            path = path,
            color = primaryColor.copy(alpha = 0.85f),
            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
          )
        }

        // Face tracking reticle
        telemetry.faceCenter?.let { fc ->
          val center = Offset(fc.x * w, fc.y * h)
          val radius = 30.dp.toPx()
          drawCircle(
            color = amberColor.copy(alpha = 0.65f),
            radius = radius,
            center = center,
            style = Stroke(width = 2.dp.toPx()),
          )
          val yawShift = (telemetry.faceYaw / 35f).coerceIn(-1f, 1f) * radius
          drawCircle(
            color = amberColor,
            radius = 4.dp.toPx(),
            center = Offset(center.x + yawShift, center.y),
          )
        }

        // Air Pointer / Head-Pointer / XR Fusion Crosshair
        if (pointerMode != PointerMode.OFF) {
          telemetry.pointerPosition?.let { cursor ->
            val cx = cursor.x * w
            val cy = cursor.y * h
            val ringRadius = (if (telemetry.isPointerDragging) 19.dp else 15.dp).toPx()
            val cursorColor =
              when {
                telemetry.isPointerDragging -> secondaryColor
                pointerMode == PointerMode.HEAD_POINTER -> amberColor
                pointerMode == PointerMode.HEAD_HAND_FUSION -> primaryColor
                else -> secondaryColor
              }
            drawCircle(
              color = cursorColor.copy(alpha = if (telemetry.isPointerDragging) 0.42f else 0.30f),
              radius = ringRadius,
              center = Offset(cx, cy),
            )
            drawCircle(
              color = cursorColor,
              radius = ringRadius,
              center = Offset(cx, cy),
              style = Stroke(width = (if (telemetry.isPointerDragging) 3.dp else 2.2.dp).toPx()),
            )
            drawCircle(
              color = Color.White,
              radius = 3.5.dp.toPx(),
              center = Offset(cx, cy),
            )
          }
        }

        // Continuous Analog Vertical Bar (right side)
        if (analogMode != AnalogControlMode.OFF) {
          val barWidth = 10.dp.toPx()
          val barHeight = h * 0.56f
          val barLeft = w - 24.dp.toPx()
          val barTop = (h - barHeight) * 0.5f
          drawRoundRect(
            color = Color(0x99101822),
            topLeft = Offset(barLeft, barTop),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(50f, 50f),
          )
          val fillH = barHeight * animatedAnalog
          drawRoundRect(
            color = if (telemetry.isAnalogEngaged) secondaryColor else primaryColor.copy(alpha = 0.6f),
            topLeft = Offset(barLeft, barTop + (barHeight - fillH)),
            size = Size(barWidth, fillH),
            cornerRadius = CornerRadius(50f, 50f),
          )
        }

        // Optical motion vector from center
        if (animatedEnergy > 0.14f && !telemetry.egoMotionSuppressed) {
          val center = Offset(w * 0.5f, h * 0.5f)
          val vecEnd =
            Offset(
              center.x + telemetry.opticalMotionDx * w * 0.6f,
              center.y + telemetry.opticalMotionDy * h * 0.6f,
            )
          drawLine(
            color = secondaryColor.copy(alpha = 0.75f),
            start = center,
            end = vecEnd,
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round,
          )
        }

        // Palm hold progress ring in center
        if (animatedHold > 0.05f) {
          val arcSize = 86.dp.toPx()
          val topLeft = Offset((w - arcSize) / 2f, (h - arcSize) / 2f)
          drawArc(
            color = secondaryColor,
            startAngle = -90f,
            sweepAngle = 360f * animatedHold,
            useCenter = false,
            topLeft = topLeft,
            size = Size(arcSize, arcSize),
            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
          )
        }

        if (telemetry.proximityRatio > 0.05f) {
          drawRect(
            color = primaryColor.copy(alpha = 0.25f * telemetry.proximityRatio),
            size = size,
          )
        }
      }
    } else {
      Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Box(
          modifier =
            Modifier.size(64.dp)
              .clip(CircleShape)
              .background(MaterialTheme.colorScheme.surfaceVariant),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector =
              if (hasCameraPermission) Icons.Rounded.Cameraswitch else Icons.Rounded.VideocamOff,
            contentDescription = null,
            tint = primaryColor,
            modifier = Modifier.size(32.dp),
          )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
          text =
            when {
              cameraError != null -> cameraError
              !hasCameraPermission -> "Cámara frontal requerida"
              else -> "Detector en espera"
            },
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text =
            if (!hasCameraPermission) {
              "Concede acceso a la cámara frontal para rastrear manos y gestos en tiempo real."
            } else {
              "Pulsa «Iniciar Detector» para activar la cámara interna como sensor de gestos."
            },
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
      }
    }

    // Top Telemetry Overlay Bar
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp).align(Alignment.TopCenter),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
        color = Color(0xCC0B1118),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusDotColor))
          Spacer(modifier = Modifier.width(6.dp))
          val stageTag =
            when {
              !isDetectorActive -> "EN PAUSA"
              telemetry.isUserSoftPaused -> "PAUSA RÁPIDA"
              telemetry.pipelineStage == PipelineStage.STANDBY_WATCHDOG ->
                "VIGÍA • ${telemetry.fps} FPS"
              telemetry.pipelineStage == PipelineStage.REFRACTORY ->
                "ANTIRREBOTE • ${telemetry.fps} FPS"
              isBackgroundRunning -> "2º PLANO • ${telemetry.fps} FPS"
              else -> "ACTIVO • ${telemetry.fps} FPS"
            }
          Text(text = stageTag, style = MaterialTheme.typography.labelSmall, color = Color.White)
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (isDetectorActive && (telemetry.exposureEv > 0 || telemetry.isLowLightBoostActive)) {
          Surface(
            color = Color(0xCC0B1118),
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, amberColor.copy(alpha = 0.5f)),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.Brightness6,
                contentDescription = null,
                tint = amberColor,
                modifier = Modifier.size(12.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text =
                  if (telemetry.isLowLightBoostActive) "LLB"
                  else "+${telemetry.exposureEv} EV",
                style = MaterialTheme.typography.labelSmall,
                color = amberColor,
              )
            }
          }
        }

        if (isDetectorActive) {
          Surface(
            color = Color(0xCC0B1118),
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.Sensors,
                contentDescription = null,
                tint = if (telemetry.egoMotionSuppressed || telemetry.isUserSoftPaused) amberColor else primaryColor,
                modifier = Modifier.size(14.dp),
              )
              Spacer(modifier = Modifier.width(5.dp))
              val sidePrefix =
                telemetry.primaryHandSide?.let { "21P ${it.uppercase()}" } ?: "21P"
              val pinchCmStr =
                telemetry.pinchDistanceCm?.takeIf { it < 4.5f }?.let {
                  " • ${String.format(java.util.Locale.US, "%.1fcm", it)}"
                } ?: ""
              Text(
                text =
                  when {
                    telemetry.isUserSoftPaused -> "SILENCIADO"
                    telemetry.egoMotionSuppressed -> "IMU ESTABILIZANDO"
                    telemetry.isPointerDragging -> "ARRASTRANDO$pinchCmStr"
                    telemetry.temporalSequenceLabel != null -> telemetry.temporalSequenceLabel
                    telemetry.handsDetectedCount >= 2 -> "2 MANOS • ${activeProfile.shortLabel.uppercase()}"
                    telemetry.activeStaticHandPose != null ->
                      if (telemetry.handPoints3dCount == 21) "$sidePrefix • ${telemetry.activeStaticHandPose}$pinchCmStr"
                      else telemetry.activeStaticHandPose
                    pointerMode != PointerMode.OFF -> pointerMode.shortLabel.uppercase()
                    analogMode != AnalogControlMode.OFF && telemetry.isAnalogEngaged ->
                      "${analogMode.shortLabel.uppercase()} ${(telemetry.analogLevel * 100).roundToInt()}%"
                    telemetry.handPoints.isNotEmpty() ->
                      if (telemetry.isMediaPipeActive) "$sidePrefix • ${activeProfile.shortLabel.uppercase()}"
                      else activeProfile.shortLabel.uppercase()
                    else -> "YUV ${((abs(telemetry.opticalEnergy) * 100).toInt())}%"
                  },
                style = MaterialTheme.typography.labelSmall,
                color = if (telemetry.egoMotionSuppressed || telemetry.isUserSoftPaused) amberColor else primaryColor,
              )
            }
          }
        }
      }
    }

    // Wake Gesture Lock / Active Countdown Pill (bottom-left)
    if (isDetectorActive && wakeGuardEnabled) {
      val secsLeft = ((telemetry.wakeWindowRemainingMs + 999L) / 1000L).toInt()
      Surface(
        color =
          if (telemetry.isWakeLocked) Color(0xCC1E2631) else secondaryColor.copy(alpha = 0.88f),
        shape = RoundedCornerShape(50),
        modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector =
              if (telemetry.isWakeLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
            contentDescription = null,
            tint = if (telemetry.isWakeLocked) amberColor else Color(0xFF002110),
            modifier = Modifier.size(14.dp),
          )
          Spacer(modifier = Modifier.width(5.dp))
          Text(
            text =
              if (telemetry.isWakeLocked) "Bloqueado (Palma Quieta)"
              else "Activo ${secsLeft}s",
            style = MaterialTheme.typography.labelSmall,
            color = if (telemetry.isWakeLocked) Color.White else Color(0xFF002110),
          )
        }
      }
    }

    // Center-Bottom Animated Trigger Banner
    AnimatedVisibility(
      visible = showGestureBanner && bannerLabel != null,
      enter = fadeIn() + scaleIn(initialScale = 0.85f),
      exit = fadeOut() + scaleOut(targetScale = 0.9f),
      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
    ) {
      bannerLabel?.let { label ->
        Surface(
          color = secondaryColor.copy(alpha = 0.92f),
          shape = RoundedCornerShape(50),
          shadowElevation = 6.dp,
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = bannerGesture?.icon() ?: Icons.Rounded.Gesture,
              contentDescription = null,
              tint = Color(0xFF002110),
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = label,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = Color(0xFF002110),
            )
          }
        }
      }
    }
  }
}
