package com.visionaid.feedback

import kotlin.math.sqrt

data class SonarSettings(
    val scanIntervalMs: Long,
    val scanHz: Float,
    val minHz: Float,
    val maxHz: Float,
    val slowIntervalMs: Long,
    val fastIntervalMs: Long,
    val fullVibrationArea: Float,
)

data class SonarTarget(val dx: Float, val dy: Float, val area: Float)
data class SonarPulse(val frequencyHz: Float, val intervalMs: Long, val volume: Float, val vibration: Float)

/** Clock-driven, independent of platform audio or the obstacle haptic policy. */
class SonarFeedbackController(private val settings: SonarSettings) {
    private var lastPulse: Long? = null
    private var previouslyLocked = false

    fun map(target: SonarTarget?): SonarPulse {
        if (target == null) return SonarPulse(settings.scanHz, settings.scanIntervalMs, .10f, 0f)
        val offset = sqrt(target.dx * target.dx + target.dy * target.dy)
        val centered = 1f - (offset / .7071f).coerceIn(0f, 1f)
        val near = (target.area / settings.fullVibrationArea).coerceIn(0f, 1f)
        return SonarPulse(
            frequencyHz = settings.minHz + (settings.maxHz - settings.minHz) * centered,
            intervalMs = (settings.slowIntervalMs - (settings.slowIntervalMs - settings.fastIntervalMs) * centered).toLong(),
            volume = .22f,
            vibration = .16f + .64f * near,
        )
    }

    fun tick(nowMs: Long, target: SonarTarget?): SonarPulse? {
        val locked = target != null
        val pulse = map(target)
        val last = lastPulse
        if (locked == previouslyLocked && last != null && nowMs - last < pulse.intervalMs) return null
        previouslyLocked = locked
        lastPulse = nowMs
        return pulse
    }

    fun reset() {
        lastPulse = null
        previouslyLocked = false
    }
}
