package com.shamim.remotemonitor.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

val KonnectedHostDarkColorScheme = darkColorScheme(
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
    tertiaryContainer = SlateTertiaryContainerDark,
    onTertiaryContainer = SlateOnTertiaryContainerDark,
    error = SlateErrorDark,
    onError = SlateOnErrorDark,
    errorContainer = SlateErrorContainerDark,
    onErrorContainer = SlateOnErrorContainerDark,
    background = SlateBackgroundDark,
    onBackground = SlateOnBackgroundDark,
    surface = SlateSurfaceDark,
    onSurface = SlateOnSurfaceDark,
    surfaceVariant = SlateSurfaceVariantDark,
    onSurfaceVariant = SlateOnSurfaceVariantDark,
    surfaceTint = SlateSurfaceTintDark,
    surfaceDim = SlateSurfaceDimDark,
    surfaceBright = SlateSurfaceBrightDark,
    surfaceContainerLowest = SlateSurfaceContainerLowestDark,
    surfaceContainerLow = SlateSurfaceContainerLowDark,
    surfaceContainer = SlateSurfaceContainerDark,
    surfaceContainerHigh = SlateSurfaceContainerHighDark,
    surfaceContainerHighest = SlateSurfaceContainerHighestDark,
    outline = SlateOutlineDark,
    outlineVariant = SlateOutlineVariantDark,
    inverseSurface = SlateInverseSurfaceDark,
    inverseOnSurface = SlateInverseOnSurfaceDark,
    inversePrimary = SlateInversePrimaryDark,
)

val KonnectedHostLightColorScheme = lightColorScheme(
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
    tertiaryContainer = SlateTertiaryContainerLight,
    onTertiaryContainer = SlateOnTertiaryContainerLight,
    error = SlateErrorLight,
    onError = SlateOnErrorLight,
    errorContainer = SlateErrorContainerLight,
    onErrorContainer = SlateOnErrorContainerLight,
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

/**
 * Tactical Slate Glass Material 3 theme for KonnectedHost (`:androidApp`).
 * Dark-first by default (`#0B1326` canvas, `#171F33` cards, `#131B2E` rows, `#3E484F` borders,
 * `#060E20` terminal containers, `#8ED5FF` primary, `#4DE082` listening, `#FFC42F` warning).
 */
@Composable
fun KonnectedHostTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) KonnectedHostDarkColorScheme else KonnectedHostLightColorScheme,
        typography = KonnectedHostTypography,
        shapes = KonnectedHostShapes,
        content = content,
    )
}
