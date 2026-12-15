package com.shamim.remotemonitor.host

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.core.graphics.scale
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.shamim.remotemonitor.analysis.PostureHeuristic
import com.shamim.remotemonitor.analysis.SemanticDetection
import com.shamim.remotemonitor.analysis.TemporalLabelTracker
import com.shamim.remotemonitor.neural.AnalyzedFace
import com.shamim.remotemonitor.neural.FaceAnalysisFrame
import com.shamim.remotemonitor.neural.FaceBoxPx
import com.shamim.remotemonitor.tracking.ByteTracker
import com.shamim.remotemonitor.tracking.TrackedDetection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class VisionSnapshot(
    val detections: List<SemanticDetection>,
    val sceneLabels: List<String>,
    val newSceneLabels: List<String>,
    val timestampMs: Long,
)

/**
 * Asynchronous on-device ML Kit vision analyzer combining:
 * - Face detection (tracking IDs, gaze direction, smiling)
 * - Multi-object localization & classification
 * - Whole-scene image labeling (400+ categories) + static-room baseline diff
 *
 * Runs strictly off the camera streaming thread with drop-when-busy backpressure so live video FPS
 * never stalls.
 */
class SceneVisionAnalyzer(appContext: Context? = null) {
    private val knowledgeStore = appContext?.let(::ObjectKnowledgeStore)
    private val activeTracks = ActiveHudTrackMemory(maxEntries = 16, maxAgeMs = 10_000L)
    private var scratchPixelBuffer: IntArray? = null
    private val cloudVisionClient: CloudHudVisionClient? = appContext?.let { context ->
        CloudHudVisionClient(
            context = context,
            defaultBaseUrl = com.shamim.remotemonitor.BuildConfig.FREE_LLM_API_BASE_URL,
            defaultToken = com.shamim.remotemonitor.BuildConfig.FREE_LLM_API_TOKEN,
        ) { trackId, fingerprint, result ->
            val store = knowledgeStore ?: return@CloudHudVisionClient
            val (_, _, _, source, _, _, _) = runCatching {
                store.remember(fingerprint, result, android.os.SystemClock.elapsedRealtime(), "CLOUD_LIVE")
            }.onFailure { error ->
                Log.e(TAG, "cloud_result_store_failed error=${error.javaClass.simpleName}")
            }.getOrNull() ?: return@CloudHudVisionClient
            if (source == "USER_TAUGHT") return@CloudHudVisionClient
            val nowMs = android.os.SystemClock.elapsedRealtime()
            if (!activeTracks.matches(trackId, fingerprint, nowMs)) return@CloudHudVisionClient
            val current = latestSnapshot ?: return@CloudHudVisionClient
            latestSnapshot = current.copy(detections = current.detections.map { detection ->
                if ((detection.id == trackId) && (detection.labelSource != "USER_TAUGHT")) {
                    detection.copy(
                        label = result.label,
                        confidence = result.confidence,
                        labelSource = "CLOUD_LIVE",
                        attributes = result.attributes,
                    )
                } else detection
            })
        }
    }
    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var faceDetector: FaceDetector? = null

    @Volatile
    private var objectDetector: ObjectDetector? = null

    @Volatile
    private var imageLabeler: ImageLabeler? = null

    private val inFlight = AtomicBoolean(false)
    private val droppedFramesSinceLog = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var lastSubmitMs: Long = 0L

    @Volatile
    private var lastTimingLogMs: Long = 0L

    @Volatile
    private var latestSnapshot: VisionSnapshot? = null

    /**
     * Phase 2: invoked on the analyzer thread after each frame's face pass with
     * a pixel copy safe to hand off. Null (default) disables recognition.
     */
    @Volatile
    var onFacesAnalyzed: ((FaceAnalysisFrame) -> Unit)? = null

    // One tracker owns unique IDs for faces, people and objects; cross-kind association is forbidden.
    private val byteTracker = ByteTracker(highConfThreshold = 0.45f)

    // Guarded by single-threaded executor — lightweight in-memory temporal confirmation (2-of-3)
    // and 25s stationary background suppression with zero disk or LLM overhead on Galaxy A56.
    private val baselineLabels = HashMap<String, Float>()
    private var baselineCalmFrames: Int = 0
    private val sceneLabelTracker = TemporalLabelTracker(
        windowSize = 3,
        requiredHits = 2,
        highConfidenceBypass = 0.82f,
        stationaryPromoteMs = 25_000L,
    )
    private val objectDetectionTracker = TemporalLabelTracker(
        windowSize = 3,
        requiredHits = 2,
        highConfidenceBypass = 0.82f,
        stationaryPromoteMs = 25_000L,
    )

    @Volatile
    private var intervalMultiplier: Float = 1.0f

    @Volatile
    private var skipHeavyPasses: Boolean = false

    fun setAdaptiveThrottle(intervalMultiplier: Float, skipHeavyPasses: Boolean) {
        this.intervalMultiplier = intervalMultiplier.coerceIn(1.0f, 5.0f)
        this.skipHeavyPasses = skipHeavyPasses
    }

    fun updateThermalTelemetry(
        thermalHeadroom: Float?,
        thermalStatus: String?,
        batteryTempC: Float?
    ) {
        val isSevereThermal = ((thermalHeadroom != null) && (thermalHeadroom >= 0.85f)) ||
                (thermalStatus in setOf("SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN")) ||
                ((batteryTempC != null) && (batteryTempC >= 37.0f))

        cloudVisionClient?.updateThermalStatus(thermalStatus, thermalHeadroom)
        if (isSevereThermal) {
            setAdaptiveThrottle(intervalMultiplier = 2.5f, skipHeavyPasses = true)
        } else {
            setAdaptiveThrottle(intervalMultiplier = 1.0f, skipHeavyPasses = false)
        }
    }

    fun getLatestSnapshot(nowMs: Long, maxAgeMs: Long = 3500L): VisionSnapshot? {
        val snap = latestSnapshot ?: return null
        return if ((nowMs - snap.timestampMs) <= maxAgeMs) snap else null
    }

    fun submitFrame(sourceBitmap: Bitmap, isMoving: Boolean, elapsedNowMs: Long) {
        val baseInterval = if (isMoving) ACTIVE_INTERVAL_MS else IDLE_INTERVAL_MS
        val intervalMs = (baseInterval * intervalMultiplier).toLong().coerceAtLeast(baseInterval)
        if ((elapsedNowMs - lastSubmitMs) < intervalMs) return
        if (!inFlight.compareAndSet(false, true)) {
            droppedFramesSinceLog.incrementAndGet()
            return
        }

        val copy = try {
            if (sourceBitmap.isRecycled) {
                inFlight.set(false)
                return
            }
            // Downscale-before-copy: ML Kit needs no more than ~480px wide, and copying
            // the full-res frame on the camera thread costs memory + time per submit.
            val srcW = sourceBitmap.width
            val srcH = sourceBitmap.height
            if ((srcW <= 0) || (srcH <= 0) || (srcW <= VISION_MAX_WIDTH)) {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                val scale = VISION_MAX_WIDTH.toFloat() / srcW.toFloat()
                val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
                sourceBitmap.scale(VISION_MAX_WIDTH, dstH)
            }
        } catch (_: Throwable) {
            inFlight.set(false)
            return
        }
        if (copy == null) {
            inFlight.set(false)
            return
        }

        lastSubmitMs = elapsedNowMs
        val exec = getOrCreateExecutor()
        try {
            exec.execute {
                try {
                    processBitmap(copy, isMoving, elapsedNowMs)
                } catch (e: Throwable) {
                    Log.w(TAG, "Vision frame error: ${e.message}")
                } finally {
                    runCatching { copy.recycle() }
                    inFlight.set(false)
                }
            }
        } catch (_: Throwable) {
            runCatching { copy.recycle() }
            inFlight.set(false)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun analyzeEglFrame(
        inputImage: InputImage,
        bitmap: Bitmap,
        isMoving: Boolean = false,
        encoderWidth: Int,
        encoderHeight: Int,
        onComplete: () -> Unit,
    ) {
        val elapsedNowMs = android.os.SystemClock.elapsedRealtime()
        val exec = getOrCreateExecutor()
        try {
            exec.execute {
                try {
                    processBitmap(bitmap, isMoving = isMoving, elapsedNowMs = elapsedNowMs, encoderWidth = encoderWidth, encoderHeight = encoderHeight)
                } catch (e: Throwable) {
                    Log.w(TAG, "EGL Vision frame error: ${e.message}")
                } finally {
                    onComplete()
                }
            }
        } catch (_: Throwable) {
            onComplete()
        }
    }

    fun reset() {
        latestSnapshot = null
        activeTracks.clear()
        lastSubmitMs = 0L
        val exec = executor
        if (exec != null && !exec.isShutdown) {
            runCatching {
                exec.execute {
                    baselineLabels.clear()
                    baselineCalmFrames = 0
                    sceneLabelTracker.reset()
                    objectDetectionTracker.reset()
                    byteTracker.reset()
                }
            }
        }
    }

    fun release() {
        latestSnapshot = null
        activeTracks.clear()
        lastSubmitMs = 0L
        runCatching { cloudVisionClient?.close() }
        val exec = executor
        executor = null
        if (exec != null && !exec.isShutdown) {
            runCatching {
                exec.execute {
                    baselineLabels.clear()
                    baselineCalmFrames = 0
                    sceneLabelTracker.reset()
                    objectDetectionTracker.reset()
                    byteTracker.reset()
                    runCatching { faceDetector?.close() }
                    runCatching { objectDetector?.close() }
                    runCatching { imageLabeler?.close() }
                    faceDetector = null
                    objectDetector = null
                    imageLabeler = null
                }
                exec.shutdown()
            }
        }
    }

    private fun getOrCreateExecutor(): ExecutorService {
        val existing = executor
        if (existing != null && !existing.isShutdown) return existing
        return synchronized(this) {
            val current = executor
            if (current != null && !current.isShutdown) {
                current
            } else {
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "RemoteMonitorVisionML").apply {
                        priority = Thread.NORM_PRIORITY - 1
                        isDaemon = true
                    }
                }.also { executor = it }
            }
        }
    }

    private fun ensureClients() {
        if (faceDetector == null) {
            val faceOpts = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.12f)
                .enableTracking()
                .build()
            faceDetector = FaceDetection.getClient(faceOpts)
        }
        if (objectDetector == null) {
            val objOpts = ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
                .enableMultipleObjects()
                .enableClassification()
                .build()
            objectDetector = ObjectDetection.getClient(objOpts)
        }
        if (imageLabeler == null) {
            val labelOpts = ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.56f)
                .build()
            imageLabeler = ImageLabeling.getClient(labelOpts)
        }
    }

    private fun processBitmap(
        bitmap: Bitmap,
        isMoving: Boolean,
        elapsedNowMs: Long,
        encoderWidth: Int = bitmap.width,
        encoderHeight: Int = bitmap.height,
    ) {
        val t0Ms = android.os.SystemClock.elapsedRealtime()

        // Gate neural vision passes on static scenes: reuse existing tracks/snapshot
        if (!isMoving) {
            val existingSnap = latestSnapshot
            if (existingSnap != null && (elapsedNowMs - existingSnap.timestampMs <= 10_000L)) {
                latestSnapshot = existingSnap.copy(timestampMs = elapsedNowMs)
                return
            }
        }

        ensureClients()
        val tPrefilterMs = android.os.SystemClock.elapsedRealtime()
        val captureToBitmapMs = tPrefilterMs - t0Ms

        val inputImage = InputImage.fromBitmap(bitmap, 0)

        val detections = mutableListOf<SemanticDetection>()
        var syntheticId = 1000
        val faceDetIndices = ArrayList<Int>()
        val pendingFaces = ArrayList<AnalyzedFace>()
        val faceEyeProbs = ArrayList<Pair<Float, Float>>()

        val tFaceStartMs = android.os.SystemClock.elapsedRealtime()
        // 1. Face detection (gaze, head roll, eye-open state, smiling, tracking ID)
        val faces = runCatching {
            val client = faceDetector ?: return@runCatching emptyList()
            Tasks.await(client.process(inputImage), TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())
        val faceDetectMs = android.os.SystemClock.elapsedRealtime() - tFaceStartMs

        for (face in faces) {
            val box = face.boundingBox
            val mapped = EglAnalysisBridge.mapAnalysisBoxToNormalized(
                box = box,
                analysisWidth = bitmap.width,
                analysisHeight = bitmap.height,
                encoderWidth = encoderWidth,
                encoderHeight = encoderHeight,
            )
            val left = mapped.left
            val top = mapped.top
            val right = mapped.right
            val bottom = mapped.bottom
            val w = right - left
            val h = bottom - top
            if (w <= 0.02f || h <= 0.02f || (w * h) < 0.015f) continue

            val yaw = face.headEulerAngleY
            val pitch = face.headEulerAngleX
            if (kotlin.math.abs(yaw) > 35f || kotlin.math.abs(pitch) > 30f) continue
            val roll = face.headEulerAngleZ
            val smile = face.smilingProbability ?: -1f
            val leftEyeOpen = face.leftEyeOpenProbability ?: -1f
            val rightEyeOpen = face.rightEyeOpenProbability ?: -1f
            val trait = PostureHeuristic.classifyFaceTrait(
                yawDeg = yaw,
                pitchDeg = pitch,
                rollDeg = roll,
                smileProb = smile,
                leftEyeOpenProb = leftEyeOpen,
                rightEyeOpenProb = rightEyeOpen,
                bedContextPresent = false,
                isMoving = isMoving,
            )
            detections += SemanticDetection(
                id = face.trackingId ?: syntheticId++,
                kind = "face",
                label = "Face ($trait)",
                confidence = 0.94f,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
            )
            faceDetIndices.add(detections.lastIndex)
            faceEyeProbs.add(leftEyeOpen to rightEyeOpen)
            pendingFaces.add(
                AnalyzedFace(
                    trackingId = face.trackingId ?: -1,
                    box = FaceBoxPx(box.left, box.top, box.width(), box.height()),
                    yawDeg = yaw,
                    pitchDeg = pitch,
                    smileProb = smile,
                    rollDeg = roll,
                ),
            )
        }

        val tLabelObjStartMs = android.os.SystemClock.elapsedRealtime()
        // Under thermal or low-battery throttling, skip heavy 400-class image labeling and
        // multi-object detection passes while keeping fast face detection, ByteTrack IDs,
        // and face recognition alive.
        if (skipHeavyPasses) {
            val tTrackerStartMs = android.os.SystemClock.elapsedRealtime()
            runByteTrackAndEmitFaces(detections, faceDetIndices, pendingFaces, bitmap, elapsedNowMs)
            val trackerAndFaceEmitMs = android.os.SystemClock.elapsedRealtime() - tTrackerStartMs
            val labelAndObjectMs = tTrackerStartMs - tLabelObjStartMs
            val totalProcessMs = android.os.SystemClock.elapsedRealtime() - t0Ms

            latestSnapshot = VisionSnapshot(
                detections = detections.take(8),
                sceneLabels = latestSnapshot?.sceneLabels.orEmpty(),
                newSceneLabels = emptyList(),
                timestampMs = elapsedNowMs,
            )
            val droppedCount = droppedFramesSinceLog.getAndSet(0)
            if (totalProcessMs > 350L || (elapsedNowMs - lastTimingLogMs >= 4000L)) {
                lastTimingLogMs = elapsedNowMs
                Log.i(
                    TAG,
                    "SceneVisionAnalyzer: dims=${bitmap.width}x${bitmap.height}, isMoving=$isMoving, skipHeavyPasses=$skipHeavyPasses, intervalMultiplier=$intervalMultiplier, " +
                            "captureToBitmapMs=$captureToBitmapMs, faceDetectMs=$faceDetectMs, labelAndObjectMs=$labelAndObjectMs, " +
                            "trackerAndFaceEmitMs=$trackerAndFaceEmitMs, totalProcessMs=$totalProcessMs, " +
                            "faces=${faces.size}, detections=${detections.size}, hasFacesCallback=${onFacesAnalyzed != null}, droppedFramesSinceLog=$droppedCount"
                )
            }
            return
        }

        // 2. Scene image labeling + static-room baseline diff
        val rawLabels = runCatching {
            val client = imageLabeler ?: return@runCatching emptyList()
            Tasks.await(client.process(inputImage), TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())
            .sortedByDescending { it.confidence }

        val personLabelConf = rawLabels
            .firstOrNull { isPersonLabel(it.text) }
            ?.confidence ?: 0f

        val topLabels = rawLabels
            .asSequence()
            .filter { it.text.isNotBlank() && it.text.lowercase() !in IGNORED_GENERIC_LABELS }
            .take(6)
            .toList()

        val bedContextPresent = PostureHeuristic.hasBedOrRestSceneContext(topLabels.map { it.text })
        if (bedContextPresent && faceDetIndices.isNotEmpty()) {
            for (k in faceDetIndices.indices) {
                val detIdx = faceDetIndices[k]
                val pf = pendingFaces[k]
                val (leftEyeOpen, rightEyeOpen) = faceEyeProbs[k]
                val refinedTrait = PostureHeuristic.classifyFaceTrait(
                    yawDeg = pf.yawDeg,
                    pitchDeg = pf.pitchDeg,
                    rollDeg = pf.rollDeg,
                    smileProb = pf.smileProb,
                    leftEyeOpenProb = leftEyeOpen,
                    rightEyeOpenProb = rightEyeOpen,
                    bedContextPresent = true,
                    isMoving = isMoving,
                )
                detections[detIdx] = detections[detIdx].copy(label = "Face ($refinedTrait)")
            }
        }

        val currentLabelMap = LinkedHashMap<String, Float>()
        for (lbl in topLabels) {
            currentLabelMap[lbl.text] = lbl.confidence
        }

        if (!isMoving) {
            baselineCalmFrames++
            val alpha = if (baselineCalmFrames <= 3) 0.45f else 0.12f
            val keys = (baselineLabels.keys + currentLabelMap.keys).toSet()
            for (key in keys) {
                val prev = baselineLabels[key] ?: 0f
                val curr = currentLabelMap[key] ?: 0f
                val next = prev + (curr - prev) * alpha
                if (next < 0.05f) {
                    baselineLabels.remove(key)
                } else {
                    baselineLabels[key] = next
                }
            }
        }

        val labelObservation = sceneLabelTracker.observe(
            labelsWithConfidence = currentLabelMap,
            isMoving = isMoving,
            nowMs = elapsedNowMs,
        )
        val confirmedLabelKeys = labelObservation.confirmedLabels
            .asSequence()
            .map { TemporalLabelTracker.normalizeSceneLabelKey(it) }
            .toSet()

        val newSceneLabels = if (baselineCalmFrames >= 2) {
            topLabels
                .filter { lbl ->
                    val normKey = TemporalLabelTracker.normalizeSceneLabelKey(lbl.text)
                    val base = baselineLabels[lbl.text] ?: 0f
                    lbl.confidence >= 0.60f &&
                        base < 0.34f &&
                        normKey in confirmedLabelKeys &&
                        normKey !in labelObservation.stationaryLabels
                }
                .map { it.text }
                .take(4)
        } else {
            emptyList()
        }

        val formattedSceneLabels = topLabels
            .filter { lbl ->
                TemporalLabelTracker.normalizeSceneLabelKey(lbl.text) in confirmedLabelKeys
            }
            .map { lbl ->
                "${lbl.text} ${(lbl.confidence * 100f).roundToInt()}%"
            }

        // 3. Multi-object localization & classification with 2-of-3 temporal confirmation
        val objects = runCatching {
            val client = objectDetector ?: return@runCatching emptyList()
            Tasks.await(client.process(inputImage), TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())

        val candidateObjects = ArrayList<SemanticDetection>()
        val candidateObjectConfMap = LinkedHashMap<String, Float>()

        for (obj in objects) {
            val box = obj.boundingBox
            val mapped = EglAnalysisBridge.mapAnalysisBoxToNormalized(
                box = box,
                analysisWidth = bitmap.width,
                analysisHeight = bitmap.height,
                encoderWidth = encoderWidth,
                encoderHeight = encoderHeight,
            )
            val left = mapped.left
            val top = mapped.top
            val right = mapped.right
            val bottom = mapped.bottom
            val w = right - left
            val h = bottom - top
            val area = w * h
            if (w <= 0.02f || h <= 0.02f || area !in 0.018f..0.92f) continue

            val topCategory = obj.labels.maxByOrNull { it.confidence }
            val rawCatName = topCategory?.text?.takeIf { it.isNotBlank() }.orEmpty()
            val catConf = topCategory?.confidence ?: 0.55f

            val facesInside = detections.filter { d ->
                d.kind == "face" &&
                    d.left >= left - 0.05f && d.right <= right + 0.05f &&
                    d.top >= top - 0.05f && d.bottom <= bottom + 0.05f
            }
            val hasFaceInside = facesInside.isNotEmpty()
            val hasLayingDownFaceInside = facesInside.any {
                it.label.contains("laying down", ignoreCase = true)
            }
            val hasRestingFaceInside = facesInside.any {
                PostureHeuristic.isRestingOrLayingDownLabel(it.label)
            }

            val (kind, label, conf) = when {
                hasFaceInside || (personLabelConf >= 0.72f && rawCatName.isBlank()) -> {
                    val personLabel = PostureHeuristic.classifyPersonLabel(
                        boxWidth = right - left,
                        boxHeight = bottom - top,
                        hasLayingDownFaceInside = hasLayingDownFaceInside,
                        hasRestingFaceInside = hasRestingFaceInside,
                        bedContextPresent = bedContextPresent,
                        isMoving = isMoving,
                    )
                    Triple("person", personLabel, maxOf(catConf, personLabelConf, 0.72f))
                }
                rawCatName.isNotBlank() -> {
                    Triple("object", simplifyCategoryName(rawCatName), catConf)
                }
                else -> {
                    Triple("object", "Object", 0.55f)
                }
            }

            val det = SemanticDetection(
                id = obj.trackingId ?: syntheticId++,
                kind = kind,
                label = label,
                confidence = conf,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
            )
            if (kind == "person") {
                detections += det
            } else {
                candidateObjects += det
                val prev = candidateObjectConfMap[label] ?: 0f
                if (conf > prev) candidateObjectConfMap[label] = conf
            }
        }

        val objObservation = objectDetectionTracker.observe(
            labelsWithConfidence = candidateObjectConfMap,
            isMoving = isMoving,
            nowMs = elapsedNowMs,
        )
        val confirmedObjKeys = objObservation.confirmedLabels
            .map { TemporalLabelTracker.normalizeSceneLabelKey(it) }
            .toSet()

        for (det in candidateObjects) {
            val normKey = TemporalLabelTracker.normalizeSceneLabelKey(det.label)
            val confirmed = normKey in confirmedObjKeys || det.confidence >= 0.82f
            val suppressedStatic = !isMoving && normKey in objObservation.stationaryLabels
            if (confirmed && !suppressedStatic) detections += det
        }

        val labelAndObjectMs = android.os.SystemClock.elapsedRealtime() - tLabelObjStartMs

        val tTrackerStartMs = android.os.SystemClock.elapsedRealtime()
        // Assign one collision-free stable ID space across face/person/object tracks before
        // fingerprints are bound to IDs or any enrichment is queued.
        runByteTrackAndEmitFaces(detections, faceDetIndices, pendingFaces, bitmap, elapsedNowMs)
        for (index in detections.indices) {
            val detection = detections[index]
            if (detection.kind == "object") {
                detections[index] = identifyObject(detection, bitmap, elapsedNowMs)
            }
        }
        val trackerAndFaceEmitMs = android.os.SystemClock.elapsedRealtime() - tTrackerStartMs
        val totalProcessMs = android.os.SystemClock.elapsedRealtime() - t0Ms

        val droppedCount = droppedFramesSinceLog.getAndSet(0)
        if (totalProcessMs > 350L || (elapsedNowMs - lastTimingLogMs >= 4000L)) {
            lastTimingLogMs = elapsedNowMs
            Log.i(
                TAG,
                "SceneVisionAnalyzer: dims=${bitmap.width}x${bitmap.height}, isMoving=$isMoving, skipHeavyPasses=$skipHeavyPasses, intervalMultiplier=$intervalMultiplier, " +
                        "captureToBitmapMs=$captureToBitmapMs, faceDetectMs=$faceDetectMs, labelAndObjectMs=$labelAndObjectMs, " +
                        "trackerAndFaceEmitMs=$trackerAndFaceEmitMs, totalProcessMs=$totalProcessMs, " +
                        "faces=${faces.size}, detections=${detections.size}, hasFacesCallback=${onFacesAnalyzed != null}, droppedFramesSinceLog=$droppedCount"
            )
        }

        latestSnapshot = VisionSnapshot(
            detections = detections.take(8),
            sceneLabels = formattedSceneLabels,
            newSceneLabels = newSceneLabels,
            timestampMs = elapsedNowMs,
        )
    }

    private fun identifyObject(detection: SemanticDetection, frame: Bitmap, nowMs: Long): SemanticDetection {
        val store = knowledgeStore ?: return detection
        val mx = ((detection.right - detection.left) * 0.1f).coerceAtLeast(0.01f)
        val my = ((detection.bottom - detection.top) * 0.1f).coerceAtLeast(0.01f)
        val x1 = ((detection.left - mx).coerceIn(0f, 1f) * frame.width).toInt().coerceIn(0, frame.width - 1)
        val y1 = ((detection.top - my).coerceIn(0f, 1f) * frame.height).toInt().coerceIn(0, frame.height - 1)
        val x2 = ((detection.right + mx).coerceIn(0f, 1f) * frame.width).toInt().coerceIn(x1 + 1, frame.width)
        val y2 = ((detection.bottom + my).coerceIn(0f, 1f) * frame.height).toInt().coerceIn(y1 + 1, frame.height)
        val crop = runCatching { Bitmap.createBitmap(frame, x1, y1, x2 - x1, y2 - y1) }
            .onFailure { Log.w(TAG, "fingerprint_crop_failed error=${it.javaClass.simpleName}") }
            .getOrNull() ?: return detection
        val fingerprint = try {
            store.fingerprint(crop)
        } catch (error: Exception) {
            Log.w(TAG, "fingerprint_failed error=${error.javaClass.simpleName}")
            return detection
        } finally {
            crop.recycle()
        }
        activeTracks.remember(detection.id, fingerprint, nowMs)

        val cached = runCatching { store.lookup(fingerprint, nowMs) }
            .onFailure { Log.w(TAG, "knowledge_lookup_failed error=${it.javaClass.simpleName}") }
            .getOrNull()
        cached?.let {
            return detection.copy(
                label = it.identification.label,
                confidence = it.confidence,
                labelSource = it.source,
                attributes = it.identification.attributes,
            )
        }
        val isGeneric = detection.label.trim().equals("object", ignoreCase = true) ||
            detection.label.trim().equals("unknown", ignoreCase = true) ||
            detection.label.trim().equals("thing", ignoreCase = true) ||
            detection.label.trim().equals("item", ignoreCase = true)
        if (detection.confidence < 0.70f || isGeneric) {
            cloudVisionClient?.enqueue(
                trackId = detection.id,
                fingerprint = fingerprint,
                frame = frame,
                left = detection.left,
                top = detection.top,
                right = detection.right,
                bottom = detection.bottom,
            )
        }
        return detection
    }

    fun teachHudObject(
        trackId: Int,
        label: String,
        category: String = "",
        attributes: List<String> = emptyList(),
    ): Boolean {
        val cleanLabel = label.trim().take(80)
        if (trackId <= 0 || cleanLabel.isBlank()) return false
        val store = knowledgeStore ?: return false
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val fingerprint = activeTracks.fingerprintForTeaching(trackId, nowMs) ?: return false
        val current = latestSnapshot ?: return false
        if (current.detections.none { it.id == trackId && it.kind == "object" }) return false
        val cleanAttributes = attributes.asSequence().map { it.trim().take(80) }
            .filter(String::isNotBlank).take(8).toList()
        val taught = CloudHudIdentification(cleanLabel, category.trim().take(80), cleanAttributes, 1f)
        val saved = runCatching { store.remember(fingerprint, taught, nowMs, "USER_TAUGHT") }
            .onFailure { Log.e(TAG, "user_teach_store_failed error=${it.javaClass.simpleName}") }
            .getOrNull() ?: return false
        if (saved.source != "USER_TAUGHT") return false
        latestSnapshot = current.copy(detections = current.detections.map { detection ->
            if (detection.id == trackId) detection.copy(
                label = cleanLabel,
                confidence = 1f,
                labelSource = "USER_TAUGHT",
                attributes = cleanAttributes,
            ) else detection
        })
        return true
    }

    fun forgetHudObject(trackId: Int): Boolean {
        if (trackId <= 0) return false
        val fingerprint = activeTracks.fingerprintForTeaching(trackId, android.os.SystemClock.elapsedRealtime())
            ?: return false
        val store = knowledgeStore ?: return false
        val current = latestSnapshot ?: return false
        if (current.detections.none { it.id == trackId }) return false
        val deleted = runCatching { store.forget(fingerprint) }
            .onFailure { Log.e(TAG, "user_forget_store_failed error=${it.javaClass.simpleName}") }
            .getOrDefault(defaultValue = false)
        if (!deleted) return false
        activeTracks.remove(trackId)
        latestSnapshot = current.copy(detections = current.detections.map { detection ->
            if (detection.id == trackId && detection.labelSource != "LOCAL") {
                detection.copy(label = "Object", confidence = 0.55f, labelSource = "LOCAL", attributes = emptyList())
            } else detection
        })
        return true
    }

    private fun runByteTrackAndEmitFaces(
        detections: MutableList<SemanticDetection>,
        faceDetIndices: List<Int>,
        pendingFaces: List<AnalyzedFace>,
        bitmap: Bitmap,
        elapsedNowMs: Long,
    ) {
        runCatching {
            val trackedKinds = detections.mapIndexedNotNull { index, detection ->
                if (detection.kind == "face" || detection.kind == "person" || detection.kind == "object") {
                    index to TrackedDetection(
                        left = detection.left,
                        top = detection.top,
                        right = detection.right,
                        bottom = detection.bottom,
                        confidence = detection.confidence,
                        kind = detection.kind,
                        label = detection.label,
                    )
                } else {
                    null
                }
            }
            val hits = byteTracker.update(trackedKinds.map { it.second }, elapsedNowMs)
            val stableByDetIdx = HashMap<Int, Int>()
            for (hit in hits) {
                val detIdx = trackedKinds[hit.detectionIndex].first
                stableByDetIdx[detIdx] = hit.trackId
                detections[detIdx] = detections[detIdx].copy(id = hit.trackId)
            }
            val facesCallback = onFacesAnalyzed
            if (facesCallback != null && pendingFaces.isNotEmpty()) {
                val reqSize = bitmap.width * bitmap.height
                val px = scratchPixelBuffer?.takeIf { it.size >= reqSize }
                    ?: IntArray(reqSize).also { scratchPixelBuffer = it }
                bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val analyzed = pendingFaces.mapIndexed { k, pending ->
                    val detIdx = faceDetIndices.getOrNull(k)
                    val stableId = detIdx?.let { stableByDetIdx[it] } ?: pending.trackingId
                    pending.copy(trackingId = stableId)
                }
                facesCallback(
                    FaceAnalysisFrame(
                        faces = analyzed,
                        pixels = px.copyOf(reqSize),
                        width = bitmap.width,
                        height = bitmap.height,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    private fun isPersonLabel(label: String): Boolean {
        val lower = label.lowercase()
        return lower == "person" ||
            lower == "human" ||
            lower == "man" ||
            lower == "woman" ||
            lower == "child" ||
            lower == "hand" ||
            lower == "face"
    }

    private fun simplifyCategoryName(raw: String): String = when (raw.lowercase()) {
        "fashion good" -> "Apparel/Person"
        "home good" -> "Home Item"
        "food" -> "Food/Drink"
        "plant" -> "Plant"
        "place" -> "Background"
        else -> raw
    }

    companion object {
        private const val TAG = "ReMoniFacePerf"
        private const val ACTIVE_INTERVAL_MS = 450L
        private const val IDLE_INTERVAL_MS = 1200L
        private const val VISION_MAX_WIDTH = 480
        private const val TASK_TIMEOUT_MS = 900L

        private val IGNORED_GENERIC_LABELS = setOf(
            "fun",
            "event",
            "cool",
            "snapshot",
            "photography",
            "material property",
            "font",
            "rectangle",
            "pattern",
        )
    }
}
