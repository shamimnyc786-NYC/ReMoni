package com.shamim.remotemonitor.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Semantic telemetry status palette.
 * Synced with konnectedmilon_design_system.md status tokens.
 */
@Immutable
data class KonnectedStatusColors(
    val tailscaleDirect: Color,
    val tailscaleDirectContainer: Color,
    val tailscaleDerp: Color,
    val tailscaleDerpContainer: Color,
    val fallbackActive: Color,
    val fallbackActiveContainer: Color,
    val reconnecting: Color,
    val reconnectingContainer: Color,
    val offline: Color,
    val offlineContainer: Color
)

val DarkStatusColors = KonnectedStatusColors(
    tailscaleDirect = Color(0xFF00E5C9),
    tailscaleDirectContainer = Color(0xFF00391C),
    tailscaleDerp = Color(0xFF00E5FF),
    tailscaleDerpContainer = Color(0xFF004D61),
    fallbackActive = Color(0xFFB45309),
    fallbackActiveContainer = Color(0xFF5C4200),
    reconnecting = Color(0xFFC2410C),
    reconnectingContainer = Color(0xFF634000),
    offline = Color(0xFFB91C1C),
    offlineContainer = Color(0xFF8C1D18)
)

val LightStatusColors = KonnectedStatusColors(
    tailscaleDirect = Color(0xFF15803D),
    tailscaleDirectContainer = Color(0xFFDCFCE7),
    tailscaleDerp = Color(0xFF0369A1),
    tailscaleDerpContainer = Color(0xFFE0F2FE),
    fallbackActive = Color(0xFFB45309),
    fallbackActiveContainer = Color(0xFFFEF3C7),
    reconnecting = Color(0xFFC2410C),
    reconnectingContainer = Color(0xFFFFEDD5),
    offline = Color(0xFFB91C1C),
    offlineContainer = Color(0xFFEEEEEE)
)

val LocalKonnectedStatusColors = staticCompositionLocalOf { DarkStatusColors }

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF18181B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF2A2A2F),
    onPrimaryContainer = Color(0xFFD6E8FF),
    secondary = Color(0xFF2DD4BF),
    onSecondary = Color(0xFF042622),
    secondaryContainer = Color(0xFF123834),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFFA78BFA),
    onTertiary = Color(0xFF1E1042),
    background = Color(0xFF0F1218),
    onBackground = Color(0xFFECF1F9),
    surface = Color(0xFF161B24),
    onSurface = Color(0xFFECF1F9),
    surfaceVariant = Color(0xFF202634),
    onSurfaceVariant = Color(0xFFA3B1C6),
    outline = Color(0xFF343D4F),
    error = Color(0xFFF85149),
    onError = Color(0xFF3B0808)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF00E5C9),
    onPrimary = Color(0xFF061A33),
    primaryContainer = Color(0xFFB8EAFF),
    onPrimaryContainer = Color(0xFF001F28),
    secondary = Color(0xFF2DD4BF),
    onSecondary = Color(0xFF042622),
    secondaryContainer = Color(0xFF123834),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFFA78BFA),
    onTertiary = Color(0xFF1E1042),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFF343D4F),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF)
)

val KonnectedTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun KonnectedTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors

    CompositionLocalProvider(LocalKonnectedStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KonnectedTypography,
            content = content
        )
    }
}

object KonnectedThemeTokens {
    val statusColors: KonnectedStatusColors
        @Composable get() = LocalKonnectedStatusColors.current
}