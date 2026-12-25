package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ColorErrorText = androidx.compose.ui.graphics.Color(0xFFFFC1CC)

private val MaxDarkColorScheme = darkColorScheme(
    primary = ArcCyan,
    onPrimary = MaxVoid,
    primaryContainer = ArcCyanContainer,
    onPrimaryContainer = ArcCyanOnContainer,
    secondary = ReactorAmber,
    onSecondary = MaxVoid,
    secondaryContainer = ReactorAmberContainer,
    onSecondaryContainer = ReactorAmberOnContainer,
    tertiary = SignalEmerald,
    onTertiary = MaxVoid,
    tertiaryContainer = SignalEmeraldContainer,
    onTertiaryContainer = SignalEmeraldOnContainer,
    background = MaxVoid,
    onBackground = MaxTextPrimary,
    surface = MaxSurface,
    onSurface = MaxTextPrimary,
    surfaceVariant = MaxSurfaceElevated,
    onSurfaceVariant = MaxTextSecondary,
    surfaceContainerLowest = MaxVoid,
    surfaceContainerLow = MaxSurface,
    surfaceContainer = MaxSurfaceElevated,
    surfaceContainerHigh = MaxSurfaceHigh,
    surfaceContainerHighest = MaxBorder,
    outline = MaxBorder,
    outlineVariant = MaxBorderBright,
    error = SignalError,
    onError = MaxVoid,
    errorContainer = SignalErrorContainer,
    onErrorContainer = ColorErrorText
)

val MaxShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun MaxAiTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = MaxDarkColorScheme,
        typography = MaxTypography,
        shapes = MaxShapes,
        content = content
    )
}
