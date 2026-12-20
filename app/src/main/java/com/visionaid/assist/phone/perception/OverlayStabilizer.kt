package com.visionaid.assist.phone.perception

import com.visionaid.perception.Detection

/**
 * 【手机端专属实现】画面叠加层的轻量多帧稳定器（纯 Kotlin，无 Android 依赖，可在 JVM 单测中直接验证）：
 *
 * 目的：601 类实时画面若直接逐帧画框，模型偶发的单帧漏检/类别跳变会让标签“乱闪”。
 * 策略（只影响屏幕叠加层，不进入决策与播报——决策层另有自己的 3 帧确认防抖）：
 * 1. **连续 N 帧确认**：同一标签、近似位置（IoU ≥ [iouMatchThreshold]）连续出现 [confirmFrames]（默认 2）帧才显示；
 * 2. **短暂丢失保留**：已确认目标丢失不超过 [keepFrames]（默认 1）帧时保留旧框（冻结在最后一次位置），超过则移除；
 * 3. 输出按置信度降序截断 [topK]（默认 6），与后处理 TopK 保持一致；
 * 4. 跨帧关联只接受同一 rawLabel（忽略大小写）且 IoU ≥ 阈值的轨迹，避免不同物体串轨迹。
 *
 * 线程模型：由 UI 层在单线程（组合渲染）中调用，非线程安全；切换实景/演示视图或暂停时可调用 [reset]。
 *
 * 未来眼镜端适配点：若眼镜端叠加显示采用独立渲染管线，可把本类替换为基于 trackId 的稳定器，
 * 输出仍是 List<Detection>，上层 UI 不变。
 */
class OverlayStabilizer(
    private val confirmFrames: Int = RecognitionConfig.STABLE_CONFIRM_FRAMES,
    private val keepFrames: Int = RecognitionConfig.STABLE_KEEP_FRAMES,
    private val iouMatchThreshold: Float = RecognitionConfig.STABLE_IOU_THRESHOLD,
    private val topK: Int = RecognitionConfig.TOP_K,
) {
    private class Track(
        var detection: Detection,
        var hits: Int,
        var confirmed: Boolean,
        var misses: Int,
    )

    private val tracks = ArrayList<Track>()

    /**
     * 送入当前帧检测列表，返回本帧应显示的稳定检测列表（已确认 + 允许范围内保留的旧框，按置信度降序 TopK）。
     * 不修改入参。
     */
    fun update(detections: List<Detection>): List<Detection> {
        val ordered = detections.sortedByDescending { it.confidence }
        val matchedOld = BooleanArray(tracks.size)
        val next = ArrayList<Track>(tracks.size + 4)

        for (d in ordered) {
            var bestIdx = -1
            var bestIou = 0f
            for (i in tracks.indices) {
                if (matchedOld[i]) continue
                val t = tracks[i]
                if (!sameRawLabel(t.detection.rawLabel, d.rawLabel)) continue
                val iou = t.detection.box.iou(d.box)
                if (iou >= iouMatchThreshold && iou > bestIou) {
                    bestIou = iou
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) {
                matchedOld[bestIdx] = true
                val t = tracks[bestIdx]
                t.detection = d
                t.hits += 1
                t.misses = 0
                if (t.hits >= confirmFrames) t.confirmed = true
                next.add(t)
            } else {
                // 新轨迹：确认帧数 ≤ 1 时立即确认（默认需 2 帧）
                next.add(Track(detection = d, hits = 1, confirmed = confirmFrames <= 1, misses = 0))
            }
        }

        // 未匹配的旧轨迹：未确认的直接淘汰（单帧误检不显示）；已确认的保留最多 keepFrames 帧
        for (i in tracks.indices) {
            if (matchedOld[i]) continue
            val t = tracks[i]
            if (!t.confirmed) continue
            t.misses += 1
            if (t.misses <= keepFrames) next.add(t)
        }

        tracks.clear()
        tracks.addAll(next)

        val visible = ArrayList<Detection>(tracks.size)
        for (t in tracks) if (t.confirmed) visible.add(t.detection)
        visible.sortByDescending { it.confidence }
        return if (topK in 0 until visible.size) ArrayList(visible.subList(0, topK)) else visible
    }

    /** 清空全部轨迹（切换视图 / 暂停恢复时调用，避免旧框残留） */
    fun reset() {
        tracks.clear()
    }

    /** 当前仍在跟踪的轨迹数（测试/调试观察用） */
    val trackCount: Int get() = tracks.size

    private fun sameRawLabel(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return a.isNullOrBlank() && b.isNullOrBlank()
        return a.equals(b, ignoreCase = true)
    }
}