package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColors = darkColorScheme(
    primary = CyanPrimary,
    onPrimary = Color(0xFF021A24),
    primaryContainer = CyanContainer,
    onPrimaryContainer = CyanOnContainer,
    secondary = EmeraldSuccess,
    onSecondary = Color(0xFF032319),
    secondaryContainer = EmeraldContainer,
    onSecondaryContainer = EmeraldOnContainer,
    tertiary = VioletInfo,
    onTertiary = Color(0xFF1F1147),
    tertiaryContainer = VioletContainer,
    onTertiaryContainer = VioletOnContainer,
    error = RoseError,
    onError = Color(0xFF310712),
    errorContainer = RoseContainer,
    onErrorContainer = RoseOnContainer,
    background = ObsidianCanvas,
    onBackground = TextPrimaryDark,
    surface = SlateSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerLowest = Color(0xFF050A17),
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceVariant,
    surfaceContainerHigh = SlateElevated,
    surfaceContainerHighest = Color(0xD9243456),
    outline = SlateBorder,
    outlineVariant = SlateBorderSubtle
)

private val LightColors = lightColorScheme(
    primary = CyanPrimaryDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xCCDCF5FF),
    onPrimaryContainer = Color(0xFF083344),
    secondary = Color(0xFF059669),
    onSecondary = Color.White,
    secondaryContainer = Color(0xCCD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = Color(0xFF7C3AED),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xCCEDE9FE),
    onTertiaryContainer = Color(0xFF4C1D95),
    error = Color(0xFFE11D48),
    onError = Color.White,
    errorContainer = Color(0xCCFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = LightCanvas,
    onBackground = TextPrimaryLight,
    surface = LightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = Color(0x80FFFFFF),
    outlineVariant = Color(0x4094A3B8)
)

// Rounded squircle Liquid Glass shapes inspired by iPhone 18
val TabPulseShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp)
)

@Composable
fun TabPulseTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colorScheme,
        typography = TabPulseTypography,
        shapes = TabPulseShapes,
        content = content
    )
}
