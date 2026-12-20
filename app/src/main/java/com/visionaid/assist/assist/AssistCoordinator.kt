package com.visionaid.assist.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.visionaid.assist.phone.emergency.EmergencyMessenger
import com.visionaid.assist.phone.feedback.AndroidHapticSink
import com.visionaid.assist.phone.feedback.AndroidTtsSink
import com.visionaid.assist.phone.motion.AndroidPhoneMotionMonitor
import com.visionaid.assist.phone.motion.CameraAheadObjectMonitor
import com.visionaid.assist.phone.motion.PhoneMotion
import com.visionaid.assist.phone.motion.UNNAMED_CAMERA_AHEAD_WARNING
import com.visionaid.assist.phone.perception.PreviewAttachable
import com.visionaid.assist.phone.perception.TfliteObstacleDetector
import com.visionaid.assist.phone.personal.PersonalSessionController
import com.visionaid.assist.phone.route.RouteDemoScript
import com.visionaid.assist.settings.AppSettings
import com.visionaid.assist.settings.Contact
import com.visionaid.assist.settings.SettingsRepository
import com.visionaid.decision.AlertPhraseBuilder
import com.visionaid.decision.DangerLevel
import com.visionaid.decision.DecisionEngine
import com.visionaid.decision.ForwardPassageObservation
import com.visionaid.decision.GuidanceCue
import com.visionaid.decision.RouteCue
import com.visionaid.feedback.AnnouncementQueue
import com.visionaid.feedback.FeedbackPriority
import com.visionaid.feedback.HapticCommand
import com.visionaid.feedback.HapticPattern
import com.visionaid.feedback.HapticPolicy
import com.visionaid.feedback.HapticUrgency
import com.visionaid.feedback.SpeechRequest
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.PerceptionError
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.PerceptionSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * 应用总协调器（Presenter / ViewModel 角色）：
 * 把“感知源 → 决策引擎 → 播报队列 / 触觉 / 紧急求助 / 路线仲裁”串成完整闭环，
 * 并把全部状态收敛到一个 [StateFlow] 供 Compose 与演示员视图订阅。
 *
 * 说明：调度器统一为 Main.immediate（单线程串行），DecisionEngine 与 AnnouncementQueue
 * 均只在该线程被访问，避免并发问题；TTS 回调由 AndroidTtsSink 切回主线程。
 */
class AssistCoordinator internal constructor(
    context: Context,
    private val scope: CoroutineScope,
    private val settingsRepo: SettingsRepository,
    private val tts: AndroidTtsSink,
    private val queue: AnnouncementQueue,
    private val haptics: AndroidHapticSink,
    private val messenger: EmergencyMessenger,
    /** 实景摄像头感知源工厂（由 AppContainer 注入 CameraX 实现） */
    private val cameraSourceFactory: (LifecycleOwner, PreviewView?) -> PerceptionSource,
    personalDetectorProvider: () -> TfliteObstacleDetector,
    private val engine: DecisionEngine = DecisionEngine(),
    private val hapticPolicy: HapticPolicy = HapticPolicy(),
) {
    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(AssistUiState())
    val state: StateFlow<AssistUiState> = _state.asStateFlow()

    private var settings = AppSettings()
    private var firstLoadDone = false
    private var lifecycleOwner: LifecycleOwner? = null
    private var previewProvider: (() -> PreviewView?)? = null
    private var activeSource: PerceptionSource? = null
    private var lastPreview: PreviewView? = null
    internal val personal = PersonalSessionController(
        appContext, scope, personalDetectorProvider, queue, haptics,
        muted = { _state.value.muted }, intensity = { _state.value.hapticIntensity },
        owner = { lifecycleOwner }, preview = { previewProvider?.invoke() ?: lastPreview },
        requestMicrophone = ::requestPersonalMicrophone,
    )
    private var pausedBeforePersonal = false
    private val phoneMotionMonitor = AndroidPhoneMotionMonitor(appContext)
    private val cameraAheadMonitor = CameraAheadObjectMonitor()
    private var phoneMotionJob: Job? = null
    private val motionLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = startPhoneMotionIfVisible()
        override fun onStop(owner: LifecycleOwner) {
            stopPhoneMotion()
            personal.suspendCamera()
        }
    }

    private var emergencyJob: Job? = null
    private var emergencyReturnJob: Job? = null
    private var routeJob: Job? = null

    private var lastDegradedQuality: FrameQuality? = null
    private var lastDegradedAtMs = 0L
    private var failedDetectionFrames = 0
    private val speechSeq = AtomicLong(0)

    private var lastEmergencySmsBody: String = ""
    private var lastEmergencySummary: String = ""

    init {
        queue.onChange = { snap -> _state.update { it.copy(queue = snap) } }
        tts.onStatusChanged = { status -> _state.update { it.copy(ttsStatus = status) } }
        syncPermissionFlags()
        scope.launch {
            settingsRepo.settings.collect { s -> applySettings(s) }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 设置加载与应用
    // ---------------------------------------------------------------------------------------------

    private fun applySettings(s: AppSettings) {
        settings = s
        tts.speechRate = s.speechRate
        tts.volume = s.speechVolume
        engine.updateConfig(engine.currentConfig.copy(reminderRangeMeters = s.reminderRangeMeters))
        _state.update {
            it.copy(
                loaded = true,
                disclaimerAccepted = s.disclaimerAccepted,
                muted = s.muted,
                demoViewEnabled = s.demoViewEnabled,
                simulateEmergency = s.simulateEmergency,
                speechRate = s.speechRate,
                speechVolume = s.speechVolume,
                hapticIntensity = s.hapticIntensity,
                reminderRangeMeters = s.reminderRangeMeters,
                contacts = s.contacts,
                ttsStatus = tts.status,
            )
        }
        startPhoneMotionIfVisible()
        if (!firstLoadDone) {
            firstLoadDone = true
            if (s.disclaimerAccepted) {
                startCameraFlow()
            } else {
                queue.enqueue(
                    SpeechRequest(
                        id = nextUtteranceId(),
                        text = "安全免责声明。本应用是辅助避障演示工具，不能替代盲杖或导盲犬。出行时请始终以盲杖和自身判断为准。请阅读屏幕上的免责声明并点击同意。",
                        priority = FeedbackPriority.HIGH,
                        key = null,
                        createdAtMs = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    private fun nextUtteranceId(): String = "va-${speechSeq.incrementAndGet()}"

    // ---------------------------------------------------------------------------------------------
    // 生命周期宿主 / 预览控件挂载
    // ---------------------------------------------------------------------------------------------

    fun attachHost(owner: LifecycleOwner, previewProvider: () -> PreviewView?) {
        lifecycleOwner?.lifecycle?.removeObserver(motionLifecycleObserver)
        lifecycleOwner = owner
        this.previewProvider = previewProvider
        owner.lifecycle.addObserver(motionLifecycleObserver)
        if (firstLoadDone && settings.disclaimerAccepted && activeSource == null && !_state.value.paused && hasCameraPermission()) {
            startCameraSource()
        }
    }

    fun detachHost() {
        if (personal.active) {
            personal.close()
            _state.update { it.copy(paused = pausedBeforePersonal) }
        }
        stopSourceInternal()
        lifecycleOwner?.lifecycle?.removeObserver(motionLifecycleObserver)
        stopPhoneMotion()
        lifecycleOwner = null
        previewProvider = null
        lastPreview = null
    }

    private fun startPhoneMotionIfVisible() {
        if (personal.active || !settings.disclaimerAccepted || phoneMotionJob?.isActive == true ||
            lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != true
        ) return
        phoneMotionMonitor.start()
        _state.update { it.copy(motionPermissionRequired = phoneMotionMonitor.needsStepPermission) }
        phoneMotionJob = scope.launch {
            while (isActive) {
                val motion = phoneMotionMonitor.status()
                _state.update { it.copy(phoneMotion = motion) }
                delay(200L)
            }
        }
    }

    private fun stopPhoneMotion() {
        phoneMotionJob?.cancel()
        phoneMotionJob = null
        phoneMotionMonitor.stop()
        cameraAheadMonitor.resetObservation()
        _state.update { it.copy(phoneMotion = PhoneMotion.UNAVAILABLE, unnamedCameraAheadObject = false) }
    }

    /** Compose 侧 PreviewView 创建完成后回调 */
    fun onPreviewAttached(view: PreviewView) {
        lastPreview = view
        (activeSource as? PreviewAttachable)?.attachPreview(view)
        personal.attachPreview(view)
    }

    fun openPersonalItems() {
        val st = _state.value
        if (!st.disclaimerAccepted || st.emergency != EmergencyUiState.Idle || personal.active || st.permissionPrompt != null) return
        if (!hasCameraPermission()) {
            requestCameraPermission()
            return
        }
        pausedBeforePersonal = st.paused
        stopSourceInternal()
        stopPhoneMotion()
        routeJob?.cancel()
        routeJob = null
        engine.clearRouteCue()
        queue.stopAndClear()
        haptics.cancel()
        _state.update { it.copy(frame = null, snapshot = null, route = RouteUiState()) }
        personal.open()
    }

    fun closePersonalItems() {
        if (!personal.active) return
        personal.close()
        _state.update { it.copy(paused = pausedBeforePersonal, permissionPrompt = it.permissionPrompt?.takeUnless { p -> p.kind == PermissionKind.PERSONAL_MICROPHONE }) }
        startPhoneMotionIfVisible()
        if (!pausedBeforePersonal) startCameraFlow()
    }

    // ---------------------------------------------------------------------------------------------
    // 感知源管理
    // ---------------------------------------------------------------------------------------------

    private fun stopSourceInternal() {
        activeSource?.stop()
        activeSource = null
    }

    /** 启动实景避障：无相机权限则先走“透明说明 → 系统授权”，否则直接启动 CameraX 感知源 */
    private fun startCameraFlow() {
        if (!hasCameraPermission()) {
            requestCameraPermission()
        } else {
            startCameraSource()
        }
    }

    private fun startCameraSource() {
        if (personal.active) return
        val owner = lifecycleOwner
        if (owner == null) {
            // UI 尚未完成挂载，attachHost() 时会重试
            return
        }
        stopSourceInternal()
        engine.reset()
        hapticPolicy.reset()
        failedDetectionFrames = 0
        val preview = previewProvider?.invoke() ?: lastPreview
        val source = cameraSourceFactory(owner, preview)
        activeSource = source
        lastPreview = preview
        cameraAheadMonitor.resetObservation()
        _state.update {
            it.copy(paused = false, frame = null, snapshot = null, modelStatus = "相机启动中…", detectionUnavailable = false, unnamedCameraAheadObject = false)
        }
        source.start(
            onResult = { r -> scope.launch { if (activeSource === source) onPerception(r) } },
            onError = { e -> scope.launch { if (activeSource === source) onPerceptionError(e) } },
        )
    }

    private fun onPerceptionError(error: PerceptionError) {
        log("感知错误：${error.message}")
        _state.update { it.copy(modelStatus = error.message) }
        when (error) {
            is PerceptionError.PermissionDenied -> {
                stopSourceInternal()
                syncPermissionFlags()
                _state.update { it.copy(modelStatus = "未获得相机权限，无法进行实景检测") }
                speak(
                    "未获得相机权限，无法检测障碍物。请允许相机权限后重试。",
                    FeedbackPriority.HIGH,
                    key = null,
                    category = "system",
                )
            }
            is PerceptionError.CameraUnavailable -> {
                stopSourceInternal()
                _state.update { it.copy(detectionUnavailable = true, modelStatus = "相机不可用：${error.message}") }
                speak(
                    "相机不可用。${AlertPhraseBuilder.DETECTION_UNAVAILABLE}",
                    FeedbackPriority.HIGH,
                    key = null,
                    category = "system",
                )
            }
            else -> {
                speak("感知模块异常：${error.message}", FeedbackPriority.HIGH, category = "system")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 核心：每帧感知 → 决策 → 反馈
    // ---------------------------------------------------------------------------------------------

    private fun onPerception(result: PerceptionResult) {
        val st = _state.value
        if (!st.disclaimerAccepted || st.paused || personal.active) return

        if (result.detectionError != null) {
            failedDetectionFrames++
            val snapshot = engine.onResult(result)
            cameraAheadMonitor.resetObservation()
            _state.update {
                it.copy(
                    frame = result,
                    snapshot = snapshot,
                    modelStatus = result.modelStatus,
                    detectionUnavailable = true,
                    unnamedCameraAheadObject = false,
                    route = it.route.copy(heldBack = snapshot.guidance.routeCueHeldBack),
                )
            }
            if (failedDetectionFrames == 3) {
                log(result.detectionError.orEmpty())
                if (!st.muted) speak(AlertPhraseBuilder.DETECTION_UNAVAILABLE, FeedbackPriority.HIGH, key = "detection-unavailable", category = "system")
            }
            return
        }
        failedDetectionFrames = 0

        val nowWall = System.currentTimeMillis()
        val snapshot = engine.onResult(result)
        val top = snapshot.alerts.firstOrNull { !it.stale }
        val motion = phoneMotionMonitor.status()
        val announceCameraObject = cameraAheadMonitor.update(
            result, motion,
            obstacleAlertActive = top != null || st.muted || st.emergency != EmergencyUiState.Idle,
            nowMs = SystemClock.elapsedRealtime(),
        )
        val status = if (result.modelStatus.isNotEmpty()) result.modelStatus else st.modelStatus
        _state.update {
            it.copy(
                frame = result,
                snapshot = snapshot,
                fps = result.fps,
                latencyMs = result.inferenceLatencyMs,
                modelStatus = status,
                detectionUnavailable = false,
                phoneMotion = motion,
                unnamedCameraAheadObject = cameraAheadMonitor.objectConfirmed,
                route = it.route.copy(heldBack = snapshot.guidance.routeCueHeldBack),
            )
        }

        // ① 画质降级（遮挡 / 弱光 / 过曝 / 模糊）：独立通道提示，不产生障碍物警报
        val degraded = snapshot.guidance.degraded
        if (degraded != null) {
            if (!st.muted) {
                val changed = degraded.quality != lastDegradedQuality
                if (changed || nowWall - lastDegradedAtMs > 4000L) {
                    lastDegradedQuality = degraded.quality
                    lastDegradedAtMs = nowWall
                    speak(degraded.message, FeedbackPriority.HIGH, key = "degraded|${degraded.quality.name}", category = "alert")
                    log("画质降级：${degraded.quality.name} → ${degraded.message}")
                }
            }
            return
        }
        lastDegradedQuality = null

        // ② 静音状态：不产生任何自动播报与提示震动（紧急求助 / 用户主动操作仍可用）
        if (st.muted) return

        // ③ 触觉：仅对最危险一条警报给差异化节奏（内置节流，升级立即触发）
        if (top != null) {
            val cmd = hapticPolicy.onTopAlert(toUrgency(top.dangerLevel), top.key, _state.value.hapticIntensity, nowWall)
            if (cmd != null) haptics.perform(cmd)
        }

        // ④ 语音：本帧“应当播报”的最高优先级警报（冷却到期 / 距离升级 / 等级升级 / 新目标）
        val toAnnounce = snapshot.alerts.firstOrNull { it.shouldAnnounce }
        if (toAnnounce != null) {
            val priority = when (toAnnounce.dangerLevel) {
                DangerLevel.CRITICAL -> FeedbackPriority.CRITICAL
                DangerLevel.HIGH -> FeedbackPriority.HIGH
                DangerLevel.MEDIUM, DangerLevel.LOW -> FeedbackPriority.NORMAL
            }
            speak(toAnnounce.phrase, priority, key = toAnnounce.key, category = "alert")
        } else if (announceCameraObject) {
            haptics.perform(HapticCommand(HapticPattern.NOTICE_SINGLE, st.hapticIntensity))
            speak(UNNAMED_CAMERA_AHEAD_WARNING, FeedbackPriority.NORMAL, key = "camera-ahead-object", category = "alert")
        } else if (snapshot.guidance.announceForwardPassage) {
            speak(snapshot.guidance.forwardPassage.message, FeedbackPriority.NORMAL, key = "forward-observation", category = "alert")
        }

        // ⑤ 路线提示：已由决策层仲裁器保证只在无 HIGH/CRITICAL 障碍时放行；反馈层再用 LOW 优先级兜底
        snapshot.guidance.routeCue?.let { emission ->
            speak(emission.cue.phrase, FeedbackPriority.LOW, key = "route|${emission.sequence}", isRoute = true, category = "route")
            _state.update { it.copy(route = it.route.copy(currentCuePhrase = emission.cue.phrase, heldBack = false)) }
            log("路线提示放行：${emission.cue.phrase}")
        }
    }

    private fun toUrgency(level: DangerLevel): HapticUrgency = when (level) {
        DangerLevel.CRITICAL -> HapticUrgency.CRITICAL
        DangerLevel.HIGH -> HapticUrgency.HIGH
        DangerLevel.MEDIUM -> HapticUrgency.MEDIUM
        DangerLevel.LOW -> HapticUrgency.LOW
    }

    /**
     * 提交一条语音（非阻塞）。category 按系统、避障和路线演示区分日志。
     */
    private fun speak(
        text: String,
        priority: FeedbackPriority,
        key: String? = null,
        isRoute: Boolean = false,
        category: String = "system",
    ) {
        val request = SpeechRequest(
            id = nextUtteranceId(),
            text = text,
            priority = priority,
            key = key,
            isRouteGuidance = isRoute,
            createdAtMs = System.currentTimeMillis(),
        )
        val decision = queue.enqueue(request)
        when (decision.type) {
            com.visionaid.feedback.SpeechDecisionType.STARTED -> {
                log("播报[${priority.name}]：$text")
            }
            com.visionaid.feedback.SpeechDecisionType.PREEMPTED_CURRENT -> {
                log("播报抢占：${priority.name}『${text.take(16)}』打断『${decision.preempted?.text?.take(16) ?: ""}』")
            }
            com.visionaid.feedback.SpeechDecisionType.QUEUED -> log("播报排队[${priority.name}]：${text.take(18)}")
            com.visionaid.feedback.SpeechDecisionType.DROPPED_LOWER -> if (category == "route") log("路线提示被避障播报压制丢弃")
            com.visionaid.feedback.SpeechDecisionType.DROPPED_DUPLICATE -> Unit
        }
    }

    private fun log(message: String) {
        val line = "${SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())} $message"
        _state.update { it.copy(eventLog = (listOf(line) + it.eventLog).take(12)) }
    }

    // ---------------------------------------------------------------------------------------------
    // 免责声明
    // ---------------------------------------------------------------------------------------------

    fun acceptDisclaimer() {
        if (settings.disclaimerAccepted) return
        scope.launch {
            settingsRepo.update { it.copy(disclaimerAccepted = true) }
            log("已确认安全免责声明")
            startCameraFlow()
            speak(
                "免责声明已确认。已进入实景避障模式。单击重播，双击暂停，长按求助，上下滑动调语速，左滑切换提醒距离，右滑静音。",
                FeedbackPriority.HIGH,
                category = "system",
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 盲操作手势：单击 / 双击 / 长按 / 上下左右滑动
    // ---------------------------------------------------------------------------------------------

    /**
     * 单击：
     * - 倒计时中 → 取消紧急求助
     * - 求助结果展示中 → 关闭结果
     * - 正在播报某条警报时 → 快速静音纠错（立即停播 + 抑制该目标 15 秒）
     * - 空闲时 → 播报当前障碍与画质状态
     */
    fun onTap() {
        val st = _state.value
        when (val em = st.emergency) {
            is EmergencyUiState.Countdown -> {
                cancelEmergency("单击取消")
                return
            }
            is EmergencyUiState.Sent, is EmergencyUiState.Cancelled -> {
                dismissEmergency()
                return
            }
            EmergencyUiState.Idle -> Unit
        }
        if (!st.disclaimerAccepted) return
        val current = queue.snapshot().current
        val frameAgeNs = st.frame?.let { SystemClock.elapsedRealtimeNanos() - it.timestampNanos }
        val snapshot = st.snapshot.takeIf { frameAgeNs != null && frameAgeNs in 0L..1_000_000_000L }
        val liveAlerts = snapshot?.alerts.orEmpty().filterNot { it.stale }
        val speakingAlert = liveAlerts.firstOrNull { it.key == current?.key }
        if (speakingAlert != null && !st.muted) {
            // 快速静音纠错：立即停止当前播报，15 秒内不再提醒该目标
            queue.stopAndClear()
            engine.suppressKey(speakingAlert.key, MUTE_CORRECTION_MS)
            haptics.perform(HapticCommand(HapticPattern.DEBOUNCE_CANCEL, st.hapticIntensity))
            speak("已静音本条提示，十五秒内不再提醒这个目标", FeedbackPriority.NORMAL, key = null, category = "system")
            log("静音纠错：抑制 ${speakingAlert.key} ${MUTE_CORRECTION_MS / 1000} 秒")
        } else if (st.muted) {
            speak("当前处于静音状态，右滑可取消静音", FeedbackPriority.NORMAL, key = null, category = "system")
        } else {
            val text = when {
                st.paused -> "检测已暂停，${AlertPhraseBuilder.UNKNOWN_PASSAGE}。"
                st.detectionUnavailable || !st.cameraPermissionGranted -> AlertPhraseBuilder.DETECTION_UNAVAILABLE
                else -> snapshot?.guidance?.degraded?.message ?: liveAlerts.firstOrNull()?.phrase
                    ?: UNNAMED_CAMERA_AHEAD_WARNING.takeIf { snapshot != null && st.unnamedCameraAheadObject && phoneMotionMonitor.status() == PhoneMotion.STEP_PATTERN }
                    ?: (snapshot?.guidance?.forwardPassage ?: ForwardPassageObservation.UNCONFIRMED).message
            }
            speak(text, FeedbackPriority.NORMAL, key = null, category = "system")
        }
    }

    /** 双击：暂停 / 恢复检测 */
    fun onDoubleTap() {
        val st = _state.value
        if (!st.disclaimerAccepted) return
        if (st.emergency is EmergencyUiState.Countdown) return
        queue.stopAndClear()
        haptics.cancel()
        if (!st.paused) {
            engine.reset()
            hapticPolicy.reset()
            cameraAheadMonitor.resetObservation()
            _state.update { it.copy(paused = true, snapshot = null, unnamedCameraAheadObject = false) }
            speak("已暂停检测，双击恢复", FeedbackPriority.HIGH, key = null, category = "system")
            haptics.perform(HapticCommand(HapticPattern.ACTION_DOUBLE, st.hapticIntensity))
            log("检测已暂停")
        } else {
            engine.reset()
            hapticPolicy.reset()
            _state.update { it.copy(paused = false) }
            // 若此前因权限/相机错误没有活跃感知源，恢复检测时顺带重试启动
            if (activeSource == null) startCameraFlow()
            speak("已恢复检测", FeedbackPriority.HIGH, key = null, category = "system")
            haptics.perform(HapticCommand(HapticPattern.ACTION_DOUBLE, st.hapticIntensity))
            log("检测已恢复")
        }
    }

    /** 长按：触发紧急求助（倒计时中再次长按 = 取消） */
    fun onLongPress() {
        val st = _state.value
        if (!st.disclaimerAccepted) return
        if (personal.active) closePersonalItems()
        if (st.emergency is EmergencyUiState.Countdown) {
            cancelEmergency("再次长按取消")
        } else {
            startEmergency()
        }
    }

    /** 上滑：语速 +0.1（范围 0.6–1.8） */
    fun onSwipeUp() = adjustSpeechRate(+RATE_STEP)

    /** 下滑：语速 -0.1 */
    fun onSwipeDown() = adjustSpeechRate(-RATE_STEP)

    /** 左滑：循环切换提醒距离阈值（2.0 → 2.5 → 3.0 → 3.5 → 4.0 米 → 回到 2.0） */
    fun onSwipeLeft() = cycleReminderRange()

    /** 右滑：快速静音 / 取消静音 */
    fun onSwipeRight() = toggleMute()

    private fun cycleReminderRange() {
        val cur = settings.reminderRangeMeters
        val next = REMINDER_RANGE_STEPS.firstOrNull { it > cur + 0.01f } ?: REMINDER_RANGE_STEPS.first()
        scope.launch {
            settingsRepo.update { it.copy(reminderRangeMeters = next) }
            engine.updateConfig(engine.currentConfig.copy(reminderRangeMeters = next))
            speak("提醒距离${String.format(Locale.US, "%.1f", next)}米", FeedbackPriority.NORMAL, key = null, category = "system")
            haptics.perform(HapticCommand(HapticPattern.ACTION_ACK, _state.value.hapticIntensity))
            log("提醒距离阈值：${String.format(Locale.US, "%.1f", next)} 米（左滑/按钮）")
        }
    }

    private fun adjustSpeechRate(delta: Float) {
        scope.launch {
            val newRate = (((settings.speechRate + delta).coerceIn(0.6f, 1.8f)) * 10f).roundToInt() / 10f
            settingsRepo.update { it.copy(speechRate = newRate) }
            tts.speechRate = newRate
            speak("语速${String.format(Locale.US, "%.1f", newRate)}", FeedbackPriority.NORMAL, key = null, category = "system")
            haptics.perform(HapticCommand(HapticPattern.ACTION_ACK, _state.value.hapticIntensity))
            log("语速调整为 ${String.format(Locale.US, "%.1f", newRate)}")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 静音 / 路线演示 / 设置项
    // ---------------------------------------------------------------------------------------------

    fun toggleMute() = setMuted(!_state.value.muted)

    fun setMuted(muted: Boolean) {
        if (_state.value.muted == muted) return
        scope.launch {
            if (muted) {
                queue.stopAndClear()
                haptics.cancel()
            }
            settingsRepo.update { it.copy(muted = muted) }
            _state.update { it.copy(muted = muted) }
            speak(
                if (muted) "已静音，避障播报与提示震动已关闭，右滑可取消" else "已取消静音",
                FeedbackPriority.HIGH,
                key = null,
                category = "system",
            )
            haptics.perform(HapticCommand(HapticPattern.ACTION_DOUBLE, _state.value.hapticIntensity))
            log(if (muted) "静音开启" else "静音关闭")
        }
    }

    /** 演示两侧有物体而实际通行未知的室内场景。 */
    fun setRouteDemoEnabled(enabled: Boolean) {
        routeJob?.cancel()
        routeJob = null
        engine.clearRouteCue()
        if (!enabled) {
            _state.update { it.copy(route = RouteUiState()) }
            log("路线引导演示：关闭")
            return
        }
        val steps = RouteDemoScript.steps
        _state.update { it.copy(route = RouteUiState(active = true, stepIndex = 0, totalSteps = steps.size)) }
        log("路线引导演示：开始（共 ${steps.size} 步）")
        speak("路线引导演示开始", FeedbackPriority.NORMAL, key = null, category = "system")
        routeJob = scope.launch {
            for ((index, step) in steps.withIndex()) {
                delay(step.delayMs)
                if (!isActive) break
                _state.update { it.copy(route = it.route.copy(stepIndex = index + 1)) }
                engine.submitRouteCue(RouteCue(cue = step.cue, phrase = step.phrase, isFinal = step.isFinal))
                log(step.phrase)
                if (step.isFinal) {
                    delay(200L)
                    _state.update { it.copy(route = it.route.copy(completed = true)) }
                    log("路线引导演示：全部提示已送出")
                    break
                }
            }
            routeJob = null
        }
    }

    fun setDemoViewEnabled(enabled: Boolean) {
        scope.launch {
            settingsRepo.update { it.copy(demoViewEnabled = enabled) }
            _state.update { it.copy(demoViewEnabled = enabled) }
            log(if (enabled) "演示员视图：开启" else "演示员视图：关闭")
        }
    }

    fun setSimulateEmergency(enabled: Boolean) {
        scope.launch {
            settingsRepo.update { it.copy(simulateEmergency = enabled) }
            _state.update { it.copy(simulateEmergency = enabled) }
            log(if (enabled) "求助：模拟发送" else "求助：调用系统拨号与短信")
        }
    }

    fun setSpeechRate(rate: Float) {
        scope.launch {
            val r = (rate.coerceIn(0.6f, 1.8f) * 10f).roundToInt() / 10f
            settingsRepo.update { it.copy(speechRate = r) }
            tts.speechRate = r
        }
    }

    fun setSpeechVolume(volume: Float) {
        scope.launch {
            val v = (volume.coerceIn(0.3f, 1f) * 10f).roundToInt() / 10f
            settingsRepo.update { it.copy(speechVolume = v) }
            tts.volume = v
        }
    }

    fun setHapticIntensity(intensity: Float) {
        scope.launch {
            val i = (intensity.coerceIn(0.2f, 1f) * 10f).roundToInt() / 10f
            settingsRepo.update { it.copy(hapticIntensity = i) }
        }
    }

    fun setReminderRange(meters: Float) {
        scope.launch {
            val m = (meters.coerceIn(1.5f, 4f) * 2f).roundToInt() / 2f
            settingsRepo.update { it.copy(reminderRangeMeters = m) }
            engine.updateConfig(engine.currentConfig.copy(reminderRangeMeters = m))
            log("提醒距离阈值：${String.format(Locale.US, "%.1f", m)} 米")
        }
    }

    fun addContact(name: String, phone: String) {
        val n = name.trim()
        val p = phone.trim()
        if (n.isEmpty() || p.isEmpty()) return
        scope.launch {
            settingsRepo.update { it.copy(contacts = it.contacts + Contact(n, p)) }
            log("添加紧急联系人：$n")
        }
    }

    fun removeContact(index: Int) {
        scope.launch {
            settingsRepo.update { s -> s.copy(contacts = s.contacts.filterIndexed { i, _ -> i != index }) }
            log("删除紧急联系人 #${index + 1}")
        }
    }

    /** 设置页：试听当前语速 / 音量 */
    fun previewVoice() {
        val s = settings
        speak(
            "测试播报。当前语速${String.format(Locale.US, "%.1f", s.speechRate)}，提醒距离${String.format(Locale.US, "%.1f", s.reminderRangeMeters)}米。",
            FeedbackPriority.HIGH,
            key = null,
            category = "system",
        )
    }

    /** 设置页：测试震动强度（极近危险节奏） */
    fun previewHaptic() {
        haptics.perform(HapticCommand(HapticPattern.CRITICAL_PULSE, _state.value.hapticIntensity))
    }

    // ---------------------------------------------------------------------------------------------
    // 紧急求助（长按 / 演示按钮）：5 秒可取消倒计时 + 震动倒数 + 拨号与带位置摘要的短信
    // ---------------------------------------------------------------------------------------------

    private fun startEmergency() {
        emergencyJob?.cancel()
        emergencyReturnJob?.cancel()
        queue.stopAndClear()
        haptics.cancel()
        if (!hasLocationPermission()) requestLocationPermissionForEmergency()
        emergencyJob = scope.launch {
            val total = EMERGENCY_COUNTDOWN_SECONDS
            _state.update { it.copy(emergency = EmergencyUiState.Countdown(total, total)) }
            log("紧急求助：${total} 秒倒计时开始（单击任意位置取消）")
            speak("紧急求助将在${total}秒后发出，单击屏幕任意位置取消", FeedbackPriority.EMERGENCY, key = null, category = "system")
            for (s in total downTo 1) {
                _state.update { it.copy(emergency = EmergencyUiState.Countdown(s, total)) }
                haptics.perform(HapticCommand(HapticPattern.SOS_COUNTDOWN_TICK, 1.0f))
                if (s < total) speak("$s", FeedbackPriority.EMERGENCY, key = null, category = "system")
                delay(1000L)
            }
            _state.update { it.copy(emergency = EmergencyUiState.Countdown(0, total)) }
            val summary = messenger.buildSummary()
            val contacts = settings.contacts
            lastEmergencySummary = summary.text
            lastEmergencySmsBody = summary.smsBody
            if (settings.simulateEmergency) {
                _state.update {
                    it.copy(emergency = EmergencyUiState.Sent(summary.text, summary.smsBody, simulated = true, dispatched = true))
                }
                haptics.perform(HapticCommand(HapticPattern.SOS_SENT, 1.0f))
                speak("紧急求助已模拟发送给${contacts.size}位联系人", FeedbackPriority.EMERGENCY, key = null, category = "system")
                log("紧急求助：模拟发送完成 → ${contacts.joinToString { it.name }.ifEmpty { "（未配置联系人）" }}｜${summary.locationText}")
            } else {
                val first = contacts.firstOrNull()
                val dispatched = if (first != null) {
                    val a = messenger.openDialer(first.phone)
                    val b = messenger.openSms(first.phone, summary.smsBody)
                    a || b
                } else {
                    false
                }
                _state.update {
                    it.copy(emergency = EmergencyUiState.Sent(summary.text, summary.smsBody, simulated = false, dispatched = dispatched))
                }
                haptics.perform(HapticCommand(HapticPattern.SOS_SENT, 1.0f))
                speak(
                    if (dispatched) "已打开拨号盘和短信界面，请确认发出" else "未配置紧急联系人，请在设置中添加后再试",
                    FeedbackPriority.EMERGENCY,
                    key = null,
                    category = "system",
                )
                log("紧急求助：真实发送 dispatched=$dispatched → ${first?.name ?: "无联系人"}｜${summary.locationText}")
            }
            emergencyJob = null
        }
    }

    /** 取消求助倒计时（单击屏幕 / 取消按钮 / 再次长按） */
    fun cancelEmergency(reason: String = "用户取消") {
        if (_state.value.emergency !is EmergencyUiState.Countdown) return
        emergencyJob?.cancel()
        emergencyJob = null
        haptics.cancel()
        _state.update { it.copy(emergency = EmergencyUiState.Cancelled(reason)) }
        haptics.perform(HapticCommand(HapticPattern.ACTION_DOUBLE, _state.value.hapticIntensity))
        speak("已取消紧急求助", FeedbackPriority.EMERGENCY, key = null, category = "system")
        log("紧急求助取消：$reason")
        emergencyReturnJob?.cancel()
        emergencyReturnJob = scope.launch {
            delay(1200L)
            if (_state.value.emergency is EmergencyUiState.Cancelled) _state.update { it.copy(emergency = EmergencyUiState.Idle) }
        }
    }

    /** 关闭求助结果面板 */
    fun dismissEmergency() {
        if (_state.value.emergency is EmergencyUiState.Countdown) return
        _state.update { it.copy(emergency = EmergencyUiState.Idle) }
    }

    /** 求助结果面板：打开系统拨号盘（首位联系人） */
    fun emergencyDialFirst() {
        val c = settings.contacts.firstOrNull()
        if (c == null) {
            speak("未配置紧急联系人", FeedbackPriority.HIGH, key = null, category = "system")
            return
        }
        val ok = messenger.openDialer(c.phone)
        log("打开拨号盘（${c.name}）：${if (ok) "成功" else "失败"}")
        if (!ok) speak("无法打开拨号盘", FeedbackPriority.HIGH, key = null, category = "system")
    }

    /** 求助结果面板：打开系统短信应用并带入位置摘要（首位联系人） */
    fun emergencySmsFirst() {
        val c = settings.contacts.firstOrNull()
        if (c == null) {
            speak("未配置紧急联系人", FeedbackPriority.HIGH, key = null, category = "system")
            return
        }
        val body = lastEmergencySmsBody
        val ok = messenger.openSms(c.phone, body)
        log("打开短信应用（${c.name}）：${if (ok) "成功" else "失败"}")
        if (!ok) speak("无法打开短信应用", FeedbackPriority.HIGH, key = null, category = "system")
    }

    // ---------------------------------------------------------------------------------------------
    // 权限（最小化 + 透明语音说明）
    // ---------------------------------------------------------------------------------------------

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun syncPermissionFlags() {
        _state.update { it.copy(cameraPermissionGranted = hasCameraPermission(), locationPermissionGranted = hasLocationPermission()) }
    }

    private fun requestCameraPermission() {
        val prompt = PermissionPrompt(
            kind = PermissionKind.CAMERA,
            title = "需要相机权限",
            rationale = "实景避障检测需要使用摄像头，在手机本地实时识别障碍物。原始画面不会保存，也不会离开手机；本应用没有申请联网权限。",
            permissions = listOf(Manifest.permission.CAMERA),
        )
        _state.update { it.copy(permissionPrompt = prompt) }
        speak("${prompt.title}。${prompt.rationale}", FeedbackPriority.HIGH, key = null, category = "system")
    }

    /** 重新发起相机授权 / 启动检测（演示面板“申请相机权限”按钮、权限被拒后重试） */
    fun retryCameraStart() {
        if (!settings.disclaimerAccepted) return
        syncPermissionFlags()
        if (activeSource != null) {
            speak("相机检测正在运行", FeedbackPriority.NORMAL, key = null, category = "system")
            return
        }
        startCameraFlow()
    }

    private fun requestLocationPermissionForEmergency() {
        val prompt = PermissionPrompt(
            kind = PermissionKind.LOCATION_FOR_EMERGENCY,
            title = "求助时获取当前位置",
            rationale = "紧急求助短信需要附带您当前的位置。定位仅在您发起紧急求助时调用一次，平时完全不使用。",
            permissions = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
        _state.update { it.copy(permissionPrompt = prompt) }
    }

    fun requestMotionPermission() {
        if (!settings.disclaimerAccepted || !phoneMotionMonitor.needsStepPermission || _state.value.permissionPrompt != null) return
        val prompt = PermissionPrompt(
            kind = PermissionKind.MOTION,
            title = "启用步伐检测",
            rationale = "身体活动权限只用于在前台接收手机的步伐事件。应用不会保存步数或推断实际行进方向。相机避障可独立工作。",
            permissions = listOf(Manifest.permission.ACTIVITY_RECOGNITION),
        )
        _state.update { it.copy(permissionPrompt = prompt) }
        speak("${prompt.title}。${prompt.rationale}", FeedbackPriority.NORMAL, key = null, category = "system")
    }

    private fun requestPersonalMicrophone() {
        if (!personal.active || _state.value.permissionPrompt != null) return
        val prompt = PermissionPrompt(PermissionKind.PERSONAL_MICROPHONE, "启用离线语音输入",
            "麦克风仅在您主动说物品名称时启用。语音由手机端识别，也可以手动输入。",
            listOf(Manifest.permission.RECORD_AUDIO))
        _state.update { it.copy(permissionPrompt = prompt) }
    }

    /** 系统权限弹窗返回后调用 */
    fun onPermissionResult(kind: PermissionKind, granted: Boolean) {
        _state.update { it.copy(permissionPrompt = null) }
        syncPermissionFlags()
        when (kind) {
            PermissionKind.PERSONAL_MICROPHONE -> personal.microphonePermission(granted)
            PermissionKind.CAMERA -> {
                if (granted) {
                    log("相机权限：已授予")
                    _state.update { it.copy(paused = false, modelStatus = "相机启动中…") }
                    startCameraSource()
                    speak("相机权限已授予，开始检测障碍物", FeedbackPriority.HIGH, key = null, category = "system")
                } else {
                    log("相机权限：已拒绝")
                    _state.update { it.copy(modelStatus = "未获得相机权限，无法进行实景检测") }
                    speak(
                        "未获得相机权限，无法检测障碍物。请允许相机权限后重试。",
                        FeedbackPriority.HIGH,
                        key = null,
                        category = "system",
                    )
                }
            }
            PermissionKind.MOTION -> {
                stopPhoneMotion()
                startPhoneMotionIfVisible()
                log(if (granted) "身体活动权限：已授予" else "身体活动权限：未授予")
            }
            PermissionKind.LOCATION_FOR_EMERGENCY -> {
                log(if (granted) "定位权限：已授予" else "定位权限：已拒绝")
                speak(
                    if (granted) "已允许定位，求助时将附带当前位置" else "未允许定位，求助摘要将不包含位置",
                    FeedbackPriority.NORMAL,
                    key = null,
                    category = "system",
                )
            }
        }
    }

    /** 权限说明弹窗点击“暂不” */
    fun denyPermissionPrompt() {
        val prompt = _state.value.permissionPrompt ?: return
        onPermissionResult(prompt.kind, granted = false)
    }

    /** TextView / 演示面板直接展示用 */
    fun currentSettings(): AppSettings = settings

    companion object {
        const val EMERGENCY_COUNTDOWN_SECONDS = 5
        const val MUTE_CORRECTION_MS = 15_000L
        private const val RATE_STEP = 0.1f

        /** 左滑 / 按钮循环切换的提醒距离档位（米） */
        private val REMINDER_RANGE_STEPS = listOf(2.0f, 2.5f, 3.0f, 3.5f, 4.0f)
    }
}
