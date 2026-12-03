package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class GestoSemanticColors(
  val signalGreen: Color,
  val signalGreenContainer: Color,
  val amberPulse: Color,
  val amberPulseContainer: Color,
  val hudBorder: Color,
  val monoTelemetry: Color,
)

val LocalGestoColors =
  staticCompositionLocalOf {
    GestoSemanticColors(
      signalGreen = SignalEmerald,
      signalGreenContainer = SignalEmeraldContainer,
      amberPulse = AmberPulse,
      amberPulseContainer = AmberPulseContainer,
      hudBorder = ObsidianBorder,
      monoTelemetry = CyberCyan,
    )
  }

private val GestoDarkColorScheme =
  darkColorScheme(
    primary = CyberCyan,
    onPrimary = OnCyberCyan,
    primaryContainer = CyberCyanContainer,
    onPrimaryContainer = CyberCyan,
    secondary = SignalEmerald,
    onSecondary = Color(0xFF002110),
    secondaryContainer = SignalEmeraldContainer,
    onSecondaryContainer = SignalEmerald,
    tertiary = AmberPulse,
    onTertiary = Color(0xFF281800),
    tertiaryContainer = AmberPulseContainer,
    onTertiaryContainer = AmberPulse,
    background = ObsidianBg,
    onBackground = TextPrimaryDark,
    surface = ObsidianSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    outline = ObsidianBorder,
    error = CoralAlert,
    errorContainer = CoralAlertContainer,
    onError = Color.White,
    onErrorContainer = Color.White,
  )

private val GestoLightColorScheme =
  lightColorScheme(
    primary = TealPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = Color(0xFF001F25),
    secondary = EmeraldSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = EmeraldContainerLight,
    onSecondaryContainer = Color(0xFF00210E),
    tertiary = AmberTertiaryLight,
    onTertiary = Color.White,
    background = CrispLightBg,
    onBackground = TextPrimaryLight,
    surface = CrispLightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = CrispLightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = Color(0xFFBDCDD9),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6),
    onError = Color.White,
    onErrorContainer = Color(0xFF410002),
  )

private val GestoShapes =
  Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
  )

@Composable
fun GestoCamTheme(
  darkTheme: Boolean = true,
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) GestoDarkColorScheme else GestoLightColorScheme
  val semanticColors =
    if (darkTheme) {
      GestoSemanticColors(
        signalGreen = SignalEmerald,
        signalGreenContainer = SignalEmeraldContainer,
        amberPulse = AmberPulse,
        amberPulseContainer = AmberPulseContainer,
        hudBorder = ObsidianBorder,
        monoTelemetry = CyberCyan,
      )
    } else {
      GestoSemanticColors(
        signalGreen = EmeraldSecondaryLight,
        signalGreenContainer = EmeraldContainerLight,
        amberPulse = AmberTertiaryLight,
        amberPulseContainer = Color(0xFFFFE6A8),
        hudBorder = Color(0xFFBDCDD9),
        monoTelemetry = TealPrimaryLight,
      )
    }

  CompositionLocalProvider(LocalGestoColors provides semanticColors) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      shapes = GestoShapes,
      content = content,
    )
  }
}
