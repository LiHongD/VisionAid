package com.visionaid.assist.phone.personal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.visionaid.assist.phone.feedback.AndroidHapticSink
import com.visionaid.assist.phone.perception.CameraXPerceptionSource
import com.visionaid.assist.phone.perception.TfliteObstacleDetector
import com.visionaid.decision.AlertPhraseBuilder
import com.visionaid.decision.AssistMode
import com.visionaid.decision.AssistModeGate
import com.visionaid.decision.AssistModeSession
import com.visionaid.decision.PersonalPoseHint
import com.visionaid.feedback.AnnouncementQueue
import com.visionaid.feedback.FeedbackPriority
import com.visionaid.feedback.HapticCommand
import com.visionaid.feedback.HapticPattern
import com.visionaid.feedback.SonarFeedbackController
import com.visionaid.feedback.SonarTarget
import com.visionaid.feedback.SpeechRequest
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.PersonalItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.math.abs

internal enum class PersonalPage { CLOSED, LIBRARY, NAME, ENROLL, SEARCH }

internal data class PersonalUiState(
    val page: PersonalPage = PersonalPage.CLOSED,
    val items: List<PersonalItem> = emptyList(),
    val name: String = "",
    val message: String = "",
    val listening: Boolean = false,
    val analysis: PersonalAnalysisUpdate? = null,
)

/** Main-thread owner of personal sessions. The obstacle coordinator retains permission and SOS ownership. */
internal class PersonalSessionController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val detector: () -> TfliteObstacleDetector,
    private val queue: AnnouncementQueue,
    private val haptics: AndroidHapticSink,
    private val muted: () -> Boolean,
    private val intensity: () -> Float,
    private val owner: () -> LifecycleOwner?,
    private val preview: () -> PreviewView?,
    private val requestMicrophone: () -> Unit,
) {
    private val config = PersonalSearchConfig
    private val repository = AndroidPersonalItemRepository(context)
    private val gate = AssistModeGate()
    private val pose = AndroidPersonalPose(context)
    private val microphone = OfflinePersonalSpeechRecognizer(context)
    private val feedback = SonarFeedbackController(config.SONAR)
    private val sonar = AndroidSonarSink()
    private val ui = MutableStateFlow(PersonalUiState())
    val state = ui.asStateFlow()
    val active: Boolean get() = gate.current.mode == AssistMode.PERSONAL_ITEM_SEARCH
    val voiceAvailable: Boolean get() = microphone.supported()

    private var camera: CameraXPerceptionSource? = null
    private var captureJob: Job? = null
    private var freshnessJob: Job? = null
    private var editing: PersonalItem? = null
    private var lastPromptMs = -config.PROMPT_INTERVAL_MS
    private var found = false
    private var centered = false
    private var lastHandHint: String? = null
    private var voiceForSearch = false

    fun open() = library("寻物模式。请停稳使用，实时避障已暂停。", announce = true)

    fun close() {
        gate.enter(AssistMode.OBSTACLE_ASSIST)
        release()
        editing = null
        ui.value = PersonalUiState()
    }

    fun suspendCamera() {
        if (active && (ui.value.page == PersonalPage.ENROLL || ui.value.page == PersonalPage.SEARCH || ui.value.listening)) {
            library("寻物已暂停。")
        }
    }

    fun attachPreview(view: PreviewView) { camera?.attachPreview(view) }

    fun library(message: String = "", announce: Boolean = false) {
        val token = changePage(PersonalPage.LIBRARY, message = message)
        editing = null
        if (announce) say(message)
        scope.launch {
            try {
                val items = repository.list()
                if (gate.isCurrent(token)) ui.update { it.copy(items = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (gate.isCurrent(token)) ui.update { it.copy(message = "无法读取本地物品库。") }
            }
        }
    }

    fun name(item: PersonalItem? = null) {
        changePage(PersonalPage.NAME, name = item?.name.orEmpty())
        editing = item
    }

    fun setName(value: String) { ui.update { it.copy(name = value.take(config.MAX_NAME_LENGTH)) } }

    fun delete(item: PersonalItem) {
        val token = gate.current
        scope.launch {
            try {
                repository.delete(item.id)
                if (gate.isCurrent(token)) library("已删除物品。", announce = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (gate.isCurrent(token)) ui.update { it.copy(message = "删除失败，请重试。") }
            }
        }
    }

    fun useVoice(search: Boolean) {
        if (!active || ui.value.listening) return
        if (!voiceAvailable) {
            ui.update { it.copy(message = "设备端语音识别不可用，请手动输入或从列表选择。") }
            return
        }
        voiceForSearch = search
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMicrophone()
        } else microphonePermission(true)
    }

    fun microphonePermission(granted: Boolean) {
        if (!active) return
        if (!granted) {
            ui.update { it.copy(message = "麦克风未授权，请手动输入或从列表选择。") }
            return
        }
        val token = gate.current
        val finding = voiceForSearch
        queue.cancelByKeyPrefix(PREFIX)
        ui.update { it.copy(listening = true, message = "正在离线听取物品名称…") }
        microphone.listen { phrases ->
            if (!gate.isCurrent(token)) return@listen
            ui.update { it.copy(listening = false) }
            if (phrases.isEmpty()) {
                ui.update { it.copy(message = "没有识别到名称，请重试或手动输入。") }
            } else if (!finding) {
                setName(phrases.first().trim())
                ui.update { it.copy(message = "请核对名称，再开始录入。") }
            } else {
                fun clean(value: String) = value.trim().lowercase()
                val names = phrases.flatMap { listOf(clean(it), clean(it.removePrefix("找").removePrefix("一下"))) }.toSet()
                val items = ui.value.items.filter { clean(it.name) in names }
                if (items.size == 1) search(items[0]) else ui.update { it.copy(message = "无法唯一匹配，请从列表选择。") }
            }
        }
    }

    fun enroll() {
        val name = ui.value.name.trim().take(config.MAX_NAME_LENGTH)
        if (ui.value.page != PersonalPage.NAME || name.isBlank()) return
        val previous = editing
        val intro = "请把物品拿在镜头前约三十厘米处，缓慢转动，听到提示音即完成。"
        val token = changePage(PersonalPage.ENROLL, name, intro)
        val instruction = say(intro)
        captureJob = scope.launch {
            if (instruction != null) {
                withTimeoutOrNull(9000L) {
                    while (queue.snapshot().let { snap -> snap.current?.id == instruction || snap.pending.any { it.id == instruction } }) delay(90L)
                }
            }
            if (!gate.isCurrent(token)) return@launch
            val firstFrame = CompletableDeferred<Unit>(coroutineContext[Job])
            lateinit var analyzer: PersonalCameraAnalysis
            analyzer = PersonalCameraAnalysis(context, detector, null) { update ->
                scope.launch updateFrame@{
                    if (!gate.isCurrent(token)) return@updateFrame
                    if (update.failure != null) {
                        library(update.failure, announce = true)
                        return@updateFrame
                    }
                    firstFrame.complete(Unit)
                    ui.update { it.copy(analysis = update) }
                    poseHint()
                    if (update.samples >= config.MAX_TEMPLATES) finishCapture(token, analyzer, name, previous)
                }
            }
            if (!startCamera(token, analyzer)) return@launch
            if (withTimeoutOrNull(config.CAMERA_START_TIMEOUT_MS) { firstFrame.await(); true } != true) {
                if (gate.isCurrent(token)) library("未收到相机画面，请重试。", announce = true)
                return@launch
            }
            if (!muted()) sonar.play(510f, .18f)
            ui.update { it.copy(message = "正在采集，请缓慢转动物品。") }
            delay(config.ENROLL_MS)
            finishCapture(token, analyzer, name, previous)
        }
    }

    private fun finishCapture(token: AssistModeSession, analyzer: PersonalCameraAnalysis, name: String, previous: PersonalItem?) {
        if (!gate.isCurrent(token) || ui.value.page != PersonalPage.ENROLL) return
        val saving = changePage(PersonalPage.LIBRARY, message = "正在保存…")
        scope.launch {
            try {
                val saved = withContext(Dispatchers.Default) {
                    analyzer.complete(previous?.id ?: UUID.randomUUID().toString(), name, previous?.createdAt ?: System.currentTimeMillis())
                }
                if (!gate.isCurrent(saving)) return@launch
                if (saved != null) {
                    repository.save(saved)
                    if (!gate.isCurrent(saving)) return@launch
                    library("录入完成，已保存 ${saved.templates.size} 个视角。", announce = true)
                    if (!muted()) {
                        sonar.play(780f, .22f)
                        haptics.perform(HapticCommand(HapticPattern.ACTION_DOUBLE, intensity()))
                    }
                } else {
                    library("不同视角不足八个。请换角度、换背景后重新录入。", announce = true)
                    if (!muted()) haptics.perform(HapticCommand(HapticPattern.ERROR, intensity()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (gate.isCurrent(saving)) library("保存失败，已有记录仍在。", announce = true)
            }
        }
    }

    fun search(item: PersonalItem) {
        val token = changePage(PersonalPage.SEARCH, item.name, "正在寻找。请保持站稳。")
        say("开始寻找，请保持站稳。")
        val analyzer = PersonalCameraAnalysis(context, detector, item) { update ->
            scope.launch { if (gate.isCurrent(token)) onSearchFrame(update) }
        }
        if (startCamera(token, analyzer)) {
            freshnessJob = scope.launch {
                val startAt = SystemClock.elapsedRealtime()
                var receivedFrame = false
                while (gate.isCurrent(token)) {
                    val analysis = ui.value.analysis
                    receivedFrame = receivedFrame || analysis != null
                    if (!receivedFrame && SystemClock.elapsedRealtime() - startAt > config.CAMERA_START_TIMEOUT_MS) {
                        library("未收到相机画面，请重试。", announce = true)
                        return@launch
                    }
                    if (analysis != null && SystemClock.elapsedRealtime() - analysis.atMs > config.MAX_FRAME_AGE_MS) {
                        ui.update { it.copy(analysis = null, message = "画面暂不可用，目标尚未确认。") }
                        feedback.reset()
                        found = false
                        centered = false
                    }
                    delay(250L)
                }
            }
        }
    }

    private fun startCamera(token: AssistModeSession, analysis: PersonalCameraAnalysis): Boolean {
        val lifecycleOwner = owner()
        if (lifecycleOwner == null) { library("相机界面未就绪。"); return false }
        val source = CameraXPerceptionSource(context, lifecycleOwner, preview(), detector, privateAnalyzer = analysis)
        camera = source
        pose.start()
        source.start(onResult = {}, onError = { error ->
            scope.launch { if (gate.isCurrent(token)) library("相机无法用于寻物。${error.message}", announce = true) }
        })
        return true
    }

    private fun onSearchFrame(update: PersonalAnalysisUpdate) {
        if (update.failure != null) { library(update.failure, announce = true); return }
        if (SystemClock.elapsedRealtime() - update.atMs > config.MAX_FRAME_AGE_MS) return
        val lock = update.match?.takeIf { it.fresh }
        val modeText = when {
            update.quality != FrameQuality.GOOD -> "镜头画质不足，目标尚未确认。"
            lock?.match?.detectedObject != null -> "相似目标在${direction(lock.match.region)}。"
            lock != null -> "画面${direction(lock.match.region)}区域有相似画面，物品位置待确认。"
            else -> "正在寻找，目标尚未确认。"
        }
        ui.update { it.copy(analysis = update, message = modeText) }
        if (lock == null) {
            if (update.match == null) { found = false; centered = false; lastHandHint = null }
            if (update.match != null) return // Visual hold is never used for guidance.
            if (update.quality != FrameQuality.GOOD) {
                prompt(AlertPhraseBuilder.degradedMessage(update.quality)); return
            }
        } else {
            val box = lock.match.region
            val localized = lock.match.detectedObject != null
            val discovery = if (localized) "检测到相似物品，在画面${direction(box)}。" + cameraAdjustment(box)
                else "画面${direction(box)}区域有相似特征，物品位置待确认。"
            if (!found && prompt(discovery)) found = true
            val nearCenter = localized && box.area >= config.CLOSE_IMAGE_AREA && abs(box.centerX - .5f) < config.CENTER_TOLERANCE &&
                abs(box.centerY - .5f) < config.CENTER_TOLERANCE
            if (!nearCenter) centered = false
            if (found && nearCenter && !centered && prompt("目标已居中，请先确认周围再取物。")) centered = true
            val handText = update.hand?.let { relativeHand(it, box) }
            if (handText == null) lastHandHint = null
            else if (handText != lastHandHint && prompt(handText)) lastHandHint = handText
        }
        poseHint()
        if (muted() || queue.snapshot().current != null) return
        val target = lock?.match?.let {
            SonarTarget(it.region.centerX - .5f, it.region.centerY - .5f, it.detectedObject?.area ?: 0f)
        }
        val pulse = feedback.tick(SystemClock.elapsedRealtime(), target) ?: return
        sonar.play(pulse.frequencyHz, pulse.volume)
        haptics.personalPulse(pulse.vibration * intensity())
    }

    private fun direction(box: BoundingBox): String {
        val x = box.centerX - .5f
        val y = box.centerY - .5f
        val horizontal = when { x < -config.CENTER_TOLERANCE -> "左"; x > config.CENTER_TOLERANCE -> "右"; else -> "" }
        val vertical = when { y < -config.CENTER_TOLERANCE -> "上"; y > config.CENTER_TOLERANCE -> "下"; else -> "" }
        return if (horizontal.isEmpty() && vertical.isEmpty()) "中央" else "$horizontal${vertical}方"
    }

    private fun cameraAdjustment(box: BoundingBox): String {
        val direction = direction(box)
        return if (direction == "中央") "" else "请把手机镜头慢慢朝${direction}调整。"
    }

    private fun relativeHand(hand: BoundingBox, target: BoundingBox): String? = when {
        hand.centerX < target.centerX - config.HAND_TOLERANCE -> "画面中，手在目标左侧。"
        hand.centerX > target.centerX + config.HAND_TOLERANCE -> "画面中，手在目标右侧。"
        hand.centerY < target.centerY - config.HAND_TOLERANCE -> "画面中，手在目标上方。"
        hand.centerY > target.centerY + config.HAND_TOLERANCE -> "画面中，手在目标下方。"
        else -> null
    }

    private fun poseHint() {
        when (pose.hint()) {
            PersonalPoseHint.MOVE_SLOWER -> prompt("手机移动慢一点。")
            PersonalPoseHint.LEVEL_PHONE -> prompt("请把手机稍微端平。")
            null -> Unit
        }
    }

    private fun prompt(text: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (muted() || queue.snapshot().current != null || now - lastPromptMs < config.PROMPT_INTERVAL_MS) return false
        lastPromptMs = now
        return say(text) != null
    }

    private fun say(text: String): String? {
        if (muted() || text.isBlank()) return null
        val id = "$PREFIX${UUID.randomUUID()}"
        queue.enqueue(SpeechRequest(id, text, FeedbackPriority.NORMAL, key = id, offlineVoiceOnly = true))
        return id
    }

    private fun changePage(page: PersonalPage, name: String = "", message: String = ""): AssistModeSession {
        val token = gate.enter(AssistMode.PERSONAL_ITEM_SEARCH)
        release()
        ui.update { it.copy(page = page, name = name, message = message, listening = false, analysis = null) }
        return token
    }

    private fun release() {
        captureJob?.cancel()
        captureJob = null
        freshnessJob?.cancel()
        freshnessJob = null
        camera?.stop()
        camera = null
        microphone.close()
        pose.stop()
        sonar.close()
        haptics.cancel()
        queue.cancelByKeyPrefix(PREFIX)
        feedback.reset()
        lastPromptMs = -config.PROMPT_INTERVAL_MS
        found = false
        centered = false
        lastHandHint = null
    }

    private companion object { const val PREFIX = "personal:" }
}
