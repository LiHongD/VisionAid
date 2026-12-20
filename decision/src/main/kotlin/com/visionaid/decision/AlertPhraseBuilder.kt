package com.visionaid.decision

import com.visionaid.perception.FrameQuality
import com.visionaid.perception.ObstacleClass
import java.util.Locale

/**
 * 播报短语生成器：把结构化警报转成简短、可直接朗读的中文句子。
 * 纯函数、无状态，便于单元测试与多语言扩展（后续可替换为 i18n 资源）。
 */
object AlertPhraseBuilder {

    const val UNKNOWN_PASSAGE = "无法判断哪侧可绕行"
    const val DETECTION_UNAVAILABLE = "物体识别不可用，请先停下，$UNKNOWN_PASSAGE。"

    /** 类别分数只用来决定是否报告模型猜测；低分不会取消避障提醒。 */
    fun reportableName(name: String?, confidence: Float): String? =
        name?.trim()?.takeIf { it.isNotEmpty() && it != "未知目标" && confidence in .70f..1f }

    fun formatDistance(meters: Float): String = String.format(Locale.US, "%.1f", meters)

    fun build(
        alert: ObstacleAlert,
        sectors: Set<HorizontalDirection>,
        nearbyObstruction: Boolean,
        forwardPassage: ForwardPassageObservation = ForwardPassageObservation.UNCONFIRMED,
        sideCoverage: CameraSideCoverage? = null,
    ): String {
        if (alert.stale) return "刚才的障碍位置暂无法确认，$UNKNOWN_PASSAGE。"
        val dir = alert.direction.phrase
        // 601 类场景优先念具体中文标签名（如“长椅”“轮椅”“楼梯”），未命中回退障碍类通用名（如“障碍物”）
        val name = reportableName(alert.displayName, alert.confidence)
        val description = if (name == null) "镜头${dir}有障碍物，名称未确认" else "镜头${dir}疑似有$name"
        val distance = when {
            alert.distanceFromDepth -> "，约${formatDistance(alert.distanceMeters)}米"
            alert.direction == HorizontalDirection.CENTER -> 
                monocularDistanceBand(alert)?.let { "，单目粗估$it" } ?: "，距离无法可靠估计"
            else -> ""
        }
        val stairsHint = if (alert.label == ObstacleClass.STAIRS || alert.rawLabel?.contains("stair", ignoreCase = true) == true) {
            "，注意脚下"
        } else {
            ""
        }
        val bothSides = HorizontalDirection.LEFT in sectors && HorizontalDirection.RIGHT in sectors
        val prefix = when {
            alert.dangerLevel == DangerLevel.CRITICAL -> "危险，请立即停下。"
            nearbyObstruction -> "请先停下。"
            alert.dangerLevel == DangerLevel.HIGH -> "注意。"
            else -> ""
        }
        val otherSectors = when {
            bothSides -> "镜头左、右前方都有障碍迹象。"
            sectors.size > 1 -> "镜头${HorizontalDirection.entries.filter { it in sectors }.joinToString("和") { it.phrase }}都有障碍迹象。"
            else -> ""
        }
        val sideObservation = if (alert.dangerLevel.rank < DangerLevel.HIGH.rank) sideCoverage?.message.orEmpty() else ""
        val coverage = if (sideObservation.isEmpty()) "" else "$sideObservation。"
        val passage = when (forwardPassage) {
            ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES ->
                "$otherSectors${if (bothSides) "" else "镜头两侧都检出物体。"}${coverage}前方能否通行未确认，请用盲杖确认。"
            else -> "$otherSectors$coverage$UNKNOWN_PASSAGE。"
        }
        return "${prefix}$description，${alert.distanceBand.speechWord}$distance$stairsHint。$passage"
    }

    private fun monocularDistanceBand(alert: ObstacleAlert): String? {
        val box = alert.box
        if (alert.confidence < .80f || (alert.label != ObstacleClass.PERSON && alert.label != ObstacleClass.CHAIR) ||
            box.left < .03f || box.right > .97f || box.top < .03f || box.bottom > .97f || box.height < .18f ||
            (alert.label == ObstacleClass.PERSON && box.height < 1.4f * box.width)
        ) return null
        return when (alert.distanceBand) {
            DistanceBand.IMMINENT -> "不到一米"
            DistanceBand.NEAR -> "一到两米"
            DistanceBand.FAR -> "两到四米"
            DistanceBand.OUT_OF_RANGE -> null
        }
    }

    fun degradedMessage(quality: FrameQuality): String = when (quality) {
        FrameQuality.OCCLUDED -> "摄像头可能被遮挡。请先停下，$UNKNOWN_PASSAGE。"
        FrameQuality.TOO_DARK -> "光线过暗。请先停下，$UNKNOWN_PASSAGE。"
        FrameQuality.TOO_BRIGHT -> "画面过曝。请先停下，$UNKNOWN_PASSAGE。"
        FrameQuality.BLURRY -> "画面模糊。请先停下，$UNKNOWN_PASSAGE。"
        FrameQuality.GOOD -> ""
    }

    fun degraded(quality: FrameQuality): FrameDegradation =
        FrameDegradation(quality = quality, message = degradedMessage(quality))
}
