package com.example.remotemonitor.host

import android.graphics.Bitmap
import android.util.Log
import com.example.remotemonitor.analysis.SemanticDetection
import com.example.remotemonitor.analysis.TemporalLabelTracker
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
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
class SceneVisionAnalyzer {
    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var faceDetector: FaceDetector? = null

    @Volatile
    private var objectDetector: ObjectDetector? = null

    @Volatile
    private var imageLabeler: ImageLabeler? = null

    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var lastSubmitMs: Long = 0L

    @Volatile
    private var latestSnapshot: VisionSnapshot? = null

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

    fun getLatestSnapshot(nowMs: Long, maxAgeMs: Long = 3500L): VisionSnapshot? {
        val snap = latestSnapshot ?: return null
        return if ((nowMs - snap.timestampMs) <= maxAgeMs) snap else null
    }

    fun submitFrame(sourceBitmap: Bitmap, isMoving: Boolean, elapsedNowMs: Long) {
        val intervalMs = if (isMoving) ACTIVE_INTERVAL_MS else IDLE_INTERVAL_MS
        if (elapsedNowMs - lastSubmitMs < intervalMs) return
        if (!inFlight.compareAndSet(false, true)) return

        val copy = try {
            if (sourceBitmap.isRecycled) {
                inFlight.set(false)
                return
            }
            // Downscale-before-copy: ML Kit needs no more than ~480px wide, and copying
            // the full-res frame on the camera thread costs memory + time per submit.
            val srcW = sourceBitmap.width
            val srcH = sourceBitmap.height
            if (srcW <= VISION_MAX_WIDTH || srcW <= 0 || srcH <= 0) {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                val scale = VISION_MAX_WIDTH.toFloat() / srcW.toFloat()
                val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(sourceBitmap, VISION_MAX_WIDTH, dstH, false)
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

    fun reset() {
        latestSnapshot = null
        lastSubmitMs = 0L
        val exec = executor
        if (exec != null && !exec.isShutdown) {
            runCatching {
                exec.execute {
                    baselineLabels.clear()
                    baselineCalmFrames = 0
                    sceneLabelTracker.reset()
                    objectDetectionTracker.reset()
                }
            }
        }
    }

    fun release() {
        latestSnapshot = null
        lastSubmitMs = 0L
        val exec = executor
        executor = null
        if (exec != null && !exec.isShutdown) {
            runCatching {
                exec.execute {
                    baselineLabels.clear()
                    baselineCalmFrames = 0
                    sceneLabelTracker.reset()
                    objectDetectionTracker.reset()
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
                .setMinFaceSize(0.08f)
                .enableTracking()
                .build()
            faceDetector = FaceDetection.getClient(faceOpts)
        }
        if (objectDetector == null) {
            val objOpts = ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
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

    private fun processBitmap(bitmap: Bitmap, isMoving: Boolean, elapsedNowMs: Long) {
        ensureClients()
        val width = bitmap.width.coerceAtLeast(1).toFloat()
        val height = bitmap.height.coerceAtLeast(1).toFloat()
        val inputImage = InputImage.fromBitmap(bitmap, 0)

        val detections = mutableListOf<SemanticDetection>()
        var syntheticId = 1000

        // 1. Face detection (gaze, smiling, tracking ID)
        val faces = runCatching {
            val client = faceDetector ?: return@runCatching emptyList()
            Tasks.await(client.process(inputImage), TASK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())

        for (face in faces) {
            val box = face.boundingBox
            val left = (box.left / width).coerceIn(0f, 1f)
            val top = (box.top / height).coerceIn(0f, 1f)
            val right = (box.right / width).coerceIn(left, 1f)
            val bottom = (box.bottom / height).coerceIn(top, 1f)
            if ((right - left) * (bottom - top) < 0.002f) continue

            val yaw = face.headEulerAngleY
            val smile = face.smilingProbability ?: -1f
            val trait = when {
                smile >= 0.65f -> "smiling"
                abs(yaw) <= 18f -> "looking"
                else -> "turned"
            }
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
            .filter { it.text.isNotBlank() && it.text.lowercase() !in IGNORED_GENERIC_LABELS }
            .take(6)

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
            val left = (box.left / width).coerceIn(0f, 1f)
            val top = (box.top / height).coerceIn(0f, 1f)
            val right = (box.right / width).coerceIn(left, 1f)
            val bottom = (box.bottom / height).coerceIn(top, 1f)
            val area = (right - left) * (bottom - top)
            if (area < 0.008f || area > 0.92f) continue

            val topCategory = obj.labels.maxByOrNull { it.confidence }
            val rawCatName = topCategory?.text?.takeIf { it.isNotBlank() }.orEmpty()
            val catConf = topCategory?.confidence ?: 0.55f

            val hasFaceInside = detections.any { d ->
                d.kind == "face" &&
                    d.left >= left - 0.05f && d.right <= right + 0.05f &&
                    d.top >= top - 0.05f && d.bottom <= bottom + 0.05f
            }

            val (kind, label, conf) = when {
                hasFaceInside || (personLabelConf >= 0.72f && rawCatName.isBlank()) -> {
                    Triple("person", "Person", maxOf(catConf, personLabelConf, 0.72f))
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
            if (confirmed && !suppressedStatic) {
                detections += det
            }
        }

        latestSnapshot = VisionSnapshot(
            detections = detections.take(8),
            sceneLabels = formattedSceneLabels,
            newSceneLabels = newSceneLabels,
            timestampMs = elapsedNowMs,
        )
    }

    private fun isPersonLabel(label: String): Boolean {
        val lower = label.lowercase()
        return lower == "person" ||
            lower == "human" ||
            lower == "man" ||
            lower == "woman" ||
            lower == "child" ||
            lower == "selfie" ||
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
        private const val TAG = "SceneVisionAnalyzer"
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
