package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.ActionCategory
import com.example.model.AppProfile
import com.example.model.CustomGestureTemplate
import com.example.model.DeviceAction
import com.example.model.GestureMappingConfig
import com.example.model.GestureType
import com.example.model.NormalizedPoint
import com.example.service.AppProfileMonitor
import com.example.ui.components.icon
import com.example.ui.theme.LocalGestoColors
import kotlin.math.max
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MappingsScreen(
  mappings: List<GestureMappingConfig>,
  customTemplates: List<CustomGestureTemplate>,
  activeProfile: AppProfile,
  autoSwitchProfiles: Boolean,
  manualProfile: AppProfile,
  isDetectorActive: Boolean,
  isRecordingCustom: Boolean,
  liveRecordingTrail: List<NormalizedPoint>,
  isAccessibilityEnabled: Boolean,
  onSelectAction: (GestureType, DeviceAction) -> Unit,
  onToggleGesture: (GestureType, Boolean) -> Unit,
  onUpdateProfileSettings: (autoSwitch: Boolean?, manualProfile: AppProfile?) -> Unit,
  onStartRecording: () -> Unit,
  onStopRecording: () -> List<NormalizedPoint>,
  onClearCapturedSamples: () -> Unit = {},
  onSaveCustomTemplate: (
    name: String,
    action: DeviceAction,
    rawPoints: List<NormalizedPoint>,
    useCapturedSamples: Boolean,
  ) -> Unit,
  onToggleCustomTemplate: (id: String, enabled: Boolean) -> Unit,
  onDeleteCustomTemplate: (id: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var editingGesture by remember { mutableStateOf<GestureMappingConfig?>(null) }
  var showRecorderDialog by rememberSaveable { mutableStateOf(false) }
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  if (editingGesture != null) {
    val active = editingGesture!!
    val sheetProfileOverride = AppProfileMonitor.profileActionFor(activeProfile, active.gesture)
    ModalBottomSheet(
      onDismissRequest = { editingGesture = null },
      sheetState = sheetState,
      containerColor = MaterialTheme.colorScheme.surface,
    ) {
      ActionPickerSheetContent(
        gestureConfig = active,
        activeProfile = activeProfile,
        profileOverride = sheetProfileOverride,
        isAccessibilityEnabled = isAccessibilityEnabled,
        onPickAction = { chosen ->
          onSelectAction(active.gesture, chosen)
          editingGesture = null
        },
      )
    }
  }

  if (showRecorderDialog) {
    CustomGestureRecorderDialog(
      isDetectorActive = isDetectorActive,
      isRecording = isRecordingCustom,
      liveCameraTrail = liveRecordingTrail,
      onStartCapture = onStartRecording,
      onStopCapture = onStopRecording,
      onClearCapturedSamples = onClearCapturedSamples,
      onSave = { name, action, pts, useCapturedSamples ->
        onSaveCustomTemplate(name, action, pts, useCapturedSamples)
        showRecorderDialog = false
      },
      onDismiss = {
        onClearCapturedSamples()
        showRecorderDialog = false
      },
    )
  }

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item(key = "header_mappings") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(text = "Gestos y Perfiles", style = MaterialTheme.typography.headlineMedium)
          Text(
            text =
              "Configura perfiles automáticos por aplicación, graba gestos personalizados DTW y asigna acciones.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      // App-Aware Profiles Card
      item(key = "app_profiles_card") {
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
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Column(modifier = Modifier.weight(1f)) {
                Text("Perfiles automáticos por app", style = MaterialTheme.typography.titleSmall)
                Text(
                  text = "Adapta los gestos al abrir TikTok/Reels, Spotify, Lectura o Cámara.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = autoSwitchProfiles,
                onCheckedChange = { onUpdateProfileSettings(it, null) },
                modifier = Modifier.testTag("switch_auto_profiles"),
              )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              AppProfile.entries.forEach { profile ->
                val isSelected =
                  if (autoSwitchProfiles) activeProfile == profile else manualProfile == profile
                FilterChip(
                  selected = isSelected,
                  onClick = {
                    onUpdateProfileSettings(if (autoSwitchProfiles) false else null, profile)
                  },
                  label = { Text(profile.shortLabel, style = MaterialTheme.typography.labelSmall) },
                  modifier = Modifier.testTag("profile_chip_${profile.name.lowercase()}"),
                )
              }
            }

            Text(
              text = "${activeProfile.label}: ${activeProfile.description}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }

      // Custom DTW Gestures Section
      item(key = "dtw_header") {
        Row(
          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Gestos Personalizados (DTW)", style = MaterialTheme.typography.titleMedium)
            Text(
              text = "Dibuja formas en el aire (círculo, Z, L) y reconócelas por trayectoria.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          FilledTonalButton(
            onClick = { showRecorderDialog = true },
            modifier = Modifier.testTag("open_dtw_recorder_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Add,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text("Grabar")
          }
        }
      }

      if (customTemplates.isEmpty()) {
        item(key = "dtw_empty") {
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            shape = RoundedCornerShape(16.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Rounded.Gesture,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
              )
              Spacer(modifier = Modifier.width(12.dp))
              Text(
                text = "Aún no tienes trazos personalizados. Pulsa «Grabar» para crear uno.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      } else {
        items(items = customTemplates, key = { "dtw_${it.id}" }) { tpl ->
          CustomTemplateCard(
            template = tpl,
            onToggle = { onToggleCustomTemplate(tpl.id, it) },
            onDelete = { onDeleteCustomTemplate(tpl.id) },
          )
        }
      }

      item(key = "base_gestures_title") {
        Text(
          text = "Gestos Base (${activeProfile.shortLabel})",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.padding(top = 6.dp),
        )
      }

      items(items = mappings, key = { it.gesture.name }) { config ->
        val profileOverride = AppProfileMonitor.profileActionFor(activeProfile, config.gesture)
        val (effectiveEnabled, effectiveAction) =
          AppProfileMonitor.effectiveMapping(activeProfile, config.gesture, config)
        val displayedAction = if (effectiveEnabled) effectiveAction else config.action
        val showProfileBadge =
          effectiveEnabled && profileOverride != null && effectiveAction == profileOverride
        GestureMappingCard(
          config = config,
          effectiveEnabled = effectiveEnabled,
          effectiveAction = displayedAction,
          isProfileOverride = showProfileBadge,
          isAccessibilityEnabled = isAccessibilityEnabled,
          onClick = { editingGesture = config },
          onToggle = { enabled -> onToggleGesture(config.gesture, enabled) },
        )
      }

      item(key = "bottom_spacer") { Spacer(modifier = Modifier.height(12.dp)) }
    }
  }
}

@Composable
private fun CustomTemplateCard(
  template: CustomGestureTemplate,
  onToggle: (Boolean) -> Unit,
  onDelete: () -> Unit,
) {
  val primary = MaterialTheme.colorScheme.primary
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(18.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // Mini normalized trajectory preview
      Box(
        modifier =
          Modifier.size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
      ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(6.dp)) {
          val pts = template.points
          if (pts.size >= 2) {
            val minX = pts.minOf { it.x }
            val maxX = pts.maxOf { it.x }
            val minY = pts.minOf { it.y }
            val maxY = pts.maxOf { it.y }
            val span = max(maxX - minX, maxY - minY).coerceAtLeast(0.1f)
            val path = Path()
            pts.forEachIndexed { idx, pt ->
              val px = ((pt.x - minX) / span) * size.width
              val py = ((pt.y - minY) / span) * size.height
              if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(
              path = path,
              color = primary,
              style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
          }
        }
      }
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(text = template.name, style = MaterialTheme.typography.titleSmall)
        Text(
          text = "→ ${template.action.displayName}",
          style = MaterialTheme.typography.bodySmall,
          color = LocalGestoColors.current.signalGreen,
        )
      }
      Switch(checked = template.enabled, onCheckedChange = onToggle)
      IconButton(onClick = onDelete) {
        Icon(
          imageVector = Icons.Rounded.DeleteOutline,
          contentDescription = "Eliminar gesto personalizado",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

internal val NormalizedPointListSaver =
  listSaver<List<NormalizedPoint>, Float>(
    save = { points -> points.flatMap { listOf(it.x, it.y) } },
    restore = { flat ->
      flat.chunked(2).mapNotNull { pair ->
        if (pair.size == 2) NormalizedPoint(pair[0], pair[1]) else null
      }
    },
  )

@Composable
private fun CustomGestureRecorderDialog(
  isDetectorActive: Boolean,
  isRecording: Boolean,
  liveCameraTrail: List<NormalizedPoint>,
  onStartCapture: () -> Unit,
  onStopCapture: () -> List<NormalizedPoint>,
  onClearCapturedSamples: () -> Unit,
  onSave: (String, DeviceAction, List<NormalizedPoint>, Boolean) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by rememberSaveable { mutableStateOf("") }
  var selectedActionName by rememberSaveable { mutableStateOf(DeviceAction.GLOBAL_RECENTS.name) }
  val selectedAction =
    DeviceAction.entries.firstOrNull { it.name == selectedActionName } ?: DeviceAction.GLOBAL_RECENTS
  var actionMenuExpanded by remember { mutableStateOf(false) }
  var capturedPoints by
    rememberSaveable(stateSaver = NormalizedPointListSaver) { mutableStateOf(emptyList()) }
  var usedCameraCapture by rememberSaveable { mutableStateOf(false) }
  var drawnFallback by
    rememberSaveable(stateSaver = NormalizedPointListSaver) { mutableStateOf(emptyList()) }
  var captureWarning by rememberSaveable { mutableStateOf<String?>(null) }
  var secondsLeft by remember { mutableStateOf(0) }

  val latestIsRecording by rememberUpdatedState(isRecording)
  val latestOnStopCapture by rememberUpdatedState(onStopCapture)
  DisposableEffect(Unit) {
    onDispose {
      if (latestIsRecording) {
        latestOnStopCapture()
      }
    }
  }

  LaunchedEffect(isRecording) {
    if (isRecording) {
      secondsLeft = 3
      while (secondsLeft > 0) {
        delay(1000L)
        secondsLeft--
      }
      val snap = onStopCapture()
      if (snap.size >= 6) {
        capturedPoints = snap
        usedCameraCapture = true
        captureWarning = null
      } else {
        captureWarning =
          "Trazo muy corto (${snap.size} pts). Mueve más la mano o dibuja con el dedo."
      }
    }
  }

  val previewPoints =
    when {
      isRecording -> liveCameraTrail
      capturedPoints.isNotEmpty() -> capturedPoints
      else -> drawnFallback
    }

  val primary = MaterialTheme.colorScheme.primary
  val green = LocalGestoColors.current.signalGreen

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Grabar Gesto en el Aire (DTW)") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text =
            if (isDetectorActive) {
              "Pulsa «Capturar 3s» y dibuja la forma frente a la cámara frontal, o trázala aquí abajo con el dedo."
            } else {
              "Dibuja el trazo aquí abajo con el dedo (o activa el detector para grabarlo en el aire)."
            },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Box(
          modifier =
            Modifier.fillMaxWidth()
              .height(160.dp)
              .clip(RoundedCornerShape(16.dp))
              .background(MaterialTheme.colorScheme.surfaceVariant)
              .pointerInput(isRecording) {
                if (!isRecording) {
                  detectDragGestures(
                    onDragStart = { offset ->
                      capturedPoints = emptyList()
                      usedCameraCapture = false
                      captureWarning = null
                      onClearCapturedSamples()
                      drawnFallback =
                        listOf(
                          NormalizedPoint(
                            (offset.x / size.width).coerceIn(0f, 1f),
                            (offset.y / size.height).coerceIn(0f, 1f),
                          )
                        )
                    },
                    onDrag = { change, _ ->
                      change.consume()
                      drawnFallback =
                        drawnFallback +
                          NormalizedPoint(
                            (change.position.x / size.width).coerceIn(0f, 1f),
                            (change.position.y / size.height).coerceIn(0f, 1f),
                          )
                    },
                  )
                }
              }
        ) {
          Canvas(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            if (previewPoints.size >= 2) {
              val path = Path()
              path.moveTo(previewPoints.first().x * size.width, previewPoints.first().y * size.height)
              for (i in 1 until previewPoints.size) {
                path.lineTo(previewPoints[i].x * size.width, previewPoints[i].y * size.height)
              }
              drawPath(
                path = path,
                color = if (isRecording) green else primary,
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
              )
            }
          }
          if (previewPoints.isEmpty()) {
            Text(
              text = if (isRecording) "Mueve tu mano ahora (${secondsLeft}s)..." else "Área de trazo",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.align(Alignment.Center),
            )
          }
        }

        captureWarning?.let { warning ->
          Text(
            text = warning,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("capture_warning_text"),
          )
        }

        if (isDetectorActive) {
          OutlinedButton(
            onClick = {
              if (isRecording) {
                val snap = onStopCapture()
                if (snap.size >= 6) {
                  capturedPoints = snap
                  usedCameraCapture = true
                  captureWarning = null
                } else {
                  captureWarning =
                    "Trazo muy corto (${snap.size} pts). Mueve más la mano o dibuja con el dedo."
                }
              } else {
                drawnFallback = emptyList()
                capturedPoints = emptyList()
                usedCameraCapture = false
                captureWarning = null
                onStartCapture()
              }
            },
            modifier = Modifier.fillMaxWidth().testTag("capture_air_gesture_button"),
          ) {
            Icon(
              imageVector = if (isRecording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
              contentDescription = null,
              tint = if (isRecording) MaterialTheme.colorScheme.error else green,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (isRecording) "Detener (${secondsLeft}s)" else "Capturar en el aire (3s)")
          }
        }

        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text("Nombre del gesto (ej. Círculo, Z)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("custom_gesture_name_input"),
        )

        Box(modifier = Modifier.fillMaxWidth()) {
          OutlinedButton(
            onClick = { actionMenuExpanded = true },
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text("Acción: ${selectedAction.displayName}")
          }
          DropdownMenu(
            expanded = actionMenuExpanded,
            onDismissRequest = { actionMenuExpanded = false },
          ) {
            DeviceAction.entries
              .filter { it != DeviceAction.NONE }
              .forEach { action ->
                DropdownMenuItem(
                  text = { Text(action.displayName) },
                  onClick = {
                    selectedActionName = action.name
                    actionMenuExpanded = false
                  },
                )
              }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onSave(name.ifBlank { "Trazo aéreo" }, selectedAction, previewPoints, usedCameraCapture)
        },
        enabled = previewPoints.size >= 6 && !isRecording,
        modifier = Modifier.testTag("save_custom_gesture_button"),
      ) {
        Text("Guardar")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

@Composable
private fun GestureMappingCard(
  config: GestureMappingConfig,
  effectiveEnabled: Boolean,
  effectiveAction: DeviceAction,
  isProfileOverride: Boolean,
  isAccessibilityEnabled: Boolean,
  onClick: () -> Unit,
  onToggle: (Boolean) -> Unit,
) {
  val gestoColors = LocalGestoColors.current
  val needsAcc = effectiveEnabled && effectiveAction.requiresAccessibility && !isAccessibilityEnabled

  Card(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(20.dp))
        .clickable(onClick = onClick)
        .testTag("mapping_card_${config.gesture.name.lowercase()}"),
    colors =
      CardDefaults.cardColors(
        containerColor =
          if (effectiveEnabled && effectiveAction != DeviceAction.NONE) {
            MaterialTheme.colorScheme.surface
          } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
          }
      ),
    shape = RoundedCornerShape(20.dp),
    border =
      BorderStroke(
        1.dp,
        if (effectiveEnabled && effectiveAction != DeviceAction.NONE) {
          MaterialTheme.colorScheme.outline
        } else {
          MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
        },
      ),
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
          modifier =
            Modifier.size(46.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(
                if (effectiveEnabled) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant
              ),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = config.gesture.icon(),
            contentDescription = config.gesture.displayName,
            tint =
              if (effectiveEnabled) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
          )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(text = config.gesture.displayName, style = MaterialTheme.typography.titleMedium)
          Text(
            text = config.gesture.howToPerform,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
          checked = effectiveEnabled,
          onCheckedChange = onToggle,
          modifier = Modifier.testTag("switch_gesture_${config.gesture.name.lowercase()}"),
        )
      }

      Spacer(modifier = Modifier.height(12.dp))

      Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = effectiveAction.icon(),
            contentDescription = null,
            tint =
              if (effectiveAction == DeviceAction.NONE) MaterialTheme.colorScheme.onSurfaceVariant
              else gestoColors.signalGreen,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(text = effectiveAction.displayName, style = MaterialTheme.typography.labelLarge)
              if (isProfileOverride) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = "(Perfil)",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
            }
            if (needsAcc) {
              Text(
                text = "Requiere activar Accesibilidad",
                style = MaterialTheme.typography.labelSmall,
                color = gestoColors.amberPulse,
              )
            }
          }
          Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = "Cambiar acción",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}

@Composable
private fun ActionPickerSheetContent(
  gestureConfig: GestureMappingConfig,
  activeProfile: AppProfile,
  profileOverride: DeviceAction?,
  isAccessibilityEnabled: Boolean,
  onPickAction: (DeviceAction) -> Unit,
) {
  val grouped = remember {
    listOf(
        ActionCategory.MEDIA,
        ActionCategory.SYSTEM,
        ActionCategory.TOUCH,
        ActionCategory.NONE,
      )
      .map { cat -> cat to DeviceAction.entries.filter { it.category == cat } }
  }

  LazyColumn(
    modifier = Modifier.fillMaxWidth(),
    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    item(key = "sheet_title") {
      Column(
        modifier = Modifier.padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
          text = "Acción base para «${gestureConfig.gesture.displayName}»",
          style = MaterialTheme.typography.titleLarge,
        )
        Text(
          text = gestureConfig.gesture.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (activeProfile != AppProfile.GENERAL && profileOverride != null) {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
            shape = RoundedCornerShape(12.dp),
          ) {
            Text(
              text =
                "El perfil «${activeProfile.shortLabel}» usa «${profileOverride.displayName}» automáticamente mientras esa app esté en primer plano.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )
          }
        }
      }
    }

    grouped.forEach { (category, actions) ->
      item(key = "cat_${category.name}") {
        Text(
          text = category.label.uppercase(),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
        )
      }
      items(items = actions, key = { it.name }) { action ->
        val selected = action == gestureConfig.action
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(14.dp))
              .clickable { onPickAction(action) }
              .testTag("pick_action_${action.name.lowercase()}"),
          color =
            if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(14.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(
              modifier =
                Modifier.size(34.dp)
                  .clip(CircleShape)
                  .background(MaterialTheme.colorScheme.surface),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = action.icon(),
                contentDescription = null,
                tint =
                  if (selected) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp),
              )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = action.displayName, style = MaterialTheme.typography.titleSmall)
                if (action.requiresAccessibility && !isAccessibilityEnabled) {
                  Spacer(modifier = Modifier.width(6.dp))
                  Icon(
                    imageVector = Icons.Rounded.AccessibilityNew,
                    contentDescription = "Requiere Accesibilidad",
                    tint = LocalGestoColors.current.amberPulse,
                    modifier = Modifier.size(14.dp),
                  )
                }
              }
              Text(
                text = action.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            if (selected) {
              Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Seleccionado",
                tint = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
      }
    }
  }
}
