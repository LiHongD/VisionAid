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

class ForwardPassageObservationTest {
    private var now = 10_000L
    private val engine = DecisionEngine(clockMs = { now })

    private val chair = Detection(ObstacleClass.CHAIR, .92f, BoundingBox(.06f, .35f, .27f, .88f), distanceMeters = 2.5f)
    private val dispenser = Detection(
        ObstacleClass.OTHER, .91f, BoundingBox(.75f, .24f, .94f, .93f),
        voiceAlert = false, displayName = "茶吧机",
    )
    private val centerObject = Detection(
        ObstacleClass.OTHER, .65f, BoundingBox(.47f, .87f, .53f, .92f),
        voiceAlert = false,
    )

    private fun frame(vararg detections: Detection) = PerceptionResult(
        timestampNanos = now * 1_000_000L,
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
    fun chairAndDispenserProduceAnObservationRatherThanATravelCue() {
        val result = frame(chair, dispenser)
        repeat(2) {
            assertEquals(ForwardPassageObservation.UNCONFIRMED, engine.onResult(result).guidance.forwardPassage)
        }
        val snapshot = engine.onResult(result)
        assertEquals(ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES, snapshot.guidance.forwardPassage)
        assertNull(snapshot.guidance.routeCue)
        assertFalse(snapshot.guidance.announceForwardPassage) // Included in the chair alert.
        assertTrue(snapshot.alerts.single().phrase.contains("镜头两侧都检出物体"))
        assertTrue(snapshot.alerts.single().phrase.contains("前方能否通行未确认"))
    }

    @Test
    fun unrecognizedRightHandObjectAndEmptyPictureDoNotProduceClearance() {
        val depth = DepthEstimate(DepthSource.TOF, centerDistanceMeters = 4f, minDistanceMeters = 2.5f, confidence = .98f)
        for (result in listOf(frame(), frame(chair), frame(chair, dispenser.copy(confidence = .2f)), frame().copy(depth = depth))) {
            val guidance = confirm(result).guidance
            assertEquals(ForwardPassageObservation.UNCONFIRMED, guidance.forwardPassage)
            assertFalse(guidance.announceForwardPassage)
            assertNull(guidance.routeCue)
        }
    }

    @Test
    fun smallUnvoicedBoxAndIntrudingBoxEdgeBothInvalidateTheFlankObservationImmediately() {
        confirm(frame(chair, dispenser))
        val occupied = engine.onResult(frame(chair, dispenser, centerObject)).guidance
        assertEquals(ForwardPassageObservation.CENTER_OBJECT, occupied.forwardPassage)
        assertFalse(occupied.announceForwardPassage)

        val intrudingChair = chair.copy(box = chair.box.copy(right = .39f))
        assertEquals(ForwardPassageObservation.CENTER_OBJECT, engine.onResult(frame(intrudingChair, dispenser)).guidance.forwardPassage)
        repeat(2) {
            assertEquals(ForwardPassageObservation.UNCONFIRMED, engine.onResult(frame(chair, dispenser)).guidance.forwardPassage)
        }
        assertEquals(ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES, engine.onResult(frame(chair, dispenser)).guidance.forwardPassage)

        val uncertainCenter = engine.onResult(frame(chair, dispenser, centerObject.copy(confidence = .2f))).guidance
        assertEquals(ForwardPassageObservation.UNCONFIRMED, uncertainCenter.forwardPassage)
    }

    @Test
    fun losingAFlankOrCameraDataImmediatelyWithdrawsTheObservation() {
        val valid = frame(chair, dispenser)
        for (bad in listOf(frame(chair), valid.copy(quality = FrameQuality.OCCLUDED), valid.copy(detectionError = "timeout"))) {
            assertEquals(ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES, confirm(valid).guidance.forwardPassage)
            val withdrawn = engine.onResult(bad).guidance
            assertEquals(ForwardPassageObservation.UNCONFIRMED, withdrawn.forwardPassage)
            assertFalse(withdrawn.announceForwardPassage)
            assertNull(withdrawn.routeCue)
            assertEquals(ForwardPassageObservation.UNCONFIRMED, engine.onResult(valid).guidance.forwardPassage)
        }
    }

    @Test
    fun twoAnnotationOnlyObjectsCanPromptOnceWithoutCreatingAnObstacleWarning() {
        val frame = frame(chair.copy(voiceAlert = false), dispenser)
        val first = confirm(frame)
        assertTrue(first.alerts.isEmpty())
        assertTrue(first.guidance.announceForwardPassage)
        assertFalse(engine.onResult(frame).guidance.announceForwardPassage)
        engine.onResult(frame.copy(detections = emptyList()))
        assertFalse(confirm(frame).guidance.announceForwardPassage)
        now += 4_000L
        assertTrue(engine.onResult(frame).guidance.announceForwardPassage)
    }

    @Test
    fun everyObservationExplicitlyStatesPassageIsUnconfirmed() {
        for (state in ForwardPassageObservation.entries) {
            assertTrue(state.message.contains("前方能否通行未确认"))
            assertTrue(state.message.contains("盲杖"))
            assertFalse(listOf("可以直行", "请直行", "可以往前", "继续前进", "安全通行").any { it in state.message })
        }
    }
}
