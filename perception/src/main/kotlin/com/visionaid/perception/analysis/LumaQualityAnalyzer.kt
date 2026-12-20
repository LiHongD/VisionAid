package com.visionaid.perception.analysis

import com.visionaid.perception.FrameQuality
import com.visionaid.perception.FrameStats

/**
 * 基于亮度平面（Y plane）的轻量画质分析：相机遮挡 / 弱光 / 过曝 / 模糊检测。
 *
 * 纯 Kotlin 实现，不做任何内存分配之外的 I/O；手机端从 CameraX YUV_420_888 的 Y 平面调用，
 * 眼镜端可直接对灰度帧调用。采样步长为 2 像素，单帧耗时 < 1ms。
 *
 * @param yPlane 亮度平面数据（行优先，长度 ≥ (height-1)*rowStride + (width-1)*pixelStride + 1）
 * @param width 有效宽度（像素）
 * @param height 有效高度（像素）
 * @param rowStride 行跨度（字节）
 * @param pixelStride 像素跨度（通常为 1，Y 平面可能为 1 或 2）
 */
object LumaQualityAnalyzer {
    private const val SAMPLE_STEP = 2
    private const val DARK_THRESHOLD = 28f
    private const val BRIGHT_THRESHOLD = 238f
    private const val FLAT_STD_THRESHOLD = 8f
    private const val BLUR_SHARPNESS_THRESHOLD = 2.5f

    fun analyze(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width,
        pixelStride: Int = 1,
    ): FrameStats {
        if (width <= 4 || height <= 4) return FrameStats()
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        var gradSum = 0.0
        var gradCount = 0
        var y = 1
        while (y < height - 1) {
            val rowBase = y * rowStride
            var x = 1
            while (x < width - 1) {
                val idx = rowBase + x * pixelStride
                if (idx + 2 * pixelStride + rowStride >= yPlane.size) break
                val v = yPlane[idx].toInt() and 0xFF
                sum += v
                sumSq += v * v
                count++
                // 水平 + 垂直一阶差分近似清晰度（只取样一行内的相邻像素）
                val vr = yPlane[idx + pixelStride].toInt() and 0xFF
                val vd = yPlane[idx + rowStride].toInt() and 0xFF
                gradSum += kotlin.math.abs(vr - v) + kotlin.math.abs(vd - v)
                gradCount += 2
                x += SAMPLE_STEP
            }
            y += SAMPLE_STEP
        }
        if (count == 0) return FrameStats()
        val mean = (sum / count).toFloat()
        val variance = (sumSq / count - (sum / count) * (sum / count)).coerceAtLeast(0.0)
        val std = kotlin.math.sqrt(variance).toFloat()
        val sharpness = if (gradCount == 0) 0f else (gradSum / gradCount).toFloat()
        return FrameStats(meanLuma = mean, lumaStdDev = std, sharpness = sharpness)
    }

    /** 根据统计结果分类画质（顺序即优先级：遮挡 > 弱光 > 过曝 > 模糊） */
    fun classify(stats: FrameStats): FrameQuality {
        if (stats.lumaStdDev < FLAT_STD_THRESHOLD && stats.meanLuma in 20f..245f) return FrameQuality.OCCLUDED
        if (stats.meanLuma < DARK_THRESHOLD) return FrameQuality.TOO_DARK
        if (stats.meanLuma > BRIGHT_THRESHOLD) return FrameQuality.TOO_BRIGHT
        if (stats.sharpness < BLUR_SHARPNESS_THRESHOLD) return FrameQuality.BLURRY
        return FrameQuality.GOOD
    }

    fun analyzeAndClassify(
        yPlane: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width,
        pixelStride: Int = 1,
    ): Pair<FrameStats, FrameQuality> {
        val stats = analyze(yPlane, width, height, rowStride, pixelStride)
        return stats to classify(stats)
    }
}