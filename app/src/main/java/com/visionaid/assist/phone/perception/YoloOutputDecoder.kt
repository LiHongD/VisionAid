package com.visionaid.assist.phone.perception

import com.visionaid.perception.BoundingBox
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * YOLOv8 TFLite 单输出张量的布局（纯 Kotlin，无 Android 依赖，可在 JVM 单测中直接验证）。
 */
enum class YoloLayout(val tag: String) {
    /** [1, 4+nc, N]：通道在前（Ultralytics TFLite/ONNX 默认导出），N 为 anchor 数（416 输入时 3549） */
    CHANNEL_FIRST("CH-FIRST"),

    /** [1, N, 4+nc]：通道在后（转置格式） */
    ANCHOR_FIRST("ANCHOR-FIRST"),

    /** [1, N, 6]：端到端内置 NMS（CoreML nms=True）：x1, y1, x2, y2, score, class */
    END2END_NMS("END2END"),
}

/**
 * 【手机端专属实现】YOLOv8 输出张量解码器（纯 Kotlin）：
 *
 * 输入：[TfliteObstacleDetector] 拷贝出来的 float32 输出数组（已反量化）、张量形状、letterbox 变换参数。
 * 输出：已反映射回原始帧归一化坐标的 [RawDetection] 列表（仅做阈值预剪枝 + 忽略名单过滤，NMS/TopK 在 DetectionPostProcessor）。
 *
 * 关键设计：
 * 1. **动态读取张量维度**：不写死类别数与输出通道，[detectLayout] 按 `4 + classCount` 与形状自动判定布局；
 * 2. **坐标单位自适应**：Ultralytics TFLite 输出通常是 [0,1] 归一化坐标，也可能是输入像素坐标；
 *    单框坐标绝对值最大值 ≤ [RecognitionConfig.NORMALIZED_COORD_LIMIT] 按归一化处理（乘输入尺寸），否则按像素处理；
 * 3. **CPU 缓存友好**：CHANNEL_FIRST 采用「外层遍历类别 c、内层连续遍历 anchor i」维护每个 anchor 的最高分与类别索引，
 *    避免逐 anchor 在 601 个类别间大跨步访存；bestScore/bestClass 复用缓冲，零逐帧分配；
 * 4. **人体拆件过滤**：在选出最高分类别后回调 [ignored]（默认 OivLabelMapper.isIgnored），命中直接跳过，
 *    防止 Human eye 等局部小框占到 TopK。
 *
 * 未来眼镜端适配点：若眼镜端 NPU 输出为 [1, N, 4+nc] 或自带 NMS 的 [1, N, 6]，本解码器直接兼容，
 * 只需保证最终产出统一的 [RawDetection]（进入同一后处理与决策层）。
 */
class YoloOutputDecoder(
    val classCount: Int,
    val inputWidth: Int,
    val inputHeight: Int,
) {
    /** 复用缓冲：每个 anchor 的最高分与类别索引 */
    private var bestScore: FloatArray = FloatArray(0)
    private var bestClass: IntArray = IntArray(0)

    /**
     * 根据输出张量形状判定布局；无法识别（例如多输出 NMS 模型 [1,1,N,4]+[1,1,N]）返回 null。
     * 约定输出为 3 维 `[1, a, b]`：
     * - a == 4+classCount → [YoloLayout.CHANNEL_FIRST]
     * - b == 4+classCount → [YoloLayout.ANCHOR_FIRST]
     * - b == 6（其余情况）→ [YoloLayout.END2END_NMS]（CoreML nms=True 输出 [1, N, 6]）
     */
    fun detectLayout(shape: IntArray): YoloLayout? {
        if (shape.size != 3 || shape[0] != 1) return null
        val a = shape[1]
        val b = shape[2]
        if (a <= 0 || b <= 0) return null
        val channels = 4 + classCount
        return when {
            a == channels -> YoloLayout.CHANNEL_FIRST
            b == channels -> YoloLayout.ANCHOR_FIRST
            b == 6 -> YoloLayout.END2END_NMS
            else -> null
        }
    }

    /**
     * 完整解码。
     * @param data 输出张量（float32，行优先，已反量化）
     * @param shape 输出张量形状（如 [1, 605, 3549]）
     * @param transform 当前帧的 letterbox 变换（输入空间归一化坐标 → 原始帧归一化坐标）
     * @param confidenceThreshold 预剪枝阈值（默认 [RecognitionConfig.CONF_THRESHOLD]）
     * @param labelNameAt 类别索引 → 英文原标签名（越界返回 null）
     * @param ignored 忽略名单判定（返回 true 的标签直接跳过）
     * @return 新分配的 [RawDetection] 列表（无共享可变状态，调用方可自由持有）
     */
    fun decode(
        data: FloatArray,
        shape: IntArray,
        transform: LetterboxTransform,
        confidenceThreshold: Float = RecognitionConfig.CONF_THRESHOLD,
        labelNameAt: (Int) -> String?,
        ignored: (String) -> Boolean = { false },
    ): List<RawDetection> {
        val layout = detectLayout(shape) ?: return emptyList()
        val total = shape[0].toLong() * shape[1] * shape[2]
        if (total <= 0L || data.size < total) return emptyList()
        return when (layout) {
            YoloLayout.CHANNEL_FIRST -> decodeChannelFirst(data, shape, transform, confidenceThreshold, labelNameAt, ignored)
            YoloLayout.ANCHOR_FIRST -> decodeAnchorFirst(data, shape, transform, confidenceThreshold, labelNameAt, ignored)
            YoloLayout.END2END_NMS -> decodeEnd2End(data, shape, transform, confidenceThreshold, labelNameAt, ignored)
        }
    }

    /** [1, 4+nc, N]：外层 c、内层 i 连续访存，维护每个 anchor 的最高分与类别索引 */
    private fun decodeChannelFirst(
        data: FloatArray,
        shape: IntArray,
        transform: LetterboxTransform,
        threshold: Float,
        labelNameAt: (Int) -> String?,
        ignored: (String) -> Boolean,
    ): List<RawDetection> {
        val anchors = shape[2]
        val channels = 4 + classCount
        if (anchors <= 0 || data.size < channels * anchors) return emptyList()
        if (bestScore.size < anchors) {
            bestScore = FloatArray(anchors)
            bestClass = IntArray(anchors)
        }
        val scores = bestScore
        val classes = bestClass
        java.util.Arrays.fill(scores, 0, anchors, -1f)
        java.util.Arrays.fill(classes, 0, anchors, -1)
        for (c in 0 until classCount) {
            val rowOffset = (4 + c) * anchors
            for (i in 0 until anchors) {
                val s = data[rowOffset + i]
                // NaN 与任何数比较均为 false，不会写入最高分
                if (s > scores[i]) {
                    scores[i] = s
                    classes[i] = c
                }
            }
        }
        val out = ArrayList<RawDetection>(16)
        val rowCy = anchors
        val rowW = 2 * anchors
        val rowH = 3 * anchors
        for (i in 0 until anchors) {
            val score = scores[i]
            if (score < threshold) continue
            val c = classes[i]
            if (c < 0) continue
            val name = labelNameAt(c) ?: continue
            if (ignored(name)) continue
            val box = cxcywhToFrameBox(data[i], data[rowCy + i], data[rowW + i], data[rowH + i], transform) ?: continue
            out.add(RawDetection(rawLabel = name, confidence = score, box = box))
        }
        return out
    }

    /** [1, N, 4+nc]：逐 anchor 连续读取，单次内层循环求最高分 */
    private fun decodeAnchorFirst(
        data: FloatArray,
        shape: IntArray,
        transform: LetterboxTransform,
        threshold: Float,
        labelNameAt: (Int) -> String?,
        ignored: (String) -> Boolean,
    ): List<RawDetection> {
        val anchors = shape[1]
        val stride = 4 + classCount
        if (anchors <= 0 || data.size < anchors * stride) return emptyList()
        val out = ArrayList<RawDetection>(16)
        for (i in 0 until anchors) {
            val row = i * stride
            var bestS = -1f
            var bestC = -1
            for (c in 0 until classCount) {
                val s = data[row + 4 + c]
                if (s > bestS) {
                    bestS = s
                    bestC = c
                }
            }
            if (bestS < threshold || bestC < 0) continue
            val name = labelNameAt(bestC) ?: continue
            if (ignored(name)) continue
            val box = cxcywhToFrameBox(data[row], data[row + 1], data[row + 2], data[row + 3], transform) ?: continue
            out.add(RawDetection(rawLabel = name, confidence = bestS, box = box))
        }
        return out
    }

    /** [1, N, 6]：端到端 NMS 输出（x1, y1, x2, y2, score, class） */
    private fun decodeEnd2End(
        data: FloatArray,
        shape: IntArray,
        transform: LetterboxTransform,
        threshold: Float,
        labelNameAt: (Int) -> String?,
        ignored: (String) -> Boolean,
    ): List<RawDetection> {
        val anchors = shape[1]
        if (anchors <= 0 || data.size < anchors * 6) return emptyList()
        val limit = RecognitionConfig.NORMALIZED_COORD_LIMIT
        val out = ArrayList<RawDetection>(16)
        for (i in 0 until anchors) {
            val base = i * 6
            val score = data[base + 4]
            if (!(score >= threshold)) continue
            val clsRaw = data[base + 5]
            if (clsRaw.isNaN()) continue
            val c = clsRaw.roundToInt()
            if (c < 0 || c >= classCount) continue
            val name = labelNameAt(c) ?: continue
            if (ignored(name)) continue
            val x1 = data[base]
            val y1 = data[base + 1]
            val x2 = data[base + 2]
            val y2 = data[base + 3]
            if (x1.isNaN() || y1.isNaN() || x2.isNaN() || y2.isNaN()) continue
            val m = maxOf(abs(x1), abs(y1), abs(x2), abs(y2))
            val kx: Float
            val ky: Float
            if (m <= limit) {
                kx = 1f
                ky = 1f
            } else {
                kx = 1f / inputWidth
                ky = 1f / inputHeight
            }
            val left = minOf(x1 * kx, x2 * kx)
            val right = maxOf(x1 * kx, x2 * kx)
            val top = minOf(y1 * ky, y2 * ky)
            val bottom = maxOf(y1 * ky, y2 * ky)
            if (right <= left || bottom <= top) continue
            out.add(
                RawDetection(
                    rawLabel = name,
                    confidence = score,
                    box = transform.toFrameBox(ymin = top, xmin = left, ymax = bottom, xmax = right),
                ),
            )
        }
        return out
    }

    /**
     * cx, cy, w, h → 原始帧归一化框。
     * 坐标单位自适应：单框坐标绝对值最大值 ≤ [RecognitionConfig.NORMALIZED_COORD_LIMIT] 视为 [0,1] 归一化，
     * 否则视为输入像素坐标（除以 inputWidth/inputHeight 换算到输入空间归一化坐标）。
     */
    private fun cxcywhToFrameBox(cx: Float, cy: Float, w: Float, h: Float, transform: LetterboxTransform): BoundingBox? {
        if (cx.isNaN() || cy.isNaN() || w.isNaN() || h.isNaN()) return null
        if (w <= 0f || h <= 0f) return null
        val m = maxOf(abs(cx), abs(cy), abs(w), abs(h))
        val cxN: Float
        val cyN: Float
        val wN: Float
        val hN: Float
        if (m <= RecognitionConfig.NORMALIZED_COORD_LIMIT) {
            cxN = cx
            cyN = cy
            wN = w
            hN = h
        } else {
            cxN = cx / inputWidth
            cyN = cy / inputHeight
            wN = w / inputWidth
            hN = h / inputHeight
        }
        val xmin = cxN - wN / 2f
        val xmax = cxN + wN / 2f
        val ymin = cyN - hN / 2f
        val ymax = cyN + hN / 2f
        return transform.toFrameBox(ymin = ymin, xmin = xmin, ymax = ymax, xmax = xmax)
    }
}