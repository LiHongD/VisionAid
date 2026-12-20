package com.visionaid.feedback

/**
 * 反馈层统一输出契约（纯 Kotlin，无 Android 依赖）。
 *
 * 手机端默认实现：Android TTS 语音队列 + Vibrator 差异化震动。
 * 眼镜端适配点：开放式双耳空间音频 / 骨传导 / 镜腿触觉（见 PeripheralContracts.kt），
 * 只需实现同一组 [SpeechSink] / [HapticSink] / [FeedbackPort]，上层策略零改动。
 */

/** 播报优先级：数值越大越优先；高优先级可立即打断低优先级 */
enum class FeedbackPriority(val value: Int) {
    /** 路线引导提示（最低，任何时候都可被避障播报打断） */
    LOW(0),
    /** 普通提示 / 操作反馈 */
    NORMAL(1),
    /** 警惕级障碍、状态切换反馈 */
    HIGH(2),
    /** 极近危险障碍 */
    CRITICAL(3),
    /** 紧急求助流程（最高，不可被打断，可打断一切） */
    EMERGENCY(4),
}

/** 一条语音播报请求（非阻塞提交） */
data class SpeechRequest(
    /** 唯一 utterance id，需与 TTS 回调对应 */
    val id: String,
    val text: String,
    val priority: FeedbackPriority,
    /** 去重键（例如 "CHAIR|CENTER"）；窗口内同一 key 只接受更高优先级的更新。 */
    val key: String? = null,
    /** 是否为路线引导提示（演示视图高亮用） */
    val isRouteGuidance: Boolean = false,
    val createdAtMs: Long = 0L,
    val offlineVoiceOnly: Boolean = false,
)

/**
 * 语音通道抽象（SpeechSink）。
 * - 手机端：Android `TextToSpeech` 实现，播报完成 / 被打断 / 出错时回调 onDone。
 * - 眼镜端：可替换为骨传导通道或空间音频通道。
 */
interface SpeechSink {
    val isSpeaking: Boolean

    /** 开始播报；必须在播报结束（含被打断）时回调 [onDone]，参数为 request.id */
    fun speak(request: SpeechRequest, onDone: (String) -> Unit)

    /** 立即停止当前播报（不得触发新的播报） */
    fun stop()
}

/** 播报队列对一次提交的处理结果 */
enum class SpeechDecisionType {
    /** 通道空闲，已立即开始播报 */
    STARTED,
    /** 优先级更高，已打断当前播报并立即播报 */
    PREEMPTED_CURRENT,
    /** 与当前播报同优先级，进入有界等待队列 */
    QUEUED,
    /** 优先级低于当前播报，直接丢弃（不堆积） */
    DROPPED_LOWER,
    /** 去重窗口内重复，丢弃 */
    DROPPED_DUPLICATE,
}

data class SpeechDecision(
    val type: SpeechDecisionType,
    val request: SpeechRequest,
    val preempted: SpeechRequest? = null,
)

/** 播报队列配置 */
data class QueueConfig(
    /** 同优先级等待队列上限（有界，保证“最新提示优先”） */
    val maxPending: Int = 2,
    /** 同一 key 的去重窗口（毫秒） */
    val dedupeWindowMs: Long = 1000L,
    /** 等待队列中消息的存活时间（毫秒），超时则丢弃，避免播报过时信息 */
    val pendingTtlMs: Long = 4000L,
)

data class QueueStats(
    val started: Int = 0,
    val preempted: Int = 0,
    val completed: Int = 0,
    val dropped: Int = 0,
)

/** 播报队列快照（供演示员视图实时展示当前播报与等待队列） */
data class QueueSnapshot(
    val current: SpeechRequest? = null,
    val pending: List<SpeechRequest> = emptyList(),
    val lastSpoken: SpeechRequest? = null,
    val stats: QueueStats = QueueStats(),
)

/** 触觉震动模式（抽象语义，具体波形由各端 HapticSink 实现） */
enum class HapticPattern(val label: String) {
    /** 极近危险：强长震 */
    CRITICAL_PULSE("极近危险：强长震"),
    /** 警惕：双短震 */
    WARNING_DOUBLE("警惕：双短震"),
    /** 注意：单短震 */
    NOTICE_SINGLE("注意：单短震"),
    /** 路线提示：微震 */
    ROUTE_TICK("路线提示：微震"),
    /** 普通操作确认：短震 */
    ACTION_ACK("操作确认：短震"),
    /** 模式切换 / 开关切换：双短震 */
    ACTION_DOUBLE("切换确认：双短震"),
    /** 求助倒数：每秒滴答震 */
    SOS_COUNTDOWN_TICK("求助倒数：滴答震"),
    /** 求助已发出：超长震 */
    SOS_SENT("求助发出：超长震"),
    /** 错误 / 不可用：长震 */
    ERROR("错误：长震"),
    /** 静音纠错确认：双微震 */
    DEBOUNCE_CANCEL("静音纠错：双微震"),
}

/** 触觉指令（含强度缩放，范围 0..1） */
data class HapticCommand(
    val pattern: HapticPattern,
    val intensity: Float,
    val repeatCount: Int = 1,
)

/**
 * 触觉通道抽象。
 * - 手机端：Android `Vibrator` 实现波形与幅度。
 * - 眼镜端：可替换为镜腿线性马达 / 骨传导振子。
 */
interface HapticSink {
    fun perform(command: HapticCommand)
    fun cancel()
}

/**
 * 反馈层统一输出端口（Facade）：上层只需面向本接口提交语音 / 触觉指令。
 */
interface FeedbackPort {
    /** 非阻塞提交一条语音请求，返回仲裁结果（立即播报 / 打断 / 排队 / 丢弃） */
    fun submitSpeak(request: SpeechRequest): SpeechDecision

    /** 提交一条触觉指令（立即执行） */
    fun submitHaptic(command: HapticCommand)

    /** 停止全部语音与触觉（静音、暂停、求助取消时调用） */
    fun stopAll()
}
