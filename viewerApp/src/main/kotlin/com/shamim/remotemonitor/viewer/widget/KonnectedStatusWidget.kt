package com.shamim.remotemonitor.viewer.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.color.ColorProvider
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.shamim.remotemonitor.viewer.ConnectionStatus
import com.shamim.remotemonitor.viewer.R
import com.shamim.remotemonitor.viewer.ViewerMainActivity
import com.shamim.remotemonitor.viewer.ViewerUiState
import java.util.Locale

/**
 * Stitch `quick_status_widget_4x2` Jetpack Glance 4×2 Home Screen Widget.
 *
 * Uses `#1B1B1F` surface, `#3F4947` outer border, `ONLINE • 8765` pill on `#00E5C9`,
 * 3 compact monospace telemetry chips (`Battery`, `Thermal`, `Motion`) on `#0D0E11`,
 * and a `48.dp` full-width `Live View` deep-link button.
 *
 * Zero bitmaps are embedded, keeping IPC memory well within Android 17 (API 37) limits.
 */
class KonnectedStatusWidget : GlanceAppWidget() {

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            DpSize(250.dp, 110.dp),
            DpSize(340.dp, 150.dp),
        ),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val hostName = prefs[KEY_HOST_NAME] ?: "Studio Milon"
            val online = prefs[KEY_ONLINE] ?: false
            val port = prefs[KEY_PORT] ?: 8765
            val battery = prefs[KEY_BATTERY] ?: "--%"
            val thermal = prefs[KEY_THERMAL] ?: "--°C"
            val lastMotion = prefs[KEY_LAST_MOTION] ?: "Idle"
            val hostAddress = prefs[KEY_HOST_ADDRESS].orEmpty()

            QuickStatusWidgetContent(
                context = context,
                hostName = hostName,
                online = online,
                port = port,
                battery = battery,
                thermal = thermal,
                lastMotion = lastMotion,
                hostAddress = hostAddress,
            )
        }
    }

    override fun onCompositionError(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        throwable: Throwable,
    ) {
        Log.e(TAG, "Widget composition error for id=$appWidgetId: ${throwable.message}", throwable)
        val fallback = RemoteViews(context.packageName, R.layout.widget_konnected_error_fallback)
        runCatching {
            AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, fallback)
        }
    }

    companion object {
        private const val TAG = "KonnectedStatusWidget"

        val KEY_HOST_NAME = stringPreferencesKey("host_name")
        val KEY_ONLINE = booleanPreferencesKey("online")
        val KEY_PORT = intPreferencesKey("port")
        val KEY_BATTERY = stringPreferencesKey("battery")
        val KEY_THERMAL = stringPreferencesKey("thermal")
        val KEY_LAST_MOTION = stringPreferencesKey("last_motion")
        val KEY_HOST_ADDRESS = stringPreferencesKey("host_address")
        val KEY_UPDATED_MS = longPreferencesKey("updated_ms")
    }
}

@Composable
private fun QuickStatusWidgetContent(
    context: Context,
    hostName: String,
    online: Boolean,
    port: Int,
    battery: String,
    thermal: String,
    lastMotion: String,
    hostAddress: String,
) {
    val widgetBorder = Color(0xFF3F4947)
    val widgetSurface = Color(0xFF1B1B1F)
    val dockSurface = Color(0xFF0D0E11)
    val tealCta = Color(0xFF00E5C9)
    val onTealCta = Color(0xFF003830)
    val tealConfidence = Color(0xFF70FFE5)
    val navPillActive = Color(0xFF005046)
    val navIconActive = Color(0xFF66FFE6)
    val onSurface = Color(0xFFE6E0E9)
    val onSurfaceVariant = Color(0xFFCAC4D0)
    val offlinePillBg = Color(0xFF344B48)

    val liveIntent = Intent(context, ViewerMainActivity::class.java).apply {
        action = ViewerMainActivity.ACTION_WIDGET_LIVE_VIEW
        putExtra(ViewerMainActivity.EXTRA_OPEN_LIVE_VIEW, true)
        if (hostAddress.isNotBlank()) {
            putExtra(ViewerMainActivity.EXTRA_HOST, hostAddress.substringBefore(":"))
            putExtra(ViewerMainActivity.EXTRA_PORT, port)
        }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    // Outer 1.dp #3F4947 border frame
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(widgetBorder)
            .cornerRadius(24.dp)
            .padding(1.dp),
    ) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(widgetSurface)
                .cornerRadius(23.dp)
                .padding(14.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            // Top Row: Host Name + ONLINE • 8765 pill
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .clickable(actionRunCallback<RefreshQuickStatusAction>()),
                verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
                Box(
                    modifier = GlanceModifier
                        .width(28.dp)
                        .height(28.dp)
                        .background(navPillActive)
                        .cornerRadius(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "●",
                        style = TextStyle(
                            color = ColorProvider(day = navIconActive, night = navIconActive),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Spacer(modifier = GlanceModifier.width(8.dp))
                Text(
                    text = hostName,
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(day = onSurface, night = onSurface),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .background(if (online) tealCta else offlinePillBg)
                        .cornerRadius(14.dp)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val pillTextColor = if (online) onTealCta else onSurface
                    Text(
                        text = if (online) "ONLINE • $port" else "STANDBY • $port",
                        maxLines = 1,
                        style = TextStyle(
                            color = ColorProvider(day = pillTextColor, night = pillTextColor),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }

            Spacer(modifier = GlanceModifier.height(10.dp))

            // Middle Row: Three Compact Monospace Telemetry Chips
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
                WidgetTelemetryChip(
                    label = "Battery",
                    value = battery,
                    valueColor = onSurface,
                    labelColor = onSurfaceVariant,
                    chipBg = dockSurface,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                WidgetTelemetryChip(
                    label = "Thermal",
                    value = thermal,
                    valueColor = tealConfidence,
                    labelColor = onSurfaceVariant,
                    chipBg = dockSurface,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                WidgetTelemetryChip(
                    label = "Motion",
                    value = lastMotion,
                    valueColor = onSurface,
                    labelColor = onSurfaceVariant,
                    chipBg = dockSurface,
                    modifier = GlanceModifier.defaultWeight(),
                )
            }

            Spacer(modifier = GlanceModifier.height(10.dp))

            // Bottom 48.dp Full-Width #00E5C9 Live View Deep-Link CTA
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(tealCta)
                    .cornerRadius(24.dp)
                    .clickable(actionStartActivity(liveIntent)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "▶  Live View",
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(day = onTealCta, night = onTealCta),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}

@Composable
private fun WidgetTelemetryChip(
    label: String,
    value: String,
    valueColor: Color,
    labelColor: Color,
    chipBg: Color,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(
        modifier = modifier
            .background(chipBg)
            .cornerRadius(10.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            maxLines = 1,
            style = TextStyle(
                color = ColorProvider(day = labelColor, night = labelColor),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
        Text(
            text = value,
            maxLines = 1,
            style = TextStyle(
                color = ColorProvider(day = valueColor, night = valueColor),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            ),
        )
    }
}

class RefreshQuickStatusAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        KonnectedStatusWidget().update(context, glanceId)
    }
}

class KonnectedStatusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = KonnectedStatusWidget()
}

object QuickStatusWidgetUpdater {
    private const val TAG = "QuickStatusWidgetUpdater"

    suspend fun pushState(context: Context, state: ViewerUiState) {
        runCatching {
            val appContext = context.applicationContext
            val manager = GlanceAppWidgetManager(appContext)
            val glanceIds = manager.getGlanceIds(KonnectedStatusWidget::class.java)
            if (glanceIds.isEmpty()) return

            val telemetry = state.telemetry
            val hostName = telemetry?.deviceName?.ifBlank { null } ?: "Studio Milon"
            val online = state.connectionStatus == ConnectionStatus.CONNECTED
            val port = state.connectedAddress.substringAfter(":", "").toIntOrNull()
                ?: state.hostPortInput.toIntOrNull()
                ?: 8765
            val battery = telemetry?.let { "${it.batteryPercent}%" } ?: "--%"
            val thermal = telemetry?.let {
                String.format(Locale.US, "%.1f°C", it.batteryTempC)
            } ?: "--°C"
            val lastMotionEvent = state.monitorEvents.firstOrNull()
            val lastMotion = when {
                telemetry?.motionDetected == true -> "Active"
                lastMotionEvent != null && lastMotionEvent.timestampMs > 0L -> {
                    val ageMin =
                        ((System.currentTimeMillis() - lastMotionEvent.timestampMs) / 60_000L)
                            .coerceAtLeast(0L)
                    if (ageMin == 0L) "Just now" else "${ageMin}m ago"
                }

                else -> "Clear"
            }

            val widget = KonnectedStatusWidget()
            for (glanceId in glanceIds) {
                updateAppWidgetState(appContext, glanceId) { prefs ->
                    prefs[KonnectedStatusWidget.KEY_HOST_NAME] = hostName
                    prefs[KonnectedStatusWidget.KEY_ONLINE] = online
                    prefs[KonnectedStatusWidget.KEY_PORT] = port
                    prefs[KonnectedStatusWidget.KEY_BATTERY] = battery
                    prefs[KonnectedStatusWidget.KEY_THERMAL] = thermal
                    prefs[KonnectedStatusWidget.KEY_LAST_MOTION] = lastMotion
                    prefs[KonnectedStatusWidget.KEY_HOST_ADDRESS] = state.connectedAddress
                    prefs[KonnectedStatusWidget.KEY_UPDATED_MS] = System.currentTimeMillis()
                }
                widget.update(appContext, glanceId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Widget sync skipped: ${err.message}")
        }
    }
}
