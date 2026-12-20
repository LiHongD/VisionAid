package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.ObstacleClass

/**
 * 决策层数据模型（纯 Kotlin，与任何硬件 / UI 框架无关）。
 */

/** 水平方位：左前方 / 正前方 / 右前方 */
enum class HorizontalDirection(val phrase: String, val shortLabel: String) {
    LEFT("左前方", "左"),
    CENTER("正前方", "中"),
    RIGHT("右前方", "右"),
}

/** 距离区间：极近 <1m / 较近 1–2m / 提示 2–4m / 范围外 */
enum class DistanceBand(val index: Int, val label: String, val speechWord: String) {
    IMMINENT(0, "极近 <1m", "极近"),
    NEAR(1, "较近 1–2m", "较近"),
    FAR(2, "提示 2–4m", "较远"),
    OUT_OF_RANGE(3, "范围外 >4m", "范围外");

    /** 是否比 [other] 更近（用于“距离升级立即播报”） */
    fun isCloserThan(other: DistanceBand): Boolean = index < other.index
}

/** 危险等级（rank 越大越危险，用于排序与打断仲裁） */
enum class DangerLevel(val rank: Int, val label: String) {
    LOW(0, "提示"),
    MEDIUM(1, "注意"),
    HIGH(2, "警惕"),
    CRITICAL(3, "危险"),
}

/** 经过决策层确认、排序后的单条障碍物警报 */
data class ObstacleAlert(
    /** 冷却/去重/静音纠错键：类别|原始标签(小写)|方位，例如 "CHAIR|chair|CENTER"、"OTHER|bench|LEFT" */
    val key: String,
    val label: ObstacleClass,
    val direction: HorizontalDirection,
    /** 钟表方位：10 / 11 / 12 / 1 / 2 */
    val clockHour: Int,
    /** 水平偏角（度），负=左，正=右 */
    val angleDegrees: Float,
    val distanceMeters: Float,
    val distanceBand: DistanceBand,
    /** true = 距离来自深度来源（ToF/双目，眼镜端）；false = 单目几何先验估算 */
    val distanceFromDepth: Boolean,
    val confidence: Float,
    val dangerLevel: DangerLevel,
    val dangerScore: Float,
    val box: BoundingBox,
    /** 已生成的播报短语 */
    val phrase: String,
    /** 防抖跟踪 ID（同一目标跨帧保持一致） */
    val trackId: Int,
    /** 本帧是否应当播报（冷却策略判定结果） */
    val shouldAnnounce: Boolean = false,
    /** 本帧处于短暂丢失的滞回保持窗口内（沿用上一帧的框与距离） */
    val stale: Boolean = false,
    /** 模型原始标签（如 "Stairs"、"Wheelchair"），用于区分同一障碍类下的具体物体轨迹 */
    val rawLabel: String? = null,
    /**
     * 播报与展示用的具体名称：优先中文标签名（如“楼梯”“门”“轮椅”“长椅”），
     * 未命中映射时回退为障碍类通用名（如“障碍物”）。
     */
    val displayName: String = label.displayName,
)

/** 帧质量降级提示（相机遮挡 / 弱光 / 过曝 / 模糊） */
data class FrameDegradation(
    val quality: FrameQuality,
    val message: String,
)

/** 路线引导提示类型 */
enum class GuidanceCue(val defaultPhrase: String) {
    STRAIGHT("请沿当前方向直行"),
    SLIGHT_LEFT("前方偏左，请向右修正"),
    SLIGHT_RIGHT("前方偏右，请向左修正"),
    TURN_RIGHT("前方路口右转"),
    TURN_LEFT("前方路口左转"),
    OBSERVE_SCENE("观察到两侧物体"),
    UNVERIFIED_PASSAGE("前方能否通行未确认"),
    ARRIVE("已到达终点，路线引导结束"),
}

/** 路线引擎（当前为路线演示模拟器 / 未来真实导航 SDK）送入决策层的路线提示 */
data class RouteCue(
    val cue: GuidanceCue,
    val phrase: String = cue.defaultPhrase,
    val isFinal: Boolean = false,
)

/** 经优先级仲裁后允许播出的路线提示 */
data class RouteCueEmission(
    val cue: RouteCue,
    val sequence: Int,
    val emittedAtMs: Long,
)

/** 描述当前画面的检测证据。所有状态的真实通行情况均未知。 */
enum class ForwardPassageObservation(val message: String) {
    UNCONFIRMED("前方能否通行未确认。请用盲杖确认脚下和前方。"),
    CENTER_OBJECT("镜头中部检出物体，前方能否通行未确认。请用盲杖确认。"),
    OBJECTS_ON_BOTH_SIDES("前方能否通行未确认。镜头两侧都检出物体，请用盲杖确认脚下和前方。"),
}

/** 路线提示与避障仲裁后的决策输出 */
data class GuidanceDecision(
    /** 画质降级提示（最高优先级，独立于避障播报） */
    val degraded: FrameDegradation? = null,
    /** 允许播出的路线提示；高危障碍存在时为 null（被压制） */
    val routeCue: RouteCueEmission? = null,
    /** 是否有路线提示正因避障让路而挂起等待 */
    val routeCueHeldBack: Boolean = false,
    /** 当帧确认的障碍框覆盖到的镜头方位。集合缺项代表未观察到，不能用来推断通行空间。 */
    val observedObstacleSectors: Set<HorizontalDirection> = emptySet(),
    val forwardPassage: ForwardPassageObservation = ForwardPassageObservation.UNCONFIRMED,
    val announceForwardPassage: Boolean = false,
    val cameraSideCoverage: CameraSideCoverage? = null,
)

/** 决策层对一帧感知结果的完整输出 */
data class DecisionSnapshot(
    val timestampMs: Long,
    /** 已按危险等级降序排序的警报（仅包含已确认、未被静音纠错的目标） */
    val alerts: List<ObstacleAlert>,
    /** 本帧因置信度不足被过滤的检测数 */
    val suppressedByConfidence: Int,
    /** 本帧因超过提醒距离被忽略的检测数 */
    val suppressedByRange: Int,
    /** 本帧处于“等待连续帧确认”的候选数 */
    val pendingDebounceCount: Int,
    val frameQuality: FrameQuality,
    val guidance: GuidanceDecision,
    /** 当前处于“静音纠错”抑制中的 key 列表（演示视图展示） */
    val suppressedKeys: List<String> = emptyList(),
)

/**
 * 决策引擎可调参数（由设置界面实时更新）。
 */
data class DecisionConfig(
    /**
     * 置信度阈值：低于该值的检测直接丢弃。
     * 端侧检测器已先按 [RecognitionConfig] 的 0.38 阈值过滤，本值（0.35）作为决策层的兜底门槛，
     * 避免旧阈值把检测器放行的检测再次过滤掉；眼镜端若换用更高精度模型，可单独调高本值。
     */
    val confidenceThreshold: Float = 0.35f,
    /** 连续 N 帧确认防抖 */
    val confirmFrames: Int = 3,
    /** 连续 M 帧丢失后释放（滞回，防止框闪烁导致播报抖动） */
    val releaseFrames: Int = 3,
    /** 跨帧关联的最小 IoU */
    val iouMatchThreshold: Float = 0.25f,
    /** 相机水平视场角（度） */
    val horizontalFovDegrees: Float = 65f,
    /** 正前方扇区的半角（度） */
    val centerHalfAngleDegrees: Float = 12f,
    /** 方位判定滞回（度），防止目标在边界附近来回跳变 */
    val hysteresisDegrees: Float = 3f,
    /** 最大提醒距离（米），超出则不提醒（对应设置项“提醒距离阈值”） */
    val reminderRangeMeters: Float = 3.5f,
    /** 同一目标常规播报冷却（毫秒） */
    val cooldownMs: Long = 3500L,
    /** 极近危险目标播报冷却（毫秒），更短以便持续示警 */
    val criticalCooldownMs: Long = 1500L,
)
