package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.GesturePreferencesRepository
import com.example.model.AppProfile
import com.example.model.DeviceAction
import com.example.model.GestureType
import com.example.service.AppProfileMonitor
import com.example.vision.HandModelManager
import com.example.vision.HandModelState
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("GestoCam", appName)
  }

  @Test
  fun `default gesture mappings provide core navigation and media actions`() {
    assertEquals(
      DeviceAction.GLOBAL_BACK,
      GesturePreferencesRepository.defaultActionFor(GestureType.SWIPE_LEFT),
    )
    assertEquals(
      DeviceAction.MEDIA_PLAY_PAUSE,
      GesturePreferencesRepository.defaultActionFor(GestureType.PALM_HOLD),
    )
    assertTrue(GesturePreferencesRepository.defaultEnabledFor(GestureType.SWIPE_DOWN))
  }

  @Test
  fun `preferences repository tracks explicit enable overrides separately from defaults`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      repo.resetDefaults()

      val initial = repo.mappingsFlow.first().associateBy { it.gesture }
      val winkDefault = initial[GestureType.BLINK_WINK]!!
      assertFalse(winkDefault.enabled)
      assertFalse(winkDefault.hasExplicitEnabledOverride)

      val (readerAutoEnabled, _) =
        AppProfileMonitor.effectiveMapping(AppProfile.READER, GestureType.BLINK_WINK, winkDefault)
      assertTrue(readerAutoEnabled)

      repo.setGestureEnabled(GestureType.BLINK_WINK, false)
      val afterExplicitToggle = repo.mappingsFlow.first().associateBy { it.gesture }
      val winkExplicitOff = afterExplicitToggle[GestureType.BLINK_WINK]!!
      assertTrue(winkExplicitOff.hasExplicitEnabledOverride)

      val (readerAfterUserOff, _) =
        AppProfileMonitor.effectiveMapping(
          AppProfile.READER,
          GestureType.BLINK_WINK,
          winkExplicitOff,
        )
      assertFalse(readerAfterUserOff)
    }

  @Test
  fun `hand model manager rejects invalid task payload and accepts valid tflite zip`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      HandModelManager.deleteLocalModel(context)

      val badFile = File(context.cacheDir, "corrupt_model.task").apply {
        writeBytes(ByteArray(120_000) { 0x42 })
      }
      HandModelManager.importFromUri(context, Uri.fromFile(badFile))
      assertTrue(HandModelManager.state.value is HandModelState.Error)

      val validTaskFile = File(context.cacheDir, "valid_hand_landmarker.task")
      ZipOutputStream(FileOutputStream(validTaskFile)).use { zos ->
        zos.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
        zos.putNextEntry(ZipEntry("hand_landmarks_detector.tflite"))
        zos.write(ByteArray(120_000) { 0x11 })
        zos.closeEntry()
      }
      val prevGen = HandModelManager.modelGeneration
      HandModelManager.importFromUri(context, Uri.fromFile(validTaskFile))
      assertTrue(HandModelManager.state.value is HandModelState.Ready)
      assertTrue(HandModelManager.modelGeneration > prevGen)

      HandModelManager.deleteLocalModel(context)
    }

  @Test
  fun `pooled upright extractor keeps leased roi bitmap unrecycled until late release after recycle`() {
    val extractor = com.example.vision.PooledUprightExtractor()
    val dummyUpright =
      android.graphics.Bitmap.createBitmap(320, 240, android.graphics.Bitmap.Config.ARGB_8888)
    val roiPair =
      extractor.acquireZoomedRoiBitmap(
        dummyUpright,
        com.example.model.NormalizedRect(0.2f, 0.2f, 0.6f, 0.6f),
      )
    val roiBitmap = roiPair!!.first
    assertFalse(roiBitmap.isRecycled)

    // Recycling pool while MediaPipe still holds a lease must NOT recycle the leased bitmap early
    extractor.recycle()
    assertFalse(roiBitmap.isRecycled)

    // Once MediaPipe closes inputImage and invokes releaseRoiBitmap, it is recycled immediately
    extractor.releaseRoiBitmap(roiBitmap)
    assertTrue(roiBitmap.isRecycled)
    dummyUpright.recycle()
  }

  @Test
  fun `detector coordinator centralizes user stopped state cleanly`() {
    com.example.service.DetectorCoordinator.setUserStoppedDetector(true)
    assertTrue(com.example.service.DetectorCoordinator.userStoppedDetector.value)
    com.example.service.DetectorCoordinator.setBackgroundServiceRunning(true)
    assertFalse(com.example.service.DetectorCoordinator.userStoppedDetector.value)
    com.example.service.DetectorCoordinator.setBackgroundServiceRunning(false)
    com.example.service.DetectorCoordinator.setUserStoppedDetector(false)
  }

  @Test
  fun `hand model manager loads direct byte buffer and delete cleans temp files`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      HandModelManager.deleteLocalModel(context)

      val validTaskFile = File(context.cacheDir, "buffer_test_hand_landmarker.task")
      ZipOutputStream(FileOutputStream(validTaskFile)).use { zos ->
        zos.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
        zos.putNextEntry(ZipEntry("hand_landmarks_detector.tflite"))
        zos.write(ByteArray(120_000) { 0x2A })
        zos.closeEntry()
      }
      HandModelManager.importFromUri(context, Uri.fromFile(validTaskFile))

      val buffer = HandModelManager.loadModelBuffer(context)
      assertTrue(buffer != null && buffer.isDirect && buffer.remaining() > 100_000)

      val staleTemp = File(File(context.filesDir, "models"), "hand_landmarker.task.tmp").apply {
        writeBytes(ByteArray(32))
      }
      assertTrue(staleTemp.exists())

      val genBeforeDelete = HandModelManager.modelGeneration
      HandModelManager.deleteLocalModel(context)
      assertFalse(staleTemp.exists())
      assertTrue(HandModelManager.modelGeneration > genBeforeDelete)
      assertEquals(null, HandModelManager.loadModelBuffer(context))
    }

  @Test
  fun `device action executor distinguishes pointer drag from sandbox navigation scrolls`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val eventsCollector = mutableListOf<com.example.model.GestureEvent>()
      val collectJob =
        launch(Dispatchers.Unconfined) {
          com.example.control.DeviceActionExecutor.events.collect { eventsCollector.add(it) }
        }
      try {
        com.example.control.DeviceActionExecutor.startPointerDrag(
          context = context,
          pos = com.example.model.NormalizedPoint(0.5f, 0.5f),
          pointerMode = com.example.model.PointerMode.HAND_POINTER,
          hapticEnabled = false,
          activeProfile = AppProfile.GENERAL,
        )
        val dragEvent = eventsCollector.last()
        assertEquals(DeviceAction.TOUCH_SCROLL_DOWN, dragEvent.action)
        assertFalse(dragEvent.countsTowardSandboxNav)

        val scrollEvent =
          com.example.control.DeviceActionExecutor.execute(
            context = context,
            gesture = GestureType.SWIPE_DOWN,
            action = DeviceAction.TOUCH_SCROLL_DOWN,
            source = com.example.model.DetectionSource.POSE_HAND,
            confidence = 0.9f,
            hapticEnabled = false,
            activeProfile = AppProfile.GENERAL,
          )
        assertTrue(scrollEvent.countsTowardSandboxNav)
      } finally {
        collectJob.cancel()
      }
    }

  @Test
  fun `low light controller handles null camera and reset cleanly`() {
    val controller = com.example.vision.LowLightController()
    controller.updateLuminance(camera = null, meanLuma = 0.1f, enabled = true)
    controller.updateLuminance(camera = null, meanLuma = 0.1f, enabled = false)
    controller.reset()
    assertEquals(0, controller.currentEvIndex)
    assertFalse(controller.isLowLightBoostActive)
  }

  @Test
  fun `app profile monitor init ignores dynamic app package name`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AppProfileMonitor.init(context)
    AppProfileMonitor.onForegroundPackageChanged("com.spotify.music")
    assertEquals(AppProfile.MUSIC, AppProfileMonitor.detectedProfile.value)

    AppProfileMonitor.onForegroundPackageChanged(context.packageName)
    assertEquals(AppProfile.MUSIC, AppProfileMonitor.detectedProfile.value)
  }

  @Test
  fun `detector coordinator updates soft pause and camera error reliably`() {
    val coordinator = com.example.service.DetectorCoordinator
    coordinator.setUserSoftPaused(true)
    assertTrue(coordinator.telemetry.value.isUserSoftPaused)
    coordinator.toggleUserSoftPause()
    assertFalse(coordinator.telemetry.value.isUserSoftPaused)

    coordinator.reportCameraError("Test error")
    assertEquals("Test error", coordinator.cameraError.value)
    coordinator.reportCameraError(null)
    assertEquals(null, coordinator.cameraError.value)
  }
}
