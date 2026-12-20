package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.DepthEstimate
import com.visionaid.perception.DepthSource
import com.visionaid.perception.Detection
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.ObstacleClass
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.SensorSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObstacleDirectionTest {
    private val engine = DecisionEngine()

    private fun chair(left: Float, right: Float, distance: Float? = null) = Detection(
        label = ObstacleClass.CHAIR,
        confidence = .9f,
        box = BoundingBox(left, .2f, right, .85f),
        distanceMeters = distance,
    )

    private fun frame(vararg detections: Detection) = PerceptionResult(
        timestampNanos = 0L,
        source = SensorSource.MONOCULAR_RGB,
        frameWidth = 480,
        frameHeight = 640,
        detections = detections.toList(),
    )

    private fun confirm(result: PerceptionResult): DecisionSnapshot {
        repeat(2) { engine.onResult(result) }
        return engine.onResult(result)
    }

    @Test
    fun singleLeftOrRightObstacleReportsOnlyItsCameraBearing() {
        val cases = listOf(
            Triple(chair(.04f, .24f), HorizontalDirection.LEFT, "左前方"),
            Triple(chair(.76f, .96f), HorizontalDirection.RIGHT, "右前方"),
        )
        for ((obstacle, direction, label) in cases) {
            engine.reset()
            val snap = confirm(frame(obstacle))
            assertEquals(setOf(direction), snap.guidance.observedObstacleSectors)
            val phrase = snap.alerts.single().phrase
            assertTrue(phrase.contains("镜头${label}疑似有椅子"))
            assertTrue(phrase.endsWith("无法判断哪侧可绕行。"))
            assertFalse(phrase.contains("米"))
            assertFalse(phrase.contains("安全"))
            assertFalse(phrase.contains("向左") || phrase.contains("向右"))
        }
    }

    @Test
    fun frontObstaclePromptsStopEvenIfNoOtherObjectIsDetected() {
        val snap = confirm(frame(chair(.42f, .58f)))
        assertEquals(setOf(HorizontalDirection.CENTER), snap.guidance.observedObstacleSectors)
        val phrase = snap.alerts.single().phrase
        assertTrue(phrase.contains("停下。镜头正前方疑似有椅子"))
        assertTrue(phrase.endsWith("无法判断哪侧可绕行。"))
    }

    @Test
    fun separateNearObstaclesAndWideObstaclesCanBothCoverTwoSides() {
        val two = confirm(frame(chair(.04f, .24f, 1.5f), chair(.76f, .96f, 1.5f)))
        assertEquals(setOf(HorizontalDirection.LEFT, HorizontalDirection.RIGHT), two.guidance.observedObstacleSectors)
        assertTrue(two.alerts.all { it.phrase.startsWith("请先停下。") && it.phrase.contains("左、右前方都有障碍迹象") })

        engine.reset()
        val wide = confirm(frame(chair(.18f, .82f, 1.5f)))
        assertEquals(HorizontalDirection.entries.toSet(), wide.guidance.observedObstacleSectors)
        assertTrue(wide.alerts.single().phrase.contains("左、右前方都有障碍迹象"))
    }

    @Test
    fun missingDetectionClearsReportedSectorsWithoutAnnouncingClearance() {
        val result = frame(chair(.04f, .24f))
        assertTrue(engine.onResult(result).guidance.observedObstacleSectors.isEmpty())
        assertTrue(engine.onResult(result).alerts.isEmpty())
        assertTrue(engine.onResult(result).alerts.single().shouldAnnounce)

        val missed = engine.onResult(frame())
        assertTrue(missed.guidance.observedObstacleSectors.isEmpty())
        assertTrue(missed.alerts.single().stale)
        assertFalse(missed.alerts.single().shouldAnnounce)
        repeat(3) { engine.onResult(frame()) }
        assertTrue(engine.onResult(frame()).alerts.isEmpty())
    }

    @Test
    fun interruptedUnconfirmedTrackMustEarnThreeFreshFrames() {
        val result = frame(chair(.42f, .58f))
        repeat(2) { assertTrue(engine.onResult(result).alerts.isEmpty()) }
        engine.onResult(frame())
        repeat(2) { assertTrue(engine.onResult(result).alerts.isEmpty()) }
        assertTrue(engine.onResult(result).alerts.single().shouldAnnounce)
    }

    @Test
    fun newNearFrontOverlapDoesNotWaitForTheAnnouncementCooldown() {
        val left = chair(.10f, .32f, 1.5f)
        val initial = confirm(frame(left)).alerts.single()
        assertTrue(initial.shouldAnnounce)
        assertFalse(initial.phrase.contains("停下"))

        val widened = left.copy(box = left.box.copy(right = .38f))
        val current = engine.onResult(frame(widened)).alerts.single()
        assertEquals(initial.trackId, current.trackId)
        assertEquals(initial.direction, current.direction)
        assertTrue(current.shouldAnnounce)
        assertEquals(DangerLevel.HIGH, current.dangerLevel)
        assertTrue(current.phrase.startsWith("请先停下。"))
    }

    @Test
    fun degradedFramesAndInferenceErrorsDiscardEvidenceAndHoldRouteDemo() {
        val result = frame(chair(.42f, .58f))
        confirm(result)
        engine.submitRouteCue(RouteCue(GuidanceCue.TURN_RIGHT))
        for (quality in FrameQuality.entries.filterNot { it == FrameQuality.GOOD }) {
            val degraded = engine.onResult(result.copy(quality = quality))
            assertTrue(degraded.alerts.isEmpty())
            assertTrue(degraded.guidance.observedObstacleSectors.isEmpty())
            assertTrue(degraded.guidance.degraded!!.message.contains("先停下，无法判断哪侧可绕行"))
            assertTrue(degraded.guidance.routeCueHeldBack)
        }
        val failed = engine.onResult(result.copy(detectionError = "inference failed"))
        assertNull(failed.guidance.routeCue)
        assertTrue(failed.guidance.routeCueHeldBack)
        assertTrue(failed.guidance.observedObstacleSectors.isEmpty())
        assertTrue(engine.onResult(result).alerts.isEmpty())
    }

    @Test
    fun objectDistanceAndGlobalDepthAreInsufficientToRecommendASide() {
        val result = frame(chair(.42f, .58f, 1.4f)).copy(
            source = SensorSource.STEREO_RGB,
            depth = DepthEstimate(DepthSource.STEREO, 1.4f, 1.4f, .98f),
        )
        val phrase = confirm(result).alerts.single().phrase
        assertTrue(phrase.contains("约1.4米"))
        assertTrue(phrase.endsWith("无法判断哪侧可绕行。"))
    }

    @Test
    fun monocularCenterDistanceIsBroadAndWithheldAtTheFrameEdge() {
        val centered = chair(.42f, .58f)
        val estimate = confirm(frame(centered)).alerts.single().phrase
        assertTrue(estimate.contains("单目粗估不到一米"))
        assertTrue(estimate.contains("无法判断哪侧可绕行"))

        engine.reset()
        val cropped = centered.copy(box = centered.box.copy(bottom = 1f))
        val clipped = confirm(frame(cropped)).alerts.single().phrase
        assertTrue(clipped.contains("距离无法可靠估计"))
        assertFalse(clipped.contains("单目粗估"))
    }

    @Test
    fun coverageComparesBoxUnionAndNeverCreatesATurnCue() {
        val broad = BoundingBox(.60f, .1f, .95f, .8f)
        val small = BoundingBox(.10f, .3f, .23f, .55f)
        assertEquals(CameraSideCoverage.RIGHT_HEAVIER, compareCameraSides(listOf(broad, small)))
        assertEquals(CameraSideCoverage.LEFT_HEAVIER, compareCameraSides(listOf(BoundingBox(.05f, .1f, .40f, .8f), BoundingBox(.77f, .3f, .90f, .55f))))
        assertNull(compareCameraSides(listOf(BoundingBox(.2f, .1f, .8f, .9f))))
        assertNull(compareCameraSides(listOf(small, small, small, small)))

        val observed = frame(chair(.05f, .18f, 2.5f).copy(box = small), chair(.60f, .95f, 2.5f).copy(box = broad))
        var snap = confirm(observed)
        repeat(2) { snap = engine.onResult(observed) }
        assertEquals(CameraSideCoverage.RIGHT_HEAVIER, snap.guidance.cameraSideCoverage)
        assertNull(snap.guidance.routeCue)
        assertTrue(snap.alerts.any { it.phrase.contains("右半画面检出的物体覆盖较多") })
        assertTrue(snap.alerts.all { !it.phrase.contains("向左转") && !it.phrase.contains("往前走") })
        assertNull(engine.onResult(observed.copy(quality = FrameQuality.OCCLUDED)).guidance.cameraSideCoverage)
    }
}
