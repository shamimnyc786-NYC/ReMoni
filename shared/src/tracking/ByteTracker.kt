package com.shamim.remotemonitor.tracking

/** One detector box in normalized 0..1 coordinates. */
data class TrackedDetection(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val confidence: Float,
    val kind: String,
    val label: String,
)

/** A track matched to a detection this frame. */
data class TrackHit(
    /** Index into the input detection list. */
    val detectionIndex: Int,
    val trackId: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val kind: String,
    val label: String,
    val confidence: Float,
)

/**
 * ByteTrack multi-object tracker: Kalman motion prediction plus two-stage
 * association (high-confidence detections first, then low-confidence ones
 * against unmatched tracks including coasting lost tracks). Track ids stay
 * stable across brief occlusions up to [maxLostFrames]; low-confidence
 * detections can continue tracks but never birth new ones.
 */
class ByteTracker(
    private val highConfThreshold: Float = 0.6f,
    private val lowConfThreshold: Float = 0.1f,
    private val minIou: Double = 0.25,
    private val maxLostFrames: Int = 30,
) {
    private class Track(
        val id: Int,
        val kf: KalmanBoxFilter,
        var kind: String,
        var label: String,
        var confidence: Float,
        var lostFrames: Int = 0,
        var hits: Int = 0,
    )

    private val tracks = ArrayList<Track>()
    private var nextId = 1
    private var lastTimestampMs: Long = -1L

    @Synchronized
    fun update(detections: List<TrackedDetection>, timestampMs: Long): List<TrackHit> {
        val dtSec = if (lastTimestampMs < 0L) {
            0.25
        } else {
            ((timestampMs - lastTimestampMs).coerceAtLeast(0L) / 1000.0)
        }
        lastTimestampMs = timestampMs
        val predicted = tracks.map { it.kf.predict(dtSec) }

        val highIdx = ArrayList<Int>()
        val lowIdx = ArrayList<Int>()
        detections.forEachIndexed { i, d ->
            when {
                d.confidence >= highConfThreshold -> highIdx.add(i)
                d.confidence >= lowConfThreshold -> lowIdx.add(i)
            }
        }

        val matchedTrackIds = HashSet<Int>()
        val matchedDetIdx = HashSet<Int>()
        val hits = ArrayList<TrackHit>()

        // Stage 1: high-confidence detections vs all known tracks (live + coasting
        // lost), so reappearing targets rejoin instead of birthing new tracks.
        matchStage(detections, highIdx, tracks.indices.toList(), predicted, matchedTrackIds, matchedDetIdx, hits)

        // Stage 2: low-confidence detections vs remaining unmatched tracks.
        val remainingTracks = tracks.indices.filter { tracks[it].id !in matchedTrackIds }
        matchStage(detections, lowIdx, remainingTracks, predicted, matchedTrackIds, matchedDetIdx, hits)

        // Births: unmatched high-confidence detections only.
        for (i in highIdx) {
            if (i in matchedDetIdx) continue
            val det = detections[i]
            val track = Track(
                id = nextId++,
                kf = KalmanBoxFilter(),
                kind = det.kind,
                label = det.label,
                confidence = det.confidence,
            )
            track.kf.initiate(TrackBox.fromLtrb(det.left, det.top, det.right, det.bottom))
            track.hits = 1
            tracks.add(track)
            // Newly born tracks are live on their birth frame (lostFrames == 0).
            matchedTrackIds.add(track.id)
            hits.add(
                TrackHit(
                    detectionIndex = i,
                    trackId = track.id,
                    left = det.left,
                    top = det.top,
                    right = det.right,
                    bottom = det.bottom,
                    kind = det.kind,
                    label = det.label,
                    confidence = det.confidence,
                ),
            )
        }

        // Age unmatched tracks; drop the long-lost. Track membership by immutable
        // track.id so removing expired entries never shifts subsequent indices.
        val it = tracks.iterator()
        while (it.hasNext()) {
            val track = it.next()
            if (track.id !in matchedTrackIds) {
                track.lostFrames++
            }
            if (track.lostFrames > maxLostFrames.coerceAtLeast(1)) {
                it.remove()
            }
        }
        return hits.sortedBy { it.detectionIndex }
    }

    @Synchronized
    fun reset() {
        tracks.clear()
        nextId = 1
        lastTimestampMs = -1L
    }

    @Synchronized
    fun liveTrackCount(): Int = tracks.count { it.lostFrames == 0 }

    private fun matchStage(
        detections: List<TrackedDetection>,
        detIdx: List<Int>,
        trackIdx: List<Int>,
        predicted: List<TrackBox>,
        matchedTrackIds: HashSet<Int>,
        matchedDetIdx: HashSet<Int>,
        hits: ArrayList<TrackHit>,
    ) {
        if (detIdx.isEmpty() || trackIdx.isEmpty()) return
        val cost = Array(detIdx.size) { r ->
            DoubleArray(trackIdx.size) { c ->
                val detection = detections[detIdx[r]]
                val trackIndex = trackIdx[c]
                if (tracks[trackIndex].kind != detection.kind) {
                    1.0
                } else {
                    1.0 - iou(detection, predicted[trackIndex])
                }
            }
        }
        val pairs = Hungarian.assign(cost, maxCost = 1.0 - minIou)
        for ((r, c) in pairs) {
            val di = detIdx[r]
            val ti = trackIdx[c]
            val det = detections[di]
            val track = tracks[ti]
            track.kf.update(TrackBox.fromLtrb(det.left, det.top, det.right, det.bottom))
            track.lostFrames = 0
            track.hits++
            track.label = det.label
            track.confidence = det.confidence
            matchedTrackIds.add(track.id)
            matchedDetIdx.add(di)
            val box = track.kf.box().toLtrb()
            hits.add(
                TrackHit(
                    detectionIndex = di,
                    trackId = track.id,
                    left = box[0],
                    top = box[1],
                    right = box[2],
                    bottom = box[3],
                    kind = track.kind,
                    label = track.label,
                    confidence = track.confidence,
                ),
            )
        }
    }

    private fun iou(det: TrackedDetection, box: TrackBox): Double {
        val b = box.toLtrb()
        val ix0 = maxOf(det.left, b[0]).toDouble()
        val iy0 = maxOf(det.top, b[1]).toDouble()
        val ix1 = minOf(det.right, b[2]).toDouble()
        val iy1 = minOf(det.bottom, b[3]).toDouble()
        val iw = ix1 - ix0
        val ih = iy1 - iy0
        if ((iw <= 0.0) || (ih <= 0.0)) return 0.0
        val inter = iw * ih
        val areaDet = (det.right - det.left).toDouble() * (det.bottom - det.top).toDouble()
        val areaBox = (b[2] - b[0]).toDouble() * (b[3] - b[1]).toDouble()
        val union = areaDet + areaBox - inter
        if (union <= 0.0) return 0.0
        return (inter / union).coerceIn(0.0, 1.0)
    }
}
