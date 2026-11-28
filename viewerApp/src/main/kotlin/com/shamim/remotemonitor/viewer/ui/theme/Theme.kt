package com.shamim.remotemonitor.viewer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class KonnectedExtendedColors(
    val telemetryBg: Color = TelemetryBg,
    val surfaceCanvas: Color = SurfaceCanvas,
    val telemetryCard: Color = TelemetryCard,
    val telemetrySheet: Color = TelemetrySheet,
    val telemetryWidget: Color = TelemetryWidget,
    val telemetryWidgetBorder: Color = TelemetryWidgetBorder,
    val dockSurface: Color = DockSurface,
    val navPillActive: Color = NavPillActive,
    val onNavPillActive: Color = OnNavPillActive,
    val navIconActive: Color = NavIconActive,
    val tealCta: Color = TealCta,
    val onTealCta: Color = OnTealCta,
    val tealMuted: Color = TealMuted,
    val tealConfidence: Color = TealConfidence,
    val lavenderPrimary: Color = M3LavenderPrimary,
    val onLavenderPrimary: Color = M3OnLavenderPrimary,
    val failoverBg: Color = FailoverBg,
    val failoverText: Color = FailoverText,
    val failoverProgress: Color = FailoverProgress,
    val alertBorder: Color = AlertBorder,
    val alertBadge: Color = AlertBadge,
    val onAlertBadge: Color = OnAlertBadge,
    val captionPrimary: Color = CaptionPrimary,
    val captionSecondary: Color = CaptionSecondary,
    val success: Color = SuccessDark,
    val onSuccess: Color = OnSuccessDark,
    val successContainer: Color = SuccessContainerDark,
    val onSuccessContainer: Color = OnSuccessContainerDark,
    val warning: Color = WarningDark,
    val onWarning: Color = OnWarningDark,
    val warningContainer: Color = WarningContainerDark,
    val onWarningContainer: Color = OnWarningContainerDark,
)

@Immutable
data class KonnectedStatusColors(
    val tailscaleDirect: Color = Color(0xFF00E676),
    val tailscaleDirectContainer: Color = Color(0xFF00391C),
    val tailscaleDerp: Color = Color(0xFF00E5FF),
    val tailscaleDerpContainer: Color = Color(0xFF004D61),
    val fallbackActive: Color = Color(0xFFF5BF48),
    val fallbackActiveContainer: Color = Color(0xFF5C4200),
    val reconnecting: Color = Color(0xFFFF9100),
    val reconnectingContainer: Color = Color(0xFF634000),
    val offline: Color = Color(0xFFF2B8B5),
    val offlineContainer: Color = Color(0xFF8C1D18),
)

val LocalKonnectedColors = staticCompositionLocalOf { KonnectedExtendedColors() }
val LocalKonnectedStatusColors = staticCompositionLocalOf { KonnectedStatusColors() }

val KonnectedDarkColorScheme = darkColorScheme(
    primary = PrimaryDark,
    onPrimary = OnPrimaryDark,
    primaryContainer = PrimaryContainerDark,
    onPrimaryContainer = OnPrimaryContainerDark,
    secondary = SecondaryDark,
    onSecondary = OnSecondaryDark,
    secondaryContainer = SecondaryContainerDark,
    onSecondaryContainer = OnSecondaryContainerDark,
    tertiary = TertiaryDark,
    onTertiary = OnTertiaryDark,
    tertiaryContainer = TertiaryContainerDark,
    onTertiaryContainer = OnTertiaryContainerDark,
    error = ErrorDark,
    onError = OnErrorDark,
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark,
    background = BackgroundDark,
    onBackground = OnBackgroundDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    surfaceTint = SurfaceTintDark,
    surfaceDim = SurfaceDimDark,
    surfaceBright = SurfaceBrightDark,
    surfaceContainerLowest = SurfaceContainerLowestDark,
    surfaceContainerLow = SurfaceContainerLowDark,
    surfaceContainer = SurfaceContainerDark,
    surfaceContainerHigh = SurfaceContainerHighDark,
    surfaceContainerHighest = SurfaceContainerHighestDark,
    outline = OutlineDark,
    outlineVariant = OutlineVariantDark,
    inverseSurface = InverseSurfaceDark,
    inverseOnSurface = InverseOnSurfaceDark,
    inversePrimary = InversePrimaryDark,
)

val KonnectedLightColorScheme = lightColorScheme(
    primary = PrimaryLight,
    onPrimary = OnPrimaryLight,
    primaryContainer = PrimaryContainerLight,
    onPrimaryContainer = OnPrimaryContainerLight,
    secondary = SecondaryLight,
    onSecondary = OnSecondaryLight,
    secondaryContainer = SecondaryContainerLight,
    onSecondaryContainer = OnSecondaryContainerLight,
    tertiary = TertiaryLight,
    onTertiary = OnTertiaryLight,
    tertiaryContainer = TertiaryContainerLight,
    onTertiaryContainer = OnTertiaryContainerLight,
    error = ErrorLight,
    onError = OnErrorLight,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight,
    background = BackgroundLight,
    onBackground = OnBackgroundLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    surfaceTint = SurfaceTintLight,
    surfaceDim = SurfaceDimLight,
    surfaceBright = SurfaceBrightLight,
    surfaceContainerLowest = SurfaceContainerLowestLight,
    surfaceContainerLow = SurfaceContainerLowLight,
    surfaceContainer = SurfaceContainerLight,
    surfaceContainerHigh = SurfaceContainerHighLight,
    surfaceContainerHighest = SurfaceContainerHighestLight,
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight,
    inverseSurface = InverseSurfaceLight,
    inverseOnSurface = InverseOnSurfaceLight,
    inversePrimary = InversePrimaryLight,
)

object KonnectedThemeTokens {
    val colors: KonnectedExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalKonnectedColors.current

    val statusColors: KonnectedStatusColors
        @Composable
        @ReadOnlyComposable
        get() = LocalKonnectedStatusColors.current
}

/**
 * Konnected Material 3 theme (Precision Telemetry M3).
 *
 * Dark-first by default to match `konnectedmilon_design_system.md` (deep neutral surfaces
 * `#121316` / `#141218`, `#1F1F23` cards, `#292A2D` sheets, `#0D0E11` dock/transcript,
 * `#005046` active pills, and `#00E5C9` / `#66FFE6` accents).
 */
@Composable
fun KonnectedTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalKonnectedColors provides KonnectedExtendedColors(),
        LocalKonnectedStatusColors provides KonnectedStatusColors(),
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) KonnectedDarkColorScheme else KonnectedLightColorScheme,
            typography = KonnectedTypography,
            shapes = KonnectedShapes,
            content = content,
        )
    }
}
