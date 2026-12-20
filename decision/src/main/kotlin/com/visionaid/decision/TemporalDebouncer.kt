package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.ObstacleClass

/** 单帧映射后的候选障碍（尚未经过防抖确认） */
data class CandidateObstacle(
    val detection: Detection,
    val angleDegrees: Float,
    val distanceMeters: Float,
    val distanceFromDepth: Boolean,
)

/** 已跨帧跟踪的障碍物（confirmed=true 表示已达连续帧确认门槛） */
data class TrackedObstacle(
    val trackId: Int,
    val label: ObstacleClass,
    val box: BoundingBox,
    val confidence: Float,
    val angleDegrees: Float,
    val direction: HorizontalDirection,
    val clockHour: Int,
    val distanceMeters: Float,
    val distanceBand: DistanceBand,
    val distanceFromDepth: Boolean,
    val hitFrames: Int,
    val confirmed: Boolean,
    val rawLabel: String?,
    /** 具体展示/播报名（中文标签名，未命中回退通用名）；null 时由上层回退 label.displayName */
    val displayName: String? = null,
    /** 本帧是否丢失（仍在滞回保持窗口内，沿用上一帧的框与距离） */
    val stale: Boolean = false,
)

data class DebounceResult(
    /** 本帧存在且已确认的障碍（已按危险分降序无关，由引擎排序） */
    val confirmed: List<TrackedObstacle>,
    /** 本帧存在但尚未达到确认帧数的候选（演示视图展示为“待确认”） */
    val pending: List<TrackedObstacle>,
    /** 本帧因未达确认帧数被抑制的候选数量 */
    val suppressedByDebounce: Int,
)

/**
 * 连续帧防抖（误报处理核心）：
 * - 以 (类别相同 + 框 IoU ≥ 阈值) 做跨帧关联；方位变化不打断跟踪（目标横穿时平滑切换方位）。
 * - 连续 [confirmFrames] 帧命中才确认；确认后需连续 [releaseFrames] 帧丢失才释放（滞回）。
 * - 单帧闪烁（光影噪点）永远不会被确认，从而从源头抑制误报。
 */
class TemporalDebouncer(
    private val confirmFrames: Int = 3,
    private val releaseFrames: Int = 3,
    private val iouMatchThreshold: Float = 0.25f,
    private val directionMapper: DirectionMapper = DirectionMapper(),
    private val distanceMapper: DistanceMapper = DistanceMapper(),
) {
    private class Track(
        val id: Int,
        val label: ObstacleClass,
        var box: BoundingBox,
        var direction: HorizontalDirection?,
        var hits: Int,
        var misses: Int,
        var confirmed: Boolean,
        var detection: Detection,
        var angleDegrees: Float,
        var distanceMeters: Float,
        var distanceFromDepth: Boolean,
        var matchedThisFrame: Boolean,
    )

    private val tracks = mutableListOf<Track>()
    private var nextTrackId = 1
    private var frameIndex = 0L

    val activeTrackCount: Int get() = tracks.size

    /** 原始标签兼容判定：双方都非空时忽略大小写比较；任一方为空时退化为仅按障碍类关联（兼容无 rawLabel 的感知源/测试） */
    private fun rawLabelCompatible(a: String?, b: String?): Boolean {
        val x = a?.trim()
        val y = b?.trim()
        if (x.isNullOrEmpty() || y.isNullOrEmpty()) return true
        return x.equals(y, ignoreCase = true)
    }

    fun reset() {
        tracks.clear()
        frameIndex = 0L
    }

    fun update(candidates: List<CandidateObstacle>): DebounceResult {
        frameIndex++
        tracks.forEach { it.matchedThisFrame = false }
        val matchedTrackIds = HashSet<Int>()

        // 按置信度从高到低匹配，优先把高置信框关联到已有轨迹
        for (c in candidates.sortedByDescending { it.detection.confidence }) {
            var best: Track? = null
            var bestIou = iouMatchThreshold
            for (t in tracks) {
                if (t.id in matchedTrackIds) continue
                if (t.label != c.detection.label) continue
                // 同一障碍类下区分具体物体（如 CHAIR 下的 Chair / Bench / Wheelchair），避免不同物体串轨迹
                if (!rawLabelCompatible(t.detection.rawLabel, c.detection.rawLabel)) continue
                val iou = t.box.iou(c.detection.box)
                if (iou >= bestIou && (t.id !in matchedTrackIds)) {
                    best = t
                    bestIou = iou
                }
            }
            if (best != null) {
                matchedTrackIds.add(best.id)
                best.box = c.detection.box
                // 方位带滞回，避免边界抖动
                best.direction = directionMapper.direction(c.angleDegrees, best.direction)
                best.hits++
                best.misses = 0
                best.detection = c.detection
                best.angleDegrees = c.angleDegrees
                best.distanceMeters = c.distanceMeters
                best.distanceFromDepth = c.distanceFromDepth
                best.matchedThisFrame = true
                if (!best.confirmed && best.hits >= confirmFrames) best.confirmed = true
            } else {
                val track = Track(
                    id = nextTrackId++,
                    label = c.detection.label,
                    box = c.detection.box,
                    direction = directionMapper.direction(c.angleDegrees, null),
                    hits = 1,
                    misses = 0,
                    confirmed = confirmFrames <= 1,
                    detection = c.detection,
                    angleDegrees = c.angleDegrees,
                    distanceMeters = c.distanceMeters,
                    distanceFromDepth = c.distanceFromDepth,
                    matchedThisFrame = true,
                )
                tracks.add(track)
                matchedTrackIds.add(track.id)
            }
        }

        // 未匹配轨迹累加丢失帧数，超过滞回窗口后释放
        val iterator = tracks.iterator()
        while (iterator.hasNext()) {
            val t = iterator.next()
            if (!t.matchedThisFrame) {
                if (!t.confirmed) t.hits = 0
                t.misses++
                if (t.misses > releaseFrames) iterator.remove()
            }
        }

        val confirmed = ArrayList<TrackedObstacle>()
        val pending = ArrayList<TrackedObstacle>()
        for (t in tracks) {
            val dir = t.direction ?: HorizontalDirection.CENTER
            val band = distanceMapper.bandOf(t.distanceMeters)
            val item = TrackedObstacle(
                trackId = t.id,
                label = t.label,
                box = t.box,
                confidence = t.detection.confidence,
                angleDegrees = t.angleDegrees,
                direction = dir,
                clockHour = directionMapper.clockHour(t.angleDegrees),
                distanceMeters = t.distanceMeters,
                distanceBand = band,
                distanceFromDepth = t.distanceFromDepth,
                hitFrames = t.hits,
                confirmed = t.confirmed,
                rawLabel = t.detection.rawLabel,
                displayName = t.detection.displayName,
                stale = !t.matchedThisFrame,
            )
            when {
                // 已确认目标在短暂丢失（≤ releaseFrames 帧）内继续输出（stale=true），
                // 避免警报在帧间闪烁，也让路线提示不会趁“丢帧瞬间”抢播
                t.confirmed && (t.matchedThisFrame || t.misses <= releaseFrames) -> confirmed.add(item)
                t.matchedThisFrame -> pending.add(item)
            }
        }
        return DebounceResult(
            confirmed = confirmed,
            pending = pending,
            suppressedByDebounce = pending.size,
        )
    }
}
