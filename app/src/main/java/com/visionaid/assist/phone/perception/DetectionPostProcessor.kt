package com.visionaid.assist.phone.perception

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.ObstacleClass
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 检测框的 letterbox 坐标变换（纯 Kotlin，无 Android 依赖，可在 JVM 单测中直接验证）。
 *
 * 为什么需要它：
 * - 直接把 4:3 的相机帧（640×480）“压扁/拉伸”成 1:1 模型输入会把人和车横向拉宽 33%，
 *   与训练分布不一致，导致置信度下降、漏检增多；
 * - letterbox 等比缩放（416 下 640×480 → 416×312），上下各填充 52 行中性灰（114），
 *   推理后按同一组参数把框坐标“反映射”回原始帧的归一化坐标（0..1）。
 *
 * 未来眼镜端适配点：若眼镜端检测器使用其它输入尺寸（320/448/640…）或自带 ROI 裁剪，
 * 只需用 [compute] 传入对应输入尺寸即可复用本变换，不需要改决策层。
 */
data class LetterboxTransform(
    val srcWidth: Int,
    val srcHeight: Int,
    val inputWidth: Int,
    val inputHeight: Int,
    val scaledWidth: Int,
    val scaledHeight: Int,
    val padLeft: Int,
    val padTop: Int,
) {
    /**
     * 模型输入空间（归一化 0..1：ymin, xmin, ymax, xmax）→ 原始帧归一化框。
     * 超出有效内容区（落在填充边内）的部分会被裁剪到 0..1，返回的框已做 [BoundingBox.clamped]。
     */
    fun toFrameBox(ymin: Float, xmin: Float, ymax: Float, xmax: Float): BoundingBox {
        val left = (xmin * inputWidth - padLeft) / scaledWidth
        val top = (ymin * inputHeight - padTop) / scaledHeight
        val right = (xmax * inputWidth - padLeft) / scaledWidth
        val bottom = (ymax * inputHeight - padTop) / scaledHeight
        return BoundingBox(left = left, top = top, right = right, bottom = bottom).clamped()
    }

    companion object {
        /** letterbox 填充色：中性灰 114（比纯黑更不容易在目标边缘造出虚假暗边） */
        const val PAD_COLOR_GRAY: Int = 114

        /** 根据源帧尺寸与模型输入尺寸计算等比缩放比例与居中填充量 */
        fun compute(srcWidth: Int, srcHeight: Int, inputWidth: Int, inputHeight: Int): LetterboxTransform {
            val w = srcWidth.coerceAtLeast(1)
            val h = srcHeight.coerceAtLeast(1)
            val scale = min(inputWidth.toFloat() / w, inputHeight.toFloat() / h)
            val scaledW = (w * scale).roundToInt().coerceIn(1, inputWidth)
            val scaledH = (h * scale).roundToInt().coerceIn(1, inputHeight)
            return LetterboxTransform(
                srcWidth = w,
                srcHeight = h,
                inputWidth = inputWidth,
                inputHeight = inputHeight,
                scaledWidth = scaledW,
                scaledHeight = scaledH,
                padLeft = (inputWidth - scaledW) / 2,
                padTop = (inputHeight - scaledH) / 2,
            )
        }
    }
}

/**
 * 检测器的单条原始输出（已从模型空间反映射到帧坐标系）。
 */
data class RawDetection(
    val rawLabel: String,
    val confidence: Float,
    val box: BoundingBox,
    val displayName: String? = null,
)

/**
 * 端侧检测后处理（纯 Kotlin，无 Android 依赖，可在 JVM 单测中直接验证）：
 *
 * 1. **置信度阈值**：低于 [RecognitionConfig.CONF_THRESHOLD]（默认 0.38）直接丢弃；
 * 2. **忽略名单**：OIV7 人体局部拆件（Human eye/hand/face…）在 NMS 之前过滤，避免占满 TopK；
 * 3. **最小框尺寸过滤**（宽或高 < 1.5% 画面的噪点框丢弃）；
 * 4. **「画面全标，语音预警分流」**：经 [OivLabelMapper.toObstacleClass] 映射障碍本体：
 *    - 命中 → `label = 对应障碍类`、`voiceAlert = true`（进入决策层语音/触觉预警）；
 *    - 未命中 → `label = OTHER`、`voiceAlert = false`（只画框，不占语音通道）；
 *    - `displayName` 取中文标签名（未命中回退英文原名），播报与标注统一优先念具体名字；
 * 5. **类别无关 NMS**（IoU ≥ [RecognitionConfig.NMS_IOU_THRESHOLD]=0.45 合并，忽略类别差异，只保留置信度最高者），
 *    避免同一物体同时叠出“人、衣服、衬衫”等多个框；
 * 6. 按置信度降序、只保留最高的 [RecognitionConfig.TOP_K]（默认 6）条。
 */
object DetectionPostProcessor {

    /** 全局分数下限（即 [RecognitionConfig.CONF_THRESHOLD]） */
    const val GLOBAL_SCORE_FLOOR: Float = RecognitionConfig.CONF_THRESHOLD

    /** 类无关 NMS 的 IoU 阈值（[RecognitionConfig.NMS_IOU_THRESHOLD]） */
    const val NMS_IOU_THRESHOLD: Float = RecognitionConfig.NMS_IOU_THRESHOLD

    /** 归一化最小框边长（[RecognitionConfig.MIN_BOX_SIDE]） */
    const val MIN_BOX_SIDE: Float = RecognitionConfig.MIN_BOX_SIDE

    /** 每帧最多输出的目标数（[RecognitionConfig.TOP_K]） */
    const val DEFAULT_MAX_DETECTIONS: Int = RecognitionConfig.TOP_K

    /**
     * 完整后处理：置信度过滤 → 忽略名单 → 最小框过滤 → 障碍本体映射/语音分流 → 类无关 NMS → 置信度降序截断。
     * 纯函数，不修改入参。
     */
    fun process(
        raw: List<RawDetection>,
        maxDetections: Int = RecognitionConfig.TOP_K,
        iouThreshold: Float = RecognitionConfig.NMS_IOU_THRESHOLD,
        confidenceThreshold: Float = RecognitionConfig.CONF_THRESHOLD,
    ): List<Detection> {
        val candidates = ArrayList<Detection>(min(raw.size, 64))
        for (r in raw) {
            val conf = r.confidence
            if (!conf.isFinite() || conf < confidenceThreshold || conf > 1f) continue
            if (OivLabelMapper.isIgnored(r.rawLabel)) continue
            if (r.box.width < MIN_BOX_SIDE || r.box.height < MIN_BOX_SIDE) continue
            val mapped = OivLabelMapper.toObstacleClass(r.rawLabel)
            candidates.add(
                Detection(
                    label = mapped ?: ObstacleClass.OTHER,
                    confidence = conf,
                    box = r.box,
                    distanceMeters = null, // 单目相机无深度，交由决策层按类别先验高度估算
                    rawLabel = r.rawLabel,
                    voiceAlert = mapped != null,
                    displayName = r.displayName ?: OivLabelMapper.displayName(r.rawLabel),
                ),
            )
        }
        return nonMaxSuppression(candidates, iouThreshold).take(maxDetections.coerceAtLeast(0))
    }

    /**
     * 类无关贪心 NMS：按置信度降序，若与已保留的任一框 IoU ≥ [iouThreshold] 则丢弃（跨类别合并，保留高分者）。
     * 纯函数，不修改入参。
     */
    fun nonMaxSuppression(items: List<Detection>, iouThreshold: Float = NMS_IOU_THRESHOLD): List<Detection> {
        val ordered = items.sortedByDescending { it.confidence }
        val kept = ArrayList<Detection>(ordered.size)
        for (d in ordered) {
            var duplicate = false
            for (k in kept) {
                if (d.box.iou(k.box) >= iouThreshold) {
                    duplicate = true
                    break
                }
            }
            if (!duplicate) kept.add(d)
        }
        return kept
    }
}
