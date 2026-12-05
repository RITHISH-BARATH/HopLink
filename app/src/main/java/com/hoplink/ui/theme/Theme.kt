package com.hoplink.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColorScheme = lightColorScheme(
    primary = HopTealPrimary,
    onPrimary = HopTealOnPrimary,
    primaryContainer = HopTealContainer,
    onPrimaryContainer = HopTealOnContainer,
    secondary = HopSlateSecondary,
    onSecondary = HopSlateOnSecondary,
    secondaryContainer = HopSlateContainer,
    onSecondaryContainer = HopSlateOnContainer,
    background = HopSurfaceLight,
    surface = HopSurfaceLight
)

private val DarkColorScheme = darkColorScheme(
    primary = HopTealPrimaryDark,
    onPrimary = HopTealOnPrimaryDark,
    primaryContainer = HopTealContainerDark,
    onPrimaryContainer = HopTealOnContainerDark,
    background = HopSurfaceDark,
    surface = HopSurfaceDark
)

@Composable
fun HopLinkTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = HopLinkTypography,
        content = content
    )
}
