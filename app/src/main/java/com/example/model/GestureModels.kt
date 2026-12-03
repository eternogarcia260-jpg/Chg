package com.example.model

import kotlinx.serialization.Serializable

enum class GestureType(
  val displayName: String,
  val shortLabel: String,
  val description: String,
  val howToPerform: String,
) {
  SWIPE_LEFT(
    displayName = "Deslizar Izquierda",
    shortLabel = "Izquierda",
    description = "Onda rápida de la mano hacia la izquierda",
    howToPerform = "Pasa tu mano abierta frente a la cámara de derecha a izquierda.",
  ),
  SWIPE_RIGHT(
    displayName = "Deslizar Derecha",
    shortLabel = "Derecha",
    description = "Onda rápida de la mano hacia la derecha",
    howToPerform = "Pasa tu mano abierta frente a la cámara de izquierda a derecha.",
  ),
  SWIPE_UP(
    displayName = "Subir Mano",
    shortLabel = "Arriba",
    description = "Movimiento ascendente de mano frente al lente",
    howToPerform = "Eleva tu mano desde abajo hacia arriba en un gesto fluido.",
  ),
  SWIPE_DOWN(
    displayName = "Bajar Mano",
    shortLabel = "Abajo",
    description = "Movimiento descendente de mano frente al lente",
    howToPerform = "Desciende tu mano de arriba hacia abajo frente al sensor.",
  ),
  PALM_HOLD(
    displayName = "Palma Quieta",
    shortLabel = "Palma",
    description = "Mantén la mano visible y estable un instante",
    howToPerform = "Levanta tu mano a la altura del hombro y mantenla quieta.",
  ),
  PINCH_TAP(
    displayName = "Pinza Aérea",
    shortLabel = "Pinza",
    description = "Junta pulgar e índice con la mano visible",
    howToPerform = "Con la mano frente al lente, une las puntas de pulgar e índice.",
  ),
  FIST_GRAB(
    displayName = "Puño Cerrado (21P)",
    shortLabel = "Puño",
    description = "Cierra los dedos en un puño firme (MediaPipe 21 puntos)",
    howToPerform = "Cierra todos los dedos frente a la cámara durante ~0.35 s.",
  ),
  PEACE_V(
    displayName = "Señal V / 2 Dedos (21P)",
    shortLabel = "2 Dedos",
    description = "Extiende índice y corazón manteniendo los demás cerrados",
    howToPerform = "Muestra dos dedos en V claros frente a la cámara frontal.",
  ),
  THREE_FINGERS(
    displayName = "Tres Dedos (21P)",
    shortLabel = "3 Dedos",
    description = "Extiende índice, corazón y anular simultáneamente",
    howToPerform = "Levanta tres dedos claros frente al lente durante un instante.",
  ),
  OK_SIGN(
    displayName = "Gesto OK (21P)",
    shortLabel = "OK",
    description = "Une pulgar e índice extendiendo los otros tres dedos",
    howToPerform = "Forma el signo OK con pulgar e índice y 3 dedos arriba.",
  ),
  THUMBS_UP(
    displayName = "Pulgar Arriba (21P)",
    shortLabel = "Pulgar ↑",
    description = "Pulgar extendido hacia arriba con puño cerrado",
    howToPerform = "Haz «pulgar arriba» estable frente a la cámara.",
  ),
  THUMBS_DOWN(
    displayName = "Pulgar Abajo (21P)",
    shortLabel = "Pulgar ↓",
    description = "Pulgar extendido hacia abajo con puño cerrado",
    howToPerform = "Apunta el pulgar hacia abajo frente a la cámara.",
  ),
  AIR_PUSH(
    displayName = "Empuje Aéreo Z (21P)",
    shortLabel = "Empuje Z",
    description = "Empuje rápido de palma hacia la cámara en profundidad 3D",
    howToPerform = "Acerca brevemente la palma recta hacia el lente en el eje Z.",
  ),
  WAVE_SHAKE(
    displayName = "Agitar Mano (Temporal)",
    shortLabel = "Agitar",
    description = "Oscilación rápida izquierda-derecha en el aire (clasificador temporal)",
    howToPerform = "Agita la mano abierta rápidamente de lado a lado 2 veces.",
  ),
  BIMANUAL_SPREAD(
    displayName = "Separar 2 Manos (21P)",
    shortLabel = "2 Manos +",
    description = "Separa ambas manos frente a la cámara simultáneamente",
    howToPerform = "Muestra ambas manos y sepáralas suavemente hacia los lados.",
  ),
  BIMANUAL_PINCH(
    displayName = "Juntar 2 Manos (21P)",
    shortLabel = "2 Manos -",
    description = "Junta ambas manos frente a la cámara simultáneamente",
    howToPerform = "Muestra ambas manos separadas y acércalas hacia el centro.",
  ),
  PROXIMITY_COVER(
    displayName = "Cubrir Sensor",
    shortLabel = "Cubrir",
    description = "Acerca la palma cerca de la cámara frontal",
    howToPerform = "Acerca la palma a ~8 cm del lente frontal por medio segundo.",
  ),
  HEAD_TURN_LEFT(
    displayName = "Giro Cabeza Izq.",
    shortLabel = "Cabeza Izq.",
    description = "Rotación suave del rostro hacia la izquierda",
    howToPerform = "Gira el rostro unos 25° a la izquierda y vuelve al centro.",
  ),
  HEAD_TURN_RIGHT(
    displayName = "Giro Cabeza Der.",
    shortLabel = "Cabeza Der.",
    description = "Rotación suave del rostro hacia la derecha",
    howToPerform = "Gira el rostro unos 25° a la derecha y vuelve al centro.",
  ),
  BLINK_WINK(
    displayName = "Guiño Sostenido",
    shortLabel = "Guiño",
    description = "Cierra un ojo brevemente sin cerrar ambos",
    howToPerform = "Haz un guiño claro durante ~0.4 s mirando a la cámara.",
  ),
}

enum class ActionCategory(val label: String) {
  NONE("Sin acción"),
  MEDIA("Multimedia y Audio"),
  SYSTEM("Navegación del Sistema"),
  TOUCH("Gestos Táctiles en Pantalla"),
}

enum class DeviceAction(
  val displayName: String,
  val category: ActionCategory,
  val requiresAccessibility: Boolean,
  val description: String,
) {
  NONE(
    displayName = "Desactivado",
    category = ActionCategory.NONE,
    requiresAccessibility = false,
    description = "Este gesto no ejecutará ninguna acción.",
  ),
  MEDIA_PLAY_PAUSE(
    displayName = "Reproducir / Pausar",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Alterna reproducción de música o vídeo activo.",
  ),
  MEDIA_NEXT(
    displayName = "Siguiente Pista",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Salta a la siguiente canción o episodio.",
  ),
  MEDIA_PREVIOUS(
    displayName = "Pista Anterior",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Vuelve a la canción o capítulo anterior.",
  ),
  VOLUME_UP(
    displayName = "Subir Volumen",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Incrementa el volumen multimedia del dispositivo.",
  ),
  VOLUME_DOWN(
    displayName = "Bajar Volumen",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Reduce el volumen multimedia del dispositivo.",
  ),
  VOLUME_MUTE(
    displayName = "Silenciar / Sonido",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Silencia o restaura el audio multimedia.",
  ),
  GLOBAL_BACK(
    displayName = "Botón Atrás",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Navega a la pantalla anterior en cualquier app.",
  ),
  GLOBAL_HOME(
    displayName = "Pantalla de Inicio",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Regresa al lanzador principal del móvil.",
  ),
  GLOBAL_RECENTS(
    displayName = "Apps Recientes",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Abre el selector de aplicaciones recientes.",
  ),
  GLOBAL_NOTIFICATIONS(
    displayName = "Panel Notificaciones",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Despliega la cortina de notificaciones.",
  ),
  GLOBAL_QUICK_SETTINGS(
    displayName = "Ajustes Rápidos",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Abre el panel de Wi-Fi, brillo y controles rápidos.",
  ),
  GLOBAL_LOCK_SCREEN(
    displayName = "Bloquear Pantalla",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Apaga y bloquea la pantalla (Android 9+).",
  ),
  GLOBAL_SCREENSHOT(
    displayName = "Captura de Pantalla",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Toma una captura instantánea (Android 9+).",
  ),
  TOUCH_SCROLL_DOWN(
    displayName = "Scroll Abajo (Reels/Web)",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Simula un deslizamiento vertical hacia abajo.",
  ),
  TOUCH_SCROLL_UP(
    displayName = "Scroll Arriba",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Simula un deslizamiento vertical hacia arriba.",
  ),
  TOUCH_SWIPE_LEFT(
    displayName = "Deslizar Pantalla Izq.",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Simula un deslizamiento horizontal hacia la izquierda.",
  ),
  TOUCH_SWIPE_RIGHT(
    displayName = "Deslizar Pantalla Der.",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Simula un deslizamiento horizontal hacia la derecha.",
  ),
  TOUCH_CENTER_TAP(
    displayName = "Toque en Centro",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Simula un toque táctil en el centro de la pantalla.",
  ),
  TOGGLE_DETECTOR_PAUSE(
    displayName = "Pausar / Reanudar Detector",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = false,
    description = "Silencia o reactiva rápidamente la detección de gestos.",
  ),
}

enum class DetectionSource(val label: String) {
  MEDIAPIPE_21("MediaPipe 21P 3D"),
  TEMPORAL_SEQ("Secuencia Temporal 3D"),
  BIMANUAL_21("Bimanual 2 Manos"),
  POSE_HAND("Esqueleto Pose"),
  OPTICAL_FLOW("Flujo Óptico"),
  YUV_CHROMA("Máscara YUV+Fondo"),
  FACE_HEAD("Rostro ML"),
  DTW_CUSTOM("Trazo DTW Multi-Canal"),
}

enum class PipelineStage(val label: String) {
  STANDBY_WATCHDOG("Vigía (Bajo Consumo)"),
  ACTIVE_TRACKING("Rastreo Activo"),
  REFRACTORY("Antirrebote"),
  SLEEP_SCREEN_OFF("Pausado (Pantalla Off)"),
  SLEEP_USER_PAUSED("Pausa Rápida"),
}

enum class AnalysisFpsMode(val label: String, val intervalMs: Long, val targetFps: Int) {
  ECO("Eco (10 FPS)", 100L, 10),
  BALANCED("Normal (15 FPS)", 66L, 15),
  TURBO("Turbo (24 FPS)", 42L, 24),
}

enum class AppProfile(val label: String, val shortLabel: String, val description: String) {
  GENERAL("General", "General", "Mapa personalizado de usuario"),
  SHORT_VIDEO("Reels / TikTok / Shorts", "Reels", "Scroll de vídeos cortos y toques rápidos"),
  MUSIC("Música y Podcasts", "Música", "Control de pistas y volumen sin mirar"),
  READER("Lectura y Navegación", "Lectura", "Paso de páginas con cabeza/guiño o mano"),
  CAMERA("Cámara y Fotos", "Cámara", "Disparo remoto con palma, paz o pinza"),
}

enum class AnalogControlMode(val label: String, val shortLabel: String) {
  OFF("Desactivado", "Off"),
  VOLUME("Volumen (Altura)", "Volumen"),
  BRIGHTNESS("Brillo (Altura)", "Brillo"),
  ROTARY_VOLUME("Perilla Muñeca (21P)", "Perilla Vol."),
}

enum class PointerMode(val label: String, val shortLabel: String) {
  OFF("Desactivado", "Off"),
  HAND_POINTER("Puntero Mano", "Puntero Mano"),
  HEAD_POINTER("Head-Pointer (Cabeza)", "Head-Pointer"),
  HEAD_HAND_FUSION("Cabeza + Pinza (XR)", "Fusión XR"),
}

@Serializable
data class NormalizedPoint(val x: Float, val y: Float)

@Serializable
data class NormalizedRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
) {
  val width: Float get() = (right - left).coerceAtLeast(0f)
  val height: Float get() = (bottom - top).coerceAtLeast(0f)
  val centerX: Float get() = (left + right) * 0.5f
  val centerY: Float get() = (top + bottom) * 0.5f
}

@Serializable
data class SpatioTemporalSample(
  val x: Float,
  val y: Float,
  val z: Float = 0f,
  val pinchOpenness: Float = 0.5f,
  val wristAngleRad: Float = 0f,
  val velocity: Float = 0f,
)

@Serializable
data class CustomGestureTemplate(
  val id: String,
  val name: String,
  val points: List<NormalizedPoint>,
  val action: DeviceAction,
  val enabled: Boolean = true,
  val spatioTemporalSamples: List<SpatioTemporalSample> = emptyList(),
)

data class CalibrationSettings(
  val sensitivity: Float = 0.6f,
  val cooldownMs: Int = 850,
  val holdDurationMs: Int = 650,
  val mirrorHorizontal: Boolean = true,
  val hapticFeedback: Boolean = true,
  val fpsMode: AnalysisFpsMode = AnalysisFpsMode.BALANCED,
  val enableMediaPipeEngine: Boolean = true,
  val enablePoseEngine: Boolean = true,
  val enableFaceEngine: Boolean = true,
  val enableOpticalEngine: Boolean = true,
  val enableYuvSegmentation: Boolean = true,
  val enableKalmanRoi: Boolean = true,
  val adaptivePowerWatchdog: Boolean = true,
  val imuCompensationEnabled: Boolean = true,
  val wakeGestureGuardEnabled: Boolean = false,
  val autoSwitchAppProfiles: Boolean = true,
  val manualProfileOverride: AppProfile = AppProfile.GENERAL,
  val analogControlMode: AnalogControlMode = AnalogControlMode.OFF,
  val analogMinY: Float = 0.16f,
  val analogMaxY: Float = 0.74f,
  val pointerMode: PointerMode = PointerMode.OFF,
  val adaptiveLowLightEnabled: Boolean = true,
  val dtwSensitivity: Float = 0.65f,
  val enableTemporalClassifier: Boolean = true,
  val enableBimanualGestures: Boolean = true,
)

data class GestureMappingConfig(
  val gesture: GestureType,
  val action: DeviceAction,
  val enabled: Boolean,
  val hasExplicitEnabledOverride: Boolean = false,
)

data class DetectorTelemetry(
  val fps: Int = 0,
  val handPoints: List<NormalizedPoint> = emptyList(),
  val secondaryHandPoints: List<NormalizedPoint> = emptyList(),
  val handConnections: List<Pair<Int, Int>> = emptyList(),
  val handPoints3dCount: Int = 0,
  val handsDetectedCount: Int = 0,
  val primaryHandSide: String? = null,
  val isMediaPipeActive: Boolean = false,
  val predictedRoi: NormalizedRect? = null,
  val yuvForegroundCentroid: NormalizedPoint? = null,
  val yuvForegroundRatio: Float = 0f,
  val activeStaticHandPose: String? = null,
  val temporalSequenceLabel: String? = null,
  val fingerCount: Int? = null,
  val wristAngleDeg: Float = 0f,
  val handDepthZ: Float = 0f,
  val faceCenter: NormalizedPoint? = null,
  val faceYaw: Float = 0f,
  val facePitch: Float = 0f,
  val faceRoll: Float = 0f,
  val leftEyeOpen: Float? = null,
  val rightEyeOpen: Float? = null,
  val opticalMotionDx: Float = 0f,
  val opticalMotionDy: Float = 0f,
  val opticalEnergy: Float = 0f,
  val proximityRatio: Float = 0f,
  val holdProgress: Float = 0f,
  val pinchRatio: Float = 1f,
  val pinchDistanceCm: Float? = null,
  val peakVelocity: Float = 0f,
  val meanLuma: Float = 0.5f,
  val exposureEv: Int = 0,
  val isLowLightBoostActive: Boolean = false,
  val pipelineStage: PipelineStage = PipelineStage.ACTIVE_TRACKING,
  val egoMotionSuppressed: Boolean = false,
  val thermalThrottled: Boolean = false,
  val isWakeLocked: Boolean = false,
  val wakeWindowRemainingMs: Long = 0L,
  val isUserSoftPaused: Boolean = false,
  val analogLevel: Float = 0.5f,
  val isAnalogEngaged: Boolean = false,
  val pointerPosition: NormalizedPoint? = null,
  val isPointerDragging: Boolean = false,
  val activeTrail: List<NormalizedPoint> = emptyList(),
  val lastDetectedGesture: GestureType? = null,
  val lastCustomGestureName: String? = null,
  val lastDetectionTimestamp: Long = 0L,
)

data class GestureEvent(
  val id: Long,
  val gestureLabel: String,
  val gestureType: GestureType?,
  val action: DeviceAction,
  val source: DetectionSource,
  val confidence: Float,
  val timestampMs: Long,
  val executedGlobally: Boolean,
  val statusMessage: String,
  val activeProfile: AppProfile = AppProfile.GENERAL,
  val countsTowardSandboxNav: Boolean = true,
)
