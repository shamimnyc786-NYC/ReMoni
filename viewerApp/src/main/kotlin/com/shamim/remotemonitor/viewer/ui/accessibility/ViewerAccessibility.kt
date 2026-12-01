package com.shamim.remotemonitor.viewer.ui.accessibility

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.time.Duration.Companion.milliseconds

/**
 * Checks Android's system reduced-motion setting (`ANIMATOR_DURATION_SCALE == 0f`).
 * Safe in Compose previews and JVM tests where `ContentResolver` may be unavailable.
 */
fun isReducedMotionEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
}.getOrDefault(defaultValue = false)

@Composable
fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) { isReducedMotionEnabled(context) }
}

/**
 * Deferred-read accessible pulsing alpha returning [State]`<Float>` so callers can read
 * `.value` inside `Modifier.graphicsLayer { alpha = pulseAlpha.value }` without forcing
 * parent screens to recompose on every display VSync frame.
 * Paced at ~15 Hz so subtle indicator dots do not force 120 FPS window redraws.
 */
@Composable
fun rememberAccessiblePulseAlphaState(
    enabled: Boolean,
    label: String = "status_pulse",
): State<Float> {
    val reducedMotion = rememberReducedMotionEnabled()
    val alphaState = remember(label) { mutableFloatStateOf(1f) }
    LaunchedEffect(enabled, reducedMotion) {
        if (!enabled || reducedMotion) {
            alphaState.floatValue = 1f
            return@LaunchedEffect
        }
        val startMs = SystemClock.uptimeMillis()
        while (true) {
            val elapsedMs = SystemClock.uptimeMillis() - startMs
            // Smooth 1800ms full cycle between 1.0f and 0.35f (matching 900ms reverse tween)
            val phase = (elapsedMs % 1800L) / 1800.0
            alphaState.floatValue = (0.675 + (0.325 * cos(phase * 2.0 * PI))).toFloat()
            delay(66.milliseconds)
        }
    }
    return alphaState
}

/**
 * Accessible pulsing alpha that freezes cleanly at `1f` whenever disabled or when
 * the user has enabled Android's Remove Animations / reduced-motion setting.
 */
@Suppress("unused")
@Composable
fun rememberAccessiblePulseAlpha(
    enabled: Boolean,
    label: String = "status_pulse",
): Float = rememberAccessiblePulseAlphaState(enabled = enabled, label = label).value

/**
 * True when system font scaling is enlarged (>= 1.3x), allowing layouts to reflow
 * multi-column cards and increase line limits to prevent clipping or truncation.
 */
@Composable
fun rememberIsLargeFontScale(): Boolean = LocalDensity.current.fontScale >= 1.3f

/**
 * Accessible live-region semantics for streaming captions and real-time alerts.
 */
@Suppress("unused")
fun androidx.compose.ui.Modifier.liveCaptionSemantics(
    caption: String,
    speaker: String? = null,
): androidx.compose.ui.Modifier = this.semantics {
    liveRegion = LiveRegionMode.Polite
    contentDescription = if (speaker.isNullOrBlank()) {
        "Live caption: $caption"
    } else {
        "Live caption from $speaker: $caption"
    }
}

