package com.visionaid.decision

import com.visionaid.perception.ObstacleClass

/**
 * 危险等级策略：把“距离区间 + 方位 + 类别风险”映射为可解释的危险等级与排序分。
 *
 * 规则（自上而下匹配）：
 * 1. 极近（<1m）→ CRITICAL（无论方位，已在伸手可及范围）
 * 2. 较近（1–2m）且（正前方 或 高风险类别：行人/车辆/台阶）→ HIGH
 * 3. 较近（其他情况）→ MEDIUM
 * 4. 提示距离（2–4m）且正前方且高风险类别 → MEDIUM
 * 5. 其余 → LOW
 *
 * 排序分 = 0.55 × 距离紧迫度 + 0.30 × 类别风险 + 0.15 × 方位系数（0..1）。
 */
object DangerPolicy {
    private val highRiskClasses = setOf(ObstacleClass.PERSON, ObstacleClass.VEHICLE, ObstacleClass.STAIRS)

    fun isHighRisk(label: ObstacleClass): Boolean = label in highRiskClasses

    private fun proximity(band: DistanceBand): Float = when (band) {
        DistanceBand.IMMINENT -> 1.00f
        DistanceBand.NEAR -> 0.65f
        DistanceBand.FAR -> 0.33f
        DistanceBand.OUT_OF_RANGE -> 0.10f
    }

    private fun directionFactor(direction: HorizontalDirection): Float = when (direction) {
        HorizontalDirection.CENTER -> 1.0f
        HorizontalDirection.LEFT, HorizontalDirection.RIGHT -> 0.8f
    }

    fun score(label: ObstacleClass, band: DistanceBand, direction: HorizontalDirection): Float =
        0.55f * proximity(band) + 0.30f * label.baseRisk + 0.15f * directionFactor(direction)

    fun level(label: ObstacleClass, band: DistanceBand, direction: HorizontalDirection): DangerLevel = when {
        band == DistanceBand.IMMINENT -> DangerLevel.CRITICAL
        band == DistanceBand.NEAR && (direction == HorizontalDirection.CENTER || isHighRisk(label)) -> DangerLevel.HIGH
        band == DistanceBand.NEAR -> DangerLevel.MEDIUM
        band == DistanceBand.FAR && direction == HorizontalDirection.CENTER && isHighRisk(label) -> DangerLevel.MEDIUM
        else -> DangerLevel.LOW
    }
}