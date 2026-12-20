package com.visionaid.perception

/**
 * 感知源统一抽象。
 *
 * 手机端实现：
 * - `CameraXPerceptionSource`：CameraX ImageAnalysis 实时帧 + TFLite 端侧检测（唯一感知源）。
 *
 * 未来眼镜端适配点：实现本接口并输出同一 [PerceptionResult] 契约即可接入，
 * 决策层 / 反馈层 / 安全策略无需任何修改。
 */
interface PerceptionSource {
    val id: String
    val capabilities: SensorCapabilities
    val isRunning: Boolean

    /**
     * 启动感知。回调可能来自后台线程（相机分析线程 / 定时线程），调用方需自行切回主线程。
     * @param onResult 每帧的感知输出（按时间顺序）
     * @param onError 不可恢复错误（权限、硬件、模型缺失等）
     */
    fun start(
        onResult: (PerceptionResult) -> Unit,
        onError: (PerceptionError) -> Unit = {},
    )

    /** 停止感知并释放占用（相机解绑、帧关闭），可重新 [start] */
    fun stop()
}

/**
 * 眼镜端适配点：具备米制深度能力的感知源（双目 / ToF）实现此接口。
 * 手机端单目相机不实现（或无深度时返回 null），决策层通过 [PerceptionResult.depth] 与
 * [Detection.distanceMeters] 自动适配“有深度 / 无深度”两种模式。
 */
interface DepthCapableSource : PerceptionSource {
    val depthSource: DepthSource

    /** 按需采样指定区域的深度（roi 为 null 时返回视野中心深度） */
    fun sampleDepth(roi: BoundingBox?): DepthEstimate?
}

/**
 * 未来眼镜端适配点：双目视差深度适配器。
 * 输入左右目帧（[PerceptionFrame]），输出统一 [DepthEstimate]；实现后交给 [DepthCapableSource] 使用。
 */
interface StereoDepthAdapter {
    fun computeDepth(left: PerceptionFrame, right: PerceptionFrame): DepthEstimate?
}

/**
 * 未来眼镜端适配点：ToF 深度图适配器。
 * @param depthMapMillimeters 深度图（单位毫米，0 表示无效像素），行优先排列
 */
interface TofDepthAdapter {
    fun computeDepth(
        depthMapMillimeters: ShortArray,
        width: Int,
        height: Int,
        roi: BoundingBox? = null,
    ): DepthEstimate?
}

/** 检测器描述信息（演示视图展示 / 模型占位加载器状态回报） */
data class DetectorInfo(
    val name: String,
    val version: String,
    val inputSize: Int,
    val isReady: Boolean,
    val statusMessage: String,
)

/** 单帧检测批次输出 */
data class DetectionBatch(
    val detections: List<Detection>,
    val latencyMs: Float,
    val modelStatus: String,
    val hasError: Boolean = false,
)

/**
 * 目标检测器统一抽象：把 [PerceptionFrame] 变成与硬件无关的 [Detection] 列表。
 * - 手机端：`TfliteObstacleDetector`（TFLite，CPU + XNNPACK）。
 * - 眼镜端适配点：可替换为 NPU / DSP 加速的检测模型，或由双目深度直接生成 Detection。
 */
interface ObstacleDetector : AutoCloseable {
    val info: DetectorInfo
    fun detect(frame: PerceptionFrame): DetectionBatch
}
