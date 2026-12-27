package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val VrDarkColorScheme = darkColorScheme(
    primary = VrTealPrimary,
    onPrimary = VrTealOnPrimary,
    primaryContainer = VrTealContainer,
    onPrimaryContainer = VrTealOnContainer,
    secondary = VrCyanSecondary,
    onSecondary = VrCyanOnSecondary,
    secondaryContainer = VrCyanContainer,
    onSecondaryContainer = VrCyanOnContainer,
    tertiary = VrAmberTertiary,
    onTertiary = VrAmberOnTertiary,
    background = VrBackground,
    onBackground = VrOnSurface,
    surface = VrSurface,
    onSurface = VrOnSurface,
    surfaceVariant = VrSurfaceContainer,
    onSurfaceVariant = VrOnSurfaceVariant,
    surfaceContainerLowest = VrVoidBlack,
    surfaceContainerLow = VrSurfaceContainerLow,
    surfaceContainer = VrSurfaceContainer,
    surfaceContainerHigh = VrSurfaceContainerHigh,
    surfaceContainerHighest = VrSurfaceContainerHigh,
    outline = VrOutline,
    outlineVariant = VrOutlineVariant,
    error = VrError,
    onError = VrOnError,
    errorContainer = VrErrorContainer,
    onErrorContainer = VrOnErrorContainer,
)

private val VrShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun VrPlayerTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = VrDarkColorScheme,
        typography = VrTypography,
        shapes = VrShapes,
        content = content,
    )
}
