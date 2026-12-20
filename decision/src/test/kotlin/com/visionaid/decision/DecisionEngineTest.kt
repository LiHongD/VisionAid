package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.ObstacleClass
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.SensorSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionEngineTest {

    private var nowMs = 100_000L

    private fun engine(config: DecisionConfig = DecisionConfig()): DecisionEngine =
        DecisionEngine(config = config, clockMs = { nowMs })

    private fun det(
        label: ObstacleClass = ObstacleClass.CHAIR,
        cx: Float = 0.5f,
        distance: Float? = 1.5f,
        conf: Float = 0.8f,
        w: Float = 0.20f,
        h: Float = 0.30f,
        bottom: Float = 0.90f,
        rawLabel: String? = label.name.lowercase(),
        voiceAlert: Boolean = true,
        displayName: String? = null,
    ): Detection = Detection(
        label = label,
        confidence = conf,
        box = BoundingBox(cx - w / 2f, bottom - h, cx + w / 2f, bottom).clamped(),
        distanceMeters = distance,
        rawLabel = rawLabel,
        voiceAlert = voiceAlert,
        displayName = displayName,
    )

    private fun frame(
        detections: List<Detection>,
        quality: FrameQuality = FrameQuality.GOOD,
        tsMs: Long = nowMs,
        frameWidth: Int = 640,
        frameHeight: Int = 480,
    ): PerceptionResult = PerceptionResult(
        timestampNanos = tsMs * 1_000_000L,
        source = SensorSource.MONOCULAR_RGB,
        frameWidth = frameWidth,
        frameHeight = frameHeight,
        detections = detections,
        quality = quality,
    )

    @Test
    fun confirmsAfterThreeFramesAndSortsByDangerLevel() {
        val e = engine()
        val detections = listOf(
            det(label = ObstacleClass.DOOR, cx = 0.15f, distance = 3.0f),
            det(label = ObstacleClass.VEHICLE, cx = 0.5f, distance = 0.8f),
            det(label = ObstacleClass.CHAIR, cx = 0.5f, distance = 1.5f),
        )
        // 前两帧：全部处于待确认状态（防抖）
        val s1 = e.onResult(frame(detections))
        assertTrue(s1.alerts.isEmpty())
        assertEquals(3, s1.pendingDebounceCount)
        assertTrue(e.onResult(frame(detections)).alerts.isEmpty())

        // 第 3 帧：全部确认，按危险等级排序：车辆(CRITICAL) > 椅子(HIGH) > 门(LOW)
        val s3 = e.onResult(frame(detections))
        assertEquals(3, s3.alerts.size)
        assertEquals(
            listOf(ObstacleClass.VEHICLE, ObstacleClass.CHAIR, ObstacleClass.DOOR),
            s3.alerts.map { it.label },
        )
        assertEquals(
            listOf(DangerLevel.CRITICAL, DangerLevel.HIGH, DangerLevel.LOW),
            s3.alerts.map { it.dangerLevel },
        )
        // 首次确认时，每帧至多挑选 1 条最紧急的警报播报：本帧只有车辆（CRITICAL）入选
        assertEquals(listOf(true, false, false), s3.alerts.map { it.shouldAnnounce })
        // 后续帧：已播报的车辆进入冷却，椅子、门依次轮到播报（不会被“饿死”）
        val s4 = e.onResult(frame(detections))
        assertEquals(listOf(false, true, false), s4.alerts.map { it.shouldAnnounce }) // 椅子 HIGH（车辆仍在冷却）
        assertEquals(ObstacleClass.CHAIR, s4.alerts.first { it.shouldAnnounce }.label)
        val s5 = e.onResult(frame(detections))
        assertEquals(listOf(false, false, true), s5.alerts.map { it.shouldAnnounce }) // 门 LOW
        assertEquals(ObstacleClass.DOOR, s5.alerts.first { it.shouldAnnounce }.label)
        // 全部播报过后进入静默冷却
        val s6 = e.onResult(frame(detections))
        assertTrue(s6.alerts.none { it.shouldAnnounce })
        // 方位与钟点
        val door = s3.alerts.first { it.label == ObstacleClass.DOOR }
        assertEquals(HorizontalDirection.LEFT, door.direction)
        assertEquals(10, door.clockHour)
        val chair = s3.alerts.first { it.label == ObstacleClass.CHAIR }
        assertEquals(HorizontalDirection.CENTER, chair.direction)
        assertEquals(12, chair.clockHour)
        assertTrue(chair.phrase.contains("请先停下") && chair.phrase.contains("正前方") && chair.phrase.contains("椅子"))
    }

    @Test
    fun lowConfidenceDetectionsAreFilteredOut() {
        val e = engine()
        val lowConf = det(label = ObstacleClass.PERSON, cx = 0.5f, distance = 0.8f, conf = 0.30f)
        repeat(5) {
            val s = e.onResult(frame(listOf(lowConf)))
            assertTrue(s.alerts.isEmpty())
            assertEquals(1, s.suppressedByConfidence)
        }
        // 置信度恢复后才开始确认
        val good = lowConf.copy(confidence = 0.62f)
        e.onResult(frame(listOf(good)))
        e.onResult(frame(listOf(good)))
        val s = e.onResult(frame(listOf(good)))
        assertEquals(1, s.alerts.size)
        assertEquals(DangerLevel.CRITICAL, s.alerts[0].dangerLevel)
        assertEquals(0, s.suppressedByConfidence)
    }

    @Test
    fun obstaclesBeyondReminderRangeAreIgnored() {
        val e = engine(DecisionConfig(reminderRangeMeters = 3.5f))
        repeat(4) {
            val s = e.onResult(frame(listOf(det(cx = 0.5f, distance = 3.6f))))
            assertTrue(s.alerts.isEmpty())
            assertEquals(1, s.suppressedByRange)
        }
        // 把设置里的提醒距离调到 4m 后，同一目标开始被确认并提醒
        e.updateConfig(e.currentConfig.copy(reminderRangeMeters = 4.0f))
        repeat(3) { e.onResult(frame(listOf(det(cx = 0.5f, distance = 3.6f)))) }
        val s = e.onResult(frame(listOf(det(cx = 0.5f, distance = 3.6f))))
        assertEquals(1, s.alerts.size)
        assertEquals(DistanceBand.FAR, s.alerts[0].distanceBand)
    }

    @Test
    fun monocularFallbackEstimatesDistanceWhenDepthIsMissing() {
        val e = engine(DecisionConfig(reminderRangeMeters = 4.0f))
        val chair = det(label = ObstacleClass.CHAIR, distance = null, h = 0.30f, bottom = 0.9f)
        repeat(3) { e.onResult(frame(listOf(chair))) }
        val s = e.onResult(frame(listOf(chair)))
        val alert = s.alerts.single()
        assertFalse(alert.distanceFromDepth)
        // f = (640/2)/tan(32.5°) ≈ 502.5；d = 502.5 * 0.85 / (0.30*480) ≈ 2.97m
        assertEquals(2.97f, alert.distanceMeters, 0.07f)
        assertEquals(DistanceBand.FAR, alert.distanceBand)
        assertEquals(DangerLevel.LOW, alert.dangerLevel)
    }

    @Test
    fun occludedFrameDegradesAndResetsDebounce() {
        val e = engine()
        val chair = det(cx = 0.5f, distance = 1.5f)
        e.onResult(frame(listOf(chair)))
        e.onResult(frame(listOf(chair))) // 2 帧候选，尚未确认

        val occluded = e.onResult(frame(listOf(chair), quality = FrameQuality.OCCLUDED))
        assertTrue(occluded.alerts.isEmpty())
        assertEquals(FrameQuality.OCCLUDED, occluded.frameQuality)
        assertNotNull(occluded.guidance.degraded)
        assertEquals(FrameQuality.OCCLUDED, occluded.guidance.degraded!!.quality)
        assertTrue(occluded.guidance.degraded!!.message.contains("遮挡"))

        // 画面恢复后需要重新累计 3 帧（防抖状态已被重置）
        assertTrue(e.onResult(frame(listOf(chair))).alerts.isEmpty())
        assertTrue(e.onResult(frame(listOf(chair))).alerts.isEmpty())
        val confirmed = e.onResult(frame(listOf(chair)))
        assertEquals(1, confirmed.alerts.size)
        assertNull(confirmed.guidance.degraded)
    }

    @Test
    fun cooldownSuppressesRepeatAnnouncementThenReannounces() {
        val e = engine(DecisionConfig(cooldownMs = 1000L, criticalCooldownMs = 300L))
        val door = det(label = ObstacleClass.DOOR, cx = 0.15f, distance = 3.0f) // LOW → 使用 cooldownMs=1000
        val announceTimes = mutableListOf<Long>()
        for (t in 0L..1500L step 100L) {
            nowMs = 100_000L + t
            val s = e.onResult(frame(listOf(door)))
            if (s.alerts.singleOrNull()?.shouldAnnounce == true) announceTimes.add(t)
        }
        // t=200ms 首次确认并播报；之后冷却 1000ms，t=1200ms 再次播报
        assertEquals(listOf(200L, 1200L), announceTimes)
    }

    @Test
    fun escalationBypassesCooldown() {
        val e = engine(DecisionConfig(cooldownMs = 5000L, criticalCooldownMs = 5000L))
        val announcedBands = mutableListOf<DistanceBand>()
        fun feed(distance: Float) {
            repeat(3) {
                nowMs += 50L
                val s = e.onResult(frame(listOf(det(cx = 0.5f, distance = distance))))
                val a = s.alerts.singleOrNull()
                if (a != null && a.shouldAnnounce) announcedBands.add(a.distanceBand)
            }
        }
        feed(2.5f) // FAR → LOW 首次播报
        feed(1.5f) // NEAR → HIGH 升级，冷却未到也必须立即播报
        feed(0.8f) // IMMINENT → CRITICAL 升级，立即播报
        feed(0.75f) // 仍 CRITICAL，冷却 5s 未到 → 不再播报
        assertEquals(listOf(DistanceBand.FAR, DistanceBand.NEAR, DistanceBand.IMMINENT), announcedBands)
    }

    @Test
    fun criticalCooldownIsShorterThanNormal() {
        val e = engine(DecisionConfig(cooldownMs = 5000L, criticalCooldownMs = 300L))
        val chair = det(cx = 0.5f, distance = 0.8f) // CRITICAL
        val times = mutableListOf<Long>()
        for (t in 0L..1000L step 100L) {
            nowMs = 100_000L + t
            val s = e.onResult(frame(listOf(chair)))
            if (s.alerts.singleOrNull()?.shouldAnnounce == true) times.add(t)
        }
        assertEquals(listOf(200L, 500L, 800L), times)
    }

    @Test
    fun suppressKeyHidesAlertUntilSuppressionExpires() {
        val e = engine()
        val chair = det(cx = 0.5f, distance = 1.5f)
        repeat(4) { e.onResult(frame(listOf(chair))) }
        val key = DecisionEngine.keyOf(ObstacleClass.CHAIR, "chair", HorizontalDirection.CENTER)
        assertEquals("CHAIR|chair|CENTER", key)
        // rawLabel 为空时该段为空串
        assertEquals("OTHER||LEFT", DecisionEngine.keyOf(ObstacleClass.OTHER, null, HorizontalDirection.LEFT))

        e.suppressKey(key, 5000L)
        val during = e.onResult(frame(listOf(chair)))
        assertTrue(during.alerts.isEmpty())
        assertEquals(listOf(key), during.suppressedKeys)

        nowMs += 5001L
        val after = e.onResult(frame(listOf(chair)))
        assertEquals(1, after.alerts.size)
        assertTrue(after.alerts[0].shouldAnnounce) // 抑制结束后视为新目标立即播报
        assertTrue(after.suppressedKeys.isEmpty())
    }

    @Test
    fun routeCueIsHeldBackWhileHighHazardPresentAndEmittedAfterClear() {
        val e = engine()
        val chair = det(cx = 0.5f, distance = 1.5f) // HIGH
        e.submitRouteCue(RouteCue(GuidanceCue.TURN_RIGHT))

        // 第 1 帧：椅子仅命中 1 帧尚未确认（无 HIGH 警报）→ 路线提示可以放行
        val first = e.onResult(frame(listOf(chair)))
        assertNotNull(first.guidance.routeCue)
        assertEquals(GuidanceCue.TURN_RIGHT, first.guidance.routeCue!!.cue.cue)
        assertFalse(first.guidance.routeCueHeldBack)

        // 第 2、3 帧：椅子被确认为 HIGH
        e.onResult(frame(listOf(chair)))
        val confirmed = e.onResult(frame(listOf(chair)))
        assertEquals(DangerLevel.HIGH, confirmed.alerts[0].dangerLevel)

        // 高危障碍存在期间送入终点提示：必须挂起，绝不与避障播报抢通道
        nowMs += 2100L
        e.submitRouteCue(RouteCue(GuidanceCue.ARRIVE, isFinal = true))
        val blocked = e.onResult(frame(listOf(chair)))
        assertNull(blocked.guidance.routeCue)
        assertTrue(blocked.guidance.routeCueHeldBack)

        // 目标开始丢失：3 帧滞回保持窗口内警报仍以 stale 形式存在 → 路线提示继续被压制
        repeat(3) {
            val held = e.onResult(frame(emptyList()))
            assertTrue(held.alerts.isNotEmpty() && held.alerts[0].stale)
            assertNull(held.guidance.routeCue)
            assertTrue(held.guidance.routeCueHeldBack)
        }
        // 第 4 帧丢失：轨迹释放、警报清空 → 挂起的路线提示立即放行
        val released = e.onResult(frame(emptyList()))
        assertTrue(released.alerts.isEmpty())
        assertNotNull(released.guidance.routeCue)
        assertEquals(GuidanceCue.ARRIVE, released.guidance.routeCue!!.cue.cue)
        assertTrue(released.guidance.routeCue!!.cue.isFinal)
        assertFalse(released.guidance.routeCueHeldBack)
    }

    @Test
    fun lowOnlyObstaclesDoNotBlockRouteCue() {
        val e = engine()
        val door = det(label = ObstacleClass.DOOR, cx = 0.15f, distance = 3.0f) // LOW
        repeat(3) { e.onResult(frame(listOf(door))) }
        nowMs += 2500L
        e.submitRouteCue(RouteCue(GuidanceCue.STRAIGHT))
        val s = e.onResult(frame(listOf(door)))
        assertEquals(DangerLevel.LOW, s.alerts.single().dangerLevel)
        assertNotNull(s.guidance.routeCue)
        assertEquals(GuidanceCue.STRAIGHT, s.guidance.routeCue!!.cue.cue)
    }

    @Test
    fun degradedFrameHoldsBackRouteCue() {
        val e = engine()
        e.submitRouteCue(RouteCue(GuidanceCue.SLIGHT_LEFT))
        val s = e.onResult(frame(emptyList(), quality = FrameQuality.TOO_DARK))
        assertNull(s.guidance.routeCue)
        assertTrue(s.guidance.routeCueHeldBack)
        assertEquals(FrameQuality.TOO_DARK, s.guidance.degraded!!.quality)

        // 画质恢复后，挂起的路线提示自动放行
        val ok = e.onResult(frame(emptyList()))
        assertNotNull(ok.guidance.routeCue)
        assertEquals(GuidanceCue.SLIGHT_LEFT, ok.guidance.routeCue!!.cue.cue)
    }

    @Test
    fun routeCueRespectsMinimumInterval() {
        val e = engine()
        e.submitRouteCue(RouteCue(GuidanceCue.STRAIGHT))
        val first = e.onResult(frame(emptyList()))
        assertNotNull(first.guidance.routeCue)

        e.submitRouteCue(RouteCue(GuidanceCue.TURN_RIGHT))
        nowMs += 500L
        assertNull(e.onResult(frame(emptyList())).guidance.routeCue) // 间隔不足 2000ms

        nowMs += 1600L
        val emitted = e.onResult(frame(emptyList()))
        assertNotNull(emitted.guidance.routeCue)
        assertEquals(GuidanceCue.TURN_RIGHT, emitted.guidance.routeCue!!.cue.cue)
        assertEquals(2, emitted.guidance.routeCue!!.sequence)
    }

    @Test
    fun alertPhraseReflectsDangerLevel() {
        val builder = { a: ObstacleAlert -> AlertPhraseBuilder.build(a, setOf(a.direction), nearbyObstruction = a.direction == HorizontalDirection.CENTER) }
        val crit = ObstacleAlert("k", ObstacleClass.STAIRS, HorizontalDirection.CENTER, 12, 0f, 0.8f, DistanceBand.IMMINENT, true, 0.9f, DangerLevel.CRITICAL, 0.9f, BoundingBox(0f, 0f, 1f, 1f), "", 1)
        val text = builder(crit)
        assertTrue(text.contains("危险"))
        assertTrue(text.contains("正前方疑似有台阶"))
        assertTrue(text.contains("0.8米"))
        assertTrue(text.contains("立即停下"))
        assertTrue(text.contains("注意脚下"))

        val low = crit.copy(label = ObstacleClass.DOOR, displayName = ObstacleClass.DOOR.displayName, direction = HorizontalDirection.RIGHT, dangerLevel = DangerLevel.LOW, distanceMeters = 3.0f, distanceBand = DistanceBand.FAR)
        assertTrue(builder(low).startsWith("镜头右前方疑似有门，较远，约3.0米"))
    }
}

class RouteGuidanceArbiterTest {

    private fun highAlert() = ObstacleAlert(
        key = "PERSON|CENTER", label = ObstacleClass.PERSON, direction = HorizontalDirection.CENTER, clockHour = 12,
        angleDegrees = 0f, distanceMeters = 1.5f, distanceBand = DistanceBand.NEAR, distanceFromDepth = true,
        confidence = 0.9f, dangerLevel = DangerLevel.HIGH, dangerScore = 0.8f, box = BoundingBox(0f, 0f, 1f, 1f),
        phrase = "p", trackId = 1,
    )

    @Test
    fun hazardBlocksPendingCueAndReleasesItLater() {
        val arbiter = RouteGuidanceArbiter(minIntervalMs = 1000L)
        arbiter.submit(RouteCue(GuidanceCue.TURN_RIGHT))
        assertNull(arbiter.onFrame(listOf(highAlert()), nowMs = 0L))
        assertTrue(arbiter.isHoldingBack)
        assertTrue(arbiter.hasPending)

        val emitted = arbiter.onFrame(emptyList(), nowMs = 500L)
        assertNotNull(emitted)
        assertEquals(GuidanceCue.TURN_RIGHT, emitted!!.cue.cue)
        assertEquals(1, emitted.sequence)
        assertFalse(arbiter.isHoldingBack)
        assertFalse(arbiter.hasPending)
    }

    @Test
    fun blockedFlagHoldsCue() {
        val arbiter = RouteGuidanceArbiter()
        arbiter.submit(RouteCue(GuidanceCue.ARRIVE, isFinal = true))
        assertNull(arbiter.onFrame(emptyList(), nowMs = 0L, blocked = true))
        assertTrue(arbiter.isHoldingBack)
    }

    @Test
    fun resetClearsPendingAndSequence() {
        val arbiter = RouteGuidanceArbiter(minIntervalMs = 100L)
        arbiter.submit(RouteCue(GuidanceCue.STRAIGHT))
        assertNotNull(arbiter.onFrame(emptyList(), nowMs = 0L))
        arbiter.reset()
        arbiter.submit(RouteCue(GuidanceCue.TURN_LEFT))
        val e = arbiter.onFrame(emptyList(), nowMs = 10L)
        assertNotNull(e)
        assertEquals(1, e!!.sequence)
    }
}
