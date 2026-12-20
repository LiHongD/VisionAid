package com.visionaid.assist

import com.visionaid.decision.DangerLevel
import com.visionaid.decision.DecisionConfig
import com.visionaid.decision.DecisionEngine
import com.visionaid.decision.DecisionSnapshot
import com.visionaid.decision.GuidanceCue
import com.visionaid.decision.RouteCue
import com.visionaid.feedback.AnnouncementQueue
import com.visionaid.feedback.FeedbackPriority
import com.visionaid.feedback.SpeechDecision
import com.visionaid.feedback.SpeechDecisionType
import com.visionaid.feedback.SpeechRequest
import com.visionaid.feedback.SpeechSink
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.ObstacleClass
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.SensorSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合成感知帧（替代原 Mock 场景，纯测试数据，不进入 App 产物）：
 * 用于在不依赖相机与模型权重的情况下，验证「感知输出 → 决策引擎 → 播报队列」整条端到端链路。
 */
private object SyntheticFrames {
    private const val W = 640
    private const val H = 480

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun box(cx: Float, bottom: Float, width: Float, height: Float): BoundingBox =
        BoundingBox(cx - width / 2f, bottom - height, cx + width / 2f, bottom).clamped()

    private fun result(
        tsMs: Long,
        detections: List<Detection>,
        quality: FrameQuality = FrameQuality.GOOD,
    ) = PerceptionResult(
        timestampNanos = tsMs * 1_000_000L,
        source = SensorSource.MONOCULAR_RGB,
        frameWidth = W,
        frameHeight = H,
        detections = detections,
        quality = quality,
        modelStatus = "TEST 合成帧",
    )

    fun empty(tsMs: Long) = result(tsMs, emptyList())

    /** 椅子正前接近：3.0m → 0.7m（6 秒线性），依次穿过 2m（HIGH）与 1m（CRITICAL） */
    fun chairApproach(t: Long): PerceptionResult {
        val p = (t % 6_000L) / 6_000f
        val d = lerp(3.0f, 0.70f, p)
        val det = Detection(
            label = ObstacleClass.CHAIR,
            confidence = lerp(0.62f, 0.92f, p),
            box = box(0.5f, 0.94f, lerp(0.18f, 0.40f, p), lerp(0.26f, 0.60f, p)),
            distanceMeters = d,
            rawLabel = "chair",
        )
        return result(t, listOf(det))
    }

    /** 行人 1.7m 处从右向左横穿（5 秒线性，中心 x：0.88 → 0.12） */
    fun personCross(t: Long): PerceptionResult {
        val p = (t.coerceIn(0L, 5_000L)) / 5_000f
        val x = lerp(0.88f, 0.12f, p)
        val det = Detection(
            label = ObstacleClass.PERSON,
            confidence = 0.88f,
            box = box(x, 0.96f, 0.20f, 0.46f),
            distanceMeters = 1.7f,
            rawLabel = "person",
        )
        return result(t, listOf(det))
    }

    /** 每 10 帧（1 秒）只闪 1 帧的单帧误检：永远无法连续 3 帧确认 */
    fun flicker(t: Long): PerceptionResult =
        if (t % 1_000L == 0L) {
            result(
                t,
                listOf(
                    Detection(
                        label = ObstacleClass.PERSON,
                        confidence = 0.80f,
                        box = box(0.5f, 0.95f, 0.20f, 0.45f),
                        distanceMeters = 1.4f,
                        rawLabel = "person",
                    ),
                ),
            )
        } else {
            result(t, emptyList())
        }

    /** 低置信噪声：前 2 秒置信度 0.30（被过滤），2 秒后恢复为 0.62（0.8m 极近椅子 → CRITICAL） */
    fun lowConfNoise(t: Long): PerceptionResult {
        val conf = if (t < 2_000L) 0.30f else 0.62f
        val det = Detection(
            label = ObstacleClass.CHAIR,
            confidence = conf,
            box = box(0.5f, 0.93f, 0.36f, 0.50f),
            distanceMeters = 0.8f,
            rawLabel = "chair",
        )
        return result(t, listOf(det))
    }

    fun occluded(t: Long) = result(t, emptyList(), FrameQuality.OCCLUDED)

    fun dark(t: Long) = result(t, emptyList(), FrameQuality.TOO_DARK)
}

/** 测试替身：可手动控制播报完成时机的 SpeechSink */
private class SimSpeechSink : SpeechSink {
    var current: SpeechRequest? = null
        private set
    private var cb: ((String) -> Unit)? = null
    val spoken = mutableListOf<SpeechRequest>()
    val interrupted = mutableListOf<SpeechRequest>()

    override val isSpeaking: Boolean get() = current != null

    override fun speak(request: SpeechRequest, onDone: (String) -> Unit) {
        spoken.add(request)
        current = request
        cb = onDone
    }

    override fun stop() {
        current?.let { interrupted.add(it) }
        current = null
    }

    fun complete() {
        val c = current ?: return
        current = null
        val f = cb
        cb = null
        f?.invoke(c.id)
    }
}

/**
 * 无 Android 依赖的“合成感知帧 → 决策 → 播报队列”端到端仿真：
 * 复刻 AssistCoordinator.onPerception 中的核心仲裁逻辑。
 */
private class PipelineHarness(
    private val config: DecisionConfig = DecisionConfig(),
    private val speakMs: Long = 1_500L,
) {
    var now = 1_000_000L
    val sink = SimSpeechSink()
    val queue = AnnouncementQueue(sink, clockMs = { now })
    val engine = DecisionEngine(config, clockMs = { now })
    val decisions = mutableListOf<SpeechDecision>()
    val firstAnnounceAt = HashMap<String, Long>()
    private var currentStartedAt = -1L
    val snapshots = mutableListOf<DecisionSnapshot>()

    private fun priorCheckAndTts(t: Long) {
        if (sink.current != null && currentStartedAt >= 0 && t - currentStartedAt >= speakMs) {
            sink.complete()
            currentStartedAt = if (sink.current != null) t else -1L
        }
    }

    /** 送入一帧并执行与生产代码一致的播报仲裁 */
    fun step(t: Long, result: PerceptionResult): DecisionSnapshot {
        now = 1_000_000L + t
        priorCheckAndTts(t)
        val snap = engine.onResult(result)
        snapshots.add(snap)
        if (snap.guidance.degraded == null) {
            snap.alerts.firstOrNull { it.shouldAnnounce }?.let { a ->
                val priority = when (a.dangerLevel) {
                    DangerLevel.CRITICAL -> FeedbackPriority.CRITICAL
                    DangerLevel.HIGH -> FeedbackPriority.HIGH
                    DangerLevel.MEDIUM, DangerLevel.LOW -> FeedbackPriority.NORMAL
                }
                val d = queue.enqueue(SpeechRequest("u$t", a.phrase, priority, a.key, createdAtMs = now), now)
                decisions.add(d)
                if (d.type == SpeechDecisionType.STARTED || d.type == SpeechDecisionType.PREEMPTED_CURRENT) {
                    currentStartedAt = t
                    firstAnnounceAt.putIfAbsent(a.key, t)
                }
            }
        }
        snap.guidance.routeCue?.let { e ->
            val d = queue.enqueue(
                SpeechRequest("r${e.sequence}", e.cue.phrase, FeedbackPriority.LOW, "route|${e.sequence}", isRouteGuidance = true, createdAtMs = now),
                now,
            )
            decisions.add(d)
            if (d.type == SpeechDecisionType.STARTED || d.type == SpeechDecisionType.PREEMPTED_CURRENT) currentStartedAt = t
        }
        return snap
    }

    fun run(durationMs: Long, frameAt: (Long) -> PerceptionResult): List<DecisionSnapshot> {
        val out = mutableListOf<DecisionSnapshot>()
        var t = 0L
        while (t <= durationMs) {
            out.add(step(t, frameAt(t)))
            t += 100L
        }
        return out
    }
}

class DecisionPipelineSimulationTest {

    @Test
    fun chairApproachEscalatesLowToHighToCriticalAndCriticalPreempts() {
        // TTS 朗读较慢（4 秒/条），确保升级播报到达时低优先级仍在播报 → 验证抢占
        val h = PipelineHarness(DecisionConfig(), speakMs = 4_000L)
        h.run(6_000L) { SyntheticFrames.chairApproach(it) }
        val texts = h.sink.spoken.map { it.text }

        val lowIdx = texts.indexOfFirst { it.contains("镜头正前方有障碍物，名称未确认，较远，约2.9米") }
        val highIdx = texts.indexOfFirst { it.startsWith("请先停下。镜头正前方疑似有椅子，较近") }
        val critIdx = texts.indexOfFirst { it.startsWith("危险，请立即停下。镜头正前方疑似有椅子，极近") }
        assertEquals("LOW 提示应在第 3 帧（t=200ms）首次确认", 200L, h.firstAnnounceAt["CHAIR|chair|CENTER"])
        assertTrue("应包含提示级播报：$texts", lowIdx >= 0)
        assertTrue("应包含警惕级播报：$texts", highIdx > lowIdx)
        assertTrue("应包含危险级播报：$texts", critIdx > highIdx)

        // 危险级播报抢占正在进行的警惕级播报
        val preemptDecisions = h.decisions.filter { it.type == SpeechDecisionType.PREEMPTED_CURRENT }
        assertTrue(preemptDecisions.isNotEmpty())
        val critPreempt = preemptDecisions.first { it.request.priority == FeedbackPriority.CRITICAL }
        assertEquals(FeedbackPriority.HIGH, critPreempt.preempted?.priority)
        assertTrue(critPreempt.preempted!!.text.startsWith("请先停下。镜头正前方疑似有椅子"))
        assertTrue(h.sink.interrupted.any { it.text.startsWith("请先停下。镜头正前方疑似有椅子") })
        assertTrue(h.queue.snapshot().stats.preempted >= 2)
        val critRequest = h.sink.spoken.last { it.text.contains("危险") }
        assertEquals(FeedbackPriority.CRITICAL, critRequest.priority)
    }

    @Test
    fun personCrossingAnnouncesRightThenCenterThenLeft() {
        val h = PipelineHarness(DecisionConfig(), speakMs = 300L)
        h.run(5_000L) { SyntheticFrames.personCross(it) }
        val texts = h.sink.spoken.map { it.text }
        val right = texts.indexOfFirst { it.contains("右前方疑似有行人") }
        val center = texts.indexOfFirst { it.contains("正前方疑似有行人") }
        val left = texts.indexOfFirst { it.contains("左前方疑似有行人") }
        assertTrue("右前方：$texts", right >= 0)
        assertTrue("正前方：$texts", center > right)
        assertTrue("左前方：$texts", left > center)
        assertTrue(h.sink.spoken.any { it.text.contains("右前方疑似有行人") && it.priority == FeedbackPriority.HIGH })
    }

    @Test
    fun flickerFalsePositivesAreNeverAnnounced() {
        val h = PipelineHarness(DecisionConfig(), speakMs = 300L)
        val snaps = h.run(3_000L) { SyntheticFrames.flicker(it) }
        assertTrue(h.sink.spoken.isEmpty())
        assertTrue(h.decisions.isEmpty())
        assertTrue(snaps.all { it.alerts.isEmpty() })
        assertTrue(snaps.sumOf { it.pendingDebounceCount } >= 3)
    }

    @Test
    fun lowConfidenceNoiseIsFilteredThenConfirmedAfterThreshold() {
        val h = PipelineHarness(DecisionConfig(), speakMs = 300L)
        val snaps = h.run(3_500L) { SyntheticFrames.lowConfNoise(it) }
        // 前 2 秒（t=0..1900，共 20 帧）全部被置信度阈值过滤，没有任何候选或警报
        val early = snaps.filter { it.timestampMs - 1_000_000L < 2_000L }
        assertEquals(20, early.size)
        assertTrue(early.all { it.alerts.isEmpty() && it.suppressedByConfidence == 1 && it.pendingDebounceCount == 0 })
        // 置信度恢复为 0.62 后，第 3 帧（t=2200ms）确认并播报极近危险（0.8m → CRITICAL）
        assertEquals(2_200L, h.firstAnnounceAt["CHAIR|chair|CENTER"])
        assertTrue(h.sink.spoken.first().text.contains("危险，请立即停下。镜头正前方有障碍物，名称未确认，极近，约0.8米"))
    }

    @Test
    fun occludedFramesOnlyTriggerDegradedPromptNeverObstacleAlerts() {
        val h = PipelineHarness(DecisionConfig(), speakMs = 300L)
        val snaps = h.run(2_500L) { SyntheticFrames.occluded(it) }
        assertTrue(snaps.all { it.frameQuality == FrameQuality.OCCLUDED })
        assertTrue(snaps.all { it.alerts.isEmpty() && it.guidance.degraded?.quality == FrameQuality.OCCLUDED })
        assertTrue(h.sink.spoken.isEmpty())
    }

    @Test
    fun darkFramesDegradeQuality() {
        val h = PipelineHarness(DecisionConfig(), speakMs = 300L)
        val snaps = h.run(1_000L) { SyntheticFrames.dark(it) }
        assertTrue(snaps.all { it.frameQuality == FrameQuality.TOO_DARK && it.guidance.degraded != null && it.alerts.isEmpty() })
    }

    @Test
    fun routeCueStaysBlockedWhileHazardPresentThenReleasedAfterClear() {
        // 第 1 帧（椅子尚未确认）时预置的 TURN_RIGHT 被放行
        val h = PipelineHarness(DecisionConfig(), speakMs = 300L)
        h.engine.submitRouteCue(RouteCue(GuidanceCue.TURN_RIGHT))
        val s0 = h.step(0L, SyntheticFrames.chairApproach(0L))
        assertEquals(GuidanceCue.TURN_RIGHT, s0.guidance.routeCue?.cue?.cue)

        // 整个 CHAIR_APPROACH（0..5900ms）期间始终有 HIGH/CRITICAL 椅子；在 t=3000 送入 ARRIVE
        var arriveSubmitted = false
        var arriveEmitted = false
        var t = 100L
        while (t < 6_000L) {
            if (t == 3_000L) {
                h.engine.submitRouteCue(RouteCue(GuidanceCue.ARRIVE, isFinal = true))
                arriveSubmitted = true
            }
            val snap = h.step(t, SyntheticFrames.chairApproach(t))
            if (snap.guidance.routeCue?.cue?.cue == GuidanceCue.ARRIVE) arriveEmitted = true
            if (arriveSubmitted && t == 5_900L) {
                assertFalse("高危障碍存在期间终点提示不得播出", arriveEmitted)
                assertTrue("终点提示应处于挂起状态", snap.guidance.routeCueHeldBack)
                assertEquals(DangerLevel.CRITICAL, snap.alerts.first().dangerLevel)
            }
            t += 100L
        }
        // 路障消失（送入空帧）：前 3 帧滞回保持（stale 警报）仍压制，第 4 帧释放并播出 ARRIVE
        val held = (1..3).map { i -> h.step(5_900L + i * 100L, SyntheticFrames.empty(5_900L + i * 100L)) }
        assertTrue("滞回保持期内路线提示应继续压制：${held.map { it.alerts.size }}", held.all { it.guidance.routeCue == null && it.alerts.all { a -> a.stale } })
        val released = h.step(6_300L, SyntheticFrames.empty(6_300L))
        assertEquals(GuidanceCue.ARRIVE, released.guidance.routeCue?.cue?.cue)
        assertFalse(released.guidance.routeCueHeldBack)
        val routeDecisions = h.decisions.filter { it.request.isRouteGuidance }
        assertTrue(routeDecisions.isNotEmpty() && routeDecisions.all { it.request.priority == FeedbackPriority.LOW })
    }
}
