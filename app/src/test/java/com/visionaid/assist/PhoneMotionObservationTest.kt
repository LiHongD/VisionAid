package com.visionaid.assist

import com.visionaid.assist.phone.motion.CameraAheadObjectMonitor
import com.visionaid.assist.phone.motion.PhoneMotion
import com.visionaid.assist.phone.motion.PhoneMotionEstimator
import com.visionaid.assist.phone.motion.UNNAMED_CAMERA_AHEAD_WARNING
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.ObstacleClass
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.SensorSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMotionObservationTest {
    @Test
    fun rotatingInPlaceAndShiftingPhoneDoNotImplyWalking() {
        val motion = PhoneMotionEstimator()
        motion.onRotation(1000, 1.1f)
        motion.onStep(1050)
        motion.onRotation(1500, .85f)
        motion.onStep(1510)
        assertEquals(PhoneMotion.PHONE_ROTATING, motion.status(1520, stepSensorActive = true))
        motion.onRotation(2300, .02f)
        motion.onLinearMotion(2310, 1.8f)
        assertEquals(PhoneMotion.PHONE_MOVING, motion.status(2330, stepSensorActive = true))
        motion.onRotation(3100, .02f)
        assertEquals(PhoneMotion.NO_RECENT_STEPS, motion.status(3100, stepSensorActive = true))
    }

    @Test
    fun timedStepsGiveEvidenceWhileTurningAndExpireAfterStopping() {
        val motion = PhoneMotionEstimator()
        for (step in listOf(1000L, 1550L, 2120L)) {
            motion.onRotation(step, .15f)
            motion.onStep(step)
        }
        assertEquals(PhoneMotion.STEP_PATTERN, motion.status(2190, stepSensorActive = true))
        assertEquals(PhoneMotion.UNAVAILABLE, motion.status(2190, stepSensorActive = false))
        assertEquals(PhoneMotion.STEPS_WITHOUT_ROTATION_DATA, motion.status(3000, stepSensorActive = true))
        motion.onRotation(3200, 1.2f)
        motion.onStep(2150) // Android can deliver a step after its timestamp.
        assertEquals(PhoneMotion.STEPS_WHILE_ROTATING, motion.status(3230, stepSensorActive = true))
        motion.onRotation(3910, .04f)
        assertEquals(PhoneMotion.NO_RECENT_STEPS, motion.status(3910, stepSensorActive = true))
    }

    @Test
    fun hardwareLikeBatchedStepsCanBeObservedEvenWhenHandsetTurns() {
        val motion = PhoneMotionEstimator()
        motion.onRotation(2092, .85f)
        motion.onStep(1000, 2092)
        motion.onStep(1710, 2092)
        motion.onRotation(3090, .85f)
        motion.onStep(2038, 3090)
        motion.onStep(2475, 3091)
        assertEquals(PhoneMotion.STEPS_WHILE_ROTATING, motion.status(3100, stepSensorActive = true))
        motion.onRotation(3840, .08f)
        assertEquals(PhoneMotion.STEP_PATTERN, motion.status(3850, stepSensorActive = true))
        motion.onRotation(5100, .03f)
        assertEquals(PhoneMotion.NO_RECENT_STEPS, motion.status(5100, stepSensorActive = true))
    }

    @Test
    fun irregularOrExpiredStepsAreInsufficient() {
        val motion = PhoneMotionEstimator()
        listOf(1000L, 1010L, 2800L, 2820L).forEach(motion::onStep)
        motion.onRotation(2850, .1f)
        assertEquals(PhoneMotion.NO_RECENT_STEPS, motion.status(2850, stepSensorActive = true))
        motion.onStep(3300)
        motion.onStep(3900)
        motion.onRotation(3900, .15f)
        assertEquals(PhoneMotion.STEP_PATTERN, motion.status(3900, stepSensorActive = true))
        motion.onRotation(5700, .06f)
        assertEquals(PhoneMotion.NO_RECENT_STEPS, motion.status(5700, stepSensorActive = true))
    }

    private fun frame(confidence: Float = .85f, voiceAlert: Boolean = false) = PerceptionResult(
        timestampNanos = 0L,
        source = SensorSource.MONOCULAR_RGB,
        frameWidth = 480,
        frameHeight = 640,
        detections = listOf(Detection(ObstacleClass.OTHER, confidence, BoundingBox(.39f, .35f, .68f, .75f), rawLabel = "unknown-model-label", voiceAlert = voiceAlert)),
    )

    @Test
    fun centralAnnotationMayPromptAVibrationAfterConsecutiveFramesButKeepsTheNameUnknown() {
        val monitor = CameraAheadObjectMonitor()
        assertFalse(monitor.update(frame(), PhoneMotion.STEP_PATTERN, obstacleAlertActive = false, 1000))
        assertFalse(monitor.update(frame(), PhoneMotion.STEP_PATTERN, obstacleAlertActive = false, 1100))
        assertTrue(monitor.update(frame(), PhoneMotion.STEP_PATTERN, obstacleAlertActive = false, 1200))
        assertTrue(monitor.objectConfirmed)
        assertFalse(monitor.update(frame(), PhoneMotion.STEP_PATTERN, obstacleAlertActive = false, 1300))
        assertTrue(UNNAMED_CAMERA_AHEAD_WARNING.contains("名称未确认"))
        assertTrue(UNNAMED_CAMERA_AHEAD_WARNING.contains("实际行进方向无法判断"))
    }

    @Test
    fun motionOrRecognitionUncertaintyWithdrawsSupplementWithoutConsumingKnownWarnings() {
        val monitor = CameraAheadObjectMonitor()
        val good = frame()
        repeat(3) { monitor.update(good, PhoneMotion.STEP_PATTERN, false, 1000L + it * 100L) }
        assertTrue(monitor.objectConfirmed)
        val cases = listOf(
            Triple(good, PhoneMotion.PHONE_ROTATING, false),
            Triple(good, PhoneMotion.STEPS_WHILE_ROTATING, false),
            Triple(good, PhoneMotion.STEPS_WITHOUT_ROTATION_DATA, false),
            Triple(good.copy(quality = FrameQuality.OCCLUDED), PhoneMotion.STEP_PATTERN, false),
            Triple(good.copy(detectionError = "inference failed"), PhoneMotion.STEP_PATTERN, false),
            Triple(frame(confidence = .38f), PhoneMotion.STEP_PATTERN, false),
            Triple(frame(voiceAlert = true), PhoneMotion.STEP_PATTERN, true),
        )
        for ((reading, motion, activeObstacle) in cases) {
            assertFalse(monitor.update(reading, motion, activeObstacle, 6000))
            assertFalse(monitor.objectConfirmed)
        }
    }
}
