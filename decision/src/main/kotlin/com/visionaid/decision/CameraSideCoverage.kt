package com.visionaid.decision

import com.visionaid.perception.BoundingBox

enum class CameraSideCoverage(val message: String) {
    LEFT_HEAVIER("左半画面检出的物体覆盖较多"),
    RIGHT_HEAVIER("右半画面检出的物体覆盖较多"),
}

/** 比较归一化画面里的检测框并集。空白像素不提供通行证据。 */
internal fun compareCameraSides(boxes: List<BoundingBox>): CameraSideCoverage? {
    val valid = boxes.filter { it.area.isFinite() && it.area > 0f }.map { it.clamped() }
    val left = coveredArea(valid, 0f, .5f)
    val right = coveredArea(valid, .5f, 1f)
    if (kotlin.math.abs(left - right) < .07f || maxOf(left, right) < 1.35f * minOf(left, right)) return null
    return if (left > right) CameraSideCoverage.LEFT_HEAVIER else CameraSideCoverage.RIGHT_HEAVIER
}

private fun coveredArea(boxes: List<BoundingBox>, start: Float, end: Float): Float {
    val edges = boxes.flatMap { listOf(it.left.coerceIn(start, end), it.right.coerceIn(start, end)) }.distinct().sorted()
    var area = 0f
    for ((left, right) in edges.zipWithNext()) {
        val intersecting = boxes.filter { it.left < right && it.right > left }.sortedBy { it.top }
        var bottom = 0f
        var height = 0f
        for (box in intersecting) {
            height += (box.bottom - maxOf(bottom, box.top)).coerceAtLeast(0f)
            bottom = maxOf(bottom, box.bottom)
        }
        area += height * (right - left)
    }
    return area
}
