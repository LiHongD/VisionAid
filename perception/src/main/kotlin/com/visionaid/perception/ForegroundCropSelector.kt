package com.visionaid.perception

import kotlin.math.min

data class PersonalProposal(val box: BoundingBox, val confidence: Float, val rawLabel: String)
data class PersonalCrop(val bounds: BoundingBox, val detectedObject: BoundingBox? = null)

/** Crops use upright analysis-frame coordinates. Squares are square in pixels. */
class ForegroundCropSelector(
    private val enrollmentMaxArea: Float,
    private val searchMaxArea: Float,
    private val margin: Float,
    private val enrollmentFraction: Float,
    private val explorationFraction: Float,
    private val sideWindowOffset: Float,
) {
    fun enrollment(proposals: List<PersonalProposal>, width: Int, height: Int): BoundingBox {
        val nearest = proposals.asSequence().filter { valid(it, enrollmentMaxArea) }
            .minByOrNull { squared(it.box.centerX - .5f) + squared(it.box.centerY - .5f) }
        return nearest?.box?.let(::expand) ?: square(.5f, width, height, enrollmentFraction)
    }

    fun search(proposals: List<PersonalProposal>, width: Int, height: Int, detectorLimit: Int, budget: Int): List<PersonalCrop> {
        val detector = proposals.asSequence().filter { valid(it, searchMaxArea) }
            .sortedByDescending { it.confidence * min(1f, it.box.area / .02f + .65f) }
            .take(detectorLimit).map { PersonalCrop(expand(it.box), it.box) }.toList()
        val center = PersonalCrop(square(.5f, width, height, explorationFraction))
        if (budget <= 0) return emptyList()
        if (detector.size >= 2) return detector.take(budget - 1) + center
        val left = PersonalCrop(square(.5f - sideWindowOffset, width, height, explorationFraction))
        val right = PersonalCrop(square(.5f + sideWindowOffset, width, height, explorationFraction))
        val sides = if (detector.firstOrNull()?.bounds?.centerX?.let { it < .5f } == true) listOf(right, left) else listOf(left, right)
        return (listOf(center) + detector + sides).take(budget)
    }

    private fun valid(proposal: PersonalProposal, maxArea: Float): Boolean {
        val tag = proposal.rawLabel.lowercase()
        return proposal.box.area.isFinite() && proposal.box.area > 0f && proposal.box.area < maxArea &&
            tag !in PeopleLabels && !tag.startsWith("human ")
    }

    private fun expand(box: BoundingBox): BoundingBox = BoundingBox(
        box.left - box.width * margin, box.top - box.height * margin,
        box.right + box.width * margin, box.bottom + box.height * margin,
    ).clamped()

    private fun square(centerX: Float, width: Int, height: Int, fraction: Float): BoundingBox {
        val side = min(width, height) * fraction
        val dx = side / width / 2f
        val dy = side / height / 2f
        val x = centerX.coerceIn(dx, 1f - dx)
        return BoundingBox(x - dx, .5f - dy, x + dx, .5f + dy)
    }

    private fun squared(value: Float) = value * value

    private companion object {
        val PeopleLabels = setOf("person", "man", "woman", "boy", "girl")
    }
}
