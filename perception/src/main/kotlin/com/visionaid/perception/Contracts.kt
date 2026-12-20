package com.visionaid.perception

/**
 * 感知层统一输入契约（纯 Kotlin，无 Android 依赖）。
 *
 * 设计原则：
 * - 手机端：CameraX 单目 RGB 帧 + 轻量端侧目标检测（见 :app 的 phone/perception 实现）。
 * - 眼镜端：双目 / ToF / RGB 管线只需产出相同的 [PerceptionResult]，决策层与反馈层零改动。
 * - 帧数据通过 [PerceptionFrame] 句柄传递，禁止在本层落盘或上传（隐私约束）。
 */

/** 感知源（传感器）类型 */
enum class SensorSource {
    /** 单目 RGB 相机（手机端默认） */
    MONOCULAR_RGB,
    /** 双目 RGB（智能眼镜端适配点） */
    STEREO_RGB,
    /** ToF / 结构光深度模组（智能眼镜端适配点） */
    TOF_DEPTH,
}

/** 感知源能力描述：决策层根据 FOV、是否具备米制深度来调整几何估算 */
data class SensorCapabilities(
    val source: SensorSource,
    val horizontalFovDegrees: Float = 65f,
    val verticalFovDegrees: Float = 39f,
    val providesMetricDepth: Boolean = false,
    val maxRangeMeters: Float = 10f,
)

/**
 * 单帧的统一输入契约。
 * 手机端实现：`CameraXFrame`（持有 ImageProxy，帧处理完立即 close，不保存、不压缩落盘）。
 * 眼镜端实现：双目帧对 / ToF 深度帧。
 */
interface PerceptionFrame {
    val timestampNanos: Long
    val source: SensorSource
    val width: Int
    val height: Int

    /** 画面需要顺时针旋转的角度（0/90/180/270），用于把检测框映射回“用户正前方”坐标系 */
    val rotationDegrees: Int
}

/** 归一化检测框（0..1），原点在画面左上角 */
data class BoundingBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val area: Float get() = width * height

    /** 与另一个框的交并比（IoU），用于连续帧关联（防抖跟踪） */
    fun iou(other: BoundingBox): Float {
        val ix1 = maxOf(left, other.left)
        val iy1 = maxOf(top, other.top)
        val ix2 = minOf(right, other.right)
        val iy2 = minOf(bottom, other.bottom)
        val iw = (ix2 - ix1).coerceAtLeast(0f)
        val ih = (iy2 - iy1).coerceAtLeast(0f)
        val inter = iw * ih
        val union = area + other.area - inter
        return if (union <= 1e-6f) 0f else inter / union
    }

    fun clamped(): BoundingBox = BoundingBox(
        left = left.coerceIn(0f, 1f),
        top = top.coerceIn(0f, 1f),
        right = right.coerceIn(0f, 1f),
        bottom = bottom.coerceIn(0f, 1f),
    )
}

/**
 * 障碍物类别（统一本体，屏蔽不同模型的标签差异）。
 * [priorHeightMeters]：真实世界典型高度，用于单目无深度时按“针孔成像”估算距离。
 * [baseRisk]：类别基础风险权重（0..1），参与危险度打分。
 */
enum class ObstacleClass(
    val displayName: String,
    val priorHeightMeters: Float,
    val baseRisk: Float,
) {
    PERSON("行人", 1.65f, 0.90f),
    VEHICLE("车辆", 1.50f, 1.00f),
    STAIRS("台阶", 0.35f, 0.95f),
    CHAIR("椅子", 0.85f, 0.55f),
    TABLE("桌子", 0.75f, 0.55f),
    WALL_PILLAR("墙柱", 2.40f, 0.70f),
    DOOR("门", 2.00f, 0.35f),
    OTHER("障碍物", 1.00f, 0.50f),
}

/**
 * 单个障碍物检测结果。
 * [distanceMeters] 为 null 表示深度来源未给出米制距离，由决策层用几何先验估算（单目模式）。
 */
data class Detection(
    val label: ObstacleClass,
    val confidence: Float,
    val box: BoundingBox,
    val distanceMeters: Float? = null,
    val trackId: Int? = null,
    /** 模型原始标签（例如 "chair"、"Stairs"，用于界面展示与决策层区分同类轨迹） */
    val rawLabel: String? = null,
    /**
     * 是否参与语音/触觉预警（「画面全标，语音预警分流」策略）：
     * - true：影响通行的障碍类别（人、车辆、桌椅、台阶、门、路面障碍等），进入决策层防抖与播报；
     * - false：仅画面标注的普通物品（日用品、服饰、背景物），不进入决策层，不占用语音/触觉通道。
     */
    val voiceAlert: Boolean = true,
    /**
     * 对外展示名称（标签映射得到的中文名；未命中中文时回退英文原名）。
     * null 时 UI 与播报回退使用 [label] 的 displayName（兼容眼镜端/测试直接构造的 Detection）。
     */
    val displayName: String? = null,
)

/** 深度数据来源 */
enum class DepthSource {
    /** 单目几何先验估算（手机端默认） */
    MONOCULAR_HEURISTIC,
    /** 双目视差（眼镜端） */
    STEREO,
    /** ToF / 结构光（眼镜端） */
    TOF,
}

/** 深度估计结果（帧级） */
data class DepthEstimate(
    val source: DepthSource,
    /** 视野中心距离（米） */
    val centerDistanceMeters: Float?,
    /** 视野内最近障碍距离（米） */
    val minDistanceMeters: Float?,
    val confidence: Float,
    /** 有效深度像素占比（0..1），过低说明深度不可信 */
    val validPixelRatio: Float = 1f,
)

/** 帧画质（用于相机遮挡 / 弱光 / 过曝 / 模糊降级） */
enum class FrameQuality {
    GOOD,
    /** 镜头被遮挡（画面几乎均匀，例如口袋、手指） */
    OCCLUDED,
    /** 光线过暗 */
    TOO_DARK,
    /** 画面过曝 */
    TOO_BRIGHT,
    /** 运动模糊 / 失焦 */
    BLURRY,
}

/** 帧亮度统计（纯数据，由 LumaQualityAnalyzer 从 Y 平面计算，手机端/眼镜端通用） */
data class FrameStats(
    val meanLuma: Float = 128f,
    val lumaStdDev: Float = 48f,
    val sharpness: Float = 100f,
)

/** 一帧感知的完整输出 —— 三层架构中感知层交给决策层的唯一数据契约 */
data class PerceptionResult(
    val timestampNanos: Long,
    val source: SensorSource,
    val frameWidth: Int,
    val frameHeight: Int,
    val detections: List<Detection>,
    val depth: DepthEstimate? = null,
    val quality: FrameQuality = FrameQuality.GOOD,
    val stats: FrameStats? = null,
    /** 单帧推理耗时（毫秒） */
    val inferenceLatencyMs: Float = 0f,
    /** 感知源实测帧率（EMA 平滑） */
    val fps: Float = 0f,
    /** 模型/感知源状态描述（演示视图与日志使用） */
    val modelStatus: String = "",
    /** 本帧检测失败的原因。成功推理但无目标时为 null。 */
    val detectionError: String? = null,
)

/** 感知层错误 */
sealed class PerceptionError(val message: String) {
    class PermissionDenied : PerceptionError("相机权限未授予")
    class CameraUnavailable(reason: String) : PerceptionError(reason)
    class ModelUnavailable(reason: String) : PerceptionError(reason)
    class PipelineFailure(reason: String) : PerceptionError(reason)
}
