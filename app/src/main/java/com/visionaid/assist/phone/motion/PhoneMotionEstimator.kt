package com.visionaid.assist.phone.motion

enum class PhoneMotion(val label: String) {
    UNAVAILABLE("运动状态无法判断"),
    NO_RECENT_STEPS("行走状态未确认"),
    PHONE_MOVING("手机在移动，行走状态未确认"),
    PHONE_ROTATING("手机正在转动"),
    STEP_PATTERN("检测到连续步伐迹象"),
    STEPS_WHILE_ROTATING("检测到连续步伐迹象，手机正在转动"),
    STEPS_WITHOUT_ROTATION_DATA("检测到连续步伐迹象，手机转动状态未确认"),
}

/** 只描述手机运动和步伐信号，既不估算人的位移，也不输出行进方位。 */
internal class PhoneMotionEstimator {
    private var lastGyro: Long? = null
    private var lastRotation: Long? = null
    private var lastTranslation: Long? = null
    private var lastStep: Long? = null
    private var lastStepReceived: Long? = null
    private var stepRun = 0

    fun onRotation(timeMs: Long, radiansPerSecond: Float) {
        if (!radiansPerSecond.isFinite() || timeMs < (lastGyro ?: 0L)) return
        lastGyro = timeMs
        if (radiansPerSecond >= TURN_RATE_RAD_PER_SECOND) {
            lastRotation = timeMs
        }
    }

    fun onLinearMotion(timeMs: Long, metersPerSecondSquared: Float) {
        if (metersPerSecondSquared.isFinite() && metersPerSecondSquared >= LINEAR_MOTION_THRESHOLD) {
            lastTranslation = maxOf(timeMs, lastTranslation ?: 0L)
        }
    }

    fun onStep(timeMs: Long, receivedAtMs: Long = timeMs) {
        if (receivedAtMs - timeMs !in 0L..MAX_STEP_DELIVERY_DELAY_MS) return
        val previous = lastStep
        if (previous != null && timeMs - previous < MIN_STEP_INTERVAL_MS) return
        stepRun = if (previous != null && timeMs - previous <= MAX_STEP_INTERVAL_MS) {
            (stepRun + 1).coerceAtMost(STEPS_TO_CONFIRM)
        } else 1
        lastStep = timeMs
        lastStepReceived = receivedAtMs
    }

    fun status(timeMs: Long, stepSensorActive: Boolean): PhoneMotion {
        val steps = stepSensorActive && stepRun >= STEPS_TO_CONFIRM &&
            recent(lastStep, timeMs, STEP_EXPIRY_MS) && recent(lastStepReceived, timeMs, RECEIPT_EXPIRY_MS)
        return when {
            !recent(lastGyro, timeMs, GYRO_EXPIRY_MS) ->
                if (steps) PhoneMotion.STEPS_WITHOUT_ROTATION_DATA else PhoneMotion.UNAVAILABLE
            recent(lastRotation, timeMs, ROTATION_HOLD_MS) ->
                if (steps) PhoneMotion.STEPS_WHILE_ROTATING else PhoneMotion.PHONE_ROTATING
            steps -> PhoneMotion.STEP_PATTERN
            recent(lastTranslation, timeMs, MOTION_HOLD_MS) -> PhoneMotion.PHONE_MOVING
            !stepSensorActive -> PhoneMotion.UNAVAILABLE
            else -> PhoneMotion.NO_RECENT_STEPS
        }
    }

    private fun recent(atMs: Long?, nowMs: Long, limitMs: Long): Boolean = atMs != null && nowMs - atMs in 0L..limitMs

    private companion object {
        const val TURN_RATE_RAD_PER_SECOND = .65f
        const val LINEAR_MOTION_THRESHOLD = 1.4f
        const val ROTATION_HOLD_MS = 650L
        const val GYRO_EXPIRY_MS = 850L
        const val MOTION_HOLD_MS = 700L
        const val STEPS_TO_CONFIRM = 3
        const val MIN_STEP_INTERVAL_MS = 250L
        const val MAX_STEP_INTERVAL_MS = 1500L
        const val MAX_STEP_DELIVERY_DELAY_MS = 2200L
        const val STEP_EXPIRY_MS = 2600L
        const val RECEIPT_EXPIRY_MS = 1700L
    }
}
