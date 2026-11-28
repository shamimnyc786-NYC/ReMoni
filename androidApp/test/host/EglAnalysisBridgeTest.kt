package com.shamim.remotemonitor.host

import org.junit.Assert.assertEquals
import org.junit.Test

class EglAnalysisBridgeTest {

    @Test
    fun testComputeMatchedAnalysisSize_landscape() {
        val (w, h) = EglAnalysisBridge.computeMatchedAnalysisSize(1280, 720, 480)
        assertEquals(480, w)
        assertEquals(270, h)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    @Test
    fun testComputeMatchedAnalysisSize_portrait() {
        val (w, h) = EglAnalysisBridge.computeMatchedAnalysisSize(720, 1280, 480)
        assertEquals(270, w)
        assertEquals(480, h)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    @Test
    fun testChooseSupportedYuvSize_snapsToHdNeverCif() {
        val galaxyA56Sizes = listOf(
            4000 to 3000,
            1920 to 1080,
            1440 to 1080,
            1280 to 720,
            960 to 720,
            720 to 480,
            640 to 480,
            352 to 288,
            320 to 240,
        )
        // Med target (1280x720) -> exact 1280x720
        assertEquals(1280 to 720, CameraStreamer.chooseSupportedYuvSize(galaxyA56Sizes, 1280, 720))
        // Low target (960x540) when 960x540 isn't listed -> snaps to 960x720 (4:3 HD), never 352x288
        assertEquals(960 to 720, CameraStreamer.chooseSupportedYuvSize(galaxyA56Sizes, 960, 540))
        // High target (1920x1080) -> exact 1920x1080
        assertEquals(
            1920 to 1080,
            CameraStreamer.chooseSupportedYuvSize(galaxyA56Sizes, 1920, 1080),
        )
        // Even with smaller target, skips CIF 352x288 in favor of VGA/HD
        assertEquals(640 to 480, CameraStreamer.chooseSupportedYuvSize(galaxyA56Sizes, 540, 404))
    }

    @Test
    fun testMapAnalysisBoxToNormalized_matchingAspect() {
        val mapped = EglAnalysisBridge.mapAnalysisBoxToNormalized(
            left = 48f,
            top = 36f,
            right = 432f,
            bottom = 324f,
            analysisWidth = 480,
            analysisHeight = 360,
            encoderWidth = 1280,
            encoderHeight = 960,
        )
        assertEquals(0.1f, mapped.left, 0.01f)
        assertEquals(0.1f, mapped.top, 0.01f)
        assertEquals(0.9f, mapped.right, 0.01f)
        assertEquals(0.9f, mapped.bottom, 0.01f)
    }

    @Test
    fun testMapAnalysisBoxToNormalized_differentAspectCenterCrop() {
        val mapped = EglAnalysisBridge.mapAnalysisBoxToNormalized(
            left = 0f,
            top = 0f,
            right = 480f,
            bottom = 360f,
            analysisWidth = 480,
            analysisHeight = 360,
            encoderWidth = 1280,
            encoderHeight = 720,
        )
        assertEquals(0.125f, mapped.left, 0.01f)
        assertEquals(0f, mapped.top, 0.01f)
        assertEquals(0.875f, mapped.right, 0.01f)
        assertEquals(1f, mapped.bottom, 0.01f)
    }

    @Test
    fun testMapAnalysisBoxToNormalized_outOfBoundsClamping() {
        val mapped = EglAnalysisBridge.mapAnalysisBoxToNormalized(
            left = -1000f,
            top = -1000f,
            right = 2000f,
            bottom = 2000f,
            analysisWidth = 480,
            analysisHeight = 360,
            encoderWidth = 1280,
            encoderHeight = 720,
        )
        assertEquals(0f, mapped.left, 0.001f)
        assertEquals(0f, mapped.top, 0.001f)
        assertEquals(1f, mapped.right, 0.001f)
        assertEquals(1f, mapped.bottom, 0.001f)
    }
}
