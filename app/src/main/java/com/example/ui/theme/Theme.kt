package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val AmpleDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = OnCyan,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = ElectricCyan,
    secondary = SignalEmerald,
    onSecondary = OnEmerald,
    secondaryContainer = DeepEmeraldContainer,
    onSecondaryContainer = SignalEmerald,
    tertiary = TelemetryAmber,
    onTertiary = OnAmber,
    tertiaryContainer = DeepAmberContainer,
    onTertiaryContainer = TelemetryAmber,
    error = AlertCoral,
    onError = OnCoral,
    errorContainer = DeepCoralContainer,
    onErrorContainer = AlertCoral,
    background = ObsidianCanvas,
    onBackground = InkPrimary,
    surface = SlateSurface,
    onSurface = InkPrimary,
    surfaceVariant = SlateSurfaceElevated,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceElevated,
    surfaceContainerHigh = SlateSurfaceHighest,
    surfaceContainerHighest = SlateSurfaceHighest,
    outline = HairlineBorder,
    outlineVariant = HairlineBorderSubtle
)

val AmpleShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun AmpleAutoPilotTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AmpleDarkColorScheme,
        typography = AmpleTypography,
        shapes = AmpleShapes,
        content = content
    )
}
