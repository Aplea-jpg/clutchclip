package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val MedalDarkColorScheme =
  darkColorScheme(
    primary = MedalGold,
    onPrimary = OnMedalGold,
    secondary = RecordRed,
    onSecondary = TextPrimary,
    tertiary = ReadyGreen,
    background = MedalBg,
    onBackground = TextPrimary,
    surface = MedalSurface,
    onSurface = TextPrimary,
    surfaceVariant = MedalSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = MedalBorder,
    error = RecordRed,
  )

@Composable
fun ClutchClipTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = MedalDarkColorScheme,
    typography = ClutchTypography,
    content = content,
  )
}
