package com.shamim.remotemonitor.analysis

import com.shamim.remotemonitor.protocol.MotionSceneSummary
import kotlin.math.abs

/**
 * Lightweight on-device posture / resting heuristic shared between the Host vision
 * analyzer (`SceneVisionAnalyzer`) and Viewer spatial speaker attribution (`ViewerClient`).
 *
 * Uses signals already available from ML Kit FaceDetection (`CLASSIFICATION_MODE_ALL`),
 * ML Kit ObjectDetection bounding-box geometry, and ML Kit ImageLabeling scene context
 * with zero extra neural models or RAM overhead.
 */
object PostureHeuristic {
    /** Head roll magnitude (degrees) at or above which a visible face is considered sideways/laying down. */
    const val LAYING_HEAD_ROLL_DEG: Float = 35f

    /** Eye-open probability at or below which an eye is treated as closed/resting. */
    const val EYES_CLOSED_MAX_PROB: Float = 0.30f

    /** Person bounding-box width/height aspect ratio at or above which posture is horizontal (laying down). */
    const val HORIZONTAL_PERSON_ASPECT_RATIO: Float = 1.25f

    /** Relaxed aspect ratio threshold when bed/pillow/blanket scene context is present while calm. */
    const val BED_CONTEXT_PERSON_ASPECT_RATIO: Float = 0.90f

    private val BED_OR_REST_KEYWORDS = setOf(
        "bed",
        "bedroom",
        "pillow",
        "bedding",
        "mattress",
        "blanket",
        "quilt",
        "duvet",
        "couch",
        "sofa",
        "nap",
        "sleep",
        "sleeping",
        "lying",
        "laying",
        "reclining",
    )

    private val RESTING_LABEL_MARKERS = listOf(
        "laying down",
        "lying down",
        "laying",
        "lying",
        "resting",
        "sleeping",
        "eyes closed",
        "reclining",
        "nap",
    )

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

    /**
     * Returns true when any confirmed/raw scene label indicates a bed, pillow, blanket,
     * couch, or sleeping/reclining context.
     */
    fun hasBedOrRestSceneContext(sceneLabels: Collection<String>): Boolean {
        return !sceneLabels.isEmpty() && sceneLabels.any { raw ->
            val norm = TemporalLabelTracker.normalizeSceneLabelKey(raw)
            if (norm.isEmpty()) return@any false
            if (norm in BED_OR_REST_KEYWORDS) return@any true
            norm.split(NON_ALNUM_REGEX).any { it in BED_OR_REST_KEYWORDS }
        }
    }

    /**
     * Classifies a detected face's posture/trait string for `"Face (<trait>)"`.
     *
     * Laying-down cues take priority over generic `"looking"`/`"turned"` so a person
     * resting on a bed/pillow in front of the front camera is immediately tagged as
     * `"laying down"` (or `"laying down, eyes closed"` / `"resting"`).
     */
    fun classifyFaceTrait(
        yawDeg: Float,
        pitchDeg: Float = 0f,
        rollDeg: Float = 0f,
        smileProb: Float = -1f,
        leftEyeOpenProb: Float = -1f,
        rightEyeOpenProb: Float = -1f,
        bedContextPresent: Boolean = false,
        isMoving: Boolean = false,
    ): String {
        val eyesMeasured = leftEyeOpenProb in 0f..1f && rightEyeOpenProb in 0f..1f
        val eyesClosed = eyesMeasured &&
                leftEyeOpenProb <= EYES_CLOSED_MAX_PROB &&
                rightEyeOpenProb <= EYES_CLOSED_MAX_PROB
        val horizontalRoll = rollDeg.isFinite() && abs(rollDeg) >= LAYING_HEAD_ROLL_DEG
        val extremePitchRecline = pitchDeg.isFinite() && abs(pitchDeg) >= 28f && bedContextPresent && !isMoving
        val layingDown = horizontalRoll ||
                extremePitchRecline ||
                (bedContextPresent && (!isMoving || eyesClosed))

        return when {
            layingDown && eyesClosed -> "laying down, eyes closed"
            layingDown -> "laying down"
            eyesClosed && !isMoving -> "resting"
            smileProb in 0.65f..1f -> "smiling"
            !yawDeg.isFinite() -> "unclassified"
            abs(yawDeg) <= 18f -> "looking"
            else -> "turned"
        }
    }

    /**
     * Classifies a detected person bounding box label (`"Person"`, `"Person (laying down)"`,
     * or `"Person (resting)"`) using bounding-box aspect ratio, contained face posture, and
     * calm bed/pillow scene context.
     */
    fun classifyPersonLabel(
        boxWidth: Float,
        boxHeight: Float,
        hasLayingDownFaceInside: Boolean = false,
        hasRestingFaceInside: Boolean = false,
        bedContextPresent: Boolean = false,
        isMoving: Boolean = false,
    ): String {
        val validGeometry = boxWidth.isFinite() && boxHeight.isFinite() && boxWidth > 0f && boxHeight > 0f
        val aspectRatio = if (validGeometry) boxWidth / boxHeight else 0f
        val horizontalBox = aspectRatio >= HORIZONTAL_PERSON_ASPECT_RATIO
        val calmBedPerson =
            bedContextPresent && !isMoving && aspectRatio >= BED_CONTEXT_PERSON_ASPECT_RATIO

        return when {
            hasLayingDownFaceInside || horizontalBox || calmBedPerson -> "Person (laying down)"
            hasRestingFaceInside -> "Person (resting)"
            else -> "Person"
        }
    }

    /**
     * Returns true if a region or scene label explicitly indicates the subject is laying down
     * or resting/sleeping.
     */
    fun isRestingOrLayingDownLabel(label: String): Boolean {
        val norm = TemporalLabelTracker.normalizeSceneLabelKey(label)
        val words = " ${TranscriptConsensus.tokenize(norm).joinToString(" ")} "
        return norm.isNotEmpty() && RESTING_LABEL_MARKERS.any { marker -> words.contains(" $marker ") }
    }

    /**
     * Inspects a [MotionSceneSummary] from the Host to determine whether the visible subject
     * on camera is laying down / resting (and therefore unlikely to be the source of distant
     * multi-speaker conversation from another room).
     */
    fun isSummarySubjectRestingOrLayingDown(summary: MotionSceneSummary?): Boolean {
        if (summary == null) return false

        // 1. Explicit laying-down / resting face or person region label
        if (summary.regions.any { r ->
                (r.kind.equals("face", ignoreCase = true) || r.kind.equals(
                    "person",
                    ignoreCase = true
                )) &&
                        isRestingOrLayingDownLabel(r.label)
            }
        ) {
            return true
        }

        // 2. Explicit resting/sleeping/laying scene label
        if (summary.sceneLabels.any(::isRestingOrLayingDownLabel) ||
            summary.newSceneLabels.any(::isRestingOrLayingDownLabel)
        ) {
            return true
        }

        val isCalm = summary.peakScore < 3.5f && summary.activeTrackCount <= 1

        // 3. Horizontal person bounding box while calm (e.g., person laying across bed/frame)
        val hasHorizontalCalmPerson = isCalm && summary.regions.any { r ->
            if (!r.kind.equals("person", ignoreCase = true)) return@any false
            val w = (r.right - r.left).coerceAtLeast(0f)
            val h = r.bottom - r.top
            w.isFinite() && h.isFinite() && w > 0f && h > 0f && (w / h) >= HORIZONTAL_PERSON_ASPECT_RATIO
        }
        if (hasHorizontalCalmPerson) return true

        // 4. Human face/person visible in a calm bed/pillow scene
        val hasHumanRegion = summary.regions.any { r ->
            r.kind.equals("face", ignoreCase = true) ||
                    r.kind.equals("person", ignoreCase = true) ||
                    TemporalLabelTracker.isHumanSceneLabel(r.label)
        }
        return hasHumanRegion && isCalm && hasBedOrRestSceneContext(summary.sceneLabels)
    }
}
