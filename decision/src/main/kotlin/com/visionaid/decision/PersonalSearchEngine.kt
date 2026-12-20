package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.EmbeddingVectors

enum class AssistMode { OBSTACLE_ASSIST, PERSONAL_ITEM_SEARCH }

data class AssistModeSession(val mode: AssistMode, val generation: Long)

/** Switch on the UI thread, check tokens from asynchronous workers. */
class AssistModeGate {
    @Volatile var current = AssistModeSession(AssistMode.OBSTACLE_ASSIST, 0L)
        private set

    fun enter(mode: AssistMode): AssistModeSession {
        return AssistModeSession(mode, current.generation + 1L).also { current = it }
    }

    fun isCurrent(session: AssistModeSession): Boolean = session == current
}

class PersonalItemMatcher(private val templates: List<FloatArray>) {
    init { require(templates.size >= 2 && templates.first().isNotEmpty() && templates.all { it.size == templates.first().size }) }

    fun score(normalized: FloatArray): Float {
        var first = -1f
        var second = -1f
        for (template in templates) {
            val score = EmbeddingVectors.cosine(template, normalized)
            if (score >= first) {
                second = first
                first = score
            } else if (score > second) {
                second = score
            }
        }
        return (first + second) * .5f
    }
}

data class PersonalMatch(val crop: BoundingBox, val score: Float, val detectedObject: BoundingBox? = null) {
    val region: BoundingBox get() = detectedObject ?: crop
}
data class PersonalLock(val match: PersonalMatch, val fresh: Boolean)

class PersonalSearchEngine(
    private val threshold: Float,
    private val lockFrames: Int,
    private val keepFrames: Int,
    private val minIou: Float,
) {
    private var pending: PersonalMatch? = null
    private var hits = 0
    private var misses = 0
    private var locked: PersonalMatch? = null

    fun update(best: PersonalMatch?): PersonalLock? {
        val hit = best?.takeIf { it.score.isFinite() && it.score >= threshold }
        if (hit == null) {
            pending = null
            hits = 0
            if (locked != null && ++misses > keepFrames) locked = null
            return locked?.let { PersonalLock(it, fresh = false) }
        }
        misses = 0
        val old = locked
        if (old != null && old.crop.iou(hit.crop) >= minIou) {
            locked = hit
            return PersonalLock(hit, fresh = true)
        }
        locked = null
        hits = if (pending?.crop?.iou(hit.crop)?.let { it >= minIou } == true) hits + 1 else 1
        pending = hit
        if (hits < lockFrames) return null
        locked = hit
        return PersonalLock(hit, fresh = true)
    }

    fun reset() {
        pending = null
        locked = null
        hits = 0
        misses = 0
    }
}

class PersonalFrameBudget(
    private val normal: Int,
    private val reduced: Int,
    window: Int,
    private val slowMs: Float,
    private val recoveryMs: Float,
) {
    private val samples = FloatArray(window)
    private var cursor = 0
    private var count = 0
    private var sum = 0f
    var limit: Int = normal
        private set

    fun record(totalMs: Float) {
        if (!totalMs.isFinite() || totalMs < 0f) return
        sum += totalMs - samples[cursor]
        samples[cursor] = totalMs
        cursor = (cursor + 1) % samples.size
        if (count < samples.size) count++
        if (count < samples.size) return
        val average = sum / samples.size
        if (average > slowMs) limit = reduced
        else if (average < recoveryMs) limit = normal
    }
}

enum class PersonalPoseHint { MOVE_SLOWER, LEVEL_PHONE }

class PersonalPoseEvaluator(private val maxRate: Float, private val maxPitchDegrees: Float) {
    fun hint(rotationRate: Float?, pitchDegrees: Float?): PersonalPoseHint? = when {
        rotationRate != null && rotationRate.isFinite() && rotationRate > maxRate -> PersonalPoseHint.MOVE_SLOWER
        pitchDegrees != null && pitchDegrees.isFinite() && kotlin.math.abs(pitchDegrees) > maxPitchDegrees -> PersonalPoseHint.LEVEL_PHONE
        else -> null
    }
}
