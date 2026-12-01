package com.shamim.remotemonitor.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val StitchPrimary = Color(0xFF00E5C9)
private val StitchOnPrimary = Color(0xFF061A33)
private val StitchPrimaryContainer = Color(0xFF17304F)
private val StitchOnPrimaryContainer = Color(0xFFD6E8FF)
private val StitchSecondary = Color(0xFF2DD4BF)
private val StitchOnSecondary = Color(0xFF042622)
private val StitchSecondaryContainer = Color(0xFF123834)
private val StitchOnSecondaryContainer = Color(0xFFCCFBF1)
private val StitchTertiary = Color(0xFFA78BFA)
private val StitchOnTertiary = Color(0xFF1E1042)
private val StitchTertiaryContainer = Color(0xFFE1E0FF)
private val StitchOnTertiaryContainer = Color(0xFF2C2D4D)
private val StitchBackground = Color(0xFF0F1218)
private val StitchOnBackground = Color(0xFFECF1F9)
private val StitchSurface = Color(0xFF161B24)
private val StitchOnSurface = Color(0xFFECF1F9)
private val StitchSurfaceVariant = Color(0xFF202634)
private val StitchOnSurfaceVariant = Color(0xFFA3B1C6)
private val StitchOutline = Color(0xFF343D4F)

private val LightColors = lightColorScheme(
    primary = StitchPrimary,
    onPrimary = StitchOnPrimary,
    primaryContainer = StitchPrimaryContainer,
    onPrimaryContainer = StitchOnPrimaryContainer,
    secondary = StitchSecondary,
    onSecondary = StitchOnSecondary,
    secondaryContainer = StitchSecondaryContainer,
    onSecondaryContainer = StitchOnSecondaryContainer,
    tertiary = StitchTertiary,
    onTertiary = StitchOnTertiary,
    tertiaryContainer = StitchTertiaryContainer,
    onTertiaryContainer = StitchOnTertiaryContainer,
    background = StitchBackground,
    onBackground = StitchOnBackground,
    surface = StitchSurface,
    onSurface = StitchOnSurface,
    surfaceVariant = StitchSurfaceVariant,
    onSurfaceVariant = StitchOnSurfaceVariant,
    outline = StitchOutline,
)

private val DarkColors = darkColorScheme(
    primary = StitchPrimary,
    onPrimary = StitchOnPrimary,
    primaryContainer = StitchPrimaryContainer,
    onPrimaryContainer = StitchOnPrimaryContainer,
    secondary = StitchSecondary,
    onSecondary = StitchOnSecondary,
    secondaryContainer = StitchSecondaryContainer,
    onSecondaryContainer = StitchOnSecondaryContainer,
    tertiary = StitchTertiary,
    onTertiary = StitchOnTertiary,
    tertiaryContainer = StitchTertiaryContainer,
    onTertiaryContainer = StitchOnTertiaryContainer,
    background = StitchBackground,
    onBackground = StitchOnBackground,
    surface = StitchSurface,
    onSurface = StitchOnSurface,
    surfaceVariant = StitchSurfaceVariant,
    onSurfaceVariant = StitchOnSurfaceVariant,
    outline = StitchOutline,
)

@Composable
fun RemoteMonitorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}