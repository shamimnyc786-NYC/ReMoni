@file:Suppress("PARENTHESES", "POSITIONAL_DESTRUCTURING", "UseDestructuringDeclaration", "ExpressionShouldUseClarifyingParentheses")

package com.shamim.remotemonitor.host

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.shamim.remotemonitor.analysis.AdaptiveStreamController
import com.shamim.remotemonitor.analysis.AdaptiveStreamProfile
import com.shamim.remotemonitor.analysis.LowLightEnhancer
import com.shamim.remotemonitor.analysis.MotionAnalyzer
import com.shamim.remotemonitor.analysis.MotionFrameResult
import com.shamim.remotemonitor.analysis.PresenceAssessment
import com.shamim.remotemonitor.analysis.VisualMotionObservation
import com.shamim.remotemonitor.neural.FaceAnalysisFrame
import com.shamim.remotemonitor.protocol.CameraBrightnessMode
import com.shamim.remotemonitor.protocol.CameraLens
import com.shamim.remotemonitor.protocol.CameraSourceInfo
import com.shamim.remotemonitor.protocol.H264AccessUnit
import com.shamim.remotemonitor.protocol.MonitorEventType
import com.shamim.remotemonitor.protocol.StreamQuality
import com.shamim.remotemonitor.protocol.VideoCodecMode
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

data class CameraRuntimeInfo(
    val streaming: Boolean,
    val lens: CameraLens,
    val activeKey: String,
    val activeLabel: String,
    val zoomRatio: Float,
    val catalog: List<CameraSourceInfo>,
    val message: String,
    val brightnessMode: CameraBrightnessMode = CameraBrightnessMode.AUTO,
    val sceneBrightnessPercent: Int = 0,
    val flashlightOn: Boolean = false,
)

class CameraStreamer(
    context: Context,
    private val onFrame: (ByteArray) -> Unit,
    onH264Frame: (ByteArray) -> Unit = {},
    private val onMotionState: (MotionFrameResult) -> Unit,
    private val onMotionEvent: (WireMessage.MonitorEvent) -> Unit,
    private val onStatusChange: (CameraRuntimeInfo) -> Unit,
    onFacesAnalyzed: ((FaceAnalysisFrame) -> Unit)? = null,
    private val onVisualPresenceEvaluate: ((VisualMotionObservation) -> PresenceAssessment)? = null,
) {
    private data class CameraEntry(
        val key: String,
        val logicalId: String,
        val cameraId: String,
        val physicalId: String?,
        val isBack: Boolean,
        val equivalentMm: Float,
        val minZoom: Float,
        val maxZoom: Float,
        val sensorOrientation: Int,
        val label: String,
    ) {
        fun toPublicInfo(): CameraSourceInfo = CameraSourceInfo(
            key = key,
            label = label,
            isBack = isBack,
            equivalentMm = equivalentMm,
            minZoom = minZoom,
            maxZoom = maxZoom,
        )
    }

    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    @Volatile
    private var analysisExecutor: java.util.concurrent.ExecutorService? = null
    private val bindSeq = AtomicInteger(0)
    private val motionAnalyzer = MotionAnalyzer(sensitivity = 60)
    private val sceneVisionAnalyzer = SceneVisionAnalyzer()

    init {
        sceneVisionAnalyzer.onFacesAnalyzed = onFacesAnalyzed
    }
    private val eglAnalysisBridge = EglAnalysisBridge()
    private val eglPipelineLock = Any()
    @Volatile
    private var eglPipeline: CameraEglPipeline? = null
    private var localPreviewSurface: Surface? = null
    private var localPreviewWidth: Int = 0
    private var localPreviewHeight: Int = 0
    private var camera2ActiveSurface: Surface? = null

    private val zeroCopyLumaBuffer = ByteArray(64 * 48)

    private fun getOrCreateEglPipelineLocked(encoderW: Int, encoderH: Int): CameraEglPipeline {
        val (analysisW, analysisH) = EglAnalysisBridge.computeMatchedAnalysisSize(
            encoderWidth = encoderW.coerceAtLeast(16),
            encoderHeight = encoderH.coerceAtLeast(16),
            maxWidth = 480,
        )
        val existing = eglPipeline
        if ((existing != null) &&
            !existing.isReleased &&
            (existing.analysisWidth == analysisW) &&
            (existing.analysisHeight == analysisH)
        ) {
            return existing
        }
        if (existing != null) {
            eglPipeline = null
            runCatching { existing.swapEncoderSurface(null, 0, 0) }
            runCatching { existing.setPreviewSurface(null, 0, 0) }
            runCatching { existing.release() }
        }
        val created = CameraEglPipeline(
            analysisWidth = analysisW,
            analysisHeight = analysisH,
            analysisIntervalMs = 250L,
        ) { image, releaseGate ->
            try {
                val now = SystemClock.elapsedRealtime()
                val extractedOk = synchronized(zeroCopyLumaBuffer) {
                    StreamingFormatChecker.extractLumaGridDirect(image, 64, 48, zeroCopyLumaBuffer)
                }

                if (motionTrackingEnabled && extractedOk && ((now - lastMotionAnalyzeElapsedMs) >= MOTION_INTERVAL_MS)) {
                    lastMotionAnalyzeElapsedMs = now
                    val lumaCopy = synchronized(zeroCopyLumaBuffer) { zeroCopyLumaBuffer.copyOf() }
                    runMotionAnalysisDirect(lumaCopy, now)
                }

                val (inputImage, bitmap) = eglAnalysisBridge.rgbaImageToInputImage(image)

                // Release EGL surface / ImageReader buffer IMMEDIATELY in <1ms
                releaseGate()

                val (configuredWidth, configuredHeight) = h264Encoder.getDiagnostics()
                val curEncoderW = configuredWidth.coerceAtLeast(1)
                val curEncoderH = configuredHeight.coerceAtLeast(1)
                sceneVisionAnalyzer.analyzeEglFrame(
                    inputImage = inputImage,
                    bitmap = bitmap,
                    isMoving = lastMotionDetected,
                    encoderWidth = curEncoderW,
                    encoderHeight = curEncoderH,
                ) {}
            } catch (e: Throwable) {
                Log.w(TAG, "EGL pipeline analysis error: ${e.message}")
                releaseGate()
            }
        }
        eglPipeline = created
        applyProfileToPipeline(created, adaptiveProfile)
        val preview = localPreviewSurface
        if ((preview != null) && preview.isValid && (localPreviewWidth > 0) && (localPreviewHeight > 0)) {
            runCatching { created.setPreviewSurface(preview, localPreviewWidth, localPreviewHeight) }
        }
        return created
    }

    private fun releaseEglPipeline() {
        synchronized(eglPipelineLock) {
            val existing = eglPipeline
            eglPipeline = null
            if (existing != null) {
                runCatching { existing.swapEncoderSurface(null, 0, 0) }
                runCatching { existing.setPreviewSurface(null, 0, 0) }
                runCatching { existing.release() }
            }
        }
    }

    @Suppress("unused")
    fun attachLocalPreviewSurface(surface: Surface?, width: Int, height: Int) {
        mainExecutor.execute {
            synchronized(eglPipelineLock) {
                localPreviewSurface = surface
                localPreviewWidth = width
                localPreviewHeight = height
                eglPipeline?.takeIf { !it.isReleased }?.setPreviewSurface(surface, width, height)
            }
        }
    }

    private var totalEncodedPacketsCount: Long = 0L
    private var keyFramesCount: Long = 0L
    private var deltaFramesCount: Long = 0L
    private var configPacketsCount: Long = 0L

    @Volatile
    private var lastStreamDiagLogMs: Long = 0L

    private val h264Encoder: H264HardwareEncoder = H264HardwareEncoder(
        onEncodedPacket = { unit ->
            lastFrameElapsedMs = SystemClock.elapsedRealtime()
            totalEncodedPacketsCount++
            if (unit.isKeyFrame) keyFramesCount++
            else if (unit.isCodecConfig) configPacketsCount++
            else deltaFramesCount++

            val nowMs = SystemClock.elapsedRealtime()
            if (((nowMs - lastStreamDiagLogMs) >= 4000L) || unit.isKeyFrame) {
                lastStreamDiagLogMs = nowMs
                val (
                    configuredWidth,
                    configuredHeight,
                    configuredBitrateBps,
                    activeCodec,
                    hardwareUnavailable,
                    totalPacketsEmitted,
                    configPacketsEmitted,
                    keyFramesEmitted,
                    deltaFramesEmitted,
                    consecutiveFailures,
                    consecutiveEmptyDrains,
                    totalErrors,
                    lastError,
                ) = h264Encoder.getDiagnostics()
                Log.i(
                    "ReMoniStreamPerf",
                    "StreamLatencyDiag: codec=${unit.codec.name}, res=${unit.width}x${unit.height}, targetFps=${adaptiveProfile.h264Fps}, targetBitrate=${adaptiveProfile.h264BitrateBps / 1000}kbps, " +
                            "pktsTotal=$totalEncodedPacketsCount(cfg=$configPacketsCount,key=$keyFramesCount,delta=$deltaFramesCount), " +
                            "encoderPkts=$totalPacketsEmitted, errors=$totalErrors",
                )
            }

            val legacyUnit = H264AccessUnit(
                width = unit.width,
                height = unit.height,
                flags = unit.flags,
                ptsUs = unit.ptsUs,
                data = unit.data,
            )
            onH264Frame(WireCodec.encodeH264AccessUnit(legacyUnit))
        },
    )

    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile
    private var boundCamera: Camera? = null
    private var activityLifecycleOwner: LifecycleOwner? = null
    private var activityLifecycleObserver: LifecycleEventObserver? = null
    private var serviceLifecycleOwner: LifecycleOwner? = null
    private var serviceHasCameraFgs: Boolean = false

    // Direct Camera2 fallback state (used for physical sub-cameras & OEM-hidden wide lenses)
    private var camera2Thread: HandlerThread? = null
    private var camera2Handler: Handler? = null
    private var camera2Device: CameraDevice? = null
    private var camera2Session: CameraCaptureSession? = null
    private var camera2ImageReader: ImageReader? = null
    private var activeCamera2Entry: CameraEntry? = null
    @Volatile
    private var camera2HasFlash: Boolean = false
    @Volatile
    private var camera2LowLightBoostSupported: Boolean = false
    @Volatile
    private var camera2AeCompRange: Range<Int>? = null
    @Volatile
    private var camera2LowLightFpsRange: Range<Int>? = null

    private var catalogEntries: List<CameraEntry> = emptyList()
    private var activeEntry: CameraEntry? = null
    private var activeLens: CameraLens = CameraLens.BACK
    private var desiredZoomRatio: Float = 1f
    private var desiredStreaming: Boolean = false
    @Volatile
    private var desiredTorchOn: Boolean = false
    @Volatile
    private var automaticTorchSuppressedForSession: Boolean = false
    @Volatile
    private var pitchDarkTorchTriggered: Boolean = false
    @Volatile
    private var lastFrameElapsedMs: Long = 0L
    @Volatile
    private var lastStartElapsedMs: Long = 0L
    private var lastMotionAnalyzeElapsedMs: Long = 0L
    private val initWakeLockLock = Any()
    private var initWakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var activeViewersCount: Int = 0

    @Volatile
    private var isForensicActive: Boolean = false

    @Volatile
    private var staticSceneStartTimeMs: Long = 0L

    @Volatile
    private var isStaticSceneDampened: Boolean = false

    @Volatile
    private var brightnessMode: CameraBrightnessMode = CameraBrightnessMode.AUTO

    @Volatile
    private var smoothedMeanLuma: Float = -1f

    @Volatile
    private var latestSceneBrightnessPercent: Int = 0

    @Volatile
    private var lastMotionDetected: Boolean = false

    private var enhancePixelBuffer: IntArray = IntArray(0)
    private val enhanceBufferLock = Any()

    private var motionPixelBuffer: IntArray = IntArray(64 * 48)
    private var motionLumaBuffer: ByteArray = ByteArray(64 * 48)
    private val motionBufferLock = Any()

    @Volatile
    private var streamQuality: StreamQuality = StreamQuality.MEDIUM

    @Volatile
    private var adaptiveProfile: AdaptiveStreamProfile =
        AdaptiveStreamController.defaultProfile(StreamQuality.MEDIUM)

    @Volatile
    private var previousGridMeanLuma: Float = -1f

    @Volatile
    private var videoCodecMode: VideoCodecMode = VideoCodecMode.H264

    @Volatile
    var motionTrackingEnabled: Boolean = false
        private set

    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest.asStateFlow()

    @Volatile
    private var previewConsumerAttached: Boolean = false

    @Volatile
    var isStreaming: Boolean = false
        private set

    @Volatile
    var isStarting: Boolean = false
        private set

    init {
        refreshCatalog()
    }

    fun getCatalog(): List<CameraSourceInfo> {
        if (catalogEntries.isEmpty()) refreshCatalog()
        return catalogEntries.map { it.toPublicInfo() }
    }

    fun getActiveKey(): String = activeEntry?.key.orEmpty()
    fun getActiveLabel(): String = activeEntry?.label ?: activeLens.label
    fun getZoomRatio(): Float = desiredZoomRatio
    fun getBrightnessMode(): CameraBrightnessMode = brightnessMode
    fun getSceneBrightnessPercent(): Int = latestSceneBrightnessPercent
    fun getMotionSensitivity(): Int = motionAnalyzer.getSensitivity()
    fun getVideoCodecMode(): VideoCodecMode = videoCodecMode
    fun getLastFrameElapsedMs(): Long = lastFrameElapsedMs
    fun getLastStartElapsedMs(): Long = lastStartElapsedMs

    fun applyAdaptiveProfile(profile: AdaptiveStreamProfile) {
        adaptiveProfile = profile
        if (videoCodecMode == VideoCodecMode.H264) {
            h264Encoder.updateBitrate(profile.h264BitrateBps)
        }
        sceneVisionAnalyzer.setAdaptiveThrottle(
            intervalMultiplier = profile.visionIntervalMultiplier,
            skipHeavyPasses = profile.skipHeavyVisionPasses,
        )
        applyProfileToPipeline(eglPipeline, profile)
    }

    fun updateActiveViewers(count: Int, forensicActive: Boolean = false) {
        val prevCount = activeViewersCount
        val prevForensic = isForensicActive
        activeViewersCount = count.coerceAtLeast(0)
        isForensicActive = forensicActive

        val needsEncoder = (activeViewersCount > 0) || isForensicActive
        val previouslyNeeded = (prevCount > 0) || prevForensic

        if (needsEncoder && !previouslyNeeded) {
            mainExecutor.execute {
                synchronized(eglPipelineLock) {
                    val p = eglPipeline?.takeIf { !it.isReleased }
                    if ((p != null) && (videoCodecMode == VideoCodecMode.H264)) {
                        val (configuredWidth, configuredHeight) = h264Encoder.getDiagnostics()
                        val w = if (configuredWidth > 0) configuredWidth else 1280
                        val h = if (configuredHeight > 0) configuredHeight else 720
                        val surface = h264Encoder.prepareSurfaceInput(w, h, adaptiveProfile.h264BitrateBps, adaptiveProfile.h264Fps)
                        if ((surface != null) && surface.isValid) {
                            p.swapEncoderSurface(surface, w, h)
                        }
                    }
                    applyProfileToPipeline(eglPipeline, adaptiveProfile)
                }
                h264Encoder.requestKeyFrame()
            }
            Log.i(TAG, "Viewer attached ($activeViewersCount viewers); resumed H.264 encoder & requested IDR keyframe")
        } else if (!needsEncoder && previouslyNeeded) {
            mainExecutor.execute {
                synchronized(eglPipelineLock) {
                    eglPipeline?.takeIf { !it.isReleased }?.swapEncoderSurface(null, 0, 0)
                    eglPipeline?.takeIf { !it.isReleased }?.setAnalysisIntervalMs(400L)
                }
            }
            Log.i(TAG, "Zero active viewers; paused H.264 MediaCodec rendering while keeping Camera2 session warm")
        }
    }

    private fun applyProfileToPipeline(
        pipeline: CameraEglPipeline?,
        profile: AdaptiveStreamProfile,
    ) {
        val p = pipeline?.takeIf { !it.isReleased } ?: return
        p.setEncoderTargetFps(profile.h264Fps)
        p.setPreviewDrawEnabled(profile.previewEnabled)
        val baseAnalysisIntervalMs = 250L
        val intervalMs = if ((activeViewersCount == 0) && !isForensicActive) {
            400L // 2.5 FPS luma probe when idle
        } else {
            (baseAnalysisIntervalMs * profile.visionIntervalMultiplier).toLong().coerceAtLeast(250L)
        }
        p.setAnalysisIntervalMs(intervalMs)
    }

    fun setVideoCodecMode(mode: VideoCodecMode): Pair<Boolean, String> {
        val changed = videoCodecMode != mode
        videoCodecMode = mode
        if (mode == VideoCodecMode.H264) {
            h264Encoder.requestKeyFrame()
        } else {
            mainExecutor.execute {
                synchronized(eglPipelineLock) {
                    eglPipeline?.takeIf { !it.isReleased }?.swapEncoderSurface(null, 0, 0)
                }
                h264Encoder.release()
            }
        }
        if (changed && desiredStreaming && isStreaming) {
            mainExecutor.execute {
                if (desiredStreaming && isStreaming) {
                    startCurrentEntry()
                }
            }
        }
        return true to "Video codec set to ${mode.label}"
    }

    fun requestKeyFrame() {
        if (videoCodecMode == VideoCodecMode.H264) {
            h264Encoder.requestKeyFrame()
        }
    }

    fun refreshCatalog(): List<CameraSourceInfo> {
        val discovered = try {
            discoverCameraCatalog()
        } catch (e: SecurityException) {
            Log.w(TAG, "Camera catalog SecurityException (permission denied): ${e.message}")
            emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Camera catalog discovery failed: ${e.message}", e)
            emptyList()
        }
        catalogEntries = discovered
        if ((activeEntry == null) && discovered.isNotEmpty()) {
            activeEntry = try {
                resolveEntryForPreset(activeLens)?.first
            } catch (e: Exception) {
                Log.w(TAG, "resolveEntryForPreset failed: ${e.message}")
                null
            }
        }
        val summary = try {
            discovered.joinToString(" | ") { entry ->
                "${entry.label} [key=${entry.key}, zoom=${"%.1f".format(entry.minZoom)}..${"%.1f".format(entry.maxZoom)}]"
            }
        } catch (_: Exception) {
            "${discovered.size} cameras"
        }
        Log.i(TAG, "Camera Catalog (${discovered.size}): $summary")
        return try {
            discovered.map { it.toPublicInfo() }
        } catch (e: Exception) {
            Log.w(TAG, "Catalog mapping failed: ${e.message}")
            emptyList()
        }
    }

    fun setQuality(quality: StreamQuality) {
        streamQuality = quality
        adaptiveProfile = AdaptiveStreamController.defaultProfile(quality)
    }

    fun setBrightnessMode(mode: CameraBrightnessMode): Pair<Boolean, String> {
        brightnessMode = mode
        smoothedMeanLuma = -1f
        val cxCam = boundCamera
        if (isStreaming && (cxCam != null)) {
            mainExecutor.execute {
                if (boundCamera === cxCam) {
                    applyCameraXBrightness(cxCam)
                }
            }
        }
        val c2Session = camera2Session
        val c2Device = camera2Device
        val c2Surface = camera2ActiveSurface
        if (isStreaming && (c2Session != null) && (c2Device != null) && (c2Surface != null)) {
            applyCamera2RepeatingRequest(c2Device, c2Session, c2Surface)
        }
        val msg = "Camera brightness set to ${mode.label}"
        emitStatus(isStreaming, msg)
        return true to msg
    }

    fun setMotionSensitivity(sensitivity: Int): Pair<Boolean, String> {
        val clamped = sensitivity.coerceIn(10, 95)
        motionAnalyzer.setSensitivity(clamped)
        return true to "Motion sensitivity set to $clamped%"
    }

    fun setMotionTracking(enabled: Boolean) {
        motionTrackingEnabled = enabled
        lastMotionDetected = false
        motionAnalyzer.reset()
        sceneVisionAnalyzer.reset()
        if (!enabled) {
            onMotionState(clearedMotionResult())
        }
    }

    fun hasBackgroundCameraCapability(): Boolean =
        serviceHasCameraFgs && isOwnerStarted(serviceLifecycleOwner)

    fun attachServiceLifecycle(owner: LifecycleOwner?, hasCameraFgs: Boolean) {
        mainExecutor.execute {
            val prevServiceReady = serviceHasCameraFgs && isOwnerStarted(serviceLifecycleOwner)
            serviceLifecycleOwner = owner
            serviceHasCameraFgs = (owner != null) && hasCameraFgs
            val nowServiceReady = serviceHasCameraFgs && isOwnerStarted(serviceLifecycleOwner)
            if ((owner == null) && isStreaming && (activityLifecycleOwner == null)) {
                isStreaming = false
                boundCamera = null
                _surfaceRequest.value = null
                val provider = cameraProvider
                runCatching { provider?.unbindAll() }
                cameraProvider = null
                closeDirectCamera2()
                shutdownAnalysisExecutor()
                releaseEglPipeline()
                h264Encoder.release()
                eglAnalysisBridge.release()
                camera2ActiveSurface = null
            } else if (!prevServiceReady && nowServiceReady && desiredStreaming && !isStreaming) {
                startCurrentEntry()
            }
        }
    }

    fun setPreviewConsumerAttached(attached: Boolean) {
        mainExecutor.execute {
            if (previewConsumerAttached == attached) return@execute
            previewConsumerAttached = attached
            if (!attached) {
                _surfaceRequest.value = null
            }
            if (desiredStreaming && isStreaming && (camera2Device == null)) {
                startCurrentEntry()
            }
        }
    }

    fun attachLifecycleOwner(owner: LifecycleOwner?) {
        mainExecutor.execute {
            val prevOwner = activityLifecycleOwner
            val prevObserver = activityLifecycleObserver
            if ((prevOwner != null) && (prevObserver != null)) {
                runCatching { prevOwner.lifecycle.removeObserver(prevObserver) }
            }
            activityLifecycleObserver = null
            activityLifecycleOwner = owner

            if (owner == null) {
                _surfaceRequest.value = null
                if (desiredStreaming) {
                    if (serviceHasCameraFgs && isOwnerStarted(serviceLifecycleOwner)) {
                        startCurrentEntry()
                    } else if (isStreaming && (camera2Device == null)) {
                        isStreaming = false
                        boundCamera = null
                        val provider = cameraProvider
                        runCatching { provider?.unbindAll() }
                        cameraProvider = null
                    }
                }
            } else {
                val observer = LifecycleEventObserver { _, event ->
                    if (activityLifecycleOwner !== owner) return@LifecycleEventObserver
                    when (event) {
                        Lifecycle.Event.ON_STOP -> {
                            _surfaceRequest.value = null
                            if (desiredStreaming && (camera2Device == null)) {
                                if (serviceHasCameraFgs && isOwnerStarted(serviceLifecycleOwner)) {
                                    startCurrentEntry()
                                }
                            }
                        }
                        Lifecycle.Event.ON_START -> {
                            if (desiredStreaming && (camera2Device == null) &&
                                (!isStreaming || previewConsumerAttached)
                            ) {
                                startCurrentEntry()
                            }
                        }
                        else -> Unit
                    }
                }
                activityLifecycleObserver = observer
                runCatching { owner.lifecycle.addObserver(observer) }
                if (desiredStreaming) {
                    startCurrentEntry()
                }
            }
        }
    }

    fun start(lens: CameraLens = activeLens, onComplete: ((Boolean, String) -> Unit)? = null) {
        if (catalogEntries.isEmpty()) refreshCatalog()
        val existing = activeEntry
        val entryPair = if ((existing != null) && (classifyPreset(existing) == lens)) {
            existing to desiredZoomRatio
        } else {
            resolveEntryForPreset(lens) ?: run {
                onComplete?.invoke(false, "No camera available on this device")
                return
            }
        }
        val entry = entryPair.first
        val defaultZoom = entryPair.second
        activeEntry = entry
        activeLens = lens
        desiredZoomRatio = defaultZoom.coerceIn(entry.minZoom, entry.maxZoom)
        startEntry(entry, desiredZoomRatio, onComplete)
    }

    fun selectSource(
        target: String,
        startIfStopped: Boolean = false,
        onComplete: ((Boolean, String) -> Unit)? = null,
    ) {
        if (catalogEntries.isEmpty()) refreshCatalog()
        val trimmed = target.trim()
        val cleanTarget =
            trimmed.removePrefix("id").removePrefix("ID").removePrefix("camera").trim()
        val explicitEntry = catalogEntries.firstOrNull { entry ->
            entry.key.equals(trimmed, ignoreCase = true) ||
                    entry.cameraId.equals(trimmed, ignoreCase = true) ||
                    entry.cameraId.equals(cleanTarget, ignoreCase = true)
        }
        if (explicitEntry != null) {
            val preset = classifyPreset(explicitEntry)
            val targetZoom =
                if ((preset == CameraLens.ULTRA_WIDE) && (explicitEntry.minZoom < 0.95f)) {
                explicitEntry.minZoom
            } else {
                1f.coerceIn(explicitEntry.minZoom, explicitEntry.maxZoom)
            }
            activeEntry = explicitEntry
            activeLens = preset
            desiredZoomRatio = targetZoom
            if (isStreaming || desiredStreaming || startIfStopped) {
                startEntry(explicitEntry, targetZoom, onComplete)
            } else {
                val msg = "Camera selected: ${explicitEntry.label}"
                emitStatus(streaming = false, message = msg)
                onComplete?.invoke(true, msg)
            }
            return
        }

        val preset = CameraLens.fromNameOrDefault(trimmed)
        val resolved = resolveEntryForPreset(preset)
        if (resolved == null) {
            onComplete?.invoke(false, "No matching camera for $trimmed")
            return
        }
        val entry = resolved.first
        val defaultZoom = resolved.second
        activeEntry = entry
        activeLens = preset
        desiredZoomRatio = defaultZoom.coerceIn(entry.minZoom, entry.maxZoom)
        if (isStreaming || desiredStreaming || startIfStopped) {
            startEntry(entry, desiredZoomRatio, onComplete)
        } else {
            val msg = "Camera selected: ${entry.label}"
            emitStatus(streaming = false, message = msg)
            onComplete?.invoke(true, msg)
        }
    }

    fun selectLens(lens: CameraLens, onComplete: ((Boolean, String) -> Unit)? = null) {
        selectSource(lens.name, startIfStopped = false, onComplete = onComplete)
    }

    fun switchLens(onComplete: ((Boolean, String) -> Unit)? = null) {
        selectSource(activeLens.toggled().name, startIfStopped = false, onComplete = onComplete)
    }

    fun setZoomRatio(requestedZoom: Float): Pair<Boolean, String> {
        val entry = activeEntry
        val clamped = entry?.let { e ->
            requestedZoom.coerceIn(e.minZoom, e.maxZoom)
        }
            ?: requestedZoom.coerceIn(0.5f, 10f)
        desiredZoomRatio = clamped

        val cxCam = boundCamera
        if (isStreaming && (cxCam != null)) {
            val range = cxCam.cameraInfo.zoomState.value
            val finalZoom =
                range?.let { clamped.coerceIn(it.minZoomRatio, it.maxZoomRatio) } ?: clamped
            desiredZoomRatio = finalZoom
            cxCam.cameraControl.setZoomRatio(finalZoom)
            val msg = "Zoom set to ${"%.1f".format(finalZoom)}x (${getActiveLabel()})"
            emitStatus(streaming = true, message = msg)
            return true to msg
        }

        val c2Session = camera2Session
        val c2Device = camera2Device
        val c2Surface = camera2ActiveSurface
        if (isStreaming && (c2Session != null) && (c2Device != null) && (c2Surface != null)) {
            val ok = applyCamera2RepeatingRequest(c2Device, c2Session, c2Surface)
            val msg = if (ok) {
                "Zoom set to ${"%.1f".format(clamped)}x (${getActiveLabel()})"
            } else {
                "Zoom not supported on ${getActiveLabel()}"
            }
            emitStatus(streaming = true, message = msg)
            return ok to msg
        }

        val msg = "Zoom queued: ${"%.1f".format(clamped)}x"
        emitStatus(isStreaming, msg)
        return true to msg
    }

    fun setTorch(enabled: Boolean): Pair<Boolean, String> {
        val previousTorchOn = desiredTorchOn
        desiredTorchOn = enabled
        automaticTorchSuppressedForSession = !enabled
        val camera = boundCamera
        if (isStreaming && (camera != null)) {
            if (!camera.cameraInfo.hasFlashUnit()) {
                desiredTorchOn = false
                val msg = "Active lens has no flash unit"
                emitStatus(isStreaming, msg)
                return false to msg
            }
            return try {
                val future = camera.cameraControl.enableTorch(enabled)
                future.addListener(
                    {
                        val failure = runCatching { future.get() }.exceptionOrNull()
                        if ((failure != null) && (boundCamera === camera) && isStreaming && (desiredTorchOn == enabled)) {
                            desiredTorchOn = previousTorchOn
                            val detail = "Flashlight error: ${failure.cause?.message ?: failure.message ?: "unavailable"}"
                            emitStatus(streaming = true, message = detail)
                        }
                    },
                    mainExecutor,
                )
                true to if (enabled) "Flashlight ON requested" else "Flashlight OFF requested"
            } catch (e: Exception) {
                desiredTorchOn = previousTorchOn
                val msg = "Flashlight error: ${e.message ?: "unavailable"}"
                emitStatus(isStreaming, msg)
                false to msg
            }
        }

        val c2Session = camera2Session
        val c2Device = camera2Device
        val c2Surface = camera2ActiveSurface
        if (isStreaming && (c2Session != null) && (c2Device != null) && (c2Surface != null)) {
            if (enabled && !camera2HasFlash) {
                desiredTorchOn = false
                val msg = "Active lens has no flash unit"
                emitStatus(isStreaming, msg)
                return false to msg
            }
            val ok = applyCamera2RepeatingRequest(c2Device, c2Session, c2Surface)
            if (!ok) {
                desiredTorchOn = previousTorchOn
                val msg = "Flashlight request failed"
                emitStatus(isStreaming, msg)
                return false to msg
            }
            return true to if (enabled) "Flashlight ON" else "Flashlight OFF"
        }

        val cameraManager = (appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)
        if (cameraManager == null) {
            desiredTorchOn = previousTorchOn
            val msg = "CameraManager unavailable"
            emitStatus(isStreaming, msg)
            return false to msg
        }
        return try {
            val flashCamId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
                val isBack = chars[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
            }

            if (flashCamId == null) {
                desiredTorchOn = false
                val msg = "No flash unit found on device"
                emitStatus(isStreaming, msg)
                false to msg
            } else {
                cameraManager.setTorchMode(flashCamId, enabled)
                emitStatus(isStreaming, if (enabled) "Flashlight ON" else "Flashlight OFF")
                true to if (enabled) "Flashlight ON" else "Flashlight OFF"
            }
        } catch (e: Exception) {
            desiredTorchOn = previousTorchOn
            val msg = "Flashlight error: ${e.message ?: "unavailable"}"
            emitStatus(isStreaming, msg)
            false to msg
        }
    }

    fun stop(notify: Boolean = true) {
        val stopSeq = bindSeq.incrementAndGet()
        val wasStreaming = isStreaming || desiredStreaming
        desiredStreaming = false
        desiredTorchOn = false
        automaticTorchSuppressedForSession = false
        pitchDarkTorchTriggered = false
        isStarting = false
        isStreaming = false
        lastFrameElapsedMs = 0L
        lastStartElapsedMs = 0L
        boundCamera = null
        _surfaceRequest.value = null
        lastMotionDetected = false
        smoothedMeanLuma = -1f
        motionAnalyzer.reset()
        sceneVisionAnalyzer.release()
        releaseInitWakeLock()
        onMotionState(clearedMotionResult())
        mainExecutor.execute {
            if (stopSeq != bindSeq.get()) return@execute
            // Unbind CameraX use-cases and close Camera2 FIRST so no camera frames hit released surfaces.
            val provider = cameraProvider
            runCatching { provider?.unbindAll() }
            cameraProvider = null
            closeDirectCamera2()
            releaseEglPipeline()
            h264Encoder.release()
            eglAnalysisBridge.release()
            camera2ActiveSurface = null
            // Best-effort: extinguish any CameraManager torch left on by setTorch().
            turnOffAllTorches()
            // Shutdown the analysis executor to release its thread
            shutdownAnalysisExecutor()
        }
        if (notify && wasStreaming) {
            emitStatus(streaming = false, message = "Camera stream stopped")
        }
    }

    private fun acquireInitWakeLock() {
        synchronized(initWakeLockLock) {
            runCatching {
                val existing = initWakeLock
                if ((existing != null) && existing.isHeld) {
                    existing.acquire(CAMERA_INIT_WAKE_LOCK_TIMEOUT_MS)
                    return
                }
                val pm =
                    (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager) ?: return
                val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteMonitor:CameraInit").apply {
                    setReferenceCounted(false)
                    acquire(CAMERA_INIT_WAKE_LOCK_TIMEOUT_MS)
                }
                initWakeLock = lock
            }
        }
    }

    private fun releaseInitWakeLock() {
        synchronized(initWakeLockLock) {
            val lock = initWakeLock
            initWakeLock = null
            runCatching {
                if (lock?.isHeld == true) lock.release()
            }
        }
    }

    private fun startCurrentEntry() {
        val entry = activeEntry ?: resolveEntryForPreset(activeLens)?.first ?: return
        startEntry(entry, desiredZoomRatio, null)
    }

    private fun startEntry(
        entry: CameraEntry,
        zoomRatio: Float,
        onComplete: ((Boolean, String) -> Unit)?,
    ) {
        val requestSeq = bindSeq.incrementAndGet()
        isStarting = true
        lastFrameElapsedMs = 0L
        lastStartElapsedMs = SystemClock.elapsedRealtime()
        automaticTorchSuppressedForSession = false
        pitchDarkTorchTriggered = false
        acquireInitWakeLock()

        mainExecutor.execute {
            if (requestSeq != bindSeq.get()) {
                onComplete?.invoke(false, "Superseded by newer camera request")
                return@execute
            }

            val activityOwner = activityLifecycleOwner
            val serviceOwner = serviceLifecycleOwner
            val activityVisible = isOwnerStarted(activityOwner)
            val serviceStarted = isOwnerStarted(serviceOwner)
            val hasCameraPerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED
            val screenInteractive = (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isInteractive ?: true

            val (route, attachPreview, failureReason) = BackgroundCameraPolicy.resolveStartRoute(
                CameraStartContext(
                    hasCameraPermission = hasCameraPerm,
                    activityStarted = activityVisible && (activityOwner != null),
                    previewConsumerAttached = previewConsumerAttached,
                    serviceStarted = serviceStarted && (serviceOwner != null),
                    serviceHasCameraFgs = serviceHasCameraFgs,
                    screenLockedOrBackgrounded = !activityVisible || !screenInteractive,
                ),
            )

            if (route == CameraStartRoute.REJECT) {
                isStarting = false
                desiredStreaming = false
                isStreaming = false
                releaseInitWakeLock()
                val reason = failureReason ?: BackgroundCameraPolicy.ERROR_SERVICE_NOT_ACTIVE
                emitStatus(streaming = false, message = reason)
                onComplete?.invoke(false, reason)
                return@execute
            }

            desiredStreaming = true
            motionAnalyzer.reset()
            closeDirectCamera2()

            // Direct Camera2 path for physical sub-cameras or background service start without CameraX FGS flag.
            if ((entry.physicalId != null) || (route == CameraStartRoute.DIRECT_CAMERA2_BACKGROUND)) {
                val provider = cameraProvider
                runCatching { provider?.unbindAll() }
                cameraProvider = null
                boundCamera = null
                _surfaceRequest.value = null
                openDirectCamera2(entry, zoomRatio, requestSeq, onComplete)
                return@execute
            }

            val chosenOwner = when (route) {
                CameraStartRoute.ACTIVITY_CAMERAX -> activityOwner ?: serviceOwner
                CameraStartRoute.SERVICE_FGS_CAMERAX -> serviceOwner ?: activityOwner
            }
            if (chosenOwner == null) {
                val provider = cameraProvider
                runCatching { provider?.unbindAll() }
                cameraProvider = null
                boundCamera = null
                _surfaceRequest.value = null
                openDirectCamera2(entry, zoomRatio, requestSeq, onComplete)
                return@execute
            }

            val providerFuture = ProcessCameraProvider.getInstance(appContext)
            providerFuture.addListener(
                {
                    if (requestSeq != bindSeq.get()) {
                        onComplete?.invoke(false, "Superseded by newer camera request")
                        return@addListener
                    }
                    try {
                        val provider = providerFuture.get()
                        cameraProvider = provider

                        val selector = buildCameraXSelectorForId(entry.cameraId)
                        val cameraXSupportsId =
                            runCatching { provider.hasCamera(selector) }.getOrDefault(defaultValue = false)

                        if (!cameraXSupportsId) {
                            // Many Samsung / OEM rear wide/ultra-wide IDs are hidden from CameraX but work via direct Camera2!
                            Log.i(TAG, "CameraX does not list ${entry.label} (${entry.key}); opening via direct Camera2")
                            runCatching { provider.unbindAll() }
                            cameraProvider = null
                            boundCamera = null
                            _surfaceRequest.value = null
                            openDirectCamera2(entry, zoomRatio, requestSeq, onComplete)
                            return@addListener
                        }

                        provider.unbindAll()
                        synchronized(eglPipelineLock) {
                            eglPipeline?.takeIf { !it.isReleased }?.swapEncoderSurface(null, 0, 0)
                        }

                        val targetW = adaptiveProfile.cameraMaxWidth.coerceIn(640, 1920) and -2
                        val targetH = (((targetW * 9) / 16) and -2).coerceAtLeast(360)
                        val needsEncoder = (activeViewersCount > 0) || isForensicActive
                        val encSurf = if (videoCodecMode == VideoCodecMode.H264) {
                            h264Encoder.prepareSurfaceInput(targetW, targetH, adaptiveProfile.h264BitrateBps, adaptiveProfile.h264Fps)
                        } else null

                        val camera = if (videoCodecMode == VideoCodecMode.H264) {
                            val inputSurf = synchronized(eglPipelineLock) {
                                val pipeline = getOrCreateEglPipelineLocked(targetW, targetH)
                                if (needsEncoder && (encSurf != null)) {
                                    pipeline.swapEncoderSurface(encSurf, targetW, targetH)
                                } else {
                                    pipeline.swapEncoderSurface(null, 0, 0)
                                }
                                pipeline.eglInputSurface
                            }
                            camera2ActiveSurface = inputSurf
                            val preview = Preview.Builder().build().apply {
                                setSurfaceProvider { request ->
                                    synchronized(eglPipelineLock) {
                                        val activePipeline = eglPipeline?.takeIf { !it.isReleased }
                                        if (activePipeline == null) {
                                            request.willNotProvideSurface()
                                            return@synchronized
                                        }
                                        val surf = activePipeline.eglInputSurface
                                        activePipeline.setCameraBufferSize(
                                            width = request.resolution.width,
                                            height = request.resolution.height,
                                            mirror = !entry.isBack,
                                        )
                                        request.provideSurface(surf, mainExecutor) { _ -> }
                                    }
                                }
                            }
                            _surfaceRequest.value = null
                            provider.bindToLifecycle(chosenOwner, selector, preview)
                        } else {
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                                .build()

                            val executor = getOrCreateAnalysisExecutor()
                            analysis.setAnalyzer(executor) { imageProxy ->
                                var sourceBitmap: Bitmap? = null
                                var transformed: Bitmap? = null
                                var enhanced: Bitmap? = null
                                try {
                                    val profile = adaptiveProfile
                                    val now = SystemClock.elapsedRealtime()
                                    if ((now - lastFrameElapsedMs) < profile.cameraIntervalMs) return@setAnalyzer
                                    lastFrameElapsedMs = now

                                    sourceBitmap = imageProxy.toBitmap()
                                    val rotation = imageProxy.imageInfo.rotationDegrees
                                    transformed = scaleAndRotate(sourceBitmap, rotation, profile.cameraMaxWidth)
                                    enhanced = enhanceBitmapForLowLight(transformed)

                                    if (motionTrackingEnabled && ((now - lastMotionAnalyzeElapsedMs) >= MOTION_INTERVAL_MS)) {
                                        lastMotionAnalyzeElapsedMs = now
                                        runMotionAnalysis(enhanced, now)
                                    }

                                    encodeAndEmitFrame(enhanced, profile)
                                } catch (_: Throwable) {
                                    // Ignore transient frame conversion issues.
                                } finally {
                                    if ((enhanced != null) && (enhanced !== transformed) && (enhanced !== sourceBitmap)) {
                                        runCatching { enhanced.recycle() }
                                    }
                                    if ((transformed != null) && (transformed !== sourceBitmap)) {
                                        runCatching { transformed.recycle() }
                                    }
                                    runCatching { sourceBitmap?.recycle() }
                                    runCatching { imageProxy.close() }
                                }
                            }

                            if (attachPreview) {
                                val preview = Preview.Builder().build().apply {
                                    setSurfaceProvider { request ->
                                        _surfaceRequest.value = request
                                    }
                                }
                                provider.bindToLifecycle(chosenOwner, selector, preview, analysis)
                            } else {
                                _surfaceRequest.value = null
                                provider.bindToLifecycle(chosenOwner, selector, analysis)
                            }
                        }

                        boundCamera = camera
                        activeEntry = entry
                        activeLens = classifyPreset(entry)
                        lastStartElapsedMs = SystemClock.elapsedRealtime()
                        isStarting = false
                        isStreaming = true
                        releaseInitWakeLock()

                        val clampedZoom = zoomRatio.coerceIn(entry.minZoom, entry.maxZoom)
                        desiredZoomRatio = clampedZoom
                        if ((clampedZoom != 1f) || (entry.minZoom < 0.95f)) {
                            runCatching { camera.cameraControl.setZoomRatio(clampedZoom) }
                        }
                        applyCameraXBrightness(camera)
                        if (desiredTorchOn && camera.cameraInfo.hasFlashUnit()) {
                            camera.cameraControl.enableTorch(true)
                        }

                        val modeLabel = if (attachPreview) "" else ", background"
                        val zoomNote = if (clampedZoom != 1f) " @ ${"%.1f".format(clampedZoom)}x" else ""
                        val msg = "Camera started: ${entry.label}$zoomNote (${streamQuality.label}, ${brightnessMode.label}$modeLabel)"
                        emitStatus(streaming = true, message = msg)
                        onComplete?.invoke(true, msg)
                    } catch (e: Exception) {
                        Log.w(TAG, "CameraX bind failed for ${entry.label}; falling back to direct Camera2: ${e.message}")
                        boundCamera = null
                        _surfaceRequest.value = null
                        runCatching { cameraProvider?.unbindAll() }
                        cameraProvider = null
                        openDirectCamera2(entry, zoomRatio, requestSeq, onComplete)
                    }
                },
                mainExecutor,
            )
        }
    }

    /**
     * Direct Camera2 capture path (inspired by Motion Logger's NativeCameraService) so ANY rear
     * ultra-wide, wide, macro, telephoto, or physical sub-camera ID works even if CameraX hides it.
     */
    @SuppressLint("MissingPermission")
    private fun openDirectCamera2(
        entry: CameraEntry,
        zoomRatio: Float,
        requestSeq: Int,
        onComplete: ((Boolean, String) -> Unit)?,
    ) {
        // Ensure CameraX bindings are fully cleared before opening Camera2
        val provider = cameraProvider
        runCatching { provider?.unbindAll() }
        cameraProvider = null
        boundCamera = null

        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            isStarting = false
            desiredStreaming = false
            isStreaming = false
            releaseInitWakeLock()
            val msg = BackgroundCameraPolicy.ERROR_CAMERA_PERMISSION_MISSING
            emitStatus(streaming = false, message = msg)
            onComplete?.invoke(false, msg)
            return
        }

        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cm == null) {
            isStarting = false
            desiredStreaming = false
            isStreaming = false
            releaseInitWakeLock()
            val msg = "CameraManager unavailable"
            emitStatus(streaming = false, message = msg)
            onComplete?.invoke(false, msg)
            return
        }

        closeDirectCamera2()
        val thread = HandlerThread("RemoteMonitorCamera2").apply { start() }
        val handler = Handler(thread.looper)
        camera2Thread = thread
        camera2Handler = handler
        activeCamera2Entry = entry

        val openId = entry.logicalId
        val physicalId = entry.physicalId
        val targetChars = runCatching {
            cm.getCameraCharacteristics(physicalId ?: openId)
        }.getOrNull() ?: runCatching {
            cm.getCameraCharacteristics(openId)
        }.getOrNull()
        val streamMap = runCatching {
            targetChars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        }.getOrNull()
        val supportedYuvSizes = runCatching {
            streamMap?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.map { it.width to it.height }
        }.getOrNull().orEmpty()
        val supportedSurfaceSizes = runCatching {
            streamMap?.getOutputSizes(SurfaceTexture::class.java)
                ?.map { it.width to it.height }
        }.getOrNull().orEmpty()
        val candidateSizes =
            if ((videoCodecMode == VideoCodecMode.H264) && supportedSurfaceSizes.isNotEmpty()) {
                supportedSurfaceSizes
            } else {
                supportedYuvSizes
            }
        // Size capture from active quality/adaptive profile (16:9 HD target), snapped to a
        // sensor-supported 16:9 or 4:3 HD size rather than down-snapping to CIF (352x288).
        val wantW = (adaptiveProfile.cameraMaxWidth.coerceIn(640, 1920) and -2).coerceAtLeast(640)
        val wantH = (((wantW * 9) / 16) and -2).coerceAtLeast(360)
        val sizePair = chooseSupportedYuvSize(candidateSizes, wantW, wantH)
        val captureW = sizePair.first
        val captureH = sizePair.second
        val rotated = (entry.sensorOrientation % 180) != 0
        val encW = if (rotated) captureH else captureW
        val encH = if (rotated) captureW else captureH

        synchronized(eglPipelineLock) {
            eglPipeline?.takeIf { !it.isReleased }?.swapEncoderSurface(null, 0, 0)
        }
        val encSurf = if (videoCodecMode == VideoCodecMode.H264) {
            h264Encoder.prepareSurfaceInput(
                encW,
                encH,
                adaptiveProfile.h264BitrateBps,
                adaptiveProfile.h264Fps,
            )
        } else {
            null
        }

        var reader: ImageReader? = null
        val activeSurf = if (encSurf != null) {
            // Skip allocating unused YUV_420_888 ImageReader when hardware encoder Surface is active.
            camera2ImageReader = null
            synchronized(eglPipelineLock) {
                val pipeline = getOrCreateEglPipelineLocked(encW, encH)
                pipeline.setCameraBufferSize(
                    width = captureW,
                    height = captureH,
                    mirror = !entry.isBack,
                    rotationDeg = entry.sensorOrientation,
                )
                val needsEncoder = (activeViewersCount > 0) || isForensicActive
                if (needsEncoder) {
                    pipeline.swapEncoderSurface(encSurf, encW, encH)
                } else {
                    pipeline.swapEncoderSurface(null, 0, 0)
                }
                pipeline.eglInputSurface
            }
        } else {
            val yuvSize = chooseSupportedYuvSize(supportedYuvSizes, wantW, wantH)
            val yuvW = yuvSize.first
            val yuvH = yuvSize.second
            ImageReader.newInstance(yuvW, yuvH, ImageFormat.YUV_420_888, 2).also { r ->
                reader = r
                camera2ImageReader = r
                r.setOnImageAvailableListener(
                    { imgReader ->
                        val image = runCatching { imgReader.acquireLatestImage() }.getOrNull()
                            ?: return@setOnImageAvailableListener
                        try {
                            val profile = adaptiveProfile
                            val now = SystemClock.elapsedRealtime()
                            if ((now - lastFrameElapsedMs) < profile.cameraIntervalMs) return@setOnImageAvailableListener
                            lastFrameElapsedMs = now

                            val encodedOk = processYuvFrameAndEmit(
                                image = image,
                                rotationDegrees = entry.sensorOrientation,
                                mirrorHorizontal = !entry.isBack,
                                profile = profile,
                                runMotion = motionTrackingEnabled && ((now - lastMotionAnalyzeElapsedMs) >= MOTION_INTERVAL_MS),
                                elapsedNowMs = now,
                            )
                            if (encodedOk && motionTrackingEnabled && ((now - lastMotionAnalyzeElapsedMs) >= MOTION_INTERVAL_MS)) {
                                lastMotionAnalyzeElapsedMs = now
                            }
                        } catch (_: Throwable) {
                            // Ignore transient frame conversion issues.
                        } finally {
                            runCatching { image.close() }
                        }
                    },
                    handler,
                )
            }.surface
        }
        camera2ActiveSurface = activeSurf

        camera2HasFlash = runCatching {
            (targetChars?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) ||
                    (cm.getCameraCharacteristics(openId)[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true)
        }.getOrDefault(defaultValue = false)
        camera2AeCompRange = runCatching {
            targetChars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        }.getOrNull()
        camera2LowLightBoostSupported =
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) &&
            runCatching {
                val modes = targetChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
                modes?.contains(CameraCharacteristics.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY) == true
            }.getOrDefault(defaultValue = false)
        @Suppress("PARENTHESES")
        camera2LowLightFpsRange = runCatching {
            val ranges =
                targetChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    ?.toList().orEmpty()
            ranges
                .asSequence()
                .filter { r -> ((r.upper in 24..30) && (r.lower >= 15)) }
                .maxByOrNull { it.lower }
                ?: ranges
                    .asSequence()
                    .filter { it.upper in 24..30 }
                    .maxByOrNull { it.lower }
                ?: ranges
                    .asSequence()
                    .filter { it.lower >= 15 }
                    .maxByOrNull { it.upper }
        }.getOrNull()

        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish(ok: Boolean, msg: String) {
            if (completed.compareAndSet(false, true)) {
                if (requestSeq == bindSeq.get()) {
                    isStarting = false
                    releaseInitWakeLock()
                }
                mainExecutor.execute { onComplete?.invoke(ok, msg) }
            }
        }
        // Supersede-safe cleanup: close ONLY this request's reader/thread. The shared
        // fields may already belong to a newer request, so null them on identity match.
        fun closeSupersededLocals() {
            reader?.let { r ->
                runCatching { r.close() }
                if (camera2ImageReader === r) camera2ImageReader = null
            }
            runCatching { thread.quitSafely() }
            if (camera2Thread === thread) {
                camera2Thread = null
                camera2Handler = null
            }
        }

        try {
            cm.openCamera(
                openId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (requestSeq != bindSeq.get()) {
                            runCatching { device.close() }
                            closeSupersededLocals()
                            finish(ok = false, msg = "Superseded by newer camera request")
                            return
                        }
                        camera2Device = device
                        try {
                            val surface = camera2ActiveSurface ?: reader?.surface ?: run {
                                failDirectCamera2(
                                    requestSeq,
                                    "Camera2 capture surface unavailable for ${entry.label}",
                                    ::finish,
                                )
                                return
                            }
                            val stateCallback = object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (requestSeq != bindSeq.get()) {
                                        runCatching { session.close() }
                                        runCatching { device.close() }
                                        closeSupersededLocals()
                                        finish(
                                            ok = false,
                                            msg = "Superseded by newer camera request",
                                        )
                                        return
                                    }
                                    camera2Session = session
                                    activeEntry = entry
                                    activeLens = classifyPreset(entry)
                                    desiredZoomRatio = zoomRatio.coerceIn(entry.minZoom, entry.maxZoom)
                                    val started = applyCamera2RepeatingRequest(device, session, surface)
                                    if (started) {
                                        lastStartElapsedMs = SystemClock.elapsedRealtime()
                                        isStarting = false
                                        isStreaming = true
                                        val zoomNote = if (desiredZoomRatio != 1f) {
                                            " @ ${"%.1f".format(desiredZoomRatio)}x"
                                        } else {
                                            ""
                                        }
                                        val msg = "Camera started (Camera2): ${entry.label}$zoomNote (${streamQuality.label})"
                                        mainExecutor.execute {
                                            emitStatus(streaming = true, message = msg)
                                        }
                                        finish(ok = true, msg = msg)
                                    } else {
                                        failDirectCamera2(requestSeq, "Camera2 repeating request failed for ${entry.label}", ::finish)
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    if (requestSeq != bindSeq.get()) {
                                        runCatching { session.close() }
                                        runCatching { device.close() }
                                        closeSupersededLocals()
                                        finish(
                                            ok = false,
                                            msg = "Superseded by newer camera request",
                                        )
                                        return
                                    }
                                    failDirectCamera2(requestSeq, "Camera2 configure failed for ${entry.label}", ::finish)
                                }
                            }

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                val outputConfig = OutputConfiguration(surface)
                                physicalId?.let { outputConfig.setPhysicalCameraId(it) }
                                val sessionConfig = SessionConfiguration(
                                    SessionConfiguration.SESSION_REGULAR,
                                    listOf(outputConfig),
                                    { cmd -> handler.post(cmd) },
                                    stateCallback,
                                )
                                device.createCaptureSession(sessionConfig)
                            } else {
                                @Suppress("DEPRECATION")
                                device.createCaptureSession(listOf(surface), stateCallback, handler)
                            }
                        } catch (e: Exception) {
                            failDirectCamera2(
                                requestSeq,
                                BackgroundCameraPolicy.classifyCameraOpenError(
                                    cameraLabel = entry.label,
                                    throwable = e,
                                ),
                                ::finish,
                            )
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        runCatching { device.close() }
                        if (requestSeq != bindSeq.get()) {
                            closeSupersededLocals()
                            finish(ok = false, msg = "Superseded by newer camera request")
                            return
                        }
                        if (camera2Device === device) {
                            failDirectCamera2(
                                requestSeq,
                                BackgroundCameraPolicy.classifyCameraOpenError(
                                    cameraLabel = entry.label,
                                    cameraAccessReason = CameraAccessException.CAMERA_DISCONNECTED,
                                ),
                                ::finish,
                            )
                        }
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        runCatching { device.close() }
                        if (requestSeq != bindSeq.get()) {
                            closeSupersededLocals()
                            finish(ok = false, msg = "Superseded by newer camera request")
                            return
                        }
                        failDirectCamera2(
                            requestSeq,
                            BackgroundCameraPolicy.classifyCameraOpenError(
                                cameraLabel = entry.label,
                                cameraDeviceError = error,
                            ),
                            ::finish,
                        )
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            failDirectCamera2(
                requestSeq,
                BackgroundCameraPolicy.classifyCameraOpenError(
                    cameraLabel = entry.label,
                    throwable = e,
                ),
                ::finish,
            )
        }
    }

    private fun applyCameraXBrightness(camera: Camera) {
        val mode = brightnessMode
        val wantLowLight = mode != CameraBrightnessMode.NORMAL
        val llbSupported =
            runCatching { camera.cameraInfo.isLowLightBoostSupported }.getOrDefault(defaultValue = false)
        if (llbSupported) {
            val future = camera.cameraControl.enableLowLightBoostAsync(wantLowLight)
            future.addListener(
                {
                    try {
                        future.get()
                    } catch (e: ExecutionException) {
                        Log.w(TAG, "CameraX low-light boost failed: ${e.cause?.message ?: e.message}")
                    } catch (e: Exception) {
                        Log.w(TAG, "CameraX low-light boost error: ${e.message}")
                    }
                },
                mainExecutor,
            )
        }

        val exposureState = camera.cameraInfo.exposureState
        if (exposureState.isExposureCompensationSupported) {
            val range = exposureState.exposureCompensationRange
            val targetIdx = if ((range.upper > 0) && (mode.evFraction > 0f)) {
                (range.upper * mode.evFraction).roundToInt().coerceIn(0, range.upper)
            } else {
                0.coerceIn(range.lower, range.upper)
            }
            val evFuture = camera.cameraControl.setExposureCompensationIndex(targetIdx)
            evFuture.addListener(
                {
                    try {
                        evFuture.get()
                    } catch (e: ExecutionException) {
                        Log.w(TAG, "CameraX exposure compensation failed: ${e.cause?.message ?: e.message}")
                    } catch (_: Exception) {
                        // Ignore transient cancellation when switching lenses.
                    }
                },
                mainExecutor,
            )
        }
    }

    private fun applyCamera2RepeatingRequest(
        device: CameraDevice,
        session: CameraCaptureSession,
        surface: Surface,
    ): Boolean {
        return runCatching {
            val mode = brightnessMode
            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                val afMode = if (isStaticSceneDampened) {
                    CaptureRequest.CONTROL_AF_MODE_AUTO
                } else {
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                }
                set(CaptureRequest.CONTROL_AF_MODE, afMode)
                if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) &&
                    camera2LowLightBoostSupported &&
                    (mode != CameraBrightnessMode.NORMAL)
                ) {
                    set(
                        CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY,
                    )
                } else {
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                }
                camera2AeCompRange?.let { aeRange ->
                    val targetIdx = if ((aeRange.upper > 0) && (mode.evFraction > 0f)) {
                        (aeRange.upper * mode.evFraction).roundToInt().coerceIn(0, aeRange.upper)
                    } else {
                        0.coerceIn(aeRange.lower, aeRange.upper)
                    }
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetIdx)
                }
                val fpsRange = camera2LowLightFpsRange
                if ((fpsRange != null) && (mode != CameraBrightnessMode.NORMAL)) {
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val z = activeCamera2Entry?.let { entry ->
                        desiredZoomRatio.coerceIn(entry.minZoom, entry.maxZoom)
                    }
                        ?: desiredZoomRatio
                    set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
                }
                set(
                    CaptureRequest.FLASH_MODE,
                    if (desiredTorchOn && camera2HasFlash) {
                        CaptureRequest.FLASH_MODE_TORCH
                    } else {
                        CaptureRequest.FLASH_MODE_OFF
                    },
                )
            }
            session.setRepeatingRequest(req.build(), null, camera2Handler)
            true
        }.onFailure { e ->
            Log.w(TAG, "applyCamera2RepeatingRequest failed: ${e.message}")
        }.getOrDefault(defaultValue = false)
    }

    private fun failDirectCamera2(
        requestSeq: Int,
        message: String,
        finish: (Boolean, String) -> Unit,
    ) {
        if (requestSeq != bindSeq.get()) {
            finish(false, "Superseded by newer camera request")
            return
        }
        isStarting = false
        desiredStreaming = false
        isStreaming = false
        closeDirectCamera2()
        mainExecutor.execute {
            if (requestSeq == bindSeq.get()) {
                cameraProvider = null
                boundCamera = null
                emitStatus(streaming = false, message = message)
            }
        }
        finish(false, message)
    }

    private fun turnOffAllTorches() {
        val cameraManager =
            (appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager) ?: return
        runCatching {
            cameraManager.cameraIdList.forEach { id ->
                runCatching { cameraManager.setTorchMode(id, false) }
            }
        }
    }


    private fun closeDirectCamera2() {
        // Close in reverse dependency order: session -> device -> reader -> thread.
        // Never call thread.join() here: closeDirectCamera2() runs on mainExecutor (ANR risk)
        // and from Camera2 callbacks running on camera2Thread itself (self-deadlock).
        val session = camera2Session
        camera2Session = null
        runCatching { session?.close() }

        val device = camera2Device
        camera2Device = null
        runCatching { device?.close() }

        val reader = camera2ImageReader
        camera2ImageReader = null
        runCatching { reader?.close() }

        activeCamera2Entry = null
        camera2HasFlash = false
        camera2LowLightBoostSupported = false
        camera2AeCompRange = null
        camera2LowLightFpsRange = null

        val thread = camera2Thread
        camera2Thread = null
        camera2Handler = null
        runCatching { thread?.quitSafely() }
    }

    private fun getOrCreateAnalysisExecutor(): java.util.concurrent.ExecutorService {
        return if (analysisExecutor == null) {
            Executors.newSingleThreadExecutor().also { analysisExecutor = it }
        } else {
            analysisExecutor!!
        }
    }

    private fun shutdownAnalysisExecutor() {
        val executor = analysisExecutor
        analysisExecutor = null
        // Never block the main thread on awaitTermination().
        runCatching { executor?.shutdownNow() }
    }

    private fun encodeAndEmitFrame(enhanced: Bitmap, profile: AdaptiveStreamProfile) {
        if (
            (videoCodecMode == VideoCodecMode.H264) &&
            h264Encoder.encodeBitmap(
                bitmap = enhanced,
                quality = profile.effectiveQuality,
                bitrateOverrideBps = profile.h264BitrateBps,
                fpsOverride = profile.h264Fps,
            )
        ) {
            return
        }
        val out = ByteArrayOutputStream(32 * 1024)
        enhanced.compress(Bitmap.CompressFormat.JPEG, profile.jpegQuality, out)
        onFrame(out.toByteArray())
    }

    private fun processYuvFrameAndEmit(
        image: Image,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        profile: AdaptiveStreamProfile,
        runMotion: Boolean,
        elapsedNowMs: Long,
    ): Boolean {
        val nv21 = yuv420888ToNv21(image) ?: return false
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val rawJpeg = ByteArrayOutputStream(32 * 1024)
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 82, rawJpeg)
        val decoded = BitmapFactory.decodeByteArray(rawJpeg.toByteArray(), 0, rawJpeg.size()) ?: return false
        var transformed: Bitmap? = null
        var enhanced: Bitmap? = null
        return try {
            transformed = scaleAndRotate(decoded, rotationDegrees, profile.cameraMaxWidth, mirrorHorizontal)
            enhanced = enhanceBitmapForLowLight(transformed)
            if (runMotion) {
                runMotionAnalysis(enhanced, elapsedNowMs)
            }
            encodeAndEmitFrame(enhanced, profile)
            true
        } finally {
            if ((enhanced != null) && (enhanced !== transformed) && (enhanced !== decoded)) {
                runCatching { enhanced.recycle() }
            }
            if ((transformed != null) && (transformed !== decoded)) {
                runCatching { transformed.recycle() }
            }
            runCatching { decoded.recycle() }
        }
    }

    private fun maybeEnableTorchForPitchDark(meanLuma: Float) {
        if (meanLuma >= 35f) {
            pitchDarkTorchTriggered = false
            return
        }
        if (
            (meanLuma >= 22f) || !isStreaming || desiredTorchOn ||
            automaticTorchSuppressedForSession || pitchDarkTorchTriggered
        ) {
            return
        }

        pitchDarkTorchTriggered = true
        val torchResult = setTorch(enabled = true)
        val enabled = torchResult.first
        val detail = torchResult.second
        if (enabled) {
            emitStatus(isStreaming, "Pitch dark detected; torch enabled automatically")
        } else {
            Log.w(TAG, "Automatic pitch-dark torch failed: $detail")
        }
    }

    private fun enhanceBitmapForLowLight(source: Bitmap): Bitmap {
        // Guarded: CameraX analysis and Camera2 callbacks can overlap briefly during
        // rapid path switches, and both share enhancePixelBuffer + luma smoothing state.
        synchronized(enhanceBufferLock) {
            val width = source.width
            val height = source.height
            val total = width * height
            if (total <= 0) return source

            if (enhancePixelBuffer.size != total) {
                enhancePixelBuffer = IntArray(total)
            }
            val pixels = enhancePixelBuffer
            source.getPixels(pixels, 0, width, 0, 0, width, height)

            val prevSmooth = smoothedMeanLuma.takeIf { it >= 0f }
            val enhancePair = LowLightEnhancer.enhanceArgbInPlace(
                pixels = pixels,
                mode = brightnessMode,
                smoothedMeanLuma = prevSmooth,
            )
            val effectiveMean = enhancePair.first
            val didEnhance = enhancePair.second
            smoothedMeanLuma = effectiveMean
            latestSceneBrightnessPercent = LowLightEnhancer.lumaToPercent(effectiveMean)
            maybeEnableTorchForPitchDark(effectiveMean)

            if (!didEnhance) return source

            val target = if (source.isMutable && (source.config == Bitmap.Config.ARGB_8888)) {
                source
            } else {
                source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
            }
            target.setPixels(pixels, 0, width, 0, 0, width, height)
            return target
        }
    }

    private fun clearedMotionResult(): MotionFrameResult = MotionFrameResult(
        valid = true,
        moving = false,
        score = 0f,
        illuminationShift = 0f,
        location = "",
        events = emptyList(),
        sceneBrightnessPercent = latestSceneBrightnessPercent,
        lightingCondition = if (smoothedMeanLuma >= 0f) {
            LowLightEnhancer.classifyLighting(smoothedMeanLuma)
        } else {
            ""
        },
    )

    private fun yuv420888ToNv21(image: Image): ByteArray? {
        if (image.planes.size < 3) return null
        val width = image.width
        val height = image.height
        val ySize = width * height
        val uvSize = (width * height) / 2
        val nv21 = ByteArray(ySize + uvSize)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var outPos = 0
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            if (yPixelStride == 1) {
                yBuf.position(rowStart)
                yBuf[nv21, outPos, width]
                outPos += width
            } else {
                for (col in 0 until width) {
                    nv21[outPos++] = yBuf[rowStart + (col * yPixelStride)]
                }
            }
        }

        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride
        for (row in 0 until chromaHeight) {
            val uRowStart = row * uRowStride
            val vRowStart = row * vRowStride
            for (col in 0 until chromaWidth) {
                nv21[outPos++] = vBuf[vRowStart + (col * vPixelStride)]
                nv21[outPos++] = uBuf[uRowStart + (col * uPixelStride)]
            }
        }
        return nv21
    }

    fun updateThermalState(thermalHeadroom: Float?, thermalStatus: String?, batteryTempC: Float?) {
        sceneVisionAnalyzer.updateThermalTelemetry(thermalHeadroom, thermalStatus, batteryTempC)
        val mlIntervalMs = when {
            thermalStatus in setOf(
                "SEVERE",
                "CRITICAL",
                "EMERGENCY",
                "SHUTDOWN",
            ) || ((thermalHeadroom ?: 0f) >= 0.95f) -> 2_000L // 0.5 fps
            thermalStatus == "MODERATE" || (thermalHeadroom ?: 0f) >= 0.85f -> 1_000L // 1.0 fps
            thermalStatus == "LIGHT" || (thermalHeadroom ?: 0f) >= 0.75f -> 500L // 2.0 fps
            else -> 250L // 4.0 fps
        }
        eglPipeline?.setAnalysisIntervalMs(mlIntervalMs)
    }

    fun teachHudObject(
        trackId: Int,
        label: String,
        category: String = "",
        attributes: List<String> = emptyList(),
    ): Boolean {
        return sceneVisionAnalyzer.teachHudObject(trackId, label, category, attributes)
    }

    fun forgetHudObject(trackId: Int): Boolean {
        return sceneVisionAnalyzer.forgetHudObject(trackId)
    }

    private fun runMotionAnalysisDirect(luma: ByteArray, elapsedNowMs: Long) {
        val gridW = 64
        val gridH = 48
        var lumaSum = 0L
        for (i in luma.indices) {
            lumaSum += (luma[i].toInt() and 0xFF)
        }
        val meanLuma = lumaSum.toFloat() / luma.size.coerceAtLeast(1)
        val globalLumaDelta =
            if (previousGridMeanLuma >= 0f) meanLuma - previousGridMeanLuma else 0f
        previousGridMeanLuma = meanLuma

        val vision = sceneVisionAnalyzer.getLatestSnapshot(elapsedNowMs)
        val result = motionAnalyzer.analyzeLumaGrid(
            currentLuma = luma,
            width = gridW,
            height = gridH,
            nowMs = elapsedNowMs,
            semanticDetections = vision?.detections.orEmpty(),
            sceneLabels = vision?.sceneLabels.orEmpty(),
            newSceneLabels = vision?.newSceneLabels.orEmpty(),
        )
        if (result.valid) {
            var zoneMask = 0
            for (region in result.summary.regions) {
                val cx = ((region.left + region.right) * 0.5f).coerceIn(0f, 0.999f)
                val cy = ((region.top + region.bottom) * 0.5f).coerceIn(0f, 0.999f)
                val col = (cx * 3f).toInt().coerceIn(0, 2)
                val row = (cy * 3f).toInt().coerceIn(0, 2)
                zoneMask = zoneMask or (1 shl ((row * 3) + col))
            }
            val activeZones = Integer.bitCount(zoneMask)
            val hasPersonOrFace = result.summary.regions.any { r ->
                (r.kind == "face") || (r.kind == "person")
            }
            val visualObs = VisualMotionObservation(
                motionDetected = result.moving,
                motionScore = result.score,
                changedZoneCount = if (activeZones > 0) activeZones else if (result.moving) 1 else 0,
                globalLumaDelta = globalLumaDelta,
                personOrFaceDetected = hasPersonOrFace,
                activeZonesBitmask = zoneMask,
                timestampMs = System.currentTimeMillis(),
            )
            val presence = onVisualPresenceEvaluate?.invoke(visualObs)
            val emitMotionEvents = (presence == null) || presence.presenceConfirmed

            lastMotionDetected = result.moving && emitMotionEvents
            if (result.moving) {
                if (isStaticSceneDampened) {
                    isStaticSceneDampened = false
                    mainExecutor.execute { refreshCamera2RepeatingRequest() }
                }
                staticSceneStartTimeMs = 0L
            } else {
                if (staticSceneStartTimeMs == 0L) {
                    staticSceneStartTimeMs = elapsedNowMs
                } else if (!isStaticSceneDampened && (elapsedNowMs - staticSceneStartTimeMs >= 5000L)) {
                    isStaticSceneDampened = true
                    mainExecutor.execute { refreshCamera2RepeatingRequest() }
                }
            }
            onMotionState(result)
        }
    }

    private fun refreshCamera2RepeatingRequest() {
        val dev = camera2Device ?: return
        val sess = camera2Session ?: return
        val surf = camera2ActiveSurface ?: return
        applyCamera2RepeatingRequest(dev, sess, surf)
    }

    private fun runMotionAnalysis(bitmap: Bitmap, elapsedNowMs: Long) {
        sceneVisionAnalyzer.submitFrame(bitmap, lastMotionDetected, elapsedNowMs)

        val gridW = 64
        val gridH = 48
        val small = bitmap.scale(gridW, gridH, filter = false)
        try {
            val total = gridW * gridH
            val luma = synchronized(motionBufferLock) {
                if (motionPixelBuffer.size != total) {
                    motionPixelBuffer = IntArray(total)
                    motionLumaBuffer = ByteArray(total)
                }
                small.getPixels(motionPixelBuffer, 0, gridW, 0, 0, gridW, gridH)
                val p = motionPixelBuffer
                val l = motionLumaBuffer
                for (i in 0 until total) {
                    val px = p[i]
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    val y = ((r * 77) + (g * 150) + (b * 29)) ushr 8
                    l[i] = y.toByte()
                }
                l
            }
            var lumaSum = 0L
            for (i in 0 until total) {
                lumaSum += (luma[i].toInt() and 0xFF)
            }
            val meanLuma = lumaSum.toFloat() / total.coerceAtLeast(1)
            val globalLumaDelta = if (previousGridMeanLuma >= 0f) meanLuma - previousGridMeanLuma else 0f
            previousGridMeanLuma = meanLuma

            val vision = sceneVisionAnalyzer.getLatestSnapshot(elapsedNowMs)
            val result = motionAnalyzer.analyzeLumaGrid(
                currentLuma = luma,
                width = gridW,
                height = gridH,
                nowMs = elapsedNowMs,
                semanticDetections = vision?.detections.orEmpty(),
                sceneLabels = vision?.sceneLabels.orEmpty(),
                newSceneLabels = vision?.newSceneLabels.orEmpty(),
            )
            if (result.valid) {
                var zoneMask = 0
                for (region in result.summary.regions) {
                    val cx = ((region.left + region.right) * 0.5f).coerceIn(0f, 0.999f)
                    val cy = ((region.top + region.bottom) * 0.5f).coerceIn(0f, 0.999f)
                    val col = (cx * 3f).toInt().coerceIn(0, 2)
                    val row = (cy * 3f).toInt().coerceIn(0, 2)
                    zoneMask = zoneMask or (1 shl ((row * 3) + col))
                }
                val activeZones = Integer.bitCount(zoneMask)
                val hasPersonOrFace = result.summary.regions.any { r ->
                    (r.kind == "face") || (r.kind == "person")
                }
                val visualObs = VisualMotionObservation(
                    motionDetected = result.moving,
                    motionScore = result.score,
                    changedZoneCount = if (activeZones > 0) activeZones else if (result.moving) 1 else 0,
                    globalLumaDelta = globalLumaDelta,
                    personOrFaceDetected = hasPersonOrFace,
                    activeZonesBitmask = zoneMask,
                    timestampMs = System.currentTimeMillis(),
                )
                val presence = onVisualPresenceEvaluate?.invoke(visualObs)
                val emitMotionEvents = (presence == null) || presence.presenceConfirmed

                lastMotionDetected = result.moving && emitMotionEvents
                onMotionState(result)
                if (emitMotionEvents) {
                    for (evt in result.events) {
                        onMotionEvent(
                            WireMessage.MonitorEvent(
                                type = MonitorEventType.MOTION,
                                title = evt.title,
                                detail = if ((presence != null) && (presence.corroboratedModalities.size >= 2)) {
                                    "${evt.detail} \u00B7 ${presence.summary}"
                                } else {
                                    evt.detail
                                },
                                motionScore = evt.score.coerceAtLeast(evt.peakScore),
                                location = evt.location,
                                timestampMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
            }
        } finally {
            if (small !== bitmap) runCatching { small.recycle() }
        }
    }

    private fun isOwnerStarted(owner: LifecycleOwner?): Boolean =
        owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true

    @SuppressLint("UnsafeOptInUsageError")
    private fun buildCameraXSelectorForId(cameraId: String): CameraSelector =
        CameraSelector.Builder()
            .addCameraFilter { infos ->
                infos.filter { info ->
                    runCatching { info.cameraId == cameraId }
                        .getOrDefault(defaultValue = false)
                }
            }
            .build()

    private fun classifyPreset(entry: CameraEntry): CameraLens = when {
        !entry.isBack -> CameraLens.FRONT
        entry.equivalentMm in (1f..17.9f) -> CameraLens.ULTRA_WIDE
        (entry.cameraId == "2") && entry.isBack && (entry.equivalentMm <= 0f) -> CameraLens.ULTRA_WIDE
        else -> CameraLens.BACK
    }

    private fun resolveEntryForPreset(preset: CameraLens): Pair<CameraEntry, Float>? {
        val entries = catalogEntries
        if (entries.isEmpty()) return null
        return when (preset) {
            CameraLens.ULTRA_WIDE -> {
                // 1) Standalone rear ultra-wide (< 18mm eq)
                entries
                    .asSequence()
                    .filter { e ->
                        e.isBack && (e.physicalId == null) && (e.equivalentMm in (1f..17.9f))
                    }
                    .minByOrNull(CameraEntry::equivalentMm)
                    ?.let { it to it.minZoom.coerceAtMost(1f) }
                // 2) Physical rear ultra-wide sub-camera (< 18mm eq)
                    ?: entries
                        .asSequence()
                        .filter { e ->
                            e.isBack && (e.physicalId != null) && (e.equivalentMm in (1f..17.9f))
                        }
                        .minByOrNull(CameraEntry::equivalentMm)
                        ?.let { it to it.minZoom.coerceAtMost(1f) }
                    // 3) Samsung Galaxy A-series standalone ID "2" rear camera
                    ?: entries
                        .firstOrNull { e ->
                            e.isBack && (e.physicalId == null) && (e.cameraId == "2")
                        }
                        ?.let { it to it.minZoom.coerceAtMost(1f) }
                    // 4) Logical multi-camera exposing optical wide zoom (< 0.95x)
                    ?: entries
                        .asSequence()
                        .filter { e -> e.isBack && (e.minZoom < 0.95f) }
                        .minByOrNull(CameraEntry::minZoom)
                        ?.let { it to it.minZoom }
                    // 5) Widest rear camera available
                    ?: run {
                        val widestRear = entries
                            .asSequence()
                            .filter { e -> e.isBack && (e.equivalentMm > 0f) }
                            .minByOrNull(CameraEntry::equivalentMm)
                            ?: entries.firstOrNull(CameraEntry::isBack)
                            ?: entries.first()
                        widestRear to widestRear.minZoom.coerceAtMost(1f)
                    }
            }

            CameraLens.BACK -> {
                val mainBack = entries.firstOrNull { e ->
                    e.isBack && (e.physicalId == null) && (e.cameraId == "0")
                }
                    ?: entries.firstOrNull { e ->
                        e.isBack && (e.physicalId == null) && (e.equivalentMm >= 18f)
                    }
                    ?: entries.firstOrNull(CameraEntry::isBack)
                    ?: entries.first()
                mainBack to 1f.coerceIn(mainBack.minZoom, mainBack.maxZoom)
            }

            CameraLens.FRONT -> {
                val front = entries.firstOrNull { e ->
                    !e.isBack && (e.physicalId == null)
                }
                    ?: entries.firstOrNull { e -> !e.isBack }
                    ?: entries.first()
                front to 1f.coerceIn(front.minZoom, front.maxZoom)
            }
        }
    }

    private fun discoverCameraCatalog(): List<CameraEntry> {
        val cm = (appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)
            ?: return emptyList()
        val publicIds = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        val publicSet = publicIds.toSet()
        val entries = mutableListOf<CameraEntry>()

        for (id in publicIds) {
            val chars = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            entries += buildEntry(logicalId = id, cameraId = id, physicalId = null, chars = chars)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val physicalIds = runCatching { chars.physicalCameraIds }.getOrDefault(emptySet())
                for (physId in physicalIds) {
                    if ((physId == id) || (physId in publicSet)) continue
                    val physChars = runCatching { cm.getCameraCharacteristics(physId) }.getOrNull() ?: continue
                    entries += buildEntry(logicalId = id, cameraId = physId, physicalId = physId, chars = physChars)
                }
            }
        }

        // Order: Rear lenses (widest first, standalone before physical), then Front lenses.
        return entries.sortedWith(
            compareBy(
                { e -> !e.isBack },
                { e -> e.physicalId != null },
                { e -> if (e.equivalentMm > 0f) e.equivalentMm else 999f },
                CameraEntry::cameraId,
            ),
        )
    }

    private fun buildEntry(
        logicalId: String,
        cameraId: String,
        physicalId: String?,
        chars: CameraCharacteristics,
    ): CameraEntry {
        val facing =
            chars[CameraCharacteristics.LENS_FACING] ?: CameraCharacteristics.LENS_FACING_BACK
        val isBack = facing != CameraCharacteristics.LENS_FACING_FRONT
        val eqMm = computeEquivalentMm(chars)
        val orientation = chars[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90
        val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]
        } else {
            null
        }
        val minZoom = (zoomRange?.lower ?: 1f).coerceAtLeast(0.25f)
        val maxZoom = (zoomRange?.upper ?: 1f).coerceAtLeast(minZoom)

        val facingLabel = if (isBack) "Rear" else "Front"
        val kind = when {
            !isBack -> "Selfie"
            eqMm in (1f..17.9f) -> "Ultra-Wide"
            eqMm in (18f..26.9f) -> "Wide"
            eqMm in (27f..44.9f) -> "Main"
            eqMm >= 45f -> "Tele"
            else -> "Lens"
        }
        val mmTag = if (eqMm > 0f) " ${eqMm.roundToInt()}mm" else ""
        val zoomTag = if (minZoom < 0.95f) " (${"%.1f".format(minZoom)}x)" else ""
        val idTag = if (physicalId == null) "ID $cameraId" else "ID $logicalId/$physicalId"
        val label = "$idTag \u00B7 $facingLabel $kind$mmTag$zoomTag"
        val key = if (physicalId == null) "camera:$cameraId" else "physical:$logicalId:$physicalId"

        return CameraEntry(
            key = key,
            logicalId = logicalId,
            cameraId = cameraId,
            physicalId = physicalId,
            isBack = isBack,
            equivalentMm = eqMm,
            minZoom = minZoom,
            maxZoom = maxZoom,
            sensorOrientation = orientation,
            label = label,
        )
    }

    private fun computeEquivalentMm(chars: CameraCharacteristics): Float {
        val focals = chars[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]
        val sensor = chars[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        if ((focals == null) || focals.isEmpty() || (sensor == null) || (sensor.width <= 0f)) return 0f
        return (focals[0] * 36f) / sensor.width
    }

    private fun emitStatus(streaming: Boolean, message: String) {
        onStatusChange(
            CameraRuntimeInfo(
                streaming = streaming,
                lens = activeLens,
                activeKey = getActiveKey(),
                activeLabel = getActiveLabel(),
                zoomRatio = desiredZoomRatio,
                catalog = getCatalog(),
                message = message,
                brightnessMode = brightnessMode,
                sceneBrightnessPercent = latestSceneBrightnessPercent,
                flashlightOn = desiredTorchOn,
            ),
        )
    }

    private fun scaleAndRotate(
        source: Bitmap,
        rotationDegrees: Int,
        maxWidth: Int,
        mirrorHorizontal: Boolean = false,
    ): Bitmap {
        val effectiveWidth = if ((rotationDegrees % 180) != 0) source.height else source.width
        val scale = (maxWidth.toFloat() / effectiveWidth.toFloat()).coerceAtMost(1f)
        if ((rotationDegrees == 0) && !mirrorHorizontal && (scale >= 0.99f)) return source

        val matrix = Matrix()
        if (rotationDegrees != 0) {
            matrix.postRotate(rotationDegrees.toFloat())
        }
        if (mirrorHorizontal) {
            matrix.postScale(-1f, 1f)
        }
        if (scale < 0.99f) {
            matrix.postScale(scale, scale)
        }
        val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return if ((rotationDegrees == 0) && !mirrorHorizontal) {
            source.scale(targetW, targetH)
        } else {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }
    }

    internal companion object {
        const val TAG = "RemoteMonitorHost"
        const val MOTION_INTERVAL_MS = 200L
        const val CAMERA_INIT_WAKE_LOCK_TIMEOUT_MS = 15_000L

        /**
         * Snaps the requested capture resolution to a sensor-supported 16:9 or 4:3 HD size
         * (e.g., 1280x720 or 960x720) rather than down-snapping to CIF (352x288).
         */
        internal fun chooseSupportedYuvSize(
            supported: List<Pair<Int, Int>>,
            wantW: Int,
            wantH: Int,
        ): Pair<Int, Int> {
            val fallbackW = (wantW.coerceIn(640, 1920) and -2)
            val fallbackH = (wantH.coerceIn(360, 1080) and -2)
            val valid = supported.filter { p -> p.first >= 2 && p.second >= 2 }
            if (valid.isEmpty()) return fallbackW to fallbackH
            valid.firstOrNull { p -> (p.first == wantW) && (p.second == wantH) }?.let { return it }

            val maxCapW = maxOf(wantW, 1920)
            val maxCapH = maxOf(wantH, 1080)
            val capped = valid.filter { p -> p.first <= maxCapW && p.second <= maxCapH }.ifEmpty { valid }
            // Avoid tiny CIF/QVGA modes (e.g., 352x288) whenever VGA/HD modes exist.
            val nonTiny = capped.filter { p -> p.first >= 640 && p.second >= 480 }.ifEmpty { capped }

            // Prefer standard 16:9 or 4:3 aspect ratios for crisp HD encoding and clean HUD framing.
            val standardAspect = nonTiny.filter { p ->
                val aspect = p.first.toFloat() / p.second.toFloat()
                kotlin.math.abs(aspect - (16f / 9f)) <= 0.12f ||
                        kotlin.math.abs(aspect - (4f / 3f)) <= 0.12f
            }.ifEmpty { nonTiny }

            val targetAspect = wantW.coerceAtLeast(1).toFloat() / wantH.coerceAtLeast(1).toFloat()
            // Prefer the smallest standard HD size that covers at least wantW x wantH (e.g., 960x720
            // or 1280x720 when 960x540 isn't listed); otherwise pick the highest-resolution standard size.
            val covering = standardAspect.filter { p -> p.first >= wantW && p.second >= wantH }
            if (covering.isNotEmpty()) {
                return covering.minWithOrNull(
                    compareBy(
                        { p -> p.first.toLong() * p.second.toLong() },
                        { p -> kotlin.math.abs((p.first.toFloat() / p.second.toFloat()) - targetAspect) },
                    ),
                ) ?: (fallbackW to fallbackH)
            }
            return standardAspect.maxWithOrNull(
                compareBy(
                    { p -> p.first.toLong() * p.second.toLong() },
                    { p -> -kotlin.math.abs((p.first.toFloat() / p.second.toFloat()) - targetAspect) },
                ),
            ) ?: (fallbackW to fallbackH)
        }
    }
}
