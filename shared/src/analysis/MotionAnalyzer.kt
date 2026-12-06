package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.MotionSceneSummary
import com.shamim.remotemonitor.protocol.TrackedRegion
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Optional semantic detection hint supplied by an on-device vision model (e.g. ML Kit Face / Object
 * Detection) in normalized `0f..1f` display coordinates.
 */
data class SemanticDetection(
    val id: Int,
    val kind: String, // "face", "person", "object"
    val label: String,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val labelSource: String = "LOCAL",
    val attributes: List<String> = emptyList(),
)

data class MotionFrameResult(
    val valid: Boolean,
    val moving: Boolean,
    val score: Float,
    val illuminationShift: Float,
    val location: String,
    val events: List<MotionNarrativeEvent>,
    val sceneBrightnessPercent: Int = 0,
    val lightingCondition: String = "",
    val activitySummary: String = "",
    val dominantDirection: String = "",
    val dominantSpeed: String = "",
    val zoneHeat: List<Int> = List(9) { 0 },
    val regions: List<TrackedRegion> = emptyList(),
    val summary: MotionSceneSummary = MotionSceneSummary(),
)

data class MotionNarrativeEvent(
    val phase: String, // "start", "update", "stop", "interrupted", "lighting"
    val title: String,
    val detail: String,
    val score: Float,
    val peakScore: Float,
    val durationMs: Long,
    val location: String,
)

/**
 * State-of-the-art hybrid Computer Vision motion & multi-target tracker with semantic ML fusion.
 *
 * Pipeline per grayscale luma frame (e.g. 64x48):
 * 1. Global median illumination shift compensation + lighting change detection (lights on/off).
 * 2. Dual-cue foreground mask:
 *    - Frame-to-frame temporal delta (instant kinematic sensitivity)
 *    - Adaptive running background mean & per-pixel MAD noise floor (eliminates low-light grain
 *      and prevents losing targets during brief pauses).
 * 3. 3x3 spatial majority noise filter (removes isolated single-pixel speckles).
 * 4. Connected-component BFS blob segmentation + fragment merging (bounding box, centroid, area).
 * 5. Alpha-beta multi-target persistent tracker (stable Track IDs, velocity vectors, speed,
 *    heading direction, approaching/receding area-growth detection, dwell time, entry->exit path).
 * 6. Camera shake / global pan classification vs genuine subject motion.
 * 7. Semantic fusion with on-device ML detections (Faces, Persons, Objects) + scene-diff labels.
 */
class MotionAnalyzer(
    sensitivity: Int = 60,
    private val startMs: Long = 350L,
    private val stopMs: Long = 1200L,
    private val updateMs: Long = 4500L,
    private val maxGapMs: Long = 2500L,
) {
    private data class DetectedBlob(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val cx: Float,
        val cy: Float,
        val areaPercent: Float,
        val pixelCount: Int,
        val meanDelta: Float,
    )

    private data class ActiveTrack(
        val id: Int,
        var left: Float,
        var top: Float,
        var right: Float,
        var bottom: Float,
        var cx: Float,
        var cy: Float,
        var vx: Float,
        var vy: Float,
        var areaPercent: Float,
        var areaRate: Float,
        val firstSeenMs: Long,
        var lastSeenMs: Long,
        val entryZone: String,
        var currentZone: String,
        var semanticKind: String = "motion",
        var semanticLabel: String = "",
        var semanticConfidence: Float = 0f,
    )

    @Volatile
    private var sensitivityValue: Int = sensitivity.coerceIn(10, 95)

    private var previousLuma: ByteArray? = null
    private var bgMean: FloatArray? = null
    private var bgMad: FloatArray? = null
    private var prevWidth: Int = 0
    private var prevHeight: Int = 0

    // Persistent multi-target tracks
    private val tracks = mutableListOf<ActiveTrack>()
    private var nextTrackId: Int = 1

    // Debouncer & bout narrator state
    private var active: Boolean = false
    private var pendingSince: Long? = null
    private var lastTimestampMs: Long? = null
    private var boutStartMs: Long? = null
    private var boutLastEventMs: Long = 0L
    private var boutPeakScore: Float = 0f
    private var boutEntryZone: String = ""
    private var boutDominantSubject: String = ""
    private var lastLightingEventMs: Long = 0L

    @Synchronized
    fun getSensitivity(): Int = sensitivityValue

    @Synchronized
    fun setSensitivity(value: Int) {
        sensitivityValue = value.coerceIn(10, 95)
    }

    @Synchronized
    fun reset() {
        previousLuma = null
        bgMean = null
        bgMad = null
        prevWidth = 0
        prevHeight = 0
        tracks.clear()
        nextTrackId = 1
        active = false
        pendingSince = null
        lastTimestampMs = null
        boutStartMs = null
        boutLastEventMs = 0L
        boutPeakScore = 0f
        boutEntryZone = ""
        boutDominantSubject = ""
        lastLightingEventMs = 0L
    }

    // Synchronized: analyze runs on the camera frame thread while setSensitivity/reset
    // arrive from command/UI threads (see CameraStreamer).
    @Synchronized
    fun analyzeLumaGrid(
        currentLuma: ByteArray,
        width: Int,
        height: Int,
        nowMs: Long,
        semanticDetections: List<SemanticDetection> = emptyList(),
        sceneLabels: List<String> = emptyList(),
        newSceneLabels: List<String> = emptyList(),
    ): MotionFrameResult {
        if ((width < 4) || (height < 4) || (currentLuma.size.toLong() < width.toLong() * height)) {
            return MotionFrameResult(
                valid = false,
                moving = false,
                score = 0f,
                illuminationShift = 0f,
                location = "",
                events = emptyList(),
            )
        }

        val total = width * height
        var lumaSum = 0L
        for (i in 0 until total) {
            lumaSum += (currentLuma[i].toInt() and 0xFF)
        }
        val meanLuma = lumaSum.toFloat() / total.toFloat()
        val brightnessPct = LowLightEnhancer.lumaToPercent(meanLuma)
        val lightingCond = LowLightEnhancer.classifyLighting(meanLuma)

        val lastFrameMs = lastTimestampMs
        val interruptedEvents = if (lastFrameMs != null && boutStartMs != null &&
            (prevWidth != width || prevHeight != height || nowMs < lastFrameMs || nowMs - lastFrameMs > maxGapMs)) {
            updateDebouncerAndNarrator(
                rawMoving = false, score = 0f, location = "", nowMs = nowMs,
                illuminationShift = 0f, isCameraShake = false, subjectPhrase = "",
                direction = "", speed = "", newSceneLabels = emptyList(), trackCount = 0,
            ).filter { it.phase == "interrupted" }
        } else emptyList()
        if (prevWidth != width || prevHeight != height ||
            (lastFrameMs != null && (nowMs < lastFrameMs || nowMs - lastFrameMs > maxGapMs))
        ) {
            reset()
        }
        val validDetections = semanticDetections.filter {
            it.confidence in 0f..1f &&
                it.left in 0f..1f && it.top in 0f..1f && it.right in 0f..1f && it.bottom in 0f..1f &&
                it.right > it.left && it.bottom > it.top
        }.sortedByDescending { it.confidence }.distinctBy { it.id }

        val prev = previousLuma
        val bg = bgMean
        val mad = bgMad
        if ((prev == null) || (bg == null) || (mad == null) || (prevWidth != width) || (prevHeight != height)) {
            previousLuma = currentLuma.copyOf(total)
            bgMean = FloatArray(total) { i -> (currentLuma[i].toInt() and 0xFF).toFloat() }
            bgMad = FloatArray(total) { 4f }
            prevWidth = width
            prevHeight = height
            lastTimestampMs = nowMs
            tracks.clear()
            val summary = MotionSceneSummary(
                activitySummary = "Initializing • $lightingCond ($brightnessPct%)",
                lightingCondition = lightingCond,
                sceneBrightnessPercent = brightnessPct,
                sceneLabels = sceneLabels,
                newSceneLabels = newSceneLabels,
            )
            return MotionFrameResult(
                valid = true,
                moving = false,
                score = 0f,
                illuminationShift = 0f,
                location = "",
                events = interruptedEvents,
                sceneBrightnessPercent = brightnessPct,
                lightingCondition = lightingCond,
                activitySummary = summary.activitySummary,
                summary = summary,
            )
        }

        val dtSec = lastTimestampMs?.let { ((nowMs - it).coerceIn(40L, 2500L)) / 1000f } ?: 0.2f
        val amount = sensitivityValue / 100f
        val basePixelThreshold = 34f - (amount * 24f)
        val fractionThreshold = 0.058f - (amount * 0.049f)

        // 1. Estimate global illumination shift (median frame delta & median background delta)
        val sampleStep = max(1, total / 256)
        val sampleCap = (total - 1) / sampleStep + 1
        val frameDeltas = IntArray(sampleCap)
        val bgDeltas = IntArray(sampleCap)
        var deltaCount = 0
        var sIdx = 0
        while ((sIdx < total) && (deltaCount < sampleCap)) {
            val c = currentLuma[sIdx].toInt() and 0xFF
            val p = prev[sIdx].toInt() and 0xFF
            frameDeltas[deltaCount] = c - p
            bgDeltas[deltaCount] = (c - bg[sIdx]).roundToInt()
            deltaCount++
            sIdx += sampleStep
        }
        frameDeltas.sort(0, deltaCount)
        bgDeltas.sort(0, deltaCount)
        val medianFrameShift = if (deltaCount > 0) frameDeltas[deltaCount / 2].toFloat() else 0f
        val medianBgShift = if (deltaCount > 0) bgDeltas[deltaCount / 2].toFloat() else 0f
        val illuminationShift = if (abs(medianFrameShift) >= 2f) medianFrameShift else 0f

        // If the entire room light switched abruptly, shift background model cleanly so it doesn't ghost.
        if (abs(medianFrameShift) >= 8f) {
            for (i in 0 until total) {
                bg[i] = (bg[i] + medianFrameShift).coerceIn(0f, 255f)
            }
        }

        // 2. Build raw dual-cue foreground mask (temporal delta OR persistent background deviation)
        val rawMask = BooleanArray(total)
        val deltaMag = FloatArray(total)
        for (i in 0 until total) {
            val c = (currentLuma[i].toInt() and 0xFF).toFloat()
            val p = (prev[i].toInt() and 0xFF).toFloat()
            val temporalDiff = abs((c - p) - illuminationShift)
            val bgDiff = abs((c - bg[i]) - (if (abs(medianBgShift) >= 2f) medianBgShift else 0f))
            val adaptiveNoiseFloor = max(basePixelThreshold, mad[i] * 3.1f)
            val isTemporalFg = temporalDiff > adaptiveNoiseFloor
            val isBgFg = bgDiff > (adaptiveNoiseFloor * 1.25f) && (temporalDiff > (basePixelThreshold * 0.45f))
            if (isTemporalFg || isBgFg) {
                rawMask[i] = true
                deltaMag[i] = max(temporalDiff, bgDiff * 0.8f)
            }
        }

        // 3. Spatial 3x3 majority filter to suppress single-pixel low-light sensor speckles
        val cleanMask = BooleanArray(total)
        var changedPixels = 0
        val cells = IntArray(9)
        val cellTotals = IntArray(9)
        for (y in 0 until height) {
            val row = ((y * 3) / height).coerceIn(0, 2)
            val rowOff = y * width
            for (x in 0 until width) {
                val i = rowOff + x
                val col = ((x * 3) / width).coerceIn(0, 2)
                val cellIdx = row * 3 + col
                cellTotals[cellIdx]++

                var fg = rawMask[i]
                if (fg) {
                    var neighbors = 0
                    val y0 = max(0, y - 1)
                    val y1 = min(height - 1, y + 1)
                    val x0 = max(0, x - 1)
                    val x1 = min(width - 1, x + 1)
                    for (ny in y0..y1) {
                        val nOff = ny * width
                        for (nx in x0..x1) {
                            if (rawMask[nOff + nx]) neighbors++
                        }
                    }
                    // Keep pixel if at least 2 of its 3x3 neighborhood (including itself) are active
                    fg = neighbors >= 2
                }
                cleanMask[i] = fg
                if (fg) {
                    changedPixels++
                    cells[cellIdx]++
                }

                // Selective background & noise-floor update
                val c = (currentLuma[i].toInt() and 0xFF).toFloat()
                val alpha = if (fg) 0.015f else 0.08f
                val err = abs(c - bg[i])
                bg[i] += alpha * (c - bg[i])
                mad[i] = (mad[i] * 0.94f + err * 0.06f).coerceIn(2f, 22f)
            }
        }

        // Copy current luma into previous buffer for next frame
        currentLuma.copyInto(prev, 0, 0, total)

        val changedFraction = changedPixels.toFloat() / total.toFloat()
        val score = ((changedFraction * 100f) * 10f).roundToInt() / 10f
        val zoneHeat = List(9) { idx ->
            val denom = cellTotals[idx].coerceAtLeast(1)
            val pct = (cells[idx].toFloat() / denom.toFloat()) * 100f
            (pct * 2.2f).roundToInt().coerceIn(0, 100)
        }
        val activeZonesCount = zoneHeat.count { it >= 25 }
        val isCameraShake = (changedFraction >= 0.72f) && (activeZonesCount >= 8)

        // 4. Connected-component blob extraction
        val blobs = if (!isCameraShake && (changedPixels >= 4)) {
            extractBlobs(cleanMask, deltaMag, width, height)
        } else {
            emptyList()
        }

        // 5. Update persistent multi-target tracks + fuse ML semantic detections
        updateTracks(blobs, validDetections, nowMs, dtSec)

        val rawMoving = !isCameraShake && (changedPixels >= 4) && (changedFraction >= fractionThreshold)
        val location = locateGridChange(cells, changedPixels)

        // 6. Fuse regions for display (active motion tracks + stationary ML faces/objects)
        val mergedRegions = buildMergedRegions(validDetections, nowMs)
        val primaryTrack = tracks
            .filter { (nowMs - it.lastSeenMs) <= 450L }
            .maxByOrNull { it.areaPercent }

        val dominantDirection = primaryTrack?.let { classifyDirection(it) }.orEmpty()
        val dominantSpeed = primaryTrack?.let { classifySpeed(it) }.orEmpty()
        val subjectPhrase = describePrimarySubjects(mergedRegions, sceneLabels, newSceneLabels)
        val activitySummary = buildActivityHeadline(
            moving = active || rawMoving,
            isCameraShake = isCameraShake,
            illuminationShift = illuminationShift,
            subjectPhrase = subjectPhrase,
            direction = dominantDirection,
            speed = dominantSpeed,
            location = location,
            trackCount = tracks.count { (nowMs - it.lastSeenMs) <= 500L },
            lightingCond = lightingCond,
            brightnessPct = brightnessPct,
        )

        // 7. Debouncer & rich narrative events
        val events = updateDebouncerAndNarrator(
            rawMoving = rawMoving,
            score = score,
            location = location,
            nowMs = nowMs,
            illuminationShift = illuminationShift,
            isCameraShake = isCameraShake,
            subjectPhrase = subjectPhrase,
            direction = dominantDirection,
            speed = dominantSpeed,
            newSceneLabels = newSceneLabels,
            trackCount = tracks.count { (nowMs - it.lastSeenMs) <= 500L },
        )

        val boutDurationSec = boutStartMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 1000f } ?: 0f
        val summary = MotionSceneSummary(
            activitySummary = activitySummary,
            lightingCondition = lightingCond,
            sceneBrightnessPercent = brightnessPct,
            illuminationShift = illuminationShift,
            direction = dominantDirection,
            speed = dominantSpeed,
            activeZone = if (active || rawMoving) location else "",
            activeTrackCount = tracks.count { (nowMs - it.lastSeenMs) <= 500L },
            boutDurationSec = boutDurationSec,
            peakScore = if (active) boutPeakScore else score,
            zoneHeat = zoneHeat,
            sceneLabels = sceneLabels.take(8),
            newSceneLabels = newSceneLabels.take(6),
            regions = mergedRegions.take(6),
        )

        return MotionFrameResult(
            valid = true,
            moving = active,
            score = score,
            illuminationShift = illuminationShift,
            location = if (active) location else "",
            events = events,
            sceneBrightnessPercent = brightnessPct,
            lightingCondition = lightingCond,
            activitySummary = activitySummary,
            dominantDirection = dominantDirection,
            dominantSpeed = dominantSpeed,
            zoneHeat = zoneHeat,
            regions = mergedRegions,
            summary = summary,
        )
    }

    private fun extractBlobs(
        mask: BooleanArray,
        deltaMag: FloatArray,
        width: Int,
        height: Int,
    ): List<DetectedBlob> {
        val total = width * height
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val rawBlobs = mutableListOf<DetectedBlob>()

        for (start in 0 until total) {
            if (!mask[start] || visited[start]) continue
            var qHead = 0
            var qTail = 0
            queue[qTail++] = start
            visited[start] = true

            var minX = width
            var maxX = 0
            var minY = height
            var maxY = 0
            var sumX = 0f
            var sumY = 0f
            var sumDelta = 0f
            var count = 0

            while (qHead < qTail) {
                val cur = queue[qHead++]
                val cy = cur / width
                val cx = cur % width
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                sumX += cx
                sumY += cy
                sumDelta += deltaMag[cur]
                count++

                // 4-connected neighbors
                if (cx > 0) {
                    val left = cur - 1
                    if (mask[left] && !visited[left]) {
                        visited[left] = true
                        queue[qTail++] = left
                    }
                }
                if (cx + 1 < width) {
                    val right = cur + 1
                    if (mask[right] && !visited[right]) {
                        visited[right] = true
                        queue[qTail++] = right
                    }
                }
                if (cy > 0) {
                    val up = cur - width
                    if (mask[up] && !visited[up]) {
                        visited[up] = true
                        queue[qTail++] = up
                    }
                }
                if (cy + 1 < height) {
                    val down = cur + width
                    if (mask[down] && !visited[down]) {
                        visited[down] = true
                        queue[qTail++] = down
                    }
                }
            }

            if (count >= 4) {
                rawBlobs += DetectedBlob(
                    left = (minX.toFloat() / width).coerceIn(0f, 1f),
                    top = (minY.toFloat() / height).coerceIn(0f, 1f),
                    right = ((maxX + 1).toFloat() / width).coerceIn(0f, 1f),
                    bottom = ((maxY + 1).toFloat() / height).coerceIn(0f, 1f),
                    cx = ((sumX / count) + 0.5f) / width,
                    cy = ((sumY / count) + 0.5f) / height,
                    areaPercent = (count.toFloat() / total.toFloat()) * 100f,
                    pixelCount = count,
                    meanDelta = sumDelta / count,
                )
            }
        }

        // Merge closely overlapping fragments belonging to the same physical subject
        val sorted = rawBlobs.sortedByDescending { it.pixelCount }.toMutableList()
        val merged = mutableListOf<DetectedBlob>()
        while (sorted.isNotEmpty()) {
            var acc = sorted.removeAt(0)
            var changed = true
            while (changed) {
                changed = false
                val it = sorted.iterator()
                while (it.hasNext()) {
                    val other = it.next()
                    val pad = 0.045f
                    val overlaps = (acc.left - pad <= other.right) &&
                        (acc.right + pad >= other.left) &&
                        (acc.top - pad <= other.bottom) &&
                        (acc.bottom + pad >= other.top)
                    if (overlaps) {
                        val newCount = acc.pixelCount + other.pixelCount
                        acc = DetectedBlob(
                            left = min(acc.left, other.left),
                            top = min(acc.top, other.top),
                            right = max(acc.right, other.right),
                            bottom = max(acc.bottom, other.bottom),
                            cx = (acc.cx * acc.pixelCount + other.cx * other.pixelCount) / newCount,
                            cy = (acc.cy * acc.pixelCount + other.cy * other.pixelCount) / newCount,
                            areaPercent = acc.areaPercent + other.areaPercent,
                            pixelCount = newCount,
                            meanDelta = (acc.meanDelta * acc.pixelCount + other.meanDelta * other.pixelCount) / newCount,
                        )
                        it.remove()
                        changed = true
                    }
                }
            }
            merged += acc
        }
        return merged.sortedByDescending { it.areaPercent }.take(5)
    }

    private fun updateTracks(
        blobs: List<DetectedBlob>,
        semanticDetections: List<SemanticDetection>,
        nowMs: Long,
        dtSec: Float,
    ) {
        tracks.removeAll { nowMs < it.lastSeenMs || nowMs - it.lastSeenMs > 1400L }
        val matchedTrackIds = mutableSetOf<Int>()
        val unmatchedBlobs = mutableListOf<DetectedBlob>()

        for (blob in blobs) {
            var bestTrack: ActiveTrack? = null
            var bestScore = Float.NEGATIVE_INFINITY
            for (track in tracks) {
                if (track.id in matchedTrackIds) continue
                val predX = (track.cx + track.vx * dtSec).coerceIn(0f, 1f)
                val predY = (track.cy + track.vy * dtSec).coerceIn(0f, 1f)
                val dist = hypot(blob.cx - predX, blob.cy - predY)
                val iou = boxIoU(track.left, track.top, track.right, track.bottom, blob.left, blob.top, blob.right, blob.bottom)
                if ((dist < 0.28f) || (iou > 0.08f)) {
                    val matchScore = (iou * 2.0f) - dist
                    if (matchScore > bestScore) {
                        bestScore = matchScore
                        bestTrack = track
                    }
                }
            }

            if (bestTrack != null) {
                matchedTrackIds += bestTrack.id
                val rawVx = (blob.cx - bestTrack.cx) / dtSec
                val rawVy = (blob.cy - bestTrack.cy) / dtSec
                val rawAreaRate = (blob.areaPercent - bestTrack.areaPercent) / dtSec
                // Alpha-beta smoothing for stable velocity arrows
                bestTrack.vx = bestTrack.vx * 0.55f + rawVx * 0.45f
                bestTrack.vy = bestTrack.vy * 0.55f + rawVy * 0.45f
                bestTrack.areaRate = bestTrack.areaRate * 0.60f + rawAreaRate * 0.40f
                bestTrack.left = bestTrack.left * 0.30f + blob.left * 0.70f
                bestTrack.top = bestTrack.top * 0.30f + blob.top * 0.70f
                bestTrack.right = bestTrack.right * 0.30f + blob.right * 0.70f
                bestTrack.bottom = bestTrack.bottom * 0.30f + blob.bottom * 0.70f
                bestTrack.cx = blob.cx
                bestTrack.cy = blob.cy
                bestTrack.areaPercent = blob.areaPercent
                bestTrack.lastSeenMs = nowMs
                bestTrack.currentZone = pointToZone(blob.cx, blob.cy)
            } else {
                unmatchedBlobs += blob
            }
        }

        for (blob in unmatchedBlobs) {
            if (tracks.size >= 8) break
            val zone = pointToZone(blob.cx, blob.cy)
            tracks += ActiveTrack(
                id = nextTrackId++,
                left = blob.left,
                top = blob.top,
                right = blob.right,
                bottom = blob.bottom,
                cx = blob.cx,
                cy = blob.cy,
                vx = 0f,
                vy = 0f,
                areaPercent = blob.areaPercent,
                areaRate = 0f,
                firstSeenMs = nowMs,
                lastSeenMs = nowMs,
                entryZone = zone,
                currentZone = zone,
            )
        }

        // Fuse ML semantic detections onto overlapping motion tracks
        for (track in tracks) {
            track.semanticKind = "motion"
            track.semanticLabel = ""
            track.semanticConfidence = 0f
            var bestDet: SemanticDetection? = null
            var bestOverlap = 0.08f
            for (det in semanticDetections) {
                val overlap = max(
                    boxIoU(track.left, track.top, track.right, track.bottom, det.left, det.top, det.right, det.bottom),
                    containmentRatio(det.left, det.top, det.right, det.bottom, track.left, track.top, track.right, track.bottom),
                )
                // Prefer face/person labels over generic object labels
                val priorityBonus = when (det.kind) {
                    "face" -> 0.25f
                    "person" -> 0.20f
                    else -> 0f
                }
                if ((overlap + priorityBonus) > bestOverlap && overlap > 0.05f) {
                    bestOverlap = overlap + priorityBonus
                    bestDet = det
                }
            }
            if (bestDet != null) {
                track.semanticKind = bestDet.kind
                track.semanticLabel = bestDet.label
                track.semanticConfidence = bestDet.confidence
            }
        }

        // Expire stale tracks after 1.4s grace window
        tracks.removeAll { (nowMs - it.lastSeenMs) > 1400L }
    }

    private fun buildMergedRegions(
        semanticDetections: List<SemanticDetection>,
        nowMs: Long,
    ): List<TrackedRegion> {
        val out = mutableListOf<TrackedRegion>()

        // 1. Always show fresh ML detections (faces/objects) with crisp native boxes
        for (det in semanticDetections.take(4)) {
            val matchingTrack = tracks
                .filter { (nowMs - it.lastSeenMs) <= 600L }
                .maxByOrNull {
                    max(
                        boxIoU(it.left, it.top, it.right, it.bottom, det.left, det.top, det.right, det.bottom),
                        containmentRatio(det.left, det.top, det.right, det.bottom, it.left, it.top, it.right, it.bottom),
                    )
                }
            val overlap = matchingTrack?.let {
                max(
                    boxIoU(it.left, it.top, it.right, it.bottom, det.left, det.top, det.right, det.bottom),
                    containmentRatio(det.left, det.top, det.right, det.bottom, it.left, it.top, it.right, it.bottom),
                )
            } ?: 0f
            val linkedTrack = if (overlap > 0.08f) matchingTrack else null
            val regionId = if (det.id > 0) det.id else (linkedTrack?.id ?: 0)
            if (out.any { it.id == regionId }) continue
            out += TrackedRegion(
                id = regionId,
                kind = det.kind,
                label = det.label,
                confidence = det.confidence,
                left = det.left,
                top = det.top,
                right = det.right,
                bottom = det.bottom,
                labelSource = det.labelSource,
                attributes = det.attributes,
                vx = linkedTrack?.vx ?: 0f,
                vy = linkedTrack?.vy ?: 0f,
                areaPercent = ((det.right - det.left) * (det.bottom - det.top) * 100f).coerceIn(0f, 100f),
                dwellSec = linkedTrack?.let { (nowMs - it.firstSeenMs).coerceAtLeast(0L) / 1000f } ?: 0f,
                speedLabel = linkedTrack?.let { classifySpeed(it) }.orEmpty(),
                directionLabel = linkedTrack?.let { classifyDirection(it) }.orEmpty(),
            )
        }

        // 2. Add active CV motion tracks that aren't already fully covered by an ML box
        val activeTracks = tracks
            .filter { (nowMs - it.lastSeenMs) <= 450L }
            .sortedByDescending { it.areaPercent }

        for (track in activeTracks) {
            if (out.size >= 6) break
            val alreadyCovered = out.any {
                boxIoU(it.left, it.top, it.right, it.bottom, track.left, track.top, track.right, track.bottom) > 0.55f
            }
            if (alreadyCovered || out.any { it.id == track.id }) continue

            val aspectRatio = (track.bottom - track.top) / (track.right - track.left).coerceAtLeast(0.02f)
            val inferredLabel = when {
                track.semanticLabel.isNotBlank() -> track.semanticLabel
                (aspectRatio >= 1.35f) && (track.areaPercent >= 3.5f) -> "Upright subject"
                track.areaPercent >= 12f -> "Large subject"
                else -> "Motion #${track.id}"
            }
            val inferredKind = when {
                track.semanticKind != "motion" -> track.semanticKind
                else -> "motion"
            }
            out += TrackedRegion(
                id = track.id,
                kind = inferredKind,
                label = inferredLabel,
                confidence = track.semanticConfidence,
                left = track.left,
                top = track.top,
                right = track.right,
                bottom = track.bottom,
                vx = track.vx,
                vy = track.vy,
                areaPercent = track.areaPercent,
                dwellSec = ((nowMs - track.firstSeenMs).coerceAtLeast(0L)) / 1000f,
                speedLabel = classifySpeed(track),
                directionLabel = classifyDirection(track),
            )
        }
        return out
    }

    private fun classifySpeed(track: ActiveTrack): String {
        val speed = hypot(track.vx, track.vy)
        return when {
            speed < 0.04f -> "Still"
            speed < 0.14f -> "Slow"
            speed < 0.34f -> "Moderate"
            speed < 0.65f -> "Fast"
            else -> "Rapid"
        }
    }

    private fun classifyDirection(track: ActiveTrack): String {
        val vx = track.vx
        val vy = track.vy
        val speed = hypot(vx, vy)
        if ((track.areaRate > 4.5f) && (speed < 0.25f)) return "Approaching"
        if ((track.areaRate < -4.5f) && (speed < 0.25f)) return "Receding"
        if (speed < 0.045f) return "In place"

        val absX = abs(vx)
        val absY = abs(vy)
        return when {
            absX > absY * 1.6f -> if (vx > 0f) "Left → Right" else "Right → Left"
            absY > absX * 1.6f -> if (vy > 0f) "Downward" else "Upward"
            (vx > 0f) && (vy < 0f) -> "Up-Right ↗"
            (vx > 0f) && (vy > 0f) -> "Down-Right ↘"
            (vx < 0f) && (vy < 0f) -> "Up-Left ↖"
            else -> "Down-Left ↙"
        }
    }

    private fun describePrimarySubjects(
        regions: List<TrackedRegion>,
        sceneLabels: List<String>,
        newSceneLabels: List<String>,
    ): String {
        val faceCount = regions.count { it.kind == "face" }
        val named = regions
            .filter { it.kind != "motion" && it.label.isNotBlank() }
            .map { it.label }
            .distinct()
        if (faceCount > 1) return "$faceCount faces"
        if (named.isNotEmpty()) return named.take(2).joinToString(" + ")

        val personLabel = newSceneLabels.firstOrNull {
            it.contains("person", ignoreCase = true) ||
                it.contains("human", ignoreCase = true) ||
                it.contains("hand", ignoreCase = true)
        } ?: sceneLabels.firstOrNull {
            it.startsWith("Person", ignoreCase = true) || it.startsWith("Human", ignoreCase = true)
        }?.substringBefore(" ")
        if (!personLabel.isNullOrBlank()) return personLabel

        val newObj = newSceneLabels.firstOrNull()
        if (!newObj.isNullOrBlank()) return newObj

        val upright = regions.any { it.label == "Upright subject" }
        return if (upright) "Subject" else "Movement"
    }

    private fun buildActivityHeadline(
        moving: Boolean,
        isCameraShake: Boolean,
        illuminationShift: Float,
        subjectPhrase: String,
        direction: String,
        speed: String,
        location: String,
        trackCount: Int,
        lightingCond: String,
        brightnessPct: Int,
    ): String {
        if (isCameraShake) {
            return "Camera moved / global shift • $lightingCond ($brightnessPct%)"
        }
        if (!moving && (abs(illuminationShift) >= 16f)) {
            val change = if (illuminationShift > 0f) "Lights brightened" else "Lights dimmed"
            return "$change (${if (illuminationShift > 0f) "+" else ""}${illuminationShift.roundToInt()} luma) • $lightingCond"
        }
        if (!moving) {
            val subjectNote = if (subjectPhrase != "Movement" && subjectPhrase != "Subject") {
                "$subjectPhrase visible (still)"
            } else {
                "Scene still"
            }
            return "$subjectNote • $lightingCond ($brightnessPct%)"
        }
        val countPrefix = if (trackCount > 1) "$trackCount targets ($subjectPhrase)" else subjectPhrase
        val dirBit = if (direction.isNotBlank() && direction != "In place") " · $direction" else ""
        val speedBit = if (speed.isNotBlank() && speed != "Still") " ($speed)" else ""
        val locBit = if (location.isNotBlank()) " $location" else ""
        return "$countPrefix$locBit$dirBit$speedBit"
    }

    private fun locateGridChange(cells: IntArray, changedTotal: Int): String {
        if (changedTotal < 4) return ""
        var bestIdx = 0
        var bestVal = cells[0]
        for (i in 1 until cells.size) {
            if (cells[i] > bestVal) {
                bestVal = cells[i]
                bestIdx = i
            }
        }
        if (bestVal.toFloat() / changedTotal.toFloat() < 0.40f) {
            return "across the view"
        }
        return CELL_LABELS[bestIdx]
    }

    private fun pointToZone(cx: Float, cy: Float): String {
        val col = (cx * 3f).toInt().coerceIn(0, 2)
        val row = (cy * 3f).toInt().coerceIn(0, 2)
        return CELL_LABELS[row * 3 + col]
    }

    private fun updateDebouncerAndNarrator(
        rawMoving: Boolean,
        score: Float,
        location: String,
        nowMs: Long,
        illuminationShift: Float,
        isCameraShake: Boolean,
        subjectPhrase: String,
        direction: String,
        speed: String,
        newSceneLabels: List<String>,
        trackCount: Int,
    ): List<MotionNarrativeEvent> {
        val output = mutableListOf<MotionNarrativeEvent>()

        // Log dramatic room lighting events (lights turned on/off) with 6s cooldown
        if (!rawMoving && !isCameraShake && (abs(illuminationShift) >= 24f) && ((nowMs - lastLightingEventMs) >= 6000L)) {
            lastLightingEventMs = nowMs
            val onOff = if (illuminationShift > 0f) "Lighting increased" else "Lighting dropped"
            output += MotionNarrativeEvent(
                phase = "lighting",
                title = onOff,
                detail = "Global scene brightness shifted by ${if (illuminationShift > 0f) "+" else ""}${illuminationShift.roundToInt()} luma.",
                score = 0f,
                peakScore = 0f,
                durationMs = 0L,
                location = "across the view",
            )
        }

        val prevTs = lastTimestampMs
        if ((prevTs != null) && ((nowMs < prevTs) || ((nowMs - prevTs) > maxGapMs))) {
            boutStartMs?.let { start ->
                val dur = (prevTs - start).coerceAtLeast(0L)
                output += MotionNarrativeEvent(
                    phase = "interrupted",
                    title = "Observation interrupted",
                    detail = "Observed ${boutDominantSubject.ifBlank { "activity" }} for ${formatSec(dur)}. Peak: ${formatPct(boutPeakScore)}.",
                    score = 0f,
                    peakScore = boutPeakScore,
                    durationMs = dur,
                    location = "",
                )
            }
            active = false
            pendingSince = null
            boutStartMs = null
        }
        lastTimestampMs = nowMs

        if (rawMoving == active) {
            pendingSince = null
        } else {
            val since = pendingSince ?: nowMs.also { pendingSince = it }
            val waitMs = if (rawMoving) startMs else stopMs
            if ((nowMs - since) >= waitMs) {
                active = rawMoving
                pendingSince = null
                if (active) {
                    boutStartMs = nowMs
                    boutLastEventMs = nowMs
                    boutPeakScore = score
                    boutEntryZone = location
                    boutDominantSubject = subjectPhrase
                    output += buildDescribeEvent(
                        phase = "start",
                        nowMs = nowMs,
                        score = score,
                        location = location,
                        subjectPhrase = subjectPhrase,
                        direction = direction,
                        speed = speed,
                        newSceneLabels = newSceneLabels,
                        trackCount = trackCount,
                    )
                } else {
                    val start = boutStartMs ?: nowMs
                    val dur = (nowMs - start).coerceAtLeast(0L)
                    val pathNote = if (boutEntryZone.isNotBlank() && location.isNotBlank() && boutEntryZone != location) {
                        " Path: $boutEntryZone → $location."
                    } else {
                        ""
                    }
                    output += MotionNarrativeEvent(
                        phase = "stop",
                        title = "${boutDominantSubject.ifBlank { "Movement" }} settled",
                        detail = "Lasted ${formatSec(dur)}. Peak: ${formatPct(boutPeakScore)}.$pathNote",
                        score = 0f,
                        peakScore = boutPeakScore,
                        durationMs = dur,
                        location = "",
                    )
                    boutStartMs = null
                    boutEntryZone = ""
                    boutDominantSubject = ""
                }
            }
        }

        if (active && (boutStartMs != null)) {
            if (score > boutPeakScore) boutPeakScore = score
            if (subjectPhrase != "Movement" && subjectPhrase != "Subject") {
                boutDominantSubject = subjectPhrase
            }
            if ((nowMs - boutLastEventMs) >= updateMs) {
                boutLastEventMs = nowMs
                output += buildDescribeEvent(
                    phase = "update",
                    nowMs = nowMs,
                    score = score,
                    location = location,
                    subjectPhrase = boutDominantSubject.ifBlank { subjectPhrase },
                    direction = direction,
                    speed = speed,
                    newSceneLabels = newSceneLabels,
                    trackCount = trackCount,
                )
            }
        }

        return output
    }

    private fun buildDescribeEvent(
        phase: String,
        nowMs: Long,
        score: Float,
        location: String,
        subjectPhrase: String,
        direction: String,
        speed: String,
        newSceneLabels: List<String>,
        trackCount: Int,
    ): MotionNarrativeEvent {
        val start = boutStartMs ?: nowMs
        val dur = (nowMs - start).coerceAtLeast(0L)
        val size = when {
            score < 5f -> "Subtle"
            score < 18f -> "Moderate"
            else -> "Large"
        }
        val locText = if (location.isNotBlank()) " $location" else ""
        val dirText = if (direction.isNotBlank() && direction != "In place") " · $direction" else ""
        val speedText = if (speed.isNotBlank() && speed != "Still") " ($speed)" else ""
        val multiText = if (trackCount > 1) " [$trackCount targets]" else ""
        val newItemsText = if (newSceneLabels.isNotEmpty()) {
            " New: ${newSceneLabels.take(3).joinToString(", ")}."
        } else {
            ""
        }
        val durSuffix = if (phase == "update") " Active ${formatSec(dur)}." else ""
        val title = if (phase == "start") {
            "$subjectPhrase detected$locText"
        } else {
            "$subjectPhrase continues$locText"
        }
        return MotionNarrativeEvent(
            phase = phase,
            title = title,
            detail = "$size change (${formatPct(score)})$dirText$speedText$multiText.$newItemsText$durSuffix",
            score = score,
            peakScore = boutPeakScore,
            durationMs = dur,
            location = location,
        )
    }

    private fun boxIoU(
        l1: Float,
        t1: Float,
        r1: Float,
        b1: Float,
        l2: Float,
        t2: Float,
        r2: Float,
        b2: Float,
    ): Float {
        val interL = max(l1, l2)
        val interT = max(t1, t2)
        val interR = min(r1, r2)
        val interB = min(b1, b2)
        val interW = (interR - interL).coerceAtLeast(0f)
        val interH = (interB - interT).coerceAtLeast(0f)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val area1 = ((r1 - l1) * (b1 - t1)).coerceAtLeast(1e-6f)
        val area2 = ((r2 - l2) * (b2 - t2)).coerceAtLeast(1e-6f)
        return interArea / (area1 + area2 - interArea).coerceAtLeast(1e-6f)
    }

    private fun containmentRatio(
        innerL: Float,
        innerT: Float,
        innerR: Float,
        innerB: Float,
        outerL: Float,
        outerT: Float,
        outerR: Float,
        outerB: Float,
    ): Float {
        val interW = (min(innerR, outerR) - max(innerL, outerL)).coerceAtLeast(0f)
        val interH = (min(innerB, outerB) - max(innerT, outerT)).coerceAtLeast(0f)
        val innerArea = ((innerR - innerL) * (innerB - innerT)).coerceAtLeast(1e-6f)
        return (interW * interH) / innerArea
    }

    private fun formatSec(ms: Long): String {
        val tenths = ((ms / 100.0).roundToInt()).coerceAtLeast(0)
        return "${tenths / 10}.${tenths % 10}s"
    }

    private fun formatPct(pct: Float): String {
        val tenths = (pct * 10f).roundToInt().coerceAtLeast(0)
        return "${tenths / 10}.${tenths % 10}%"
    }

    companion object {
        private val CELL_LABELS = arrayOf(
            "near upper-left",
            "near upper-center",
            "near upper-right",
            "near middle-left",
            "near center",
            "near middle-right",
            "near lower-left",
            "near lower-center",
            "near lower-right",
        )
    }
}
