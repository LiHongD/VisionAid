package com.visionaid.assist.phone.perception

/**
 * 【手机端专属实现】实时识别集中配置（YOLOv8n-OIV7 · 601 类日常物体）。
 *
 * 调参入口全部集中在本文件：改阈值 / TopK / 防抖帧数 / 忽略名单后重新编译即可，
 * 不需要在检测器、后处理与 UI 之间来回查找魔数。
 *
 * 未来眼镜端适配点：眼镜端可复用同一套配置语义（阈值、NMS、TopK、防抖），
 * 硬件相关的只有 [MODEL_ASSET]、[NUM_THREADS]（眼镜端可能改为 NPU 线程/核数配置）。
 */
object RecognitionConfig {

    // ---------------------------------------------------------------------
    // 模型与标签资源（assets/ 下路径；由 tools/export_yolov8n_oiv7.py 生成）
    // ---------------------------------------------------------------------

    /** 模型文件：默认 416 输入 FP16 权重 TFLite；换成 320 或 INT8 版本时只改这一行 */
    const val MODEL_ASSET: String = "models/yolov8n_oiv7_416_fp16.tflite"
    const val FALLBACK_MODEL_ASSET = "models/efficientdet_lite0.tflite"
    const val FALLBACK_LABELS_ASSET = "models/efficientdet_labels.tsv"

    /** 英文标签表：JSON 数组，下标 = 模型原始类别索引（0..600） */
    const val LABELS_EN_ASSET: String = "models/labels_en.json"

    /** 中文标签映射表：JSON 对象 {英文原标签: 中文名}；未命中的标签运行时自动回退显示英文 */
    const val LABELS_ZH_ASSET: String = "models/labels_zh.json"

    /** TFLite 推理线程数（CPU + XNNPACK；中端机 4 线程是延迟与发热的折中） */
    const val NUM_THREADS: Int = 4

    // ---------------------------------------------------------------------
    // 后处理过滤参数（类无关 NMS / 置信度 / TopK）
    // ---------------------------------------------------------------------

    /** 置信度阈值：低于该分数的检测直接丢弃（601 类场景 0.38 在召回与误报之间较均衡） */
    const val CONF_THRESHOLD: Float = 0.38f

    /** 类别无关 NMS 的 IoU 阈值：忽略类别差异合并重叠框，只保留置信度最高的一类（避免“人/衣服/衬衫”叠框） */
    const val NMS_IOU_THRESHOLD: Float = 0.45f

    /** 单屏最多绘制/播报置信度最高的目标数 */
    const val TOP_K: Int = 6

    /** 归一化最小框边长（宽或高小于该值的噪点框丢弃；约 640×480 帧下 10×7 像素） */
    const val MIN_BOX_SIDE: Float = 0.015f

    /**
     * TFLite 坐标单位自适应判据：
     * Ultralytics 导出的 TFLite/ONNX 输出框坐标通常是 [0,1] 归一化值；
     * 若单框坐标绝对值最大值 ≤ 该阈值，则判定为归一化值并乘以输入尺寸，否则按像素坐标处理。
     */
    const val NORMALIZED_COORD_LIMIT: Float = 2.0f

    // ---------------------------------------------------------------------
    // 画面标注轻量防抖（仅作用于屏幕叠加层，不影响决策层自己的 3 帧确认防抖）
    // ---------------------------------------------------------------------

    /** 同一近似位置（IoU ≥ [STABLE_IOU_THRESHOLD]）连续出现多少帧才显示 */
    const val STABLE_CONFIRM_FRAMES: Int = 2

    /** 已确认目标短暂丢失时保留多少帧（仅保留 1 帧，减少标签闪烁又不至于“残影”） */
    const val STABLE_KEEP_FRAMES: Int = 1

    /** 叠加层跨帧关联的最小 IoU */
    const val STABLE_IOU_THRESHOLD: Float = 0.30f

    // ---------------------------------------------------------------------
    // OIV7 人体拆件忽略名单（防止拍到人时眼/鼻/手等局部小框绕过类无关 NMS 占满 TopK）
    // ---------------------------------------------------------------------

    /** 忽略名单总开关（运行时可用 OivLabelMapper.ignoreHumanPartsEnabled 临时关闭） */
    const val IGNORE_HUMAN_PARTS: Boolean = true

    /** 默认忽略的 OIV7 人体局部拆件标签（小写英文原名；完整的 Person 标签保留） */
    val IGNORED_RAW_LABELS: Set<String> = setOf(
        "human eye",
        "human nose",
        "human mouth",
        "human ear",
        "human beard",
        "human hair",
        "human hand",
        "human arm",
        "human leg",
        "human foot",
        "human face",
        "human head",
        "human body",
    )

    // ---------------------------------------------------------------------
    // 画面调试 HUD
    // ---------------------------------------------------------------------

    /** 角落性能 HUD（推理耗时 ms / 检测 FPS）默认是否显示；运行时由角落小按钮切换（仅内存，不持久化） */
    const val SHOW_DEBUG_HUD: Boolean = true
}
