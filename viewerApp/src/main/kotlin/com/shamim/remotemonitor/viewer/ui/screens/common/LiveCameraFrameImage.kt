package com.shamim.remotemonitor.viewer.ui.screens.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Isolated 30 FPS camera frame renderer.
 *
 * Collects [cameraFrameFlow] strictly inside a leaf composable so 30 FPS decoded frames
 * never trigger recomposition of surrounding screens, scaffolds, cards, or HUD overlays.
 * [overlayContent] only recomposes when frame dimensions (or availability) change.
 */
@Composable
fun LiveCameraViewport(
    cameraFrameFlow: StateFlow<ImageBitmap?>?,
    fallbackFrame: ImageBitmap?,
    contentDescription: String,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    rotationDeg: Int = 0,
    overlayContent: @Composable BoxScope.(frameWidth: Int, frameHeight: Int) -> Unit = { _, _ -> },
    emptyContent: @Composable BoxScope.() -> Unit = {},
) {
    val dimensionsFlow = remember(cameraFrameFlow) {
        cameraFrameFlow?.map { bmp ->
            if (bmp == null) 0L else (bmp.width.toLong() shl 32) or (bmp.height.toLong() and 0xFFFFFFFFL)
        }?.distinctUntilChanged()
    }
    val packedDims: Long = if (dimensionsFlow != null) {
        val v by dimensionsFlow.collectAsStateWithLifecycle(initialValue = 0L)
        v
    } else if (fallbackFrame != null) {
        (fallbackFrame.width.toLong() shl 32) or (fallbackFrame.height.toLong() and 0xFFFFFFFFL)
    } else {
        0L
    }

    val frameW = (packedDims ushr 32).toInt()
    val frameH = (packedDims and 0xFFFFFFFFL).toInt()

    Box(modifier = modifier) {
        if ((frameW > 0) && (frameH > 0)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = rotationDeg.toFloat() },
            ) {
                LiveCameraBitmapLeaf(
                    cameraFrameFlow = cameraFrameFlow,
                    fallbackFrame = fallbackFrame,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                )
                overlayContent(frameW, frameH)
            }
        } else {
            emptyContent()
        }
    }
}

@Composable
fun LiveCameraBitmapLeaf(
    cameraFrameFlow: StateFlow<ImageBitmap?>?,
    fallbackFrame: ImageBitmap?,
    contentDescription: String,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    val frame = if (cameraFrameFlow != null) {
        val collected by cameraFrameFlow.collectAsStateWithLifecycle()
        collected ?: fallbackFrame
    } else {
        fallbackFrame
    }
    frame?.let {
        Image(
            bitmap = it,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )
    }
}
