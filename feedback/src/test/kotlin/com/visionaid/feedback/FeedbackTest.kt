package com.visionaid.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 测试替身：手动控制“播报完成”时机，模拟真实 TTS 的异步回调 */
private class FakeSpeechSink : SpeechSink {
    private var speaking = false
    val spoken = mutableListOf<SpeechRequest>()
    var current: SpeechRequest? = null
        private set
    private var callback: ((String) -> Unit)? = null
    var stopCount = 0
        private set

    override val isSpeaking: Boolean get() = speaking

    override fun speak(request: SpeechRequest, onDone: (String) -> Unit) {
        spoken.add(request)
        current = request
        speaking = true
        callback = onDone
    }

    override fun stop() {
        stopCount++
        speaking = false
        current = null
    }

    /** 当前播报正常读完 */
    fun completeCurrent() {
        val c = current ?: return
        current = null
        speaking = false
        val cb = callback
        callback = null
        cb?.invoke(c.id)
    }

    /** 模拟迟到的旧播报回调（例如 stop 触发的 onStop 晚于新播报开始才到达） */
    fun completeWithStaleId(id: String) {
        callback?.invoke(id)
    }
}

private fun req(id: String, priority: FeedbackPriority, key: String? = null, route: Boolean = false, text: String = "text-$id") =
    SpeechRequest(id = id, text = text, priority = priority, key = key, isRouteGuidance = route)

class AnnouncementQueueTest {

    private var now = 10_000L

    @Test
    fun leavingPersonalModeCancelsOnlyItsPromptsAndEmergencyCanPreemptThem() {
        val (q, sink) = newQueue()
        q.enqueue(req("personal-a", FeedbackPriority.NORMAL, key = "personal:a"))
        q.enqueue(req("normal", FeedbackPriority.NORMAL, key = "normal"))
        q.enqueue(req("personal-b", FeedbackPriority.NORMAL, key = "personal:b"))
        q.cancelByKeyPrefix("personal:")
        assertEquals("normal", sink.current?.id)
        sink.completeCurrent()
        q.enqueue(req("personal-c", FeedbackPriority.NORMAL, key = "personal:c"))
        q.enqueue(req("sos", FeedbackPriority.CRITICAL, key = "sos"))
        q.cancelByKeyPrefix("personal:")
        assertEquals("sos", sink.current?.id)
        assertTrue(q.snapshot().pending.isEmpty())
    }

    private fun newQueue(
        sink: FakeSpeechSink = FakeSpeechSink(),
        config: QueueConfig = QueueConfig(),
    ): Pair<AnnouncementQueue, FakeSpeechSink> {
        val q = AnnouncementQueue(sink = sink, clockMs = { now }, config = config)
        return q to sink
    }

    @Test
    fun idleChannelStartsImmediately() {
        val (q, sink) = newQueue()
        val d = q.enqueue(req("a", FeedbackPriority.NORMAL))
        assertEquals(SpeechDecisionType.STARTED, d.type)
        assertEquals(listOf("a"), sink.spoken.map { it.id })
        assertEquals("a", q.snapshot().current?.id)
        assertEquals(1, q.snapshot().stats.started)
    }

    @Test
    fun higherPriorityPreemptsCurrentImmediately() {
        val (q, sink) = newQueue()
        q.enqueue(req("low", FeedbackPriority.NORMAL))
        val d = q.enqueue(req("crit", FeedbackPriority.CRITICAL))
        assertEquals(SpeechDecisionType.PREEMPTED_CURRENT, d.type)
        assertEquals("low", d.preempted?.id)
        assertEquals("crit", sink.current?.id)
        assertEquals("crit", q.snapshot().current?.id)
        assertEquals(1, q.snapshot().stats.preempted)
        assertEquals(1, sink.stopCount)
    }

    @Test
    fun lowerPriorityIsDroppedWhileBusy() {
        val (q, sink) = newQueue()
        q.enqueue(req("high", FeedbackPriority.HIGH))
        val d = q.enqueue(req("normal", FeedbackPriority.NORMAL))
        assertEquals(SpeechDecisionType.DROPPED_LOWER, d.type)
        assertTrue(q.snapshot().pending.isEmpty())
        assertEquals(listOf("high"), sink.spoken.map { it.id })
        assertEquals(1, q.snapshot().stats.dropped)
    }

    @Test
    fun routeGuidanceIsDroppedBehindHazardAnnouncement() {
        val (q, _) = newQueue()
        q.enqueue(req("hazard", FeedbackPriority.HIGH))
        val d = q.enqueue(req("route", FeedbackPriority.LOW, route = true))
        assertEquals(SpeechDecisionType.DROPPED_LOWER, d.type)
        assertTrue(q.snapshot().pending.isEmpty())
    }

    @Test
    fun equalPriorityIsQueuedAndPlayedAfterCompletion() {
        val (q, sink) = newQueue()
        q.enqueue(req("a", FeedbackPriority.NORMAL))
        val d = q.enqueue(req("b", FeedbackPriority.NORMAL))
        assertEquals(SpeechDecisionType.QUEUED, d.type)
        assertEquals(1, q.snapshot().pending.size)

        sink.completeCurrent()
        assertEquals(listOf("a", "b"), sink.spoken.map { it.id })
        assertEquals("b", q.snapshot().current?.id)
        assertTrue(q.snapshot().pending.isEmpty())

        sink.completeCurrent()
        assertNull(q.snapshot().current)
        assertEquals(2, q.snapshot().stats.completed)
    }

    @Test
    fun staleCompletionAfterPreemptionIsIgnored() {
        val (q, sink) = newQueue()
        q.enqueue(req("low", FeedbackPriority.NORMAL))
        q.enqueue(req("crit", FeedbackPriority.CRITICAL))
        // 旧播报的 onStop/onDone 晚到：id=low 与当前 crit 不匹配 → 忽略
        sink.completeWithStaleId("low")
        assertEquals("crit", q.snapshot().current?.id)
        sink.completeCurrent()
        assertNull(q.snapshot().current)
    }

    @Test
    fun duplicateKeyWithinDedupeWindowIsDropped() {
        val (q, sink) = newQueue()
        q.enqueue(req("a", FeedbackPriority.NORMAL, key = "CHAIR|CENTER"))
        sink.completeCurrent()

        now += 500
        val dup = q.enqueue(req("b", FeedbackPriority.NORMAL, key = "CHAIR|CENTER"))
        assertEquals(SpeechDecisionType.DROPPED_DUPLICATE, dup.type)

        now += 600 // 累计 1100ms > dedupeWindowMs(1000)
        val fresh = q.enqueue(req("c", FeedbackPriority.NORMAL, key = "CHAIR|CENTER"))
        assertEquals(SpeechDecisionType.STARTED, fresh.type)
        assertEquals(listOf("a", "c"), sink.spoken.map { it.id })
    }

    @Test
    fun hazardEscalationPreemptsEvenWithinDedupeWindow() {
        val (q, sink) = newQueue()
        val key = "CHAIR|chair|LEFT"
        q.enqueue(req("location", FeedbackPriority.NORMAL, key))
        now += 100
        val result = q.enqueue(req("stop", FeedbackPriority.HIGH, key))
        assertEquals(SpeechDecisionType.PREEMPTED_CURRENT, result.type)
        assertEquals("stop", sink.current?.id)
        assertEquals(SpeechDecisionType.DROPPED_DUPLICATE, q.enqueue(req("repeat", FeedbackPriority.HIGH, key)).type)
    }

    @Test
    fun pendingQueueIsBoundedAndKeepsNewest() {
        val (q, sink) = newQueue(config = QueueConfig(maxPending = 2))
        q.enqueue(req("cur", FeedbackPriority.NORMAL))
        assertEquals(SpeechDecisionType.QUEUED, q.enqueue(req("p1", FeedbackPriority.NORMAL)).type)
        assertEquals(SpeechDecisionType.QUEUED, q.enqueue(req("p2", FeedbackPriority.NORMAL)).type)
        assertEquals(SpeechDecisionType.QUEUED, q.enqueue(req("p3", FeedbackPriority.NORMAL)).type)
        // 丢弃最旧的等待项 p1，保留最新的 p2、p3
        assertEquals(listOf("p2", "p3"), q.snapshot().pending.map { it.id })

        sink.completeCurrent()
        assertEquals("p2", sink.current?.id)
        sink.completeCurrent()
        assertEquals("p3", sink.current?.id)
    }

    @Test
    fun expiredPendingMessageIsDropped() {
        val (q, sink) = newQueue(config = QueueConfig(pendingTtlMs = 1000L))
        q.enqueue(req("cur", FeedbackPriority.NORMAL))
        q.enqueue(req("old", FeedbackPriority.NORMAL))
        now += 1500
        sink.completeCurrent()
        assertNull(q.snapshot().current)
        assertEquals(listOf("cur"), sink.spoken.map { it.id })
        assertTrue(q.snapshot().stats.dropped >= 1)
    }

    @Test
    fun preemptionClearsOldPendingItems() {
        val (q, sink) = newQueue()
        q.enqueue(req("a", FeedbackPriority.NORMAL))
        q.enqueue(req("b", FeedbackPriority.NORMAL))
        val d = q.enqueue(req("crit", FeedbackPriority.CRITICAL))
        assertEquals(SpeechDecisionType.PREEMPTED_CURRENT, d.type)
        assertTrue(q.snapshot().pending.isEmpty())
        sink.completeCurrent()
        assertNull(q.snapshot().current)
        assertEquals(listOf("a", "crit"), sink.spoken.map { it.id })
    }

    @Test
    fun stopAndClearStopsSinkAndIgnoresLateCallback() {
        val (q, sink) = newQueue()
        q.enqueue(req("a", FeedbackPriority.HIGH))
        q.enqueue(req("b", FeedbackPriority.HIGH))
        q.stopAndClear()
        assertNull(q.snapshot().current)
        assertTrue(q.snapshot().pending.isEmpty())
        assertFalse(sink.isSpeaking)
        sink.completeWithStaleId("a")
        assertNull(q.snapshot().current)
    }

    @Test
    fun emergencyCanPreemptEverything() {
        val (q, sink) = newQueue()
        q.enqueue(req("crit", FeedbackPriority.CRITICAL))
        q.enqueue(req("sos", FeedbackPriority.EMERGENCY))
        assertEquals("sos", sink.current?.id)
        // 反过来：紧急求助播报期间，任何更低优先级都不能打断
        val d = q.enqueue(req("crit2", FeedbackPriority.CRITICAL))
        assertEquals(SpeechDecisionType.DROPPED_LOWER, d.type)
        assertEquals("sos", sink.current?.id)
    }

    @Test
    fun onChangeCallbackDeliversSnapshots() {
        val sink = FakeSpeechSink()
        val q = AnnouncementQueue(sink = sink, clockMs = { now })
        val snapshots = mutableListOf<QueueSnapshot>()
        q.onChange = { snapshots.add(it) }
        q.enqueue(req("a", FeedbackPriority.NORMAL))
        sink.completeCurrent()
        assertTrue(snapshots.size >= 2)
        assertEquals("a", snapshots.first().current?.id)
        assertNull(snapshots.last().current)
        assertEquals("a", snapshots.last().lastSpoken?.id)
    }

    @Test
    fun updateConfigTrimsPendingQueue() {
        val (q, _) = newQueue(config = QueueConfig(maxPending = 3))
        q.enqueue(req("cur", FeedbackPriority.NORMAL))
        q.enqueue(req("p1", FeedbackPriority.NORMAL))
        q.enqueue(req("p2", FeedbackPriority.NORMAL))
        q.enqueue(req("p3", FeedbackPriority.NORMAL))
        assertEquals(3, q.snapshot().pending.size)
        q.updateConfig(QueueConfig(maxPending = 1))
        assertEquals(listOf("p3"), q.snapshot().pending.map { it.id })
    }
}

class HapticPolicyTest {

    private var now = 50_000L
    private val policy = HapticPolicy(clockMs = { now }, minIntervalMs = 800L, criticalIntervalMs = 450L)

    @Test
    fun urgencyMapsToDifferentialPatterns() {
        assertEquals(HapticPattern.CRITICAL_PULSE, policy.map(HapticUrgency.CRITICAL, 1f)?.pattern)
        assertEquals(HapticPattern.WARNING_DOUBLE, policy.map(HapticUrgency.HIGH, 1f)?.pattern)
        assertEquals(HapticPattern.NOTICE_SINGLE, policy.map(HapticUrgency.MEDIUM, 1f)?.pattern)
        assertEquals(HapticPattern.ROUTE_TICK, policy.map(HapticUrgency.ROUTE, 1f)?.pattern)
        assertNull(policy.map(HapticUrgency.LOW, 1f))
    }

    @Test
    fun intensityIsScaledAndClamped() {
        val half = policy.map(HapticUrgency.CRITICAL, 0.5f)!!
        assertEquals(0.5f, half.intensity, 1e-4f)
        val veryWeak = policy.map(HapticUrgency.ROUTE, 0.01f)!!
        assertEquals(0.05f, veryWeak.intensity, 1e-4f)
        val over = policy.map(HapticUrgency.CRITICAL, 5f)!!
        assertEquals(1f, over.intensity, 1e-4f)
    }

    @Test
    fun sameTargetIsThrottledWithinInterval() {
        assertNotNull(policy.onTopAlert(HapticUrgency.CRITICAL, "PERSON|CENTER", 0.8f, nowMs = now))
        assertNull(policy.onTopAlert(HapticUrgency.CRITICAL, "PERSON|CENTER", 0.8f, nowMs = now + 200))
        assertNotNull(policy.onTopAlert(HapticUrgency.CRITICAL, "PERSON|CENTER", 0.8f, nowMs = now + 500))
    }

    @Test
    fun escalationFiresImmediatelyEvenWithinInterval() {
        assertNotNull(policy.onTopAlert(HapticUrgency.MEDIUM, "CHAIR|CENTER", 0.8f, nowMs = now))
        now += 100
        // 同一目标从 MEDIUM 升级到 HIGH → 不受节流限制，立即震动
        assertNotNull(policy.onTopAlert(HapticUrgency.HIGH, "CHAIR|CENTER", 0.8f, nowMs = now))
        now += 100
        // 继续升级到 CRITICAL → 再次立即触发
        assertNotNull(policy.onTopAlert(HapticUrgency.CRITICAL, "CHAIR|CENTER", 0.8f, nowMs = now))
    }

    @Test
    fun differentTargetFiresWithoutWaiting() {
        assertNotNull(policy.onTopAlert(HapticUrgency.HIGH, "PERSON|LEFT", 0.8f, nowMs = now))
        now += 100
        assertNotNull(policy.onTopAlert(HapticUrgency.HIGH, "VEHICLE|CENTER", 0.8f, nowMs = now))
    }

    @Test
    fun resetClearsThrottleState() {
        assertNotNull(policy.onTopAlert(HapticUrgency.HIGH, "PERSON|LEFT", 0.8f, nowMs = now))
        assertNull(policy.onTopAlert(HapticUrgency.HIGH, "PERSON|LEFT", 0.8f, nowMs = now + 100))
        policy.reset()
        assertNotNull(policy.onTopAlert(HapticUrgency.HIGH, "PERSON|LEFT", 0.8f, nowMs = now + 100))
    }
}
