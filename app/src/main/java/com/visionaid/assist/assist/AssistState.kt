package com.visionaid.assist.assist

import com.visionaid.assist.phone.motion.PhoneMotion
import com.visionaid.assist.settings.Contact
import com.visionaid.decision.DecisionSnapshot
import com.visionaid.feedback.QueueSnapshot
import com.visionaid.perception.PerceptionResult

/** 权限提示类型 */
enum class PermissionKind { CAMERA, MOTION, LOCATION_FOR_EMERGENCY, PERSONAL_MICROPHONE }

/** 权限说明弹窗数据（先说明用途、再触发系统授权） */
data class PermissionPrompt(
    val kind: PermissionKind,
    val title: String,
    val rationale: String,
    val permissions: List<String>,
)

/** 紧急求助界面状态机 */
sealed interface EmergencyUiState {
    data object Idle : EmergencyUiState

    /** 5 秒可取消倒计时（secondsLeft=0 表示正在汇总并发送） */
    data class Countdown(val secondsLeft: Int, val totalSeconds: Int) : EmergencyUiState

    /** 已发出（模拟发送或已打开系统拨号/短信） */
    data class Sent(
        val summaryText: String,
        val smsBody: String,
        val simulated: Boolean,
        val dispatched: Boolean,
    ) : EmergencyUiState

    /** 用户取消 */
    data class Cancelled(val reason: String) : EmergencyUiState
}

/** 路线引导演示状态（演示员视图展示） */
data class RouteUiState(
    val active: Boolean = false,
    val stepIndex: Int = 0,
    val totalSteps: Int = 0,
    val currentCuePhrase: String? = null,
    /** 当前是否有路线提示因高危障碍而挂起（避障优先） */
    val heldBack: Boolean = false,
    val completed: Boolean = false,
)

/**
 * 界面 / 演示员视图的完整状态快照（单一数据源 StateFlow）。
 */
data class AssistUiState(
    val loaded: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    val paused: Boolean = false,
    val muted: Boolean = false,
    val demoViewEnabled: Boolean = false,
    val simulateEmergency: Boolean = true,
    val speechRate: Float = 1.0f,
    val speechVolume: Float = 1.0f,
    val hapticIntensity: Float = 0.8f,
    val reminderRangeMeters: Float = 3.5f,
    val contacts: List<Contact> = emptyList(),
    /** 最新一帧感知输出（实时标注层绘制原始检测框 / 调试视图绘制原始检测框） */
    val frame: PerceptionResult? = null,
    /** 最新决策快照（调试视图绘制警报框 / 方位 / 危险等级） */
    val snapshot: DecisionSnapshot? = null,
    /** 非阻塞播报队列快照 */
    val queue: QueueSnapshot = QueueSnapshot(),
    val fps: Float = 0f,
    val latencyMs: Float = 0f,
    val modelStatus: String = "",
    val detectionUnavailable: Boolean = false,
    val phoneMotion: PhoneMotion = PhoneMotion.UNAVAILABLE,
    val motionPermissionRequired: Boolean = false,
    val unnamedCameraAheadObject: Boolean = false,
    val ttsStatus: String = "",
    val route: RouteUiState = RouteUiState(),
    val emergency: EmergencyUiState = EmergencyUiState.Idle,
    val permissionPrompt: PermissionPrompt? = null,
    val cameraPermissionGranted: Boolean = false,
    val locationPermissionGranted: Boolean = false,
    /** 最近事件日志（演示员视图展示，最新在前） */
    val eventLog: List<String> = emptyList(),
)
