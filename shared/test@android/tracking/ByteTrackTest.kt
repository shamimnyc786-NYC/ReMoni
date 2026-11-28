package com.shamim.remotemonitor.tracking

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ByteTrackTest {

    private fun det(
        cx: Float,
        cy: Float,
        w: Float = 0.16f,
        h: Float = 0.3f,
        conf: Float = 0.9f,
        kind: String = "person",
        label: String = kind.replaceFirstChar { it.uppercase() },
    ) = TrackedDetection(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, conf, kind, label)

    @Test
    fun overlappingDifferentKindsNeverStealEachOthersTrackIds() {
        val tracker = ByteTracker()
        val first = tracker.update(
            listOf(det(0.5f, 0.5f, kind = "face"), det(0.5f, 0.5f, kind = "object")),
            0L,
        )
        val faceId = first.single { it.kind == "face" }.trackId
        val objectId = first.single { it.kind == "object" }.trackId
        assertTrue(faceId != objectId)

        val next = tracker.update(
            listOf(det(0.5f, 0.5f, kind = "object"), det(0.5f, 0.5f, kind = "face")),
            200L,
        )
        assertEquals(objectId, next.single { it.detectionIndex == 0 }.trackId)
        assertEquals(faceId, next.single { it.detectionIndex == 1 }.trackId)
    }

    @Test
    fun crossingTargets_keepIds() {
        val tracker = ByteTracker()
        var idA = -1
        var idB = -1
        repeat(8) { i ->
            val t = i * 200L
            val ax = 0.2f + 0.6f * i / 7f
            val bx = 0.8f - 0.6f * i / 7f
            val hits = tracker.update(listOf(det(ax, 0.5f), det(bx, 0.5f)), t)
            assertEquals(2, hits.size)
            val nearA = hits.minByOrNull { abs(((it.left + it.right) / 2) - ax) }!!
            val nearB = hits.minByOrNull { abs(((it.left + it.right) / 2) - bx) }!!
            if (i == 0) {
                idA = nearA.trackId
                idB = nearB.trackId
                assertTrue(idA != idB)
            } else {
                assertEquals(idA, nearA.trackId, "frame $i A id stable")
                assertEquals(idB, nearB.trackId, "frame $i B id stable")
            }
        }
    }

    @Test
    fun briefOcclusion_recoversSameId() {
        val tracker = ByteTracker(maxLostFrames = 5)
        val first = tracker.update(listOf(det(0.5f, 0.5f)), 0L)
        assertEquals(1, first.size)
        val id = first[0].trackId
        tracker.update(listOf(det(0.51f, 0.5f)), 200L)
        assertTrue(tracker.update(emptyList(), 400L).isEmpty())
        assertTrue(tracker.update(emptyList(), 600L).isEmpty())
        val recovered = tracker.update(listOf(det(0.52f, 0.5f)), 800L)
        assertEquals(1, recovered.size)
        assertEquals(id, recovered[0].trackId)
    }

    @Test
    fun lowConfidenceSecondStage_tracks() {
        val tracker = ByteTracker()
        val first = tracker.update(listOf(det(0.5f, 0.5f, conf = 0.9f)), 0L)
        val id = first.single().trackId
        repeat(3) { i ->
            val hits = tracker.update(
                listOf(det(0.5f + 0.01f * i, 0.5f, conf = 0.3f)),
                200L * (i + 1),
            )
            assertEquals(1, hits.size)
            assertEquals(id, hits[0].trackId)
        }
        assertEquals(1, tracker.liveTrackCount())
    }

    @Test
    fun expiredTracks_removedAndIdsNotReused() {
        val tracker = ByteTracker(maxLostFrames = 2)
        val first = tracker.update(listOf(det(0.5f, 0.5f)), 0L).single().trackId
        tracker.update(emptyList(), 200L)
        tracker.update(emptyList(), 400L)
        tracker.update(emptyList(), 600L)
        val second = tracker.update(listOf(det(0.5f, 0.5f)), 800L).single().trackId
        assertTrue(first != second)
    }

    @Test
    fun kalman_smoothsNoisyBoxes() {
        val kf = KalmanBoxFilter()
        kf.initiate(TrackBox(0.5f, 0.5f, 0.2f, 0.3f))
        val random = Random(3)
        val measured = ArrayList<Float>()
        val predicted = ArrayList<Float>()
        repeat(12) {
            val noisy = 0.5f + (random.nextFloat() - 0.5f) * 0.04f
            measured.add(noisy)
            kf.predict(0.2)
            kf.update(TrackBox(noisy, 0.5f, 0.2f, 0.3f))
            predicted.add(kf.box().cx)
        }
        fun variance(xs: List<Float>): Double {
            val mean = xs.average()
            return xs.sumOf { (it - mean) * (it - mean) } / xs.size
        }
        assertTrue(variance(predicted) < variance(measured))
        assertTrue(abs(predicted.last() - 0.5f) < 0.015f)
    }

    @Test
    fun hungarian_findsOptimum() {
        val cost = arrayOf(
            doubleArrayOf(1.0, 2.0, 3.0),
            doubleArrayOf(2.0, 4.0, 1.0),
            doubleArrayOf(3.0, 2.0, 1.0),
        )
        assertEquals(setOf(0 to 0, 1 to 2, 2 to 1), Hungarian.assign(cost).toSet())
        val rect = arrayOf(
            doubleArrayOf(1.0, 9.0),
            doubleArrayOf(9.0, 2.0),
            doubleArrayOf(5.0, 6.0),
        )
        assertEquals(setOf(0 to 0, 1 to 1), Hungarian.assign(rect).toSet())
        assertTrue(Hungarian.assign(arrayOf(doubleArrayOf(0.9)), maxCost = 0.5).isEmpty())
        assertTrue(Hungarian.assign(emptyArray()).isEmpty())
    }

    @Test
    fun matrix_inverseIdentity() {
        val a = Mat(2, 2, doubleArrayOf(4.0, 7.0, 2.0, 6.0))
        val inv = a.inverse()
        assertNotNull(inv)
        val prod = a * inv
        for (r in 0 until 2) {
            for (c in 0 until 2) {
                val expected = if (r == c) 1.0 else 0.0
                assertTrue(abs(prod[r, c] - expected) < 1e-9)
            }
        }
        assertNull(Mat(2, 2, doubleArrayOf(1.0, 2.0, 2.0, 4.0)).inverse())
    }

    @Test
    fun newbornTrack_isLiveImmediatelyAndSurvivesMaxLostZero() {
        val tracker = ByteTracker(maxLostFrames = 0)
        val first = tracker.update(listOf(det(0.5f, 0.5f)), 0L)
        assertEquals(1, first.size)
        // Regression: newborn track must start with lostFrames == 0 (not aged to 1 on birth).
        assertEquals(1, tracker.liveTrackCount())
        val second = tracker.update(listOf(det(0.51f, 0.5f)), 200L)
        assertEquals(1, second.size)
        assertEquals(first[0].trackId, second[0].trackId)
    }

    @Test
    fun simultaneousExpiryAndAging_preservesSurvivingTrackIds() {
        val tracker = ByteTracker(maxLostFrames = 2)
        val initial = tracker.update(listOf(det(0.2f, 0.5f), det(0.8f, 0.5f)), 0L)
        assertEquals(2, initial.size)
        val leftId = initial.minByOrNull { it.left }!!.trackId
        val rightId = initial.maxByOrNull { it.left }!!.trackId

        // Left target disappears for 2 frames while right stays visible.
        tracker.update(listOf(det(0.8f, 0.5f)), 200L)
        tracker.update(listOf(det(0.8f, 0.5f)), 400L)

        // On frame 3, left expires (lostFrames > 2) AND right goes unmatched in the same update.
        // Removing left must not shift indices and corrupt right's aging.
        assertTrue(tracker.update(emptyList(), 600L).isEmpty())

        // Right target reappears on frame 4 and must retain its original trackId.
        val recovered = tracker.update(listOf(det(0.8f, 0.5f)), 800L)
        assertEquals(1, recovered.size)
        assertEquals(rightId, recovered[0].trackId)
        assertTrue(recovered[0].trackId != leftId)
    }
}
