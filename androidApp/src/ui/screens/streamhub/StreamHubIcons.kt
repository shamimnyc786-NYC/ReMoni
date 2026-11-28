package com.shamim.remotemonitor.ui.screens.streamhub

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Self-contained Material-style 24dp vector icons for [StreamHubScreen].
 *
 * `androidApp/build.gradle.kts` does not currently include `material-icons-extended`.
 */
internal object StreamHubIcons {

    private val MaskFill = SolidColor(Color.Black)

    val ArrowBack: ImageVector by lazy {
        icon("ArrowBack") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 12f)
                horizontalLineTo(5f)
                moveTo(11f, 6f)
                lineTo(5f, 12f)
                lineTo(11f, 18f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 8.5f)
                arcTo(3.5f, 3.5f, 0f, true, true, 11.99f, 8.5f)
                close()
                moveTo(12f, 2.5f)
                verticalLineTo(5f)
                moveTo(12f, 19f)
                verticalLineTo(21.5f)
                moveTo(2.5f, 12f)
                horizontalLineTo(5f)
                moveTo(19f, 12f)
                horizontalLineTo(21.5f)
                moveTo(5.3f, 5.3f)
                lineTo(7.1f, 7.1f)
                moveTo(16.9f, 16.9f)
                lineTo(18.7f, 18.7f)
                moveTo(18.7f, 5.3f)
                lineTo(16.9f, 7.1f)
                moveTo(7.1f, 16.9f)
                lineTo(5.3f, 18.7f)
            }
        }
    }

    val Person: ImageVector by lazy {
        icon("Person") {
            path(fill = MaskFill) {
                moveTo(12f, 12f)
                curveTo(14.21f, 12f, 16f, 10.21f, 16f, 8f)
                curveTo(16f, 5.79f, 14.21f, 4f, 12f, 4f)
                curveTo(9.79f, 4f, 8f, 5.79f, 8f, 8f)
                curveTo(8f, 10.21f, 9.79f, 12f, 12f, 12f)
                close()
                moveTo(12f, 14f)
                curveTo(9.33f, 14f, 4f, 15.34f, 4f, 18f)
                verticalLineTo(20f)
                horizontalLineTo(20f)
                verticalLineTo(18f)
                curveTo(20f, 15.34f, 14.67f, 14f, 12f, 14f)
                close()
            }
        }
    }

    val Verified: ImageVector by lazy {
        icon("Verified") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                arcTo(9f, 9f, 0f, true, true, 11.99f, 3f)
                close()
                moveTo(8.5f, 12.2f)
                lineTo(10.8f, 14.5f)
                lineTo(15.8f, 9.5f)
            }
        }
    }

    val Timelapse: ImageVector by lazy {
        icon("Timelapse") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                arcTo(9f, 9f, 0f, true, true, 11.99f, 3f)
                close()
                moveTo(12f, 7f)
                verticalLineTo(12f)
                lineTo(15.5f, 14f)
            }
        }
    }

    val Speed: ImageVector by lazy {
        icon("Speed") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4.2f, 17f)
                curveTo(3.4f, 15.6f, 3f, 13.9f, 3f, 12.2f)
                curveTo(3f, 7.2f, 7f, 3.2f, 12f, 3.2f)
                curveTo(17f, 3.2f, 21f, 7.2f, 21f, 12.2f)
                curveTo(21f, 13.9f, 20.6f, 15.6f, 19.8f, 17f)
                moveTo(12f, 14f)
                lineTo(16.5f, 9.5f)
            }
        }
    }

    val Power: ImageVector by lazy {
        icon("Power") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 3f)
                verticalLineTo(11f)
                moveTo(7.2f, 6.2f)
                curveTo(4.6f, 8.1f, 3.5f, 11.4f, 4.6f, 14.6f)
                curveTo(5.7f, 17.8f, 8.7f, 20f, 12f, 20f)
                curveTo(15.3f, 20f, 18.3f, 17.8f, 19.4f, 14.6f)
                curveTo(20.5f, 11.4f, 19.4f, 8.1f, 16.8f, 6.2f)
            }
        }
    }

    val Videocam: ImageVector by lazy {
        icon("Videocam") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 7f)
                horizontalLineTo(15f)
                verticalLineTo(17f)
                horizontalLineTo(3f)
                close()
                moveTo(15f, 10.5f)
                lineTo(21f, 7.5f)
                verticalLineTo(16.5f)
                lineTo(15f, 13.5f)
                close()
            }
        }
    }

    val Mic: ImageVector by lazy {
        icon("Mic") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 6f)
                arcTo(3f, 3f, 0f, false, true, 15f, 6f)
                verticalLineTo(11f)
                arcTo(3f, 3f, 0f, false, true, 9f, 11f)
                close()
                moveTo(6f, 11f)
                curveTo(6f, 14.3f, 8.7f, 17f, 12f, 17f)
                curveTo(15.3f, 17f, 18f, 14.3f, 18f, 11f)
                moveTo(12f, 17f)
                verticalLineTo(21f)
                moveTo(9f, 21f)
                horizontalLineTo(15f)
            }
        }
    }

    val ScreenShare: ImageVector by lazy {
        icon("ScreenShare") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 5f)
                horizontalLineTo(21f)
                verticalLineTo(16f)
                horizontalLineTo(3f)
                close()
                moveTo(8f, 20f)
                horizontalLineTo(16f)
                moveTo(12f, 16f)
                verticalLineTo(20f)
            }
        }
    }

    val MonitorHeart: ImageVector by lazy {
        icon("MonitorHeart") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 12f)
                horizontalLineTo(7f)
                lineTo(9.5f, 6.5f)
                lineTo(13.5f, 17.5f)
                lineTo(16f, 12f)
                horizontalLineTo(21f)
            }
        }
    }

    val Tune: ImageVector by lazy {
        icon("Tune") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 7f)
                horizontalLineTo(10f)
                moveTo(14f, 7f)
                horizontalLineTo(20f)
                moveTo(10f, 5f)
                verticalLineTo(9f)
                moveTo(4f, 12f)
                horizontalLineTo(14f)
                moveTo(18f, 12f)
                horizontalLineTo(20f)
                moveTo(14f, 10f)
                verticalLineTo(14f)
                moveTo(4f, 17f)
                horizontalLineTo(8f)
                moveTo(12f, 17f)
                horizontalLineTo(20f)
                moveTo(8f, 15f)
                verticalLineTo(19f)
            }
        }
    }

    val Thermostat: ImageVector by lazy {
        icon("Thermostat") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14f, 14.76f)
                verticalLineTo(5f)
                arcTo(2f, 2f, 0f, false, false, 10f, 5f)
                verticalLineTo(14.76f)
                arcTo(3.5f, 3.5f, 0f, true, false, 14f, 14.76f)
                close()
            }
        }
    }

    val BatteryCharging: ImageVector by lazy {
        icon("BatteryCharging") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 3f)
                horizontalLineTo(15f)
                moveTo(7f, 5.5f)
                horizontalLineTo(17f)
                verticalLineTo(21f)
                horizontalLineTo(7f)
                close()
            }
            path(fill = MaskFill) {
                moveTo(13f, 8f)
                lineTo(9.5f, 14f)
                horizontalLineTo(12f)
                lineTo(11f, 18.5f)
                lineTo(14.5f, 12.5f)
                horizontalLineTo(12f)
                close()
            }
        }
    }

    val NetworkCheck: ImageVector by lazy {
        icon("NetworkCheck") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(2.5f, 9f)
                curveTo(7.8f, 4.3f, 16.2f, 4.3f, 21.5f, 9f)
                moveTo(6f, 12.8f)
                curveTo(9.3f, 9.8f, 14.7f, 9.8f, 18f, 12.8f)
                moveTo(9.5f, 16.3f)
                curveTo(10.9f, 15.1f, 13.1f, 15.1f, 14.5f, 16.3f)
            }
            path(fill = MaskFill) {
                moveTo(12f, 18.6f)
                arcTo(1.3f, 1.3f, 0f, true, true, 11.99f, 18.6f)
                close()
            }
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(7.5f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 7.5f)
                verticalLineTo(11f)
            }
        }
    }

    val Sync: ImageVector by lazy {
        icon("Sync") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 9f)
                curveTo(17.9f, 5.9f, 15f, 4f, 11.8f, 4f)
                curveTo(8.4f, 4f, 5.5f, 6.2f, 4.4f, 9.3f)
                moveTo(19f, 4.5f)
                verticalLineTo(9f)
                horizontalLineTo(14.5f)
                moveTo(5f, 15f)
                curveTo(6.1f, 18.1f, 9f, 20f, 12.2f, 20f)
                curveTo(15.6f, 20f, 18.5f, 17.8f, 19.6f, 14.7f)
                moveTo(5f, 19.5f)
                verticalLineTo(15f)
                horizontalLineTo(9.5f)
            }
        }
    }

    val Hub: ImageVector by lazy {
        icon("Hub") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 10f)
                arcTo(2f, 2f, 0f, true, true, 11.99f, 10f)
                close()
                moveTo(12f, 5f)
                verticalLineTo(10f)
                moveTo(10.3f, 13.2f)
                lineTo(6f, 17f)
                moveTo(13.7f, 13.2f)
                lineTo(18f, 17f)
            }
            path(fill = MaskFill) {
                moveTo(12f, 3.5f)
                arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 3.5f)
                close()
                moveTo(5.5f, 16.5f)
                arcTo(1.5f, 1.5f, 0f, true, true, 5.49f, 16.5f)
                close()
                moveTo(18.5f, 16.5f)
                arcTo(1.5f, 1.5f, 0f, true, true, 18.49f, 16.5f)
                close()
            }
        }
    }

    val Router: ImageVector by lazy {
        icon("Router") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(3f, 14f)
                horizontalLineTo(21f)
                verticalLineTo(20f)
                horizontalLineTo(3f)
                close()
                moveTo(17f, 14f)
                verticalLineTo(9f)
                moveTo(14.5f, 7.2f)
                curveTo(15.9f, 5.8f, 18.1f, 5.8f, 19.5f, 7.2f)
                moveTo(7f, 17f)
                horizontalLineTo(7.1f)
                moveTo(10.5f, 17f)
                horizontalLineTo(10.6f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 9f)
                horizontalLineTo(19f)
                verticalLineTo(20f)
                horizontalLineTo(9f)
                close()
                moveTo(5f, 15f)
                verticalLineTo(5f)
                horizontalLineTo(15f)
            }
        }
    }

    val Translate: ImageVector by lazy {
        icon("Translate") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                horizontalLineTo(13f)
                moveTo(8.5f, 4f)
                verticalLineTo(6f)
                moveTo(11f, 6f)
                curveTo(10.5f, 10.2f, 8f, 13.5f, 4.5f, 15.5f)
                moveTo(6.5f, 9.5f)
                curveTo(7.8f, 11.4f, 9.8f, 13.2f, 12f, 14.5f)
                moveTo(13.5f, 19f)
                lineTo(16.8f, 10.5f)
                lineTo(20f, 19f)
                moveTo(14.7f, 16.5f)
                horizontalLineTo(18.9f)
            }
        }
    }

    val Fullscreen: ImageVector by lazy {
        icon("Fullscreen") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 9f)
                verticalLineTo(4f)
                horizontalLineTo(9f)
                moveTo(15f, 4f)
                horizontalLineTo(20f)
                verticalLineTo(9f)
                moveTo(20f, 15f)
                verticalLineTo(20f)
                horizontalLineTo(15f)
                moveTo(9f, 20f)
                horizontalLineTo(4f)
                verticalLineTo(15f)
            }
        }
    }

    val Terminal: ImageVector by lazy {
        icon("Terminal") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                horizontalLineTo(20f)
                verticalLineTo(19f)
                horizontalLineTo(4f)
                close()
                moveTo(8f, 10f)
                lineTo(10.5f, 12.2f)
                lineTo(8f, 14.5f)
                moveTo(12.5f, 14.5f)
                horizontalLineTo(16f)
            }
        }
    }

    val Sensors: ImageVector by lazy {
        icon("Sensors") {
            path(fill = MaskFill) {
                moveTo(12f, 10f)
                arcTo(2f, 2f, 0f, true, true, 11.99f, 10f)
                close()
            }
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(8.5f, 8.5f)
                curveTo(6.6f, 10.4f, 6.6f, 13.6f, 8.5f, 15.5f)
                moveTo(15.5f, 8.5f)
                curveTo(17.4f, 10.4f, 17.4f, 13.6f, 15.5f, 15.5f)
                moveTo(5.7f, 5.7f)
                curveTo(2.3f, 9.1f, 2.3f, 14.9f, 5.7f, 18.3f)
                moveTo(18.3f, 5.7f)
                curveTo(21.7f, 9.1f, 21.7f, 14.9f, 18.3f, 18.3f)
            }
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()
}
