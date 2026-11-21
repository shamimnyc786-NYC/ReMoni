package com.example.remotemonitor.host

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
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
import android.os.SystemClock
import android.util.Log
import android.util.Range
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
import androidx.lifecycle.LifecycleOwner
import com.example.remotemonitor.analysis.LowLightEnhancer
import com.example.remotemonitor.analysis.MotionAnalyzer
import com.example.remotemonitor.analysis.MotionFrameResult
import com.example.remotemonitor.protocol.CameraBrightnessMode
import com.example.remotemonitor.protocol.CameraLens
import com.example.remotemonitor.protocol.CameraSourceInfo
import com.example.remotemonitor.protocol.MonitorEventType
import com.example.remotemonitor.protocol.StreamQuality
import com.example.remotemonitor.protocol.VideoCodecMode
import com.example.remotemonitor.protocol.WireMessage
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
)

class CameraStreamer(
    context: Context,
    private val onFrame: (ByteArray) -> Unit,
    onH264Frame: (ByteArray) -> Unit = {},
    private val onMotionState: (MotionFrameResult) -> Unit,
    private val onMotionEvent: (WireMessage.MonitorEvent) -> Unit,
    private val onStatusChange: (CameraRuntimeInfo) -> Unit,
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
    private val h264Encoder = H264HardwareEncoder(onEncodedPacket = onH264Frame)

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var activityLifecycleOwner: LifecycleOwner? = null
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
    private var desiredTorchOn: Boolean = false
    private var lastFrameElapsedMs: Long = 0L
    private var lastMotionAnalyzeElapsedMs: Long = 0L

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

    @Volatile
    private var streamQuality: StreamQuality = StreamQuality.MEDIUM

    @Volatile
    private var videoCodecMode: VideoCodecMode = VideoCodecMode.H264

    @Volatile
    var motionTrackingEnabled: Boolean = false
        private set

    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest.asStateFlow()

    @Volatile
    var isStreaming: Boolean = false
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

    fun setVideoCodecMode(mode: VideoCodecMode): Pair<Boolean, String> {
        videoCodecMode = mode
        if (mode == VideoCodecMode.H264) {
            h264Encoder.requestKeyFrame()
        } else {
            h264Encoder.release()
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
        if (activeEntry == null && discovered.isNotEmpty()) {
            activeEntry = try {
                resolveEntryForPreset(activeLens)?.first
            } catch (e: Exception) {
                Log.w(TAG, "resolveEntryForPreset failed: ${e.message}")
                null
            }
        }
        val summary = try {
            discovered.joinToString(" | ") {
                "${it.label} [key=${it.key}, zoom=${"%.1f".format(it.minZoom)}..${"%.1f".format(it.maxZoom)}]"
            }
        } catch (e: Exception) {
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
    }

    fun setBrightnessMode(mode: CameraBrightnessMode): Pair<Boolean, String> {
        brightnessMode = mode
        smoothedMeanLuma = -1f
        val cxCam = boundCamera
        if (isStreaming && cxCam != null) {
            mainExecutor.execute {
                if (boundCamera === cxCam) {
                    applyCameraXBrightness(cxCam)
                }
            }
        }
        val c2Session = camera2Session
        val c2Device = camera2Device
        val c2Surface = camera2ImageReader?.surface
        if (isStreaming && c2Session != null && c2Device != null && c2Surface != null) {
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

    fun attachServiceLifecycle(owner: LifecycleOwner?, hasCameraFgs: Boolean) {
        mainExecutor.execute {
            serviceLifecycleOwner = owner
            serviceHasCameraFgs = owner != null && hasCameraFgs
            if (owner == null && isStreaming && activityLifecycleOwner == null) {
                isStreaming = false
                boundCamera = null
                _surfaceRequest.value = null
                val provider = cameraProvider
                runCatching { provider?.unbindAll() }
                cameraProvider = null
                closeDirectCamera2()
                shutdownAnalysisExecutor()
            }
        }
    }

    fun attachLifecycleOwner(owner: LifecycleOwner?) {
        mainExecutor.execute {
            activityLifecycleOwner = owner
            if (owner == null) {
                _surfaceRequest.value = null
                if (desiredStreaming) {
                    if (serviceHasCameraFgs && isOwnerStarted(serviceLifecycleOwner)) {
                        startCurrentEntry()
                    } else if (isStreaming && camera2Device == null) {
                        isStreaming = false
                        boundCamera = null
                        val provider = cameraProvider
                        runCatching { provider?.unbindAll() }
                        cameraProvider = null
                    }
                }
            } else if (desiredStreaming) {
                startCurrentEntry()
            }
        }
    }

    fun start(lens: CameraLens = activeLens, onComplete: ((Boolean, String) -> Unit)? = null) {
        if (catalogEntries.isEmpty()) refreshCatalog()
        val existing = activeEntry
        val (entry, defaultZoom) = if (existing != null && classifyPreset(existing) == lens) {
            existing to desiredZoomRatio
        } else {
            resolveEntryForPreset(lens) ?: run {
                onComplete?.invoke(false, "No camera available on this device")
                return
            }
        }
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
        val explicitEntry = catalogEntries.firstOrNull {
            it.key.equals(trimmed, ignoreCase = true) ||
                it.cameraId.equals(trimmed, ignoreCase = true)
        }
        if (explicitEntry != null) {
            val preset = classifyPreset(explicitEntry)
            val targetZoom = if (preset == CameraLens.ULTRA_WIDE && explicitEntry.minZoom < 0.95f) {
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
                emitStatus(false, msg)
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
        val (entry, defaultZoom) = resolved
        activeEntry = entry
        activeLens = preset
        desiredZoomRatio = defaultZoom.coerceIn(entry.minZoom, entry.maxZoom)
        if (isStreaming || desiredStreaming || startIfStopped) {
            startEntry(entry, desiredZoomRatio, onComplete)
        } else {
            val msg = "Camera selected: ${entry.label}"
            emitStatus(false, msg)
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
        val clamped = if (entry != null) {
            requestedZoom.coerceIn(entry.minZoom, entry.maxZoom)
        } else {
            requestedZoom.coerceIn(0.5f, 10f)
        }
        desiredZoomRatio = clamped

        val cxCam = boundCamera
        if (isStreaming && cxCam != null) {
            val range = cxCam.cameraInfo.zoomState.value
            val finalZoom = if (range != null) {
                clamped.coerceIn(range.minZoomRatio, range.maxZoomRatio)
            } else {
                clamped
            }
            desiredZoomRatio = finalZoom
            cxCam.cameraControl.setZoomRatio(finalZoom)
            val msg = "Zoom set to ${"%.1f".format(finalZoom)}x (${getActiveLabel()})"
            emitStatus(true, msg)
            return true to msg
        }

        val c2Session = camera2Session
        val c2Device = camera2Device
        val c2Surface = camera2ImageReader?.surface
        if (isStreaming && c2Session != null && c2Device != null && c2Surface != null) {
            val ok = applyCamera2RepeatingRequest(c2Device, c2Session, c2Surface)
            val msg = if (ok) {
                "Zoom set to ${"%.1f".format(clamped)}x (${getActiveLabel()})"
            } else {
                "Zoom not supported on ${getActiveLabel()}"
            }
            emitStatus(true, msg)
            return ok to msg
        }

        val msg = "Zoom queued: ${"%.1f".format(clamped)}x"
        emitStatus(isStreaming, msg)
        return true to msg
    }

    fun setTorch(enabled: Boolean): Pair<Boolean, String> {
        desiredTorchOn = enabled
        val camera = boundCamera
        if (isStreaming && camera != null) {
            return if (camera.cameraInfo.hasFlashUnit()) {
                camera.cameraControl.enableTorch(enabled)
                true to if (enabled) "Flashlight ON" else "Flashlight OFF"
            } else {
                desiredTorchOn = false
                false to "Active lens has no flash unit"
            }
        }
        val c2Session = camera2Session
        val c2Device = camera2Device
        val c2Surface = camera2ImageReader?.surface
        if (isStreaming && c2Session != null && c2Device != null && c2Surface != null) {
            if (enabled && !camera2HasFlash) {
                desiredTorchOn = false
                return false to "Active lens has no flash unit"
            }
            val ok = applyCamera2RepeatingRequest(c2Device, c2Session, c2Surface)
            return if (ok) {
                true to if (enabled) "Flashlight ON" else "Flashlight OFF"
            } else {
                desiredTorchOn = false
                false to "Active lens has no flash unit"
            }
        }

        val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return false to "CameraManager unavailable"
        return try {
            val flashCamId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && isBack
            } ?: cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }

            if (flashCamId == null) {
                desiredTorchOn = false
                false to "No flash unit found on device"
            } else {
                cameraManager.setTorchMode(flashCamId, enabled)
                true to if (enabled) "Flashlight ON" else "Flashlight OFF"
            }
        } catch (e: Exception) {
            desiredTorchOn = false
            false to "Flashlight error: ${e.message ?: "unavailable"}"
        }
    }

    fun stop(notify: Boolean = true) {
        bindSeq.incrementAndGet()
        val wasStreaming = isStreaming || desiredStreaming
        desiredStreaming = false
        desiredTorchOn = false
        isStreaming = false
        boundCamera = null
        _surfaceRequest.value = null
        lastMotionDetected = false
        smoothedMeanLuma = -1f
        motionAnalyzer.reset()
        sceneVisionAnalyzer.release()
        h264Encoder.release()
        onMotionState(clearedMotionResult())
        mainExecutor.execute {
            // Unbind CameraX use-cases first, then clear the provider reference
            val provider = cameraProvider
            runCatching { provider?.unbindAll() }
            cameraProvider = null
            // Close Camera2 path
            closeDirectCamera2()
            // Best-effort: extinguish any CameraManager torch left on by setTorch().
            turnOffAllTorches()
            // Shutdown the analysis executor to release its thread
            shutdownAnalysisExecutor()
        }
        if (notify && wasStreaming) {
            emitStatus(false, "Camera stream stopped")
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
        mainExecutor.execute {
            if (requestSeq != bindSeq.get()) {
                onComplete?.invoke(false, "Superseded by newer camera request")
                return@execute
            }

            val activityOwner = activityLifecycleOwner
            val serviceOwner = serviceLifecycleOwner
            val activityVisible = isOwnerStarted(activityOwner)
            val serviceReady = serviceHasCameraFgs && isOwnerStarted(serviceOwner)

            val (chosenOwner, attachPreview) = when {
                activityVisible && activityOwner != null -> activityOwner to true
                serviceReady && serviceOwner != null -> serviceOwner to false
                else -> {
                    desiredStreaming = false
                    onComplete?.invoke(
                        false,
                        "Host screen is locked or backgrounded - wake/open Host app to start camera",
                    )
                    return@execute
                }
            }

            desiredStreaming = true
            motionAnalyzer.reset()
            closeDirectCamera2()

            // Physical sub-cameras (logicalId/physicalId) require direct Camera2 OutputConfiguration.setPhysicalCameraId.
            if (entry.physicalId != null) {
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
                        val cameraXSupportsId = runCatching { provider.hasCamera(selector) }.getOrDefault(false)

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
                                val quality = streamQuality
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastFrameElapsedMs < quality.cameraIntervalMs) return@setAnalyzer
                                lastFrameElapsedMs = now

                                sourceBitmap = imageProxy.toBitmap()
                                val rotation = imageProxy.imageInfo.rotationDegrees
                                transformed = scaleAndRotate(sourceBitmap, rotation, quality.cameraMaxWidth)
                                enhanced = enhanceBitmapForLowLight(transformed)

                                if (motionTrackingEnabled && now - lastMotionAnalyzeElapsedMs >= MOTION_INTERVAL_MS) {
                                    lastMotionAnalyzeElapsedMs = now
                                    runMotionAnalysis(enhanced, now)
                                }

                                encodeAndEmitFrame(enhanced, quality)
                            } catch (_: Throwable) {
                                // Ignore transient frame conversion issues.
                            } finally {
                                if (enhanced != null && enhanced !== transformed && enhanced !== sourceBitmap) {
                                    runCatching { enhanced.recycle() }
                                }
                                if (transformed != null && transformed !== sourceBitmap) {
                                    runCatching { transformed.recycle() }
                                }
                                runCatching { sourceBitmap?.recycle() }
                                runCatching { imageProxy.close() }
                            }
                        }

                        provider.unbindAll()
                        val camera = if (attachPreview) {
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

                        boundCamera = camera
                        activeEntry = entry
                        activeLens = classifyPreset(entry)
                        isStreaming = true

                        val clampedZoom = zoomRatio.coerceIn(entry.minZoom, entry.maxZoom)
                        desiredZoomRatio = clampedZoom
                        if (clampedZoom != 1f || entry.minZoom < 0.95f) {
                            runCatching { camera.cameraControl.setZoomRatio(clampedZoom) }
                        }
                        applyCameraXBrightness(camera)
                        if (desiredTorchOn && camera.cameraInfo.hasFlashUnit()) {
                            camera.cameraControl.enableTorch(true)
                        }

                        val modeLabel = if (attachPreview) "" else ", background"
                        val zoomNote = if (clampedZoom != 1f) " @ ${"%.1f".format(clampedZoom)}x" else ""
                        val msg = "Camera live: ${entry.label}$zoomNote (${streamQuality.label}, ${brightnessMode.label}$modeLabel)"
                        emitStatus(true, msg)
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
            desiredStreaming = false
            isStreaming = false
            val msg = "CAMERA permission not granted on host"
            emitStatus(false, msg)
            onComplete?.invoke(false, msg)
            return
        }

        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cm == null) {
            desiredStreaming = false
            isStreaming = false
            val msg = "CameraManager unavailable"
            emitStatus(false, msg)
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
        val targetCharsEarly = runCatching {
            cm.getCameraCharacteristics(physicalId ?: openId)
        }.getOrNull() ?: runCatching {
            cm.getCameraCharacteristics(openId)
        }.getOrNull()
        val supportedYuvSizes = runCatching {
            targetCharsEarly?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.map { it.width to it.height }
        }.getOrNull().orEmpty()
        // Size the capture reader from stream quality, snapped to a sensor-supported
        // YUV size (falling back to the previous fixed 640x480).
        val wantW = (streamQuality.cameraMaxWidth.coerceIn(320, 1280) and -2).coerceAtLeast(320)
        val wantH = ((wantW * 3 / 4) and -2).coerceAtLeast(240)
        val (readerW, readerH) = chooseSupportedYuvSize(supportedYuvSizes, wantW, wantH)
        val reader = ImageReader.newInstance(readerW, readerH, ImageFormat.YUV_420_888, 2)
        camera2ImageReader = reader
        reader.setOnImageAvailableListener(
            { r ->
                val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val quality = streamQuality
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastFrameElapsedMs < quality.cameraIntervalMs) return@setOnImageAvailableListener
                    lastFrameElapsedMs = now

                    val encodedOk = processYuvFrameAndEmit(
                        image = image,
                        rotationDegrees = entry.sensorOrientation,
                        mirrorHorizontal = !entry.isBack,
                        quality = quality,
                        runMotion = motionTrackingEnabled && now - lastMotionAnalyzeElapsedMs >= MOTION_INTERVAL_MS,
                        elapsedNowMs = now,
                    )
                    if (encodedOk && motionTrackingEnabled && now - lastMotionAnalyzeElapsedMs >= MOTION_INTERVAL_MS) {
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

        val targetChars = targetCharsEarly

        camera2HasFlash = runCatching {
            targetChars?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true ||
                cm.getCameraCharacteristics(openId)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }.getOrDefault(false)
        camera2AeCompRange = runCatching {
            targetChars?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        }.getOrNull()
        camera2LowLightBoostSupported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                val modes = targetChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
                modes?.contains(CameraCharacteristics.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY) == true
            }.getOrDefault(false)
        } else {
            false
        }
        camera2LowLightFpsRange = runCatching {
            val ranges = targetChars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ranges
                ?.filter { it.upper in 20..30 && it.lower <= 15 }
                ?.minByOrNull { it.lower }
        }.getOrNull()

        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish(ok: Boolean, msg: String) {
            if (completed.compareAndSet(false, true)) {
                mainExecutor.execute { onComplete?.invoke(ok, msg) }
            }
        }
        // Supersede-safe cleanup: close ONLY this request's reader/thread. The shared
        // fields may already belong to a newer request, so null them on identity match.
        fun closeSupersededLocals() {
            runCatching { reader.close() }
            runCatching { thread.quitSafely() }
            if (camera2ImageReader === reader) camera2ImageReader = null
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
                            finish(false, "Superseded by newer camera request")
                            return
                        }
                        camera2Device = device
                        try {
                            val surface = reader.surface
                            val stateCallback = object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (requestSeq != bindSeq.get()) {
                                        runCatching { session.close() }
                                        runCatching { device.close() }
                                        closeSupersededLocals()
                                        finish(false, "Superseded by newer camera request")
                                        return
                                    }
                                    camera2Session = session
                                    activeEntry = entry
                                    activeLens = classifyPreset(entry)
                                    desiredZoomRatio = zoomRatio.coerceIn(entry.minZoom, entry.maxZoom)
                                    val started = applyCamera2RepeatingRequest(device, session, surface)
                                    if (started) {
                                        isStreaming = true
                                        val zoomNote = if (desiredZoomRatio != 1f) {
                                            " @ ${"%.1f".format(desiredZoomRatio)}x"
                                        } else {
                                            ""
                                        }
                                        val msg = "Camera2 live: ${entry.label}$zoomNote (${streamQuality.label})"
                                        mainExecutor.execute {
                                            emitStatus(true, msg)
                                        }
                                        finish(true, msg)
                                    } else {
                                        failDirectCamera2(requestSeq, "Camera2 repeating request failed for ${entry.label}", ::finish)
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    if (requestSeq != bindSeq.get()) {
                                        runCatching { session.close() }
                                        runCatching { device.close() }
                                        closeSupersededLocals()
                                        finish(false, "Superseded by newer camera request")
                                        return
                                    }
                                    failDirectCamera2(requestSeq, "Camera2 configure failed for ${entry.label}", ::finish)
                                }
                            }

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                val outputConfig = OutputConfiguration(surface)
                                if (physicalId != null) {
                                    outputConfig.setPhysicalCameraId(physicalId)
                                }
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
                            failDirectCamera2(requestSeq, "Camera2 session error: ${e.message ?: "unknown"}", ::finish)
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        runCatching { device.close() }
                        if (requestSeq != bindSeq.get()) {
                            closeSupersededLocals()
                            finish(false, "Superseded by newer camera request")
                            return
                        }
                        if (camera2Device === device) {
                            failDirectCamera2(requestSeq, "Camera2 disconnected (${entry.label})", ::finish)
                        }
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        runCatching { device.close() }
                        if (requestSeq != bindSeq.get()) {
                            closeSupersededLocals()
                            finish(false, "Superseded by newer camera request")
                            return
                        }
                        failDirectCamera2(requestSeq, "Camera2 error $error on ${entry.label}", ::finish)
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            failDirectCamera2(requestSeq, "Could not open ${entry.label}: ${e.message ?: "unavailable"}", ::finish)
        }
    }

    private fun applyCameraXBrightness(camera: Camera) {
        val mode = brightnessMode
        val wantLowLight = mode != CameraBrightnessMode.NORMAL
        val llbSupported = runCatching { camera.cameraInfo.isLowLightBoostSupported }.getOrDefault(false)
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
            val targetIdx = if (range.upper > 0 && mode.evFraction > 0f) {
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
        surface: android.view.Surface,
    ): Boolean {
        return runCatching {
            val mode = brightnessMode
            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    camera2LowLightBoostSupported &&
                    mode != CameraBrightnessMode.NORMAL
                ) {
                    set(
                        CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY,
                    )
                } else {
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                }
                val aeRange = camera2AeCompRange
                if (aeRange != null) {
                    val targetIdx = if (aeRange.upper > 0 && mode.evFraction > 0f) {
                        (aeRange.upper * mode.evFraction).roundToInt().coerceIn(0, aeRange.upper)
                    } else {
                        0.coerceIn(aeRange.lower, aeRange.upper)
                    }
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetIdx)
                }
                val fpsRange = camera2LowLightFpsRange
                if (fpsRange != null && mode != CameraBrightnessMode.NORMAL) {
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val entry = activeCamera2Entry
                    val z = if (entry != null) {
                        desiredZoomRatio.coerceIn(entry.minZoom, entry.maxZoom)
                    } else {
                        desiredZoomRatio
                    }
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
        }.getOrDefault(false)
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
        desiredStreaming = false
        isStreaming = false
        closeDirectCamera2()
        mainExecutor.execute {
            if (requestSeq == bindSeq.get()) {
                cameraProvider = null
                boundCamera = null
                emitStatus(false, message)
            }
        }
        finish(false, message)
    }

    private fun turnOffAllTorches() {
        val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        runCatching {
            cameraManager.cameraIdList.forEach { id ->
                runCatching { cameraManager.setTorchMode(id, false) }
            }
        }
    }

    private fun chooseSupportedYuvSize(
        supported: List<Pair<Int, Int>>,
        wantW: Int,
        wantH: Int,
    ): Pair<Int, Int> {
        if (supported.isEmpty()) return 640 to 480
        supported.firstOrNull { (w, h) -> w == wantW && h == wantH }?.let { return it }
        // Closest size at or below the target (never above: larger captures cost
        // memory/battery for zero benefit after downscale), else the smallest available.
        val pool = supported.filter { (w, h) -> w <= wantW && h <= wantH }.ifEmpty { supported }
        return pool.minByOrNull { (w, h) ->
            kotlin.math.abs(w - wantW) + kotlin.math.abs(h - wantH)
        } ?: (640 to 480)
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

    private fun encodeAndEmitFrame(enhanced: Bitmap, quality: StreamQuality) {
        if (videoCodecMode == VideoCodecMode.H264 && h264Encoder.encodeBitmap(enhanced, quality)) {
            return
        }
        val out = ByteArrayOutputStream(32 * 1024)
        enhanced.compress(Bitmap.CompressFormat.JPEG, quality.jpegQuality, out)
        onFrame(out.toByteArray())
    }

    private fun processYuvFrameAndEmit(
        image: Image,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        quality: StreamQuality,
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
            transformed = scaleAndRotate(decoded, rotationDegrees, quality.cameraMaxWidth, mirrorHorizontal)
            enhanced = enhanceBitmapForLowLight(transformed)
            if (runMotion) {
                runMotionAnalysis(enhanced, elapsedNowMs)
            }
            encodeAndEmitFrame(enhanced, quality)
            true
        } finally {
            if (enhanced != null && enhanced !== transformed && enhanced !== decoded) {
                runCatching { enhanced.recycle() }
            }
            if (transformed != null && transformed !== decoded) {
                runCatching { transformed.recycle() }
            }
            runCatching { decoded.recycle() }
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
            val (effectiveMean, didEnhance) = LowLightEnhancer.enhanceArgbInPlace(
                pixels = pixels,
                mode = brightnessMode,
                smoothedMeanLuma = prevSmooth,
            )
            smoothedMeanLuma = effectiveMean
            latestSceneBrightnessPercent = LowLightEnhancer.lumaToPercent(effectiveMean)

            if (!didEnhance) return source

            val target = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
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
        val uvSize = width * height / 2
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
                yBuf.get(nv21, outPos, width)
                outPos += width
            } else {
                for (col in 0 until width) {
                    nv21[outPos++] = yBuf.get(rowStart + col * yPixelStride)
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
                nv21[outPos++] = vBuf.get(vRowStart + col * vPixelStride)
                nv21[outPos++] = uBuf.get(uRowStart + col * uPixelStride)
            }
        }
        return nv21
    }

    private fun runMotionAnalysis(bitmap: Bitmap, elapsedNowMs: Long) {
        sceneVisionAnalyzer.submitFrame(bitmap, lastMotionDetected, elapsedNowMs)

        val gridW = 64
        val gridH = 48
        val small = bitmap.scale(gridW, gridH, false)
        try {
            val pixels = IntArray(gridW * gridH)
            small.getPixels(pixels, 0, gridW, 0, 0, gridW, gridH)
            val luma = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val px = pixels[i]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                luma[i] = ((r * 77 + g * 150 + b * 29) ushr 8).toByte()
            }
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
                lastMotionDetected = result.moving
                onMotionState(result)
                for (ev in result.events) {
                    onMotionEvent(
                        WireMessage.MonitorEvent(
                            type = MonitorEventType.MOTION,
                            title = ev.title,
                            detail = ev.detail,
                            motionScore = ev.score.coerceAtLeast(ev.peakScore),
                            location = ev.location,
                            timestampMs = System.currentTimeMillis(),
                        ),
                    )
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
                        .getOrDefault(false)
                }
            }
            .build()

    private fun classifyPreset(entry: CameraEntry): CameraLens = when {
        !entry.isBack -> CameraLens.FRONT
        entry.equivalentMm in 1f..17.9f -> CameraLens.ULTRA_WIDE
        entry.cameraId == "2" && entry.isBack && entry.equivalentMm <= 0f -> CameraLens.ULTRA_WIDE
        else -> CameraLens.BACK
    }

    private fun resolveEntryForPreset(preset: CameraLens): Pair<CameraEntry, Float>? {
        val entries = catalogEntries
        if (entries.isEmpty()) return null
        return when (preset) {
            CameraLens.ULTRA_WIDE -> {
                // 1) Standalone rear ultra-wide (< 18mm eq)
                val standaloneUltraWide = entries
                    .filter { it.isBack && it.physicalId == null && it.equivalentMm in 1f..17.9f }
                    .minByOrNull { it.equivalentMm }
                if (standaloneUltraWide != null) {
                    return standaloneUltraWide to standaloneUltraWide.minZoom.coerceAtMost(1f)
                }
                // 2) Physical rear ultra-wide sub-camera (< 18mm eq)
                val physicalUltraWide = entries
                    .filter { it.isBack && it.physicalId != null && it.equivalentMm in 1f..17.9f }
                    .minByOrNull { it.equivalentMm }
                if (physicalUltraWide != null) {
                    return physicalUltraWide to physicalUltraWide.minZoom.coerceAtMost(1f)
                }
                // 3) Samsung Galaxy A-series standalone ID "2" rear camera
                val rearId2 = entries.firstOrNull { it.isBack && it.physicalId == null && it.cameraId == "2" }
                if (rearId2 != null) {
                    return rearId2 to rearId2.minZoom.coerceAtMost(1f)
                }
                // 4) Logical multi-camera exposing optical wide zoom (< 0.95x)
                val multiZoomWide = entries
                    .filter { it.isBack && it.minZoom < 0.95f }
                    .minByOrNull { it.minZoom }
                if (multiZoomWide != null) {
                    return multiZoomWide to multiZoomWide.minZoom
                }
                // 5) Widest rear camera available
                val widestRear = entries
                    .filter { it.isBack && it.equivalentMm > 0f }
                    .minByOrNull { it.equivalentMm }
                    ?: entries.firstOrNull { it.isBack }
                    ?: entries.first()
                widestRear to widestRear.minZoom.coerceAtMost(1f)
            }

            CameraLens.BACK -> {
                val mainBack = entries.firstOrNull { it.isBack && it.physicalId == null && it.cameraId == "0" }
                    ?: entries.firstOrNull { it.isBack && it.physicalId == null && it.equivalentMm >= 18f }
                    ?: entries.firstOrNull { it.isBack }
                    ?: entries.first()
                mainBack to 1f.coerceIn(mainBack.minZoom, mainBack.maxZoom)
            }

            CameraLens.FRONT -> {
                val front = entries.firstOrNull { !it.isBack && it.physicalId == null }
                    ?: entries.firstOrNull { !it.isBack }
                    ?: entries.first()
                front to 1f.coerceIn(front.minZoom, front.maxZoom)
            }
        }
    }

    private fun discoverCameraCatalog(): List<CameraEntry> {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptyList()
        val publicIds = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        val publicSet = publicIds.toSet()
        val entries = mutableListOf<CameraEntry>()

        for (id in publicIds) {
            val chars = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            entries += buildEntry(logicalId = id, cameraId = id, physicalId = null, chars = chars)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val physicalIds = runCatching { chars.physicalCameraIds }.getOrDefault(emptySet())
                for (physId in physicalIds) {
                    if (physId == id || physId in publicSet) continue
                    val physChars = runCatching { cm.getCameraCharacteristics(physId) }.getOrNull() ?: continue
                    entries += buildEntry(logicalId = id, cameraId = physId, physicalId = physId, chars = physChars)
                }
            }
        }

        // Order: Rear lenses (widest first, standalone before physical), then Front lenses.
        return entries.sortedWith(
            compareBy<CameraEntry>(
                { !it.isBack },
                { it.physicalId != null },
                { if (it.equivalentMm > 0f) it.equivalentMm else 999f },
                { it.cameraId },
            ),
        )
    }

    private fun buildEntry(
        logicalId: String,
        cameraId: String,
        physicalId: String?,
        chars: CameraCharacteristics,
    ): CameraEntry {
        val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
        val isBack = facing != CameraCharacteristics.LENS_FACING_FRONT
        val eqMm = computeEquivalentMm(chars)
        val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else {
            null
        }
        val minZoom = (zoomRange?.lower ?: 1f).coerceAtLeast(0.25f)
        val maxZoom = (zoomRange?.upper ?: 1f).coerceAtLeast(minZoom)

        val facingLabel = if (isBack) "Rear" else "Front"
        val kind = when {
            !isBack -> "Selfie"
            eqMm in 1f..17.9f -> "Ultra-Wide"
            eqMm in 18f..26.9f -> "Wide"
            eqMm in 27f..44.9f -> "Main"
            eqMm >= 45f -> "Tele"
            else -> "Lens"
        }
        val mmTag = if (eqMm > 0f) " ${eqMm.roundToInt()}mm" else ""
        val zoomTag = if (minZoom < 0.95f) " (${"%.1f".format(minZoom)}x)" else ""
        val idTag = if (physicalId == null) "ID $cameraId" else "ID $logicalId/$physicalId"
        val label = "$idTag · $facingLabel $kind$mmTag$zoomTag"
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
        val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val sensor = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (focals == null || focals.isEmpty() || sensor == null || sensor.width <= 0f) return 0f
        return (focals[0] * 36f / sensor.width)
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
            ),
        )
    }

    private fun scaleAndRotate(
        source: Bitmap,
        rotationDegrees: Int,
        maxWidth: Int,
        mirrorHorizontal: Boolean = false,
    ): Bitmap {
        val effectiveWidth = if (rotationDegrees % 180 != 0) source.height else source.width
        val scale = (maxWidth.toFloat() / effectiveWidth.toFloat()).coerceAtMost(1f)
        if (rotationDegrees == 0 && !mirrorHorizontal && scale >= 0.99f) return source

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
        return if (rotationDegrees == 0 && !mirrorHorizontal) {
            source.scale(targetW, targetH)
        } else {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }
    }

    private companion object {
        const val TAG = "RemoteMonitorHost"
        const val MOTION_INTERVAL_MS = 200L
    }
}
