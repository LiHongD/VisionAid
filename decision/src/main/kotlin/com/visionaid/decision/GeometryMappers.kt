package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.ObstacleClass
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * 方位映射：检测框中心 → 水平偏角 → 左/中/右 + 钟表方位（10–2 点）。
 *
 * 采用针孔相机模型：nx = (cx - 0.5) * 2，angle = atan(nx * tan(hFov/2))。
 * 手机端使用单目相机标称 FOV；眼镜端可传入实际光轴与 FOV，换算逻辑不变。
 */
class DirectionMapper(
    private val horizontalFovDegrees: Float = 65f,
    private val centerHalfAngleDegrees: Float = 12f,
    private val hysteresisDegrees: Float = 3f,
) {
    private val tanHalfFov: Float = tan(Math.toRadians(horizontalFovDegrees / 2.0)).toFloat()

    /** 归一化中心 x（0..1）→ 水平偏角（度），负=左，正=右 */
    fun angleDegrees(boxCenterX: Float): Float {
        val nx = ((boxCenterX - 0.5f) * 2f).coerceIn(-1f, 1f)
        return Math.toDegrees(atan(nx * tanHalfFov).toDouble()).toFloat()
    }

    /**
     * 偏角 → 方位。传入上一帧方位启用滞回，避免目标在扇区边界抖动导致反复“新目标”。
     */
    fun direction(angleDeg: Float, previous: HorizontalDirection? = null): HorizontalDirection {
        val c = centerHalfAngleDegrees
        val h = hysteresisDegrees
        return when {
            previous == HorizontalDirection.CENTER && abs(angleDeg) <= c + h -> HorizontalDirection.CENTER
            previous == HorizontalDirection.LEFT && angleDeg <= -(c - h) -> HorizontalDirection.LEFT
            previous == HorizontalDirection.RIGHT && angleDeg >= (c - h) -> HorizontalDirection.RIGHT
            angleDeg < -c -> HorizontalDirection.LEFT
            angleDeg > c -> HorizontalDirection.RIGHT
            else -> HorizontalDirection.CENTER
        }
    }

    /**
     * 偏角 → 钟表方位（12 点为正前方，结果限定在 10–2 点）：
     * - 正前扇区（|角| ≤ centerHalf）→ 12 点
     * - 侧前方一级（centerHalf < |角| ≤ centerHalf + 10°）→ 左 11 点 / 右 1 点
     * - 侧前方二级（更偏）→ 左 10 点 / 右 2 点
     * 这样在手机 65° 水平视场角内也能稳定覆盖 10–2 点钟方向。
     */
    fun clockHour(angleDeg: Float): Int {
        val absAngle = abs(angleDeg)
        if (absAngle <= centerHalfAngleDegrees) return 12
        val step = if (absAngle <= centerHalfAngleDegrees + 10f) 1 else 2
        return if (angleDeg < 0f) 12 - step else step
    }

    /** 偏角对应的归一化 x 坐标（演示视图绘制扇区边界用） */
    fun boundaryX(angleDeg: Float): Float {
        val t = tan(Math.toRadians(angleDeg.toDouble())).toFloat()
        return (0.5f + t / (2f * tanHalfFov)).coerceIn(0f, 1f)
    }

    companion object {
        fun clockLabel(hour: Int): String = "${hour}点钟"
    }
}

/**
 * 距离映射：米制距离 → 分级区间；无深度时用单目几何先验估算距离。
 *
 * 单目估算：distance = f * realHeight / pixelHeight（f = 焦距像素，realHeight 取类别先验高度）。
 * 眼镜端（ToF/双目）直接使用 [com.visionaid.perception.Detection.distanceMeters]，不经过此估算。
 */
class DistanceMapper(
    private val horizontalFovDegrees: Float = 65f,
) {
    private val tanHalfFov: Float = tan(Math.toRadians(horizontalFovDegrees / 2.0)).toFloat()

    /** 焦距（像素）：f = (frameWidth / 2) / tan(hFov / 2) */
    fun focalLengthPx(frameWidth: Int): Float = (frameWidth / 2f) / tanHalfFov

    /** 单目几何先验距离估算（米） */
    fun estimateDistanceMeters(
        label: ObstacleClass,
        box: BoundingBox,
        frameWidth: Int,
        frameHeight: Int,
    ): Float {
        val focal = focalLengthPx(frameWidth.coerceAtLeast(1))
        val pixelHeight = (box.height * frameHeight).coerceAtLeast(1f)
        return (focal * label.priorHeightMeters / pixelHeight).coerceIn(0.3f, 15f)
    }

    /** 米制距离 → 距离区间：<1m 极近；[1,2) 较近；[2,4] 提示；>4 范围外 */
    fun bandOf(distanceMeters: Float): DistanceBand = when {
        distanceMeters < 1.0f -> DistanceBand.IMMINENT
        distanceMeters < 2.0f -> DistanceBand.NEAR
        distanceMeters <= 4.0f -> DistanceBand.FAR
        else -> DistanceBand.OUT_OF_RANGE
    }
}