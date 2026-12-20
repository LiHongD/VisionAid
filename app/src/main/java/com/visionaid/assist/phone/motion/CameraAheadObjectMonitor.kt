package com.visionaid.assist.phone.motion

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.PerceptionResult

internal const val UNNAMED_CAMERA_AHEAD_WARNING = "镜头正前方检出物体，名称未确认。实际行进方向无法判断。"

/** 补充提示画面中央明显、原来只画框的目标，不测量距离或推断碰撞。 */
internal class CameraAheadObjectMonitor {
    private var previousBox: BoundingBox? = null
    private var previousLabel: String? = null
    private var hits = 0
    private var lastWarningMs: Long? = null

    var objectConfirmed: Boolean = false
        private set

    fun resetObservation() {
        previousBox = null
        previousLabel = null
        hits = 0
        objectConfirmed = false
    }

    fun update(result: PerceptionResult, motion: PhoneMotion, obstacleAlertActive: Boolean, nowMs: Long): Boolean {
        if (motion != PhoneMotion.STEP_PATTERN || result.quality != FrameQuality.GOOD ||
            result.detectionError != null || obstacleAlertActive
        ) {
            resetObservation()
            return false
        }

        val target = result.detections.filter { detection ->
            val box = detection.box
            !detection.voiceAlert && detection.confidence in .50f..1f &&
                box.area.isFinite() && box.area >= .02f && box.bottom >= .55f &&
                box.left < .5f && box.right > .5f
        }.maxByOrNull { it.box.area }
        if (target == null) {
            resetObservation()
            return false
        }
        val matches = target.rawLabel == previousLabel && (previousBox?.iou(target.box) ?: 0f) >= .25f
        hits = if (matches) (hits + 1).coerceAtMost(3) else 1
        previousBox = target.box
        previousLabel = target.rawLabel
        objectConfirmed = hits == 3
        val last = lastWarningMs
        if (!objectConfirmed || (last != null && nowMs - last < 4500L)) return false
        lastWarningMs = nowMs
        return true
    }
}
