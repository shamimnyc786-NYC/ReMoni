package com.shamim.remotemonitor.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Tactical Slate Glass Material 3 theme for KonnectedHost (`:androidApp`).
 *
 * Single source of truth for all UI colors, typography, and shapes.
 * All screen composables should read from [MaterialTheme.colorScheme] via the
 * [tactical*] extension properties rather than referencing [TacticalPalette] directly.
 *
 * Dark-first by default:
 *   Canvas        #0B1326  (background)
 *   Card          #171F33  (elevated surface)
 *   Row           #131B2E  (interactive container)
 *   Terminal      #060E20  (deep log / terminal)
 *   Primary       #8ED5FF  (brand)
 *   Listening     #4DE082  (active / success)
 *   Warning       #FFC42F  (thermal / alert)
 */
@Composable
fun KonnectedHostTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) darkColorScheme(
        primary = SlatePrimaryDark,
        onPrimary = SlateOnPrimaryDark,
        primaryContainer = SlatePrimaryContainerDark,
        onPrimaryContainer = SlateOnPrimaryContainerDark,
        secondary = SlateSecondaryDark,
        onSecondary = SlateOnSecondaryDark,
        secondaryContainer = SlateSecondaryContainerDark,
        onSecondaryContainer = SlateOnSecondaryContainerDark,
        tertiary = SlateTertiaryDark,
        onTertiary = SlateOnTertiaryDark,
        background = SlateSurfaceCanvas,
        onBackground = SlateOnSurfaceDark,
        surface = SlateSurfaceContainer,
        onSurface = SlateOnSurfaceDark,
        surfaceVariant = SlateSurfaceContainerHigh,
        onSurfaceVariant = SlateOnSurfaceVariantDark,
        surfaceTint = SlatePrimaryDark,
        surfaceDim = SlateSurfaceCanvas.copy(alpha = 0.3f),
        surfaceBright = SlatePrimaryDark.copy(alpha = 0.1f),
        surfaceContainerLowest = SlateSurfaceTerminal,
        surfaceContainerLow = SlateSurfaceRow,
        surfaceContainer = SlateSurfaceContainer,
        surfaceContainerHigh = SlateSurfaceContainerHigh,
        surfaceContainerHighest = SlateSurfaceContainerHigh,
        outline = SlateOutlineVariantDark,
        outlineVariant = SlateOutlineVariantDark,
        inverseSurface = SlateInverseSurfaceDark,
        inverseOnSurface = SlateInverseOnSurfaceDark,
        inversePrimary = SlatePrimaryDark,
    ) else lightColorScheme(
        primary = SlatePrimaryLight,
        onPrimary = SlateOnPrimaryLight,
        primaryContainer = SlatePrimaryContainerLight,
        onPrimaryContainer = SlateOnPrimaryContainerLight,
        secondary = SlateSecondaryLight,
        onSecondary = SlateOnSecondaryLight,
        secondaryContainer = SlateSecondaryContainerLight,
        onSecondaryContainer = SlateOnSecondaryContainerLight,
        tertiary = SlateTertiaryLight,
        onTertiary = SlateOnTertiaryLight,
        background = SlateBackgroundLight,
        onBackground = SlateOnBackgroundLight,
        surface = SlateSurfaceLight,
        onSurface = SlateOnSurfaceLight,
        surfaceVariant = SlateSurfaceVariantLight,
        onSurfaceVariant = SlateOnSurfaceVariantLight,
        surfaceTint = SlateSurfaceTintLight,
        surfaceDim = SlateSurfaceDimLight,
        surfaceBright = SlateSurfaceBrightLight,
        surfaceContainerLowest = SlateSurfaceContainerLowestLight,
        surfaceContainerLow = SlateSurfaceContainerLowLight,
        surfaceContainer = SlateSurfaceContainerLight,
        surfaceContainerHigh = SlateSurfaceContainerHighLight,
        surfaceContainerHighest = SlateSurfaceContainerHighestLight,
        outline = SlateOutlineLight,
        outlineVariant = SlateOutlineVariantLight,
        inverseSurface = SlateInverseSurfaceLight,
        inverseOnSurface = SlateInverseOnSurfaceLight,
        inversePrimary = SlateInversePrimaryLight,
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = KonnectedHostTypography,
        shapes = KonnectedHostShapes,
        content = content,
    )
}

/**
 * Extension properties on [ColorScheme] that map tactical color names to
 * Material 3 color scheme tokens. Use these instead of [TacticalPalette] so the
 * palette always stays in sync with the active theme.
 */
val androidx.compose.material3.ColorScheme.tacticalCanvas: Color
    get() = background

val androidx.compose.material3.ColorScheme.tacticalCard: Color
    get() = surface

val androidx.compose.material3.ColorScheme.tacticalRow: Color
    get() = surfaceContainerLow

val androidx.compose.material3.ColorScheme.tacticalTerminal: Color
    get() = surfaceContainerLowest

val androidx.compose.material3.ColorScheme.tacticalBorder: Color
    get() = outlineVariant

val androidx.compose.material3.ColorScheme.tacticalPrimary: Color
    get() = primary

val androidx.compose.material3.ColorScheme.tacticalOnPrimary: Color
    get() = onPrimary

val androidx.compose.material3.ColorScheme.tacticalListening: Color
    get() = secondary

val androidx.compose.material3.ColorScheme.tacticalWarning: Color
    get() = tertiary

val androidx.compose.material3.ColorScheme.tacticalTextPrimary: Color
    get() = onSurface

val androidx.compose.material3.ColorScheme.tacticalTextSecondary: Color
    get() = onSurfaceVariant

/**
 * Semantic tactical colors that don't map 1:1 to Material 3 tokens.
 * These are theme-independent constants.
 */
val TacticalDangerBg = Color(0xFF93000A)
val TacticalDangerText = Color(0xFFFFDAD6)
