package com.visionaid.feedback

/**
 * 未来眼镜端预留接口（本期不实现，仅定义契约，确保上层策略面向抽象编程）。
 * 手机端 Demo 不引用本文件中的任何类型。
 */

/** 眼镜端适配点：开放式双耳空间音频（用声像方位表达障碍物方向） */
interface SpatialAudioChannel {
    /** 播放一条带方位信息的声音线索：azimuthDegrees 负=左，正=右，0=正前 */
    fun playSpatialCue(cue: SpatialCue)

    /** 用空间声像朗读一段文字（语音 + 方位偏移） */
    fun speakSpatially(text: String, azimuthDegrees: Float, priority: FeedbackPriority, onDone: () -> Unit)

    fun stopAll()
}

/** 空间音频线索 */
data class SpatialCue(
    val azimuthDegrees: Float,
    val distanceMeters: Float,
    val urgency: HapticUrgency,
    /** 可选语音文本（null 时只播放提示音） */
    val speechText: String? = null,
)

/** 眼镜端适配点：骨传导语音通道（与开放式音频互斥或并行由眼镜端决定） */
interface BoneConductionChannel {
    fun speak(text: String, priority: FeedbackPriority, utteranceId: String, onDone: (String) -> Unit)
    fun stop()
}

/** 眼镜端适配点：镜腿触控输入（替代手机全屏手势） */
interface TempleTouchInput {
    fun start(onGesture: (TempleGesture) -> Unit)
    fun stop()
}

/** 眼镜端镜腿手势（与手机端全屏手势语义一一对应） */
sealed interface TempleGesture {
    /** 单击：重播最近提示 / 播报中单击 = 静音纠错 */
    data object SingleTap : TempleGesture
    /** 双击：暂停 / 恢复检测 */
    data object DoubleTap : TempleGesture
    /** 长按：紧急求助 */
    data object LongPress : TempleGesture
    /** 滑条 / 滑动：value ∈ [-1, 1]，纵向=语速（正=加快），横向=模式 / 静音 */
    data class Swipe(val direction: SwipeDirection, val value: Float) : TempleGesture
}

enum class SwipeDirection { LEFT, RIGHT, UP, DOWN }