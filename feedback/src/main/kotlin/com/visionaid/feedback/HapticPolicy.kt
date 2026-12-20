package com.visionaid.feedback

/** 触觉紧迫度（与决策层 DangerLevel 解耦的映射用枚举，由 App 胶水层做一次转换） */
enum class HapticUrgency(val rank: Int) {
    LOW(0),
    MEDIUM(1),
    HIGH(2),
    CRITICAL(3),
    ROUTE(-1),
}

/**
 * 触觉策略：把“最危险的一条警报”映射为差异化震动节奏，并做节流避免长震不停。
 *
 * - CRITICAL → 强长震（[HapticPattern.CRITICAL_PULSE]）
 * - HIGH → 双短震（[HapticPattern.WARNING_DOUBLE]）
 * - MEDIUM → 单短震（[HapticPattern.NOTICE_SINGLE]）
 * - LOW → 不震动（仅语音）
 * - ROUTE → 微震（[HapticPattern.ROUTE_TICK]）
 *
 * 节流：同一目标在冷却时间内不重复触发；若紧迫度升级则立即触发。
 */
class HapticPolicy(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minIntervalMs: Long = 800L,
    private val criticalIntervalMs: Long = 450L,
) {
    private var lastAtMs: Long = Long.MIN_VALUE / 4
    private var lastKey: String? = null
    private var lastUrgency: HapticUrgency? = null

    fun reset() {
        lastAtMs = Long.MIN_VALUE / 4
        lastKey = null
        lastUrgency = null
    }

    /** 纯映射（不做节流） */
    fun map(urgency: HapticUrgency, intensityScale: Float): HapticCommand? {
        val pattern = when (urgency) {
            HapticUrgency.CRITICAL -> HapticPattern.CRITICAL_PULSE
            HapticUrgency.HIGH -> HapticPattern.WARNING_DOUBLE
            HapticUrgency.MEDIUM -> HapticPattern.NOTICE_SINGLE
            HapticUrgency.ROUTE -> HapticPattern.ROUTE_TICK
            HapticUrgency.LOW -> return null
        }
        val base = when (urgency) {
            HapticUrgency.CRITICAL -> 1.0f
            HapticUrgency.HIGH -> 0.85f
            HapticUrgency.MEDIUM -> 0.6f
            HapticUrgency.ROUTE -> 0.4f
            HapticUrgency.LOW -> 0f
        }
        return HapticCommand(pattern = pattern, intensity = (base * intensityScale).coerceIn(0.05f, 1f))
    }

    /**
     * 针对当前帧“最危险警报”产出触觉指令（带节流）。
     * @param key 目标 key（类别|方位），用于判断是否同一目标
     * @param nowMs 当前时间（毫秒）
     */
    fun onTopAlert(
        urgency: HapticUrgency,
        key: String,
        intensityScale: Float,
        nowMs: Long = clockMs(),
    ): HapticCommand? {
        val cmd = map(urgency, intensityScale) ?: return null
        val interval = if (urgency == HapticUrgency.CRITICAL) criticalIntervalMs else minIntervalMs
        val escalated = lastUrgency != null && urgency.rank > lastUrgency!!.rank
        val sameTarget = key == lastKey
        if (sameTarget && !escalated && nowMs - lastAtMs < interval) return null
        lastAtMs = nowMs
        lastKey = key
        lastUrgency = urgency
        return cmd
    }
}