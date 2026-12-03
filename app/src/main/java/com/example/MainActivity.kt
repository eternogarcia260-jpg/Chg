package com.example

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.service.DetectorCoordinator
import com.example.service.GestureDetectorService
import com.example.ui.MainViewModel
import com.example.ui.screens.CalibrationScreen
import com.example.ui.screens.DetectorScreen
import com.example.ui.screens.MappingsScreen
import com.example.ui.theme.GestoCamTheme
import kotlinx.serialization.Serializable

@Serializable data object DetectorRoute
@Serializable data object MappingsRoute
@Serializable data object CalibrationRoute

private data class NavDestinationItem(
  val route: Any,
  val label: String,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
)

class MainActivity : ComponentActivity() {
  companion object {
    const val ACTION_START_FROM_TILE = "com.example.action.START_FROM_TILE"
  }

  private var pendingTileStart by mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    queueTileStartIfNeeded(intent)
    enableEdgeToEdge()
    setContent {
      GestoCamTheme(darkTheme = true) {
        GestoCamApp(suppressAutoStart = pendingTileStart)
      }
    }
  }

  override fun onNewIntent(intent: android.content.Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    queueTileStartIfNeeded(intent)
  }

  override fun onResume() {
    super.onResume()
    if (pendingTileStart) {
      pendingTileStart = false
      intent?.action = null
      val hasCam =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
          PackageManager.PERMISSION_GRANTED
      if (hasCam) {
        DetectorCoordinator.setUserStoppedDetector(false)
        if (GestureDetectorService.start(this)) {
          DetectorCoordinator.setBackgroundServiceRunning(true)
          window.decorView.post { moveTaskToBack(true) }
        } else {
          DetectorCoordinator.setBackgroundServiceRunning(false)
          DetectorCoordinator.reportCameraError("No se pudo iniciar la cámara en segundo plano")
        }
      }
    }
  }

  private fun queueTileStartIfNeeded(intent: android.content.Intent?) {
    if (intent?.action == ACTION_START_FROM_TILE) {
      pendingTileStart = true
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GestoCamApp(
  suppressAutoStart: Boolean = false,
  viewModel: MainViewModel = viewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val navController = rememberNavController()
  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = backStackEntry?.destination
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val activityLifecycleOwner = (context as? androidx.lifecycle.LifecycleOwner) ?: lifecycleOwner
  val latestUiState by rememberUpdatedState(uiState)

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.refreshAccessibilityStatus()
        val hasCam =
          ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCam && latestUiState.isDetectorActive && !latestUiState.isBackgroundRunning) {
          viewModel.stopForegroundDetector(activityLifecycleOwner)
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(uiState.inAppBrightness) {
    val brightness = uiState.inAppBrightness
    val activity = context as? Activity ?: return@LaunchedEffect
    val lp = activity.window.attributes
    lp.screenBrightness =
      brightness?.coerceIn(0.05f, 1f) ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    activity.window.attributes = lp
  }

  val navItems =
    listOf(
      NavDestinationItem(
        route = DetectorRoute,
        label = "Detector",
        selectedIcon = Icons.Rounded.Sensors,
        unselectedIcon = Icons.Outlined.Sensors,
        testTag = "nav_detector",
      ),
      NavDestinationItem(
        route = MappingsRoute,
        label = "Gestos",
        selectedIcon = Icons.Rounded.Swipe,
        unselectedIcon = Icons.Outlined.Swipe,
        testTag = "nav_mappings",
      ),
      NavDestinationItem(
        route = CalibrationRoute,
        label = "Ajustes",
        selectedIcon = Icons.Rounded.Tune,
        unselectedIcon = Icons.Outlined.Tune,
        testTag = "nav_calibration",
      ),
    )

  fun navigateTo(route: Any) {
    navController.navigate(route) {
      popUpTo(navController.graph.findStartDestination().id) { saveState = true }
      launchSingleTop = true
      restoreState = true
    }
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val isWideLayout = maxWidth >= 720.dp

    Scaffold(
      modifier = Modifier.fillMaxSize(),
      contentWindowInsets = WindowInsets.safeDrawing,
      containerColor = MaterialTheme.colorScheme.background,
      topBar = {
        CenterAlignedTopAppBar(
          title = { Text(text = "GestoCam", style = MaterialTheme.typography.titleLarge) },
          colors =
            TopAppBarDefaults.centerAlignedTopAppBarColors(
              containerColor = MaterialTheme.colorScheme.background,
              titleContentColor = MaterialTheme.colorScheme.onBackground,
            ),
        )
      },
      bottomBar = {
        if (!isWideLayout) {
          NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
            navItems.forEach { item ->
              val selected =
                when (item.route) {
                  DetectorRoute -> currentDestination?.hasRoute<DetectorRoute>() == true
                  MappingsRoute -> currentDestination?.hasRoute<MappingsRoute>() == true
                  CalibrationRoute -> currentDestination?.hasRoute<CalibrationRoute>() == true
                  else -> false
                }
              NavigationBarItem(
                selected = selected,
                onClick = { navigateTo(item.route) },
                icon = {
                  Icon(
                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                    contentDescription = item.label,
                  )
                },
                label = { Text(item.label) },
                modifier = Modifier.testTag(item.testTag),
              )
            }
          }
        }
      },
    ) { innerPadding ->
      Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
        if (isWideLayout) {
          NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
            navItems.forEach { item ->
              val selected =
                when (item.route) {
                  DetectorRoute -> currentDestination?.hasRoute<DetectorRoute>() == true
                  MappingsRoute -> currentDestination?.hasRoute<MappingsRoute>() == true
                  CalibrationRoute -> currentDestination?.hasRoute<CalibrationRoute>() == true
                  else -> false
                }
              NavigationRailItem(
                selected = selected,
                onClick = { navigateTo(item.route) },
                icon = {
                  Icon(
                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                    contentDescription = item.label,
                  )
                },
                label = { Text(item.label) },
                modifier = Modifier.testTag(item.testTag),
              )
            }
          }
        }

        NavHost(
          navController = navController,
          startDestination = DetectorRoute,
          modifier = Modifier.weight(1f).fillMaxSize(),
        ) {
          composable<DetectorRoute> {
            DetectorScreen(
              uiState = uiState,
              isWideLayout = isWideLayout,
              suppressAutoStart = suppressAutoStart,
              onStartDetector = viewModel::startForegroundDetector,
              onStopDetector = viewModel::stopForegroundDetector,
              onToggleSoftPause = viewModel::toggleSoftPause,
              onToggleBackground = viewModel::toggleBackgroundService,
              onRefreshAccessibility = viewModel::refreshAccessibilityStatus,
              onSimulateGesture = viewModel::simulateGestureTest,
              onUpdateAnalogMode = viewModel::updateAnalogMode,
              onUpdatePointerMode = viewModel::updatePointerMode,
              onDownloadHandModel = viewModel::downloadHandModel,
            )
          }
          composable<MappingsRoute> {
            MappingsScreen(
              mappings = uiState.mappings,
              customTemplates = uiState.customTemplates,
              activeProfile = uiState.activeAppProfile,
              autoSwitchProfiles = uiState.calibration.autoSwitchAppProfiles,
              manualProfile = uiState.calibration.manualProfileOverride,
              isDetectorActive = uiState.isDetectorActive,
              isRecordingCustom = uiState.isRecordingCustom,
              liveRecordingTrail = uiState.recordingTrail,
              isAccessibilityEnabled = uiState.isAccessibilityEnabled,
              onSelectAction = viewModel::updateMapping,
              onToggleGesture = viewModel::setGestureEnabled,
              onUpdateProfileSettings = viewModel::updateAppProfileSettings,
              onStartRecording = viewModel::startCustomRecording,
              onStopRecording = viewModel::stopCustomRecording,
              onClearCapturedSamples = viewModel::clearCapturedSamples,
              onSaveCustomTemplate = viewModel::saveCustomTemplate,
              onToggleCustomTemplate = viewModel::toggleCustomTemplate,
              onDeleteCustomTemplate = viewModel::deleteCustomTemplate,
            )
          }
          composable<CalibrationRoute> {
            CalibrationScreen(
              calibration = uiState.calibration,
              recentEvents = uiState.recentEvents,
              handModelState = uiState.handModelState,
              onDownloadHandModel = viewModel::downloadHandModel,
              onImportHandModel = viewModel::importHandModel,
              onDeleteHandModel = viewModel::deleteHandModel,
              onUpdateSensitivity = viewModel::updateSensitivity,
              onUpdateDtwSensitivity = viewModel::updateDtwSensitivity,
              onUpdateCooldownMs = viewModel::updateCooldownMs,
              onUpdateHoldDurationMs = viewModel::updateHoldDurationMs,
              onUpdateMirror = viewModel::updateMirrorHorizontal,
              onUpdateHaptic = viewModel::updateHapticFeedback,
              onUpdateFpsMode = viewModel::updateFpsMode,
              onUpdateEngines = viewModel::updateEngineToggles,
              onUpdateAdvancedFlags = viewModel::updateAdvancedDetectorFlags,
              onUpdateAnalogRange = viewModel::updateAnalogRange,
              onResetDefaults = viewModel::resetDefaults,
              onClearHistory = viewModel::clearHistory,
            )
          }
        }
      }
    }
  }
}
