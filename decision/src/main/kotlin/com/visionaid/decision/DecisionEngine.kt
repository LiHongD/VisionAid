package com.visionaid.decision

import com.visionaid.perception.FrameQuality
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.Detection

/**
 * 决策引擎：感知层与反馈层之间的唯一“大脑”，完全独立于硬件与 Android 框架。
 *
 * 数据流：
 * PerceptionResult → 画质门控 → 置信度过滤 → 距离/方位映射 → 连续帧防抖 → 危险等级排序
 *                  → 静音纠错抑制 → 播报冷却 → 路线提示仲裁 → DecisionSnapshot
 *
 * 线程模型：非线程安全，调用方需保证单线程串行调用（App 中统一在 Main 调度器调用）。
 */
class DecisionEngine(
    config: DecisionConfig = DecisionConfig(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private var config: DecisionConfig = config
    private var directionMapper = DirectionMapper(
        horizontalFovDegrees = config.horizontalFovDegrees,
        centerHalfAngleDegrees = config.centerHalfAngleDegrees,
        hysteresisDegrees = config.hysteresisDegrees,
    )
    private var distanceMapper = DistanceMapper(horizontalFovDegrees = config.horizontalFovDegrees)
    private var debouncer = createDebouncer(config)
    private val guidanceArbiter = RouteGuidanceArbiter()

    private data class AnnouncementRecord(
        val atMs: Long,
        val band: DistanceBand,
        val level: DangerLevel,
        val trackId: Int,
    )

    /** 冷却记录：key → 上次播报信息 */
    private val lastAnnouncements = HashMap<String, AnnouncementRecord>()

    /** 上一帧已确认警报的 key 集合：用于识别“中断后重新出现”的目标（视为新目标立即播报） */
    private val previousFrameKeys = HashSet<String>()
    private var previouslyObstructedNearby = false
    private var flankFrames = 0
    private var reportedFlanks = false
    private var lastFlankAnnouncementMs: Long? = null
    private var lastSideCoverage: CameraSideCoverage? = null
    private var sideCoverageFrames = 0

    /** 静音纠错抑制：key → 抑制截止时间（毫秒） */
    private val suppressedUntil = HashMap<String, Long>()

    val currentConfig: DecisionConfig get() = config

    private fun createDebouncer(c: DecisionConfig): TemporalDebouncer = TemporalDebouncer(
        confirmFrames = c.confirmFrames,
        releaseFrames = c.releaseFrames,
        iouMatchThreshold = c.iouMatchThreshold,
        directionMapper = directionMapper,
        distanceMapper = distanceMapper,
    )

    /** 运行时更新配置（设置界面修改语速/提醒距离等时调用），不必重建引擎 */
    fun updateConfig(newConfig: DecisionConfig) {
        val geometryChanged = newConfig.horizontalFovDegrees != config.horizontalFovDegrees ||
            newConfig.centerHalfAngleDegrees != config.centerHalfAngleDegrees ||
            newConfig.hysteresisDegrees != config.hysteresisDegrees
        val debounceChanged = newConfig.confirmFrames != config.confirmFrames ||
            newConfig.releaseFrames != config.releaseFrames ||
            newConfig.iouMatchThreshold != config.iouMatchThreshold
        val confidenceChanged = newConfig.confidenceThreshold != config.confidenceThreshold
        config = newConfig
        if (geometryChanged || debounceChanged || confidenceChanged) {
            flankFrames = 0
            reportedFlanks = false
            lastSideCoverage = null
            sideCoverageFrames = 0
        }
        if (geometryChanged) {
            directionMapper = DirectionMapper(
                horizontalFovDegrees = newConfig.horizontalFovDegrees,
                centerHalfAngleDegrees = newConfig.centerHalfAngleDegrees,
                hysteresisDegrees = newConfig.hysteresisDegrees,
            )
            distanceMapper = DistanceMapper(horizontalFovDegrees = newConfig.horizontalFovDegrees)
        }
        if (geometryChanged || debounceChanged) {
            debouncer = createDebouncer(newConfig)
        }
    }

    /** 路线引擎送入一条路线提示（由 RouteGuidanceArbiter 决定何时放行） */
    fun submitRouteCue(cue: RouteCue) {
        guidanceArbiter.submit(cue)
    }

    fun clearRouteCue() {
        guidanceArbiter.clear()
    }

    /**
     * 误报纠错：在 [durationMs] 内抑制某个 key（类别|原始标签|方位）的警报与播报。
     * 同时清除该 key 的冷却记录，抑制结束后若目标仍在会重新确认（防抖）并播报。
     */
    fun suppressKey(key: String, durationMs: Long) {
        suppressedUntil[key] = clockMs() + durationMs
        lastAnnouncements.remove(key)
    }

    fun suppress(
        label: com.visionaid.perception.ObstacleClass,
        direction: HorizontalDirection,
        durationMs: Long,
    ) = suppressKey(keyOf(label, null, direction), durationMs)

    /** 清空全部状态（切换感知源 / 暂停检测时调用） */
    fun reset() {
        debouncer.reset()
        lastAnnouncements.clear()
        previousFrameKeys.clear()
        previouslyObstructedNearby = false
        flankFrames = 0
        reportedFlanks = false
        lastFlankAnnouncementMs = null
        lastSideCoverage = null
        sideCoverageFrames = 0
        suppressedUntil.clear()
        guidanceArbiter.reset()
    }

    /**
     * 处理一帧感知结果，输出决策快照。
     */
    fun onResult(result: PerceptionResult): DecisionSnapshot {
        val nowMs = clockMs()

        // —— 0. 清理过期状态 ——
        suppressedUntil.entries.removeIf { it.value <= nowMs }
        cleanupAnnouncements(nowMs)
        val activeSuppressedKeys = suppressedUntil.keys.toList()

        // —— 1. 画质门控：坏帧不产生警报，并重置防抖状态（保守策略，避免光影噪点误报）——
        if (result.detectionError != null || result.quality != FrameQuality.GOOD) {
            debouncer.reset()
            previousFrameKeys.clear()
            previouslyObstructedNearby = false
            flankFrames = 0
            reportedFlanks = false
            lastSideCoverage = null
            sideCoverageFrames = 0
            val degraded = result.quality.takeUnless { it == FrameQuality.GOOD }?.let(AlertPhraseBuilder::degraded)
            // 降级期间路线提示同样挂起（blocked=true）
            guidanceArbiter.onFrame(emptyList(), nowMs, blocked = true)
            return DecisionSnapshot(
                timestampMs = nowMs,
                alerts = emptyList(),
                suppressedByConfidence = 0,
                suppressedByRange = 0,
                pendingDebounceCount = 0,
                frameQuality = result.quality,
                guidance = GuidanceDecision(
                    degraded = degraded,
                    routeCue = null,
                    routeCueHeldBack = guidanceArbiter.isHoldingBack,
                ),
                suppressedKeys = activeSuppressedKeys,
            )
        }

        val forwardPassage = observeForwardPassage(result.detections)
        val bothSidesObserved = forwardPassage == ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES
        if (!bothSidesObserved) reportedFlanks = false

        // —— 2. 语音预警分流 + 置信度过滤 + 距离/方位映射 ——
        // 「画面全标，语音预警分流」：voiceAlert=false 的普通物品（日用品/服饰/背景物）只画框，
        // 不进入决策层防抖/排序/播报，也不计入置信度抑制统计，避免抢占语音与触觉通道。
        var suppressedConfidence = 0
        var suppressedRange = 0
        val candidates = ArrayList<CandidateObstacle>(result.detections.size)
        for (det in result.detections) {
            if (!det.voiceAlert) continue
            if (!det.confidence.isFinite() || det.confidence < config.confidenceThreshold ||
                !det.box.area.isFinite() || det.box.area <= 0f
            ) {
                suppressedConfidence++
                continue
            }
            val angle = directionMapper.angleDegrees(det.box.centerX)
            val depthDistance = det.distanceMeters
            val fromDepth = depthDistance != null && depthDistance.isFinite() && depthDistance > 0f
            val distance = if (fromDepth) {
                depthDistance
            } else {
                distanceMapper.estimateDistanceMeters(det.label, det.box, result.frameWidth, result.frameHeight)
            }
            if (distance > config.reminderRangeMeters) {
                suppressedRange++
                continue
            }
            candidates.add(
                CandidateObstacle(
                    detection = det,
                    angleDegrees = angle,
                    distanceMeters = distance,
                    distanceFromDepth = fromDepth,
                )
            )
        }

        // —— 3. 连续帧防抖 ——
        val debounced = debouncer.update(candidates)

        // —— 4. 危险等级评估 + 静音纠错过滤 ——
        val alerts = ArrayList<ObstacleAlert>(debounced.confirmed.size)
        for (t in debounced.confirmed) {
            val key = keyOf(t.label, t.rawLabel, t.direction)
            if (suppressedUntil.containsKey(key)) continue
            val level = DangerPolicy.level(t.label, t.distanceBand, t.direction)
            val score = DangerPolicy.score(t.label, t.distanceBand, t.direction)
            alerts.add(ObstacleAlert(
                key = key,
                label = t.label,
                direction = t.direction,
                clockHour = t.clockHour,
                angleDegrees = t.angleDegrees,
                distanceMeters = t.distanceMeters,
                distanceBand = t.distanceBand,
                distanceFromDepth = t.distanceFromDepth,
                confidence = t.confidence,
                dangerLevel = level,
                dangerScore = score,
                box = t.box,
                phrase = "",
                trackId = t.trackId,
                shouldAnnounce = false,
                stale = t.stale,
                rawLabel = t.rawLabel,
                displayName = t.displayName ?: t.label.displayName,
            ))
        }

        // 比较检测框边缘而非仅用中心点，使横跨通道的大障碍也能反映在方位提示中。
        val sectors = obstacleSectors(alerts)
        val currentCoverage = compareCameraSides(alerts.filterNot { it.stale }.map { it.box })
        sideCoverageFrames = when {
            currentCoverage == null -> 0
            currentCoverage == lastSideCoverage -> (sideCoverageFrames + 1).coerceAtMost(3)
            else -> 1
        }
        lastSideCoverage = currentCoverage
        val sideCoverage = currentCoverage.takeIf { sideCoverageFrames >= 3 }
        val nearbySectors = obstacleSectors(alerts.filter { it.distanceBand == DistanceBand.NEAR || it.distanceBand == DistanceBand.IMMINENT })
        val nearbyObstruction = HorizontalDirection.CENTER in nearbySectors ||
            (HorizontalDirection.LEFT in nearbySectors && HorizontalDirection.RIGHT in nearbySectors)
        val newNearbyObstruction = nearbyObstruction && !previouslyObstructedNearby
        previouslyObstructedNearby = nearbyObstruction
        if (nearbyObstruction) {
            for (index in alerts.indices) {
                val alert = alerts[index]
                if (!alert.stale && alert.distanceBand == DistanceBand.NEAR && alert.dangerLevel == DangerLevel.MEDIUM) {
                    alerts[index] = alert.copy(dangerLevel = DangerLevel.HIGH)
                }
            }
        }

        // —— 5. 按危险等级排序：等级 > 危险分 > 距离近 > 越靠中间 ——
        alerts.sortWith(
            compareByDescending<ObstacleAlert> { it.dangerLevel.rank }
                .thenByDescending { it.dangerScore }
                .thenBy { it.distanceMeters }
                .thenBy { kotlin.math.abs(it.angleDegrees) },
        )

        // —— 6. 播报冷却判定（升级 / 新目标立即播报；平级持续存在需等待冷却）——
        // 关键契约：每帧至多挑选 1 条最该播报的警报（shouldAnnounce=true），且只为“真正被选中”的警报写入冷却记录，
        // 避免同一帧里未被播报的低优先级目标被误记为“已播报”而在冷却期内永远轮不到（如侧方门柱场景）。
        // 其余可播报目标会在后续帧中依次获得机会。
        var chosenKey: String? = null
        val finalAlerts = alerts.map { alert ->
            val requestStop = nearbyObstruction && alert.distanceBand == DistanceBand.NEAR
            val a = alert.copy(phrase = AlertPhraseBuilder.build(alert, sectors, requestStop, forwardPassage, sideCoverage))
            if (!a.stale && chosenKey == null && (newNearbyObstruction || isAnnounceable(a, nowMs))) {
                chosenKey = a.key
                lastAnnouncements[a.key] = AnnouncementRecord(nowMs, a.distanceBand, a.dangerLevel, a.trackId)
                a.copy(shouldAnnounce = true)
            } else {
                a
            }
        }
        previousFrameKeys.clear()
        finalAlerts.forEach { previousFrameKeys.add(it.key) }

        // —— 7. 路线提示仲裁（高危避障始终优先）——
        val hasObstacleAnnouncement = chosenKey != null
        val reportFlanks = bothSidesObserved && !reportedFlanks &&
            (lastFlankAnnouncementMs?.let { nowMs - it >= config.cooldownMs } ?: true) &&
            finalAlerts.none { it.dangerLevel.rank >= DangerLevel.HIGH.rank }
        val announceForwardPassage = reportFlanks && !hasObstacleAnnouncement
        if (announceForwardPassage || (bothSidesObserved && hasObstacleAnnouncement)) {
            reportedFlanks = true
            lastFlankAnnouncementMs = nowMs
        }
        val routeEmission = guidanceArbiter.onFrame(finalAlerts, nowMs, blocked = announceForwardPassage)

        return DecisionSnapshot(
            timestampMs = nowMs,
            alerts = finalAlerts,
            suppressedByConfidence = suppressedConfidence,
            suppressedByRange = suppressedRange,
            pendingDebounceCount = debounced.suppressedByDebounce,
            frameQuality = result.quality,
            guidance = GuidanceDecision(
                degraded = null,
                routeCue = routeEmission,
                routeCueHeldBack = guidanceArbiter.isHoldingBack,
                observedObstacleSectors = sectors,
                forwardPassage = forwardPassage,
                announceForwardPassage = announceForwardPassage,
                cameraSideCoverage = sideCoverage,
            ),
            suppressedKeys = activeSuppressedKeys,
        )
    }

    private fun observeForwardPassage(detections: List<Detection>): ForwardPassageObservation {
        val leftBoundary = directionMapper.boundaryX(-config.centerHalfAngleDegrees)
        val rightBoundary = directionMapper.boundaryX(config.centerHalfAngleDegrees)
        var leftBox = false
        var rightBox = false
        var centerBox = false
        var uncertainCenterBox = false
        for (detection in detections) {
            val box = detection.box
            if (!box.area.isFinite() || box.area <= 0f || box.left < 0f || box.right > 1f) continue
            val confident = detection.confidence in config.confidenceThreshold..1f
            when {
                box.right < leftBoundary -> if (confident) leftBox = true
                box.left > rightBoundary -> if (confident) rightBox = true
                confident -> centerBox = true
                else -> uncertainCenterBox = true
            }
        }
        // 两侧必须连续有检测框。任何跨进中央的框、漏检或画质问题都中断观察。
        // 这里没有从空白像素、距离先验或缺失类别推断可通行区域。
        val requiredFrames = config.confirmFrames.coerceAtLeast(1)
        flankFrames = if (leftBox && rightBox && !centerBox && !uncertainCenterBox) {
            (flankFrames + 1).coerceAtMost(requiredFrames)
        } else 0
        return when {
            centerBox -> ForwardPassageObservation.CENTER_OBJECT
            flankFrames >= requiredFrames -> ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES
            else -> ForwardPassageObservation.UNCONFIRMED
        }
    }

    private fun obstacleSectors(alerts: List<ObstacleAlert>): Set<HorizontalDirection> = buildSet {
        val half = config.centerHalfAngleDegrees
        for (alert in alerts) {
            if (alert.stale) continue
            val left = directionMapper.angleDegrees(alert.box.left)
            val right = directionMapper.angleDegrees(alert.box.right)
            if (left < -half) add(HorizontalDirection.LEFT)
            if (left < half && right > -half) add(HorizontalDirection.CENTER)
            if (right > half) add(HorizontalDirection.RIGHT)
        }
    }

    /**
     * 判定某条警报当前是否“可播报”（不修改任何状态）。
     * 冷却记录只在实际选中播报（见 [onResult] 第 6 步）时才写入。
     */
    private fun isAnnounceable(alert: ObstacleAlert, nowMs: Long): Boolean {
        val rec = lastAnnouncements[alert.key]
        val cooldown = if (alert.dangerLevel == DangerLevel.CRITICAL) config.criticalCooldownMs else config.cooldownMs
        return when {
            rec == null -> true
            alert.key !in previousFrameKeys -> true                      // 该方位目标中断后重新出现 → 视为新目标
            alert.distanceBand.isCloserThan(rec.band) -> true          // 距离升级：更近 → 立即播报
            alert.dangerLevel.rank > rec.level.rank -> true            // 危险等级升级 → 立即播报
            alert.trackId != rec.trackId -> true                       // 同方位出现新目标 → 立即播报
            nowMs - rec.atMs >= cooldown -> true                       // 持续存在 → 冷却到期后复播
            else -> false
        }
    }

    private fun cleanupAnnouncements(nowMs: Long) {
        if (lastAnnouncements.size <= 32) return
        lastAnnouncements.entries.removeIf { nowMs - it.value.atMs > 30_000L }
    }

    companion object {
        /**
         * 冷却 / 去重 / 静音纠错键：`类别|原始标签(小写)|方位`。
         * 601 类场景下同一障碍类可能对应多种物体（如 OTHER 下的 Bench/Fire hydrant/Suitcase），
         * 加入 rawLabel 可避免不同物体的冷却与静音互相干扰；rawLabel 为 null 时该段为空串。
         */
        fun keyOf(
            label: com.visionaid.perception.ObstacleClass,
            rawLabel: String?,
            direction: HorizontalDirection,
        ): String = "${label.name}|${rawLabel?.trim()?.lowercase() ?: ""}|${direction.name}"
    }
}
