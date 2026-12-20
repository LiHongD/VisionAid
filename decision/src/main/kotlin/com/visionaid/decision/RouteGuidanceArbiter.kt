package com.visionaid.decision

/**
 * 路线提示与避障警报的优先级仲裁器（决策层内部）。
 *
 * 仲裁规则：
 * 1. 只要存在 HIGH 及以上（警惕/危险）的已确认障碍，或传入的 blocked=true（画质降级帧），
 *    路线提示一律挂起（isHoldingBack=true），绝不与避障播报抢通道。
 * 2. 危险解除后，挂起的路线提示在满足最小间隔 [minIntervalMs] 后自动放出。
 * 3. 路线提示之间保持最小间隔，避免高频打扰。
 *
 * 反馈层还会用 LOW 优先级对路线提示做第二次兜底（任何避障播报都能打断它）。
 */
class RouteGuidanceArbiter(
    private val minIntervalMs: Long = 2000L,
) {
    private var pending: RouteCue? = null
    private var lastEmitMs: Long = Long.MIN_VALUE / 4
    private var sequence = 0

    /** 是否有路线提示正因避障让路而挂起 */
    var isHoldingBack: Boolean = false
        private set

    val hasPending: Boolean get() = pending != null

    /** 路线引擎送入一条新提示（覆盖尚未播出的旧提示） */
    fun submit(cue: RouteCue) {
        pending = cue
    }

    fun clear() {
        pending = null
        isHoldingBack = false
    }

    fun reset() {
        pending = null
        isHoldingBack = false
        lastEmitMs = Long.MIN_VALUE / 4
        sequence = 0
    }

    /**
     * 每帧调用一次。
     * @param alerts 当前帧已确认并排序的避障警报
     * @param nowMs 当前时间（毫秒）
     * @param blocked 额外阻塞条件（画质降级期间为 true）
     */
    fun onFrame(
        alerts: List<ObstacleAlert>,
        nowMs: Long,
        blocked: Boolean = false,
    ): RouteCueEmission? {
        val cue = pending ?: run {
            isHoldingBack = false
            return null
        }
        val hazardActive = blocked || alerts.any { it.dangerLevel.rank >= DangerLevel.HIGH.rank }
        if (hazardActive) {
            isHoldingBack = true
            return null
        }
        if (nowMs - lastEmitMs < minIntervalMs) {
            isHoldingBack = false
            return null
        }
        pending = null
        isHoldingBack = false
        lastEmitMs = nowMs
        sequence += 1
        return RouteCueEmission(cue = cue, sequence = sequence, emittedAtMs = nowMs)
    }
}