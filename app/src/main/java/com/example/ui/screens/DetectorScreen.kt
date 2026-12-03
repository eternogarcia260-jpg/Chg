package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.model.AnalogControlMode
import com.example.model.GestureType
import com.example.model.PointerMode
import com.example.ui.MainUiState
import com.example.ui.SandboxState
import com.example.ui.components.CameraHudView
import com.example.ui.components.icon
import com.example.ui.theme.LocalGestoColors
import com.example.vision.HandModelState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetectorScreen(
  uiState: MainUiState,
  isWideLayout: Boolean,
  suppressAutoStart: Boolean = false,
  onStartDetector: (androidx.lifecycle.LifecycleOwner) -> Unit,
  onStopDetector: (androidx.lifecycle.LifecycleOwner) -> Unit,
  onToggleSoftPause: () -> Unit,
  onToggleBackground: (Boolean) -> Unit,
  onRefreshAccessibility: () -> Unit,
  onSimulateGesture: (GestureType) -> Unit,
  onUpdateAnalogMode: (AnalogControlMode) -> Unit,
  onUpdatePointerMode: (PointerMode) -> Unit,
  onDownloadHandModel: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val activityLifecycleOwner = (context as? androidx.lifecycle.LifecycleOwner) ?: lifecycleOwner

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    )
  }

  var hasNotificationPermission by remember {
    mutableStateOf(
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED
      } else {
        true
      }
    )
  }

  var canWriteSystemSettings by remember {
    mutableStateOf(Settings.System.canWrite(context))
  }

  var showAccessibilityDialog by remember { mutableStateOf(false) }
  var pendingBackgroundAfterCameraPerm by remember { mutableStateOf(false) }

  val notificationLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasNotificationPermission = granted
      if (hasCameraPermission) {
        onToggleBackground(true)
      }
    }

  val cameraLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasCameraPermission = granted
      val wantsBg = pendingBackgroundAfterCameraPerm
      pendingBackgroundAfterCameraPerm = false
      if (granted) {
        if (wantsBg) {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
          } else {
            onToggleBackground(true)
          }
        } else {
          onStartDetector(activityLifecycleOwner)
        }
      }
    }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        onRefreshAccessibility()
        canWriteSystemSettings = Settings.System.canWrite(context)
        val camGranted =
          ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasCameraPermission = camGranted
        hasNotificationPermission =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
              PackageManager.PERMISSION_GRANTED
          } else {
            true
          }
        if (!camGranted && uiState.isDetectorActive && !uiState.isBackgroundRunning) {
          onStopDetector(activityLifecycleOwner)
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(
    hasCameraPermission,
    suppressAutoStart,
    uiState.isDetectorActive,
    uiState.isBackgroundRunning,
    uiState.userStoppedDetector,
  ) {
    if (
      hasCameraPermission &&
        !suppressAutoStart &&
        !uiState.isDetectorActive &&
        !uiState.isBackgroundRunning &&
        !uiState.userStoppedDetector
    ) {
      onStartDetector(activityLifecycleOwner)
    }
  }

  if (showAccessibilityDialog) {
    AlertDialog(
      onDismissRequest = { showAccessibilityDialog = false },
      icon = {
        Icon(
          imageVector = Icons.Rounded.AccessibilityNew,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
        )
      },
      title = { Text("Activar Control Global") },
      text = {
        Text(
          "GestoCam usa el servicio de Accesibilidad de Android únicamente para ejecutar acciones de navegación (Atrás, Inicio, Recientes, Scroll, Puntero) y detectar el nombre de la app activa para cambiar perfiles.\n\n" +
            "No leemos el texto de tu pantalla, contraseñas ni recopilamos datos personales. En Ajustes, busca «GestoCam — Control por Gestos» y actívalo."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showAccessibilityDialog = false
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
          },
          modifier = Modifier.testTag("open_accessibility_settings_button"),
        ) {
          Text("Ir a Ajustes")
        }
      },
      dismissButton = {
        TextButton(onClick = { showAccessibilityDialog = false }) { Text("Cancelar") }
      },
    )
  }

  val scrollState = rememberScrollState()

  if (isWideLayout) {
    Row(
      modifier = modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      CameraHudSection(
        uiState = uiState,
        hasCameraPermission = hasCameraPermission,
        onToggleDetector = {
          if (!hasCameraPermission) {
            pendingBackgroundAfterCameraPerm = false
            cameraLauncher.launch(Manifest.permission.CAMERA)
          } else if (uiState.isDetectorActive) {
            if (uiState.isBackgroundRunning) onToggleBackground(false)
            else onStopDetector(activityLifecycleOwner)
          } else {
            onStartDetector(activityLifecycleOwner)
          }
        },
        onToggleSoftPause = onToggleSoftPause,
        onToggleBackground = { enable ->
          if (!hasCameraPermission) {
            if (enable) {
              pendingBackgroundAfterCameraPerm = true
              cameraLauncher.launch(Manifest.permission.CAMERA)
            }
          } else if (
            enable &&
              Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
              !hasNotificationPermission
          ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
          } else {
            onToggleBackground(enable)
          }
        },
        modifier = Modifier.weight(1.05f),
      )

      Column(
        modifier = Modifier.weight(0.95f).verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        SpatialModesCard(
          uiState = uiState,
          canWriteSystemSettings = canWriteSystemSettings,
          onRequestWriteSettings = {
            context.startActivity(
              Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}"),
              )
            )
          },
          onUpdateAnalogMode = onUpdateAnalogMode,
          onUpdatePointerMode = onUpdatePointerMode,
          onDownloadHandModel = onDownloadHandModel,
        )
        AccessibilityStatusCard(
          isEnabled = uiState.isAccessibilityEnabled,
          onOpenSetup = { showAccessibilityDialog = true },
        )
        SandboxTestCard(
          sandbox = uiState.sandbox,
          onSimulateGesture = onSimulateGesture,
        )
      }
    }
  } else {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .widthIn(max = 600.dp)
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        CameraHudSection(
          uiState = uiState,
          hasCameraPermission = hasCameraPermission,
          onToggleDetector = {
            if (!hasCameraPermission) {
              pendingBackgroundAfterCameraPerm = false
              cameraLauncher.launch(Manifest.permission.CAMERA)
            } else if (uiState.isDetectorActive) {
              if (uiState.isBackgroundRunning) onToggleBackground(false)
              else onStopDetector(activityLifecycleOwner)
            } else {
              onStartDetector(activityLifecycleOwner)
            }
          },
          onToggleSoftPause = onToggleSoftPause,
          onToggleBackground = { enable ->
            if (!hasCameraPermission) {
              if (enable) {
                pendingBackgroundAfterCameraPerm = true
                cameraLauncher.launch(Manifest.permission.CAMERA)
              }
            } else if (
              enable &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasNotificationPermission
            ) {
              notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
              onToggleBackground(enable)
            }
          },
        )

        SpatialModesCard(
          uiState = uiState,
          canWriteSystemSettings = canWriteSystemSettings,
          onRequestWriteSettings = {
            context.startActivity(
              Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}"),
              )
            )
          },
          onUpdateAnalogMode = onUpdateAnalogMode,
          onUpdatePointerMode = onUpdatePointerMode,
          onDownloadHandModel = onDownloadHandModel,
        )

        AccessibilityStatusCard(
          isEnabled = uiState.isAccessibilityEnabled,
          onOpenSetup = { showAccessibilityDialog = true },
        )

        SandboxTestCard(
          sandbox = uiState.sandbox,
          onSimulateGesture = onSimulateGesture,
        )

        Spacer(modifier = Modifier.height(8.dp))
      }
    }
  }
}

@Composable
private fun CameraHudSection(
  uiState: MainUiState,
  hasCameraPermission: Boolean,
  onToggleDetector: () -> Unit,
  onToggleSoftPause: () -> Unit,
  onToggleBackground: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val gestoColors = LocalGestoColors.current
  Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    CameraHudView(
      isDetectorActive = uiState.isDetectorActive,
      hasCameraPermission = hasCameraPermission,
      isBackgroundRunning = uiState.isBackgroundRunning,
      wakeGuardEnabled = uiState.calibration.wakeGestureGuardEnabled,
      activeProfile = uiState.activeAppProfile,
      analogMode = uiState.calibration.analogControlMode,
      pointerMode = uiState.calibration.pointerMode,
      telemetry = uiState.telemetry,
      cameraError = uiState.cameraError,
      modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3.6f),
    )

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Button(
        onClick = onToggleDetector,
        modifier = Modifier.weight(1f).height(50.dp).testTag("toggle_detector_button"),
        shape = RoundedCornerShape(16.dp),
        colors =
          if (uiState.isDetectorActive) {
            ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.errorContainer,
              contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
          } else {
            ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
            )
          },
      ) {
        Icon(
          imageVector =
            when {
              !hasCameraPermission -> Icons.Rounded.Videocam
              uiState.isDetectorActive -> Icons.Rounded.Stop
              else -> Icons.Rounded.PlayArrow
            },
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text =
            when {
              !hasCameraPermission -> "Permitir Cámara"
              uiState.isDetectorActive -> "Detener Detector"
              else -> "Iniciar Detector"
            },
          style = MaterialTheme.typography.labelLarge,
        )
      }

      if (uiState.isDetectorActive) {
        FilledTonalButton(
          onClick = onToggleSoftPause,
          modifier = Modifier.height(50.dp).testTag("soft_pause_button"),
          shape = RoundedCornerShape(16.dp),
        ) {
          Icon(
            imageVector =
              if (uiState.telemetry.isUserSoftPaused) Icons.Rounded.PlayArrow
              else Icons.Rounded.Pause,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = if (uiState.telemetry.isUserSoftPaused) "Reanudar" else "Pausa",
            style = MaterialTheme.typography.labelLarge,
          )
        }
      }
    }

    Card(
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
      shape = RoundedCornerShape(18.dp),
      border =
        BorderStroke(
          1.dp,
          if (uiState.isBackgroundRunning) gestoColors.signalGreen.copy(alpha = 0.5f)
          else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
        ),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier =
            Modifier.size(40.dp)
              .clip(CircleShape)
              .background(
                if (uiState.isBackgroundRunning) gestoColors.signalGreenContainer
                else MaterialTheme.colorScheme.surface
              ),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Layers,
            contentDescription = null,
            tint =
              if (uiState.isBackgroundRunning) gestoColors.signalGreen
              else MaterialTheme.colorScheme.primary,
          )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Control en segundo plano",
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text =
              if (uiState.isBackgroundRunning) {
                "Activo fuera de la app • Perfil: ${uiState.activeAppProfile.label}"
              } else {
                "Mantén los gestos activos al usar otras apps"
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Switch(
          checked = uiState.isBackgroundRunning,
          onCheckedChange = onToggleBackground,
          modifier = Modifier.testTag("background_service_switch"),
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpatialModesCard(
  uiState: MainUiState,
  canWriteSystemSettings: Boolean,
  onRequestWriteSettings: () -> Unit,
  onUpdateAnalogMode: (AnalogControlMode) -> Unit,
  onUpdatePointerMode: (PointerMode) -> Unit,
  onDownloadHandModel: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(18.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(
            imageVector = Icons.Rounded.MyLocation,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text("Control Espacial y Analógico", style = MaterialTheme.typography.titleSmall)
        }
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer,
          shape = RoundedCornerShape(50),
        ) {
          Text(
            text = "Perfil: ${uiState.activeAppProfile.shortLabel}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }

      Text(
        text = "Modo Puntero (Pinza rápida = Tap • Mantén pinza = Arrastrar)",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointerMode.entries.forEach { mode ->
          FilterChip(
            selected = uiState.calibration.pointerMode == mode,
            onClick = { onUpdatePointerMode(mode) },
            label = { Text(mode.shortLabel, style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier.testTag("pointer_mode_${mode.name.lowercase()}"),
          )
        }
      }

      Text(
        text = "Deslizador Analógico (altura de la mano)",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AnalogControlMode.entries.forEach { mode ->
          FilterChip(
            selected = uiState.calibration.analogControlMode == mode,
            onClick = { onUpdateAnalogMode(mode) },
            label = { Text(mode.shortLabel, style = MaterialTheme.typography.labelSmall) },
            leadingIcon =
              if (mode == AnalogControlMode.BRIGHTNESS) {
                {
                  Icon(
                    imageVector = Icons.Rounded.Brightness6,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                  )
                }
              } else if (mode == AnalogControlMode.VOLUME) {
                {
                  Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                  )
                }
              } else {
                null
              },
            modifier = Modifier.testTag("analog_mode_${mode.name.lowercase()}"),
          )
        }
      }

      if (uiState.calibration.analogControlMode == AnalogControlMode.BRIGHTNESS && !canWriteSystemSettings) {
        Surface(
          color = LocalGestoColors.current.amberPulse.copy(alpha = 0.14f),
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, LocalGestoColors.current.amberPulse.copy(alpha = 0.45f)),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text("Brillo global del sistema", style = MaterialTheme.typography.labelLarge)
              Text(
                text = "Permite modificar el brillo fuera de GestoCam.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
              onClick = onRequestWriteSettings,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.testTag("grant_write_settings_button"),
            ) {
              Text("Permitir", style = MaterialTheme.typography.labelSmall)
            }
          }
        }
      }

      if (uiState.handModelState !is HandModelState.Ready) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(12.dp),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text("Motor Neural 21-Puntos 3D", style = MaterialTheme.typography.labelLarge)
                Text(
                  text =
                    when (val st = uiState.handModelState) {
                      is HandModelState.Downloading ->
                        "Descarga automática en curso (${(st.progress * 100).toInt()}%)..."
                      is HandModelState.Error -> st.message
                      else -> "Preparando descarga automática (Puño, 2/3 Dedos, OK, 2 Manos)..."
                    },
                  style = MaterialTheme.typography.bodySmall,
                  color =
                    if (uiState.handModelState is HandModelState.Error) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              if (uiState.handModelState !is HandModelState.Downloading) {
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                  onClick = onDownloadHandModel,
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.testTag("quick_install_21p_button"),
                ) {
                  Text(
                    text = if (uiState.handModelState is HandModelState.Error) "Reintentar" else "Descargar",
                    style = MaterialTheme.typography.labelSmall,
                  )
                }
              }
            }
            val downloadingState = uiState.handModelState as? HandModelState.Downloading
            if (downloadingState != null) {
              LinearProgressIndicator(
                progress = { downloadingState.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AccessibilityStatusCard(
  isEnabled: Boolean,
  onOpenSetup: () -> Unit,
) {
  val gestoColors = LocalGestoColors.current
  Card(
    colors =
      CardDefaults.cardColors(
        containerColor =
          if (isEnabled) gestoColors.signalGreenContainer.copy(alpha = 0.45f)
          else MaterialTheme.colorScheme.surface
      ),
    shape = RoundedCornerShape(18.dp),
    border =
      BorderStroke(
        1.dp,
        if (isEnabled) gestoColors.signalGreen.copy(alpha = 0.55f)
        else gestoColors.amberPulse.copy(alpha = 0.55f),
      ),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector =
          if (isEnabled) Icons.Rounded.CheckCircle else Icons.Rounded.AccessibilityNew,
        contentDescription = null,
        tint = if (isEnabled) gestoColors.signalGreen else gestoColors.amberPulse,
        modifier = Modifier.size(28.dp),
      )
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text =
            if (isEnabled) "Control del sistema activo" else "Falta permiso de Accesibilidad",
          style = MaterialTheme.typography.titleSmall,
        )
        Text(
          text =
            if (isEnabled) {
              "Atrás, Inicio, Scroll, Puntero y Perfiles automáticos listos."
            } else {
              "Multimedia funciona ya; activa Accesibilidad para controlar todo el móvil."
            },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (!isEnabled) {
        Spacer(modifier = Modifier.width(8.dp))
        FilledTonalButton(
          onClick = onOpenSetup,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          modifier = Modifier.testTag("setup_accessibility_button"),
        ) {
          Text("Activar")
        }
      } else {
        OutlinedButton(
          onClick = onOpenSetup,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        ) {
          Text("Ajustes")
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SandboxTestCard(
  sandbox: SandboxState,
  onSimulateGesture: (GestureType) -> Unit,
) {
  val tracks = remember {
    listOf(
      "Señal Orbital — Synth Lab",
      "Pulso Nocturno — 128 BPM",
      "Horizonte Cyber — Ambient",
      "Eco Térmico — Lo-Fi Mix",
    )
  }
  val cards = remember {
    listOf(
      "Tarjeta 1 • Desliza izquierda/derecha para cambiar",
      "Tarjeta 2 • Palma quieta pausa o reanuda",
      "Tarjeta 3 • Sube o baja la mano para desplazarte",
      "Tarjeta 4 • Cubre el sensor para ir al Inicio",
    )
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(20.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(
            imageVector = Icons.Rounded.TouchApp,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text("Zona de pruebas en vivo", style = MaterialTheme.typography.titleMedium)
        }
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer,
          shape = RoundedCornerShape(50),
        ) {
          Text(
            text = sandbox.lastActionLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier =
              Modifier.size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector =
                if (sandbox.isPlaying) Icons.Rounded.MusicNote else Icons.Rounded.Pause,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
          }
          Spacer(modifier = Modifier.width(12.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = tracks[sandbox.trackIndex % tracks.size],
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text =
                if (sandbox.isPlaying) "Reproduciendo • Scroll paso #${sandbox.scrollOffsetStep}"
                else "En pausa • Tarjeta ${sandbox.cardIndex + 1}/4",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }

      Text(
        text = cards[sandbox.cardIndex % cards.size],
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        LinearProgressIndicator(
          progress = { (sandbox.volumePercent / 100f).coerceIn(0f, 1f) },
          modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(50)),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = "${sandbox.volumePercent}%", style = MaterialTheme.typography.labelMedium)
      }

      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector = Icons.Rounded.Brightness6,
          contentDescription = null,
          tint = LocalGestoColors.current.amberPulse,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        LinearProgressIndicator(
          progress = { (sandbox.brightnessPercent / 100f).coerceIn(0f, 1f) },
          modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(50)),
          color = LocalGestoColors.current.amberPulse,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = "${sandbox.brightnessPercent}%", style = MaterialTheme.typography.labelMedium)
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        listOf(
            GestureType.SWIPE_LEFT,
            GestureType.SWIPE_RIGHT,
            GestureType.PALM_HOLD,
            GestureType.PINCH_TAP,
            GestureType.SWIPE_DOWN,
          )
          .forEach { gesture ->
            AssistChip(
              onClick = { onSimulateGesture(gesture) },
              leadingIcon = {
                Icon(
                  imageVector = gesture.icon(),
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              },
              label = { Text(gesture.shortLabel, style = MaterialTheme.typography.labelSmall) },
              modifier = Modifier.testTag("simulate_${gesture.name.lowercase()}"),
            )
          }
      }
    }
  }
}
