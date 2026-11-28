package com.shamim.remotemonitor.viewer.ui.screens.dashboard

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Self-contained Material-style 24dp vector icons for [ViewerDashboardScreen].
 *
 * `viewerApp/build.gradle.kts` does not currently include `material-icons-core` or
 * `material-icons-extended`; defining these vector glyphs directly avoids adding
 * extra Gradle dependencies while keeping crisp scalable iconography.
 */
internal object DashboardIcons {

    private val MaskFill = SolidColor(Color.Black)

    val Sensors: ImageVector by lazy {
        icon("Sensors") {
            // Center dot + concentric signal arcs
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

    val Smartphone: ImageVector by lazy {
        icon("Smartphone") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 3f)
                horizontalLineTo(17f)
                verticalLineTo(21f)
                horizontalLineTo(7f)
                close()
            }
            path(fill = MaskFill) {
                moveTo(12f, 17.2f)
                arcTo(1f, 1f, 0f, true, true, 11.99f, 17.2f)
                close()
            }
        }
    }

    val Dns: ImageVector by lazy {
        icon("Dns") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 4f)
                horizontalLineTo(20f)
                verticalLineTo(10f)
                horizontalLineTo(4f)
                close()
                moveTo(4f, 14f)
                horizontalLineTo(20f)
                verticalLineTo(20f)
                horizontalLineTo(4f)
                close()
            }
            path(fill = MaskFill) {
                moveTo(7.5f, 6.2f)
                arcTo(1f, 1f, 0f, true, true, 7.49f, 6.2f)
                close()
                moveTo(7.5f, 16.2f)
                arcTo(1f, 1f, 0f, true, true, 7.49f, 16.2f)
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
            path(fill = MaskFill) {
                moveTo(12f, 12.5f)
                arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 12.5f)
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

    val Schedule: ImageVector by lazy {
        icon("Schedule") {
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

    val PlayArrow: ImageVector by lazy {
        icon("PlayArrow") {
            path(fill = MaskFill, pathFillType = PathFillType.NonZero) {
                moveTo(8f, 5f)
                verticalLineTo(19f)
                lineTo(19f, 12f)
                close()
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

    val FlashlightOn: ImageVector by lazy {
        icon("FlashlightOn") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(7f, 4f)
                horizontalLineTo(17f)
                verticalLineTo(7f)
                lineTo(15f, 10f)
                verticalLineTo(21f)
                horizontalLineTo(9f)
                verticalLineTo(10f)
                lineTo(7f, 7f)
                close()
                moveTo(12f, 13f)
                verticalLineTo(15f)
            }
        }
    }

    val FlashlightOff: ImageVector by lazy {
        icon("FlashlightOff") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(8f, 4f)
                horizontalLineTo(17f)
                verticalLineTo(7f)
                lineTo(15f, 10f)
                verticalLineTo(12.5f)
                moveTo(15f, 17f)
                verticalLineTo(21f)
                horizontalLineTo(9f)
                verticalLineTo(10f)
                moveTo(3f, 3f)
                lineTo(21f, 21f)
            }
        }
    }

    val VolumeUp: ImageVector by lazy {
        icon("VolumeUp") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 9f)
                horizontalLineTo(8f)
                lineTo(13f, 5f)
                verticalLineTo(19f)
                lineTo(8f, 15f)
                horizontalLineTo(4f)
                close()
                moveTo(16.5f, 8.8f)
                curveTo(18f, 10.3f, 18f, 13.7f, 16.5f, 15.2f)
                moveTo(19f, 6.2f)
                curveTo(21.6f, 9.2f, 21.6f, 14.8f, 19f, 17.8f)
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        icon("VolumeOff") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 9f)
                horizontalLineTo(8f)
                lineTo(13f, 5f)
                verticalLineTo(19f)
                lineTo(8f, 15f)
                horizontalLineTo(4f)
                close()
                moveTo(16.5f, 9.5f)
                lineTo(21f, 14f)
                moveTo(21f, 9.5f)
                lineTo(16.5f, 14f)
            }
        }
    }

    val NightsStay: ImageVector by lazy {
        icon("NightsStay") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(19.5f, 14.8f)
                curveTo(18.5f, 15.2f, 17.4f, 15.4f, 16.3f, 15.4f)
                curveTo(12.2f, 15.4f, 8.8f, 12.1f, 8.8f, 8f)
                curveTo(8.8f, 6.7f, 9.2f, 5.5f, 9.8f, 4.4f)
                curveTo(6.3f, 5.2f, 3.8f, 8.3f, 3.8f, 12f)
                curveTo(3.8f, 16.4f, 7.4f, 20f, 11.8f, 20f)
                curveTo(15.2f, 20f, 18.2f, 17.9f, 19.5f, 14.8f)
                close()
            }
        }
    }

    val ReceiptLong: ImageVector by lazy {
        icon("ReceiptLong") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 3f)
                horizontalLineTo(18f)
                verticalLineTo(21f)
                lineTo(15f, 19.5f)
                lineTo(12f, 21f)
                lineTo(9f, 19.5f)
                lineTo(6f, 21f)
                close()
                moveTo(9f, 8f)
                horizontalLineTo(15f)
                moveTo(9f, 12f)
                horizontalLineTo(15f)
                moveTo(9f, 16f)
                horizontalLineTo(12.5f)
            }
        }
    }

    val CheckCircle: ImageVector by lazy {
        icon("CheckCircle") {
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

    val VerifiedUser: ImageVector by lazy {
        icon("VerifiedUser") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(19f, 6f)
                verticalLineTo(11.5f)
                curveTo(19f, 16.2f, 15.9f, 19.6f, 12f, 21f)
                curveTo(8.1f, 19.6f, 5f, 16.2f, 5f, 11.5f)
                verticalLineTo(6f)
                close()
                moveTo(9f, 12f)
                lineTo(11f, 14f)
                lineTo(15.2f, 9.8f)
            }
        }
    }

    val Info: ImageVector by lazy {
        icon("Info") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 3f)
                arcTo(9f, 9f, 0f, true, true, 11.99f, 3f)
                close()
                moveTo(12f, 11f)
                verticalLineTo(16f)
            }
            path(fill = MaskFill) {
                moveTo(12f, 7.4f)
                arcTo(1f, 1f, 0f, true, true, 11.99f, 7.4f)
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

    val GridView: ImageVector by lazy {
        icon("GridView") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 4f)
                horizontalLineTo(10f)
                verticalLineTo(10f)
                horizontalLineTo(4f)
                close()
                moveTo(14f, 4f)
                horizontalLineTo(20f)
                verticalLineTo(10f)
                horizontalLineTo(14f)
                close()
                moveTo(4f, 14f)
                horizontalLineTo(10f)
                verticalLineTo(20f)
                horizontalLineTo(4f)
                close()
                moveTo(14f, 14f)
                horizontalLineTo(20f)
                verticalLineTo(20f)
                horizontalLineTo(14f)
                close()
            }
        }
    }

    val DeveloperBoard: ImageVector by lazy {
        icon("DeveloperBoard") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(5f, 5f)
                horizontalLineTo(19f)
                verticalLineTo(19f)
                horizontalLineTo(5f)
                close()
                moveTo(9f, 9f)
                horizontalLineTo(15f)
                verticalLineTo(15f)
                horizontalLineTo(9f)
                close()
                moveTo(9f, 2f)
                verticalLineTo(5f)
                moveTo(15f, 2f)
                verticalLineTo(5f)
                moveTo(9f, 19f)
                verticalLineTo(22f)
                moveTo(15f, 19f)
                verticalLineTo(22f)
                moveTo(2f, 9f)
                horizontalLineTo(5f)
                moveTo(2f, 15f)
                horizontalLineTo(5f)
                moveTo(19f, 9f)
                horizontalLineTo(22f)
                moveTo(19f, 15f)
                horizontalLineTo(22f)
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
                moveTo(12f, 19f)
                lineTo(5f, 12f)
                lineTo(12f, 5f)
            }
        }
    }

    val FlipCamera: ImageVector by lazy {
        icon("FlipCamera") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 8f)
                horizontalLineTo(7f)
                lineTo(8.5f, 6f)
                horizontalLineTo(15.5f)
                lineTo(17f, 8f)
                horizontalLineTo(20f)
                verticalLineTo(18f)
                horizontalLineTo(4f)
                close()
                moveTo(9.5f, 13f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.5f, 13f)
                moveTo(14.5f, 13f)
                lineTo(13.5f, 12f)
                moveTo(14.5f, 13f)
                lineTo(15.5f, 12f)
            }
        }
    }

    val PhotoCamera: ImageVector by lazy {
        icon("PhotoCamera") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 8f)
                horizontalLineTo(7.5f)
                lineTo(9f, 6f)
                horizontalLineTo(15f)
                lineTo(16.5f, 8f)
                horizontalLineTo(20f)
                verticalLineTo(18f)
                horizontalLineTo(4f)
                close()
                moveTo(15.2f, 13f)
                arcTo(3.2f, 3.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 8.8f, 13f)
                arcTo(3.2f, 3.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 15.2f, 13f)
            }
        }
    }

    val Mic: ImageVector by lazy {
        icon("Mic") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.5f, 6.5f)
                verticalLineTo(11.5f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 9.5f, 11.5f)
                verticalLineTo(6.5f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 12f, 4f)
                moveTo(6.5f, 11.5f)
                arcTo(5.5f, 5.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.5f, 11.5f)
                moveTo(12f, 17f)
                verticalLineTo(20f)
                moveTo(9f, 20f)
                horizontalLineTo(15f)
            }
        }
    }

    val MicOff: ImageVector by lazy {
        icon("MicOff") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.5f, 6.5f)
                arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.5f, 6.5f)
                verticalLineTo(11f)
                moveTo(12f, 17f)
                verticalLineTo(20f)
                moveTo(9f, 20f)
                horizontalLineTo(15f)
                moveTo(4f, 4f)
                lineTo(20f, 20f)
            }
        }
    }

    val Subtitles: ImageVector by lazy {
        icon("Subtitles") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 6f)
                horizontalLineTo(21f)
                verticalLineTo(18f)
                horizontalLineTo(3f)
                close()
                moveTo(6.5f, 12f)
                horizontalLineTo(10.5f)
                moveTo(13f, 12f)
                horizontalLineTo(17.5f)
                moveTo(6.5f, 15f)
                horizontalLineTo(13.5f)
                moveTo(15.5f, 15f)
                horizontalLineTo(17.5f)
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

    val Link: ImageVector by lazy {
        icon("Link") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10f, 13f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 15f, 13f)
                lineTo(17.5f, 10.5f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 12.5f, 5.5f)
                lineTo(11f, 7f)
                moveTo(14f, 11f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 9f, 11f)
                lineTo(6.5f, 13.5f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, 11.5f, 18.5f)
                lineTo(13f, 17f)
            }
        }
    }

    val Radar: ImageVector by lazy {
        icon("Radar") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20f, 12f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4f, 12f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 20f, 12f)
                moveTo(16f, 12f)
                arcTo(4f, 4f, 0f, isMoreThanHalf = true, isPositiveArc = true, 8f, 12f)
                arcTo(4f, 4f, 0f, isMoreThanHalf = true, isPositiveArc = true, 16f, 12f)
                moveTo(12f, 12f)
                lineTo(17.5f, 6.5f)
            }
        }
    }

    val Translate: ImageVector by lazy {
        icon("Translate") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                horizontalLineTo(12f)
                moveTo(8f, 4f)
                verticalLineTo(6f)
                moveTo(10.5f, 6f)
                curveTo(10f, 9.5f, 7.5f, 12f, 4.5f, 13.5f)
                moveTo(6f, 8.5f)
                curveTo(7.2f, 10.2f, 9f, 11.8f, 11f, 13f)
                moveTo(13f, 19f)
                lineTo(16.5f, 10.5f)
                lineTo(20f, 19f)
                moveTo(14.3f, 16f)
                horizontalLineTo(18.7f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(8f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 15.5f, 8f)
                verticalLineTo(11f)
            }
        }
    }

    val RotateRight: ImageVector by lazy {
        icon("RotateRight") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 12f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = true, 14f, 5.3f)
                moveTo(14f, 3f)
                lineTo(17f, 5.5f)
                lineTo(14f, 8f)
            }
        }
    }

    val Hub: ImageVector by lazy {
        icon("Hub") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14f, 12f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 10f, 12f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 14f, 12f)
                moveTo(12f, 10f)
                verticalLineTo(5f)
                moveTo(10.3f, 13f)
                lineTo(6f, 16.5f)
                moveTo(13.7f, 13f)
                lineTo(18f, 16.5f)
            }
        }
    }

    val Key: ImageVector by lazy {
        icon("Key") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11f, 12f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4f, 12f)
                arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11f, 12f)
                moveTo(11f, 12f)
                horizontalLineTo(20f)
                moveTo(17f, 12f)
                verticalLineTo(15f)
                moveTo(20f, 12f)
                verticalLineTo(15f)
            }
        }
    }

    val RecordDot: ImageVector by lazy {
        icon("RecordDot") {
            path(fill = MaskFill) {
                moveTo(18f, 12f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = true, isPositiveArc = true, 6f, 12f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = true, isPositiveArc = true, 18f, 12f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val SwapHoriz: ImageVector by lazy {
        icon("SwapHoriz") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 9f)
                horizontalLineTo(19f)
                moveTo(15f, 5f)
                lineTo(19f, 9f)
                lineTo(15f, 13f)
                moveTo(19f, 15f)
                horizontalLineTo(5f)
                moveTo(9f, 11f)
                lineTo(5f, 15f)
                lineTo(9f, 19f)
            }
        }
    }

    val Lan: ImageVector by lazy {
        icon("Lan") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 4f)
                horizontalLineTo(15f)
                verticalLineTo(9f)
                horizontalLineTo(9f)
                close()
                moveTo(3f, 15f)
                horizontalLineTo(9f)
                verticalLineTo(20f)
                horizontalLineTo(3f)
                close()
                moveTo(15f, 15f)
                horizontalLineTo(21f)
                verticalLineTo(20f)
                horizontalLineTo(15f)
                close()
                moveTo(12f, 9f)
                verticalLineTo(12f)
                moveTo(6f, 12f)
                horizontalLineTo(18f)
                moveTo(6f, 12f)
                verticalLineTo(15f)
                moveTo(18f, 12f)
                verticalLineTo(15f)
            }
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                verticalLineTo(15f)
                moveTo(7.5f, 10.5f)
                lineTo(12f, 15f)
                lineTo(16.5f, 10.5f)
                moveTo(5f, 19f)
                horizontalLineTo(19f)
            }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            path(fill = MaskFill) {
                moveTo(7f, 5f)
                horizontalLineTo(10.5f)
                verticalLineTo(19f)
                horizontalLineTo(7f)
                close()
                moveTo(13.5f, 5f)
                horizontalLineTo(17f)
                verticalLineTo(19f)
                horizontalLineTo(13.5f)
                close()
            }
        }
    }

    val NotificationsActive: ImageVector by lazy {
        icon("NotificationsActive") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                curveTo(8.7f, 4f, 6.5f, 6.5f, 6.5f, 9.8f)
                verticalLineTo(14.5f)
                lineTo(5f, 17f)
                horizontalLineTo(19f)
                lineTo(17.5f, 14.5f)
                verticalLineTo(9.8f)
                curveTo(17.5f, 6.5f, 15.3f, 4f, 12f, 4f)
                close()
                moveTo(10f, 19.5f)
                curveTo(10.5f, 20.5f, 13.5f, 20.5f, 14f, 19.5f)
            }
        }
    }

    val Snooze: ImageVector by lazy {
        icon("Snooze") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = false, 20f, 12f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 12f, 4f)
                moveTo(9.5f, 9.5f)
                horizontalLineTo(14.5f)
                lineTo(9.5f, 14.5f)
                horizontalLineTo(14.5f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.5f, 6f)
                lineTo(15.5f, 12f)
                lineTo(9.5f, 18f)
            }
        }
    }

    val RestartAlt: ImageVector by lazy {
        icon("RestartAlt") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18f, 12f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = true, isPositiveArc = true, 12f, 6f)
                moveTo(12f, 3.5f)
                lineTo(15f, 6f)
                lineTo(12f, 8.5f)
            }
        }
    }

    val Terminal: ImageVector by lazy {
        icon("Terminal") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                horizontalLineTo(20f)
                verticalLineTo(18f)
                horizontalLineTo(4f)
                close()
                moveTo(7.5f, 10f)
                lineTo(10.5f, 12.5f)
                lineTo(7.5f, 15f)
                moveTo(12.5f, 15f)
                horizontalLineTo(16.5f)
            }
        }
    }

    val Share: ImageVector by lazy {
        icon("Share") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(16f, 6f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 20f, 6f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 16f, 6f)
                moveTo(4f, 12f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 8f, 12f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4f, 12f)
                moveTo(16f, 18f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 20f, 18f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 16f, 18f)
                moveTo(8f, 11f)
                lineTo(16f, 7f)
                moveTo(8f, 13f)
                lineTo(16f, 17f)
            }
        }
    }

    val Favorite: ImageVector by lazy {
        icon("Favorite") {
            path(fill = MaskFill) {
                moveTo(12f, 20.5f)
                lineTo(10.55f, 19.18f)
                curveTo(5.4f, 14.52f, 2f, 11.42f, 2f, 7.65f)
                curveTo(2f, 4.55f, 4.42f, 2.2f, 7.5f, 2.2f)
                curveTo(9.24f, 2.2f, 10.91f, 3.01f, 12f, 4.29f)
                curveTo(13.09f, 3.01f, 14.76f, 2.2f, 16.5f, 2.2f)
                curveTo(19.58f, 2.2f, 22f, 4.55f, 22f, 7.65f)
                curveTo(22f, 11.42f, 18.6f, 14.52f, 13.45f, 19.18f)
                close()
            }
        }
    }

    val LockOpen: ImageVector by lazy {
        icon("LockOpen") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(9f, 11f)
                verticalLineTo(7.5f)
                curveTo(9f, 5.2f, 11f, 4f, 13f, 4.3f)
                curveTo(14.5f, 4.5f, 15.3f, 5.6f, 15.5f, 7f)
            }
        }
    }

    val GraphicEq: ImageVector by lazy {
        icon("GraphicEq") {
            path(
                stroke = MaskFill,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 10f)
                verticalLineTo(14f)
                moveTo(8f, 6f)
                verticalLineTo(18f)
                moveTo(12f, 3f)
                verticalLineTo(21f)
                moveTo(16f, 7f)
                verticalLineTo(17f)
                moveTo(20f, 10f)
                verticalLineTo(14f)
            }
        }
    }

    val Refresh: ImageVector get() = RestartAlt
    val ClosedCaption: ImageVector get() = Subtitles

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()
}
