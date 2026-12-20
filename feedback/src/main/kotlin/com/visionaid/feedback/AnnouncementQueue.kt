package com.visionaid.feedback

/**
 * 非阻塞播报队列（反馈层核心策略，纯 Kotlin，可单测）。
 *
 * 规则：
 * 1. 空闲 → 立即播报。
 * 2. 新请求优先级 **高于** 当前播报 → 立即打断当前播报（PREEMPTED_CURRENT），并清空等待队列。
 * 3. 新请求与当前播报 **同优先级** → 进入有界等待队列（上限 [QueueConfig.maxPending]，超出时丢弃最旧等待项）。
 * 4. 新请求优先级 **低于** 当前播报 → 直接丢弃（DROPPED_LOWER），绝不堆积造成“播报轰炸”。
 * 5. 同一去重 key 在 [QueueConfig.dedupeWindowMs] 内只接受更高优先级的更新。
 * 6. 当前播报完成后，取等待队列中最新且未过期（[QueueConfig.pendingTtlMs]）的一条继续播报。
 *
 * 说明：手机端 `SpeechSink` 为 Android TTS；眼镜端可替换为骨传导 / 空间音频通道。
 */
class AnnouncementQueue(
    private val sink: SpeechSink,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    config: QueueConfig = QueueConfig(),
) {
    private var config: QueueConfig = config
    private val pending = ArrayDeque<SpeechRequest>()
    private data class AcceptedPrompt(val atMs: Long, val priority: FeedbackPriority)
    private val lastAcceptedByKey = HashMap<String, AcceptedPrompt>()
    private var current: SpeechRequest? = null
    private var lastSpoken: SpeechRequest? = null
    private var started = 0
    private var preempted = 0
    private var completed = 0
    private var dropped = 0

    /** 队列状态变化回调（演示员视图刷新用）；在调用线程触发 */
    var onChange: ((QueueSnapshot) -> Unit)? = null

    fun updateConfig(newConfig: QueueConfig) {
        config = newConfig
        while (pending.size > config.maxPending) pending.removeFirst()
        notifyChange()
    }

    fun enqueue(request: SpeechRequest, nowMs: Long = clockMs()): SpeechDecision {
        val req = if (request.createdAtMs == 0L) request.copy(createdAtMs = nowMs) else request

        // 1. 去重：同一 key 在窗口内只接受一次
        if (req.key != null) {
            val last = lastAcceptedByKey[req.key]
            if (last != null && nowMs - last.atMs < config.dedupeWindowMs && req.priority.value <= last.priority.value) {
                dropped++
                return SpeechDecision(SpeechDecisionType.DROPPED_DUPLICATE, req)
            }
        }

        val cur = current

        // 2. 通道空闲 → 立即播报
        if (cur == null) {
            start(req, nowMs)
            return SpeechDecision(SpeechDecisionType.STARTED, req)
        }

        // 3. 更高优先级 → 立即打断
        if (req.priority.value > cur.priority.value) {
            recordAccepted(req, nowMs)
            current = req
            pending.clear() // 旧的等待项属于被打断的低优先级语境，一并作废
            lastSpoken = req
            started++
            preempted++
            sink.stop() // 旧播报的 onDone 回调会因 id 不匹配被忽略
            sink.speak(req) { id -> handleDone(id) }
            notifyChange()
            return SpeechDecision(SpeechDecisionType.PREEMPTED_CURRENT, req, preempted = cur)
        }

        // 4. 同优先级 → 进入有界等待队列（同 key 的旧等待项被新内容替换）
        if (req.priority.value == cur.priority.value) {
            if (req.key != null) pending.removeAll { it.key == req.key }
            while (pending.size >= config.maxPending) {
                pending.removeFirst()
                dropped++
            }
            recordAccepted(req, nowMs)
            pending.addLast(req)
            notifyChange()
            return SpeechDecision(SpeechDecisionType.QUEUED, req)
        }

        // 5. 低优先级 → 直接丢弃
        dropped++
        return SpeechDecision(SpeechDecisionType.DROPPED_LOWER, req)
    }

    /** 当前播报结束（或被打断 / 出错）回调 */
    private fun handleDone(utteranceId: String) {
        val cur = current ?: return
        if (cur.id != utteranceId) return // 已失效的旧播报回调，忽略
        current = null
        completed++
        val now = clockMs()
        while (pending.isNotEmpty()) {
            val next = pending.removeFirst()
            if (now - next.createdAtMs > config.pendingTtlMs) {
                dropped++
                continue
            }
            current = next
            lastSpoken = next
            started++
            sink.speak(next) { id -> handleDone(id) }
            break
        }
        notifyChange()
    }

    /** 立即停止当前播报并清空等待队列（暂停检测 / 静音 / 紧急求助接管时调用） */
    fun stopAndClear() {
        current = null
        pending.clear()
        sink.stop()
        notifyChange()
    }

    /** Removes one feature's prompts without interrupting emergency or other output. */
    fun cancelByKeyPrefix(prefix: String) {
        require(prefix.isNotEmpty())
        val removed = pending.removeAll { it.key?.startsWith(prefix) == true }
        val active = current
        if (active?.key?.startsWith(prefix) == true) {
            sink.stop()
            handleDone(active.id)
        } else if (removed) {
            notifyChange()
        }
    }

    /** 仅停止当前播报（等待队列保留），用于“重播”等场景不需要；保留给扩展 */
    fun stopCurrent() {
        val cur = current ?: return
        current = null
        sink.stop()
        handleDone(cur.id)
    }

    fun snapshot(): QueueSnapshot = QueueSnapshot(
        current = current,
        pending = pending.toList(),
        lastSpoken = lastSpoken,
        stats = QueueStats(started = started, preempted = preempted, completed = completed, dropped = dropped),
    )

    private fun start(req: SpeechRequest, nowMs: Long) {
        recordAccepted(req, nowMs)
        current = req
        lastSpoken = req
        started++
        sink.speak(req) { id -> handleDone(id) }
        notifyChange()
    }

    private fun recordAccepted(req: SpeechRequest, nowMs: Long) {
        if (req.key != null) lastAcceptedByKey[req.key] = AcceptedPrompt(nowMs, req.priority)
    }

    private fun notifyChange() {
        onChange?.invoke(snapshot())
    }
}
