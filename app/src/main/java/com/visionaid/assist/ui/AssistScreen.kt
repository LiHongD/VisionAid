package com.visionaid.assist.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visionaid.assist.assist.AssistCoordinator
import com.visionaid.assist.assist.AssistUiState
import com.visionaid.assist.assist.EmergencyUiState
import com.visionaid.assist.phone.motion.UNNAMED_CAMERA_AHEAD_WARNING
import com.visionaid.assist.phone.personal.PersonalPage
import com.visionaid.assist.phone.perception.RecognitionConfig
import com.visionaid.decision.AlertPhraseBuilder
import com.visionaid.decision.ForwardPassageObservation
import com.visionaid.perception.FrameQuality
import kotlin.math.abs

/**
 * 主界面：全屏盲操作画布。
 *
 * 层级（自底向上）：
 * 1. 背景：CameraX 实景预览（画面仅本地内存处理，不保存、不上传）
 * 2. 实时标注层：画面全标 601 类（框 + 中文名 + 置信度%，第二行小字为方位/钟点/距离）；
 *    语音预警分流（仅通行障碍带危险等级）；演示员视图开启时替换为信息更全的高对比度调试层；
 *    左下角性能 HUD（推理耗时 ms / 检测 FPS）默认开启，可由右上角「HUD」小按钮运行时切换（仅内存状态，不写设置）
 * 3. 盲操作手势热区：全屏热区（单击 / 双击 / 长按 / 上下左右滑动）+ 无障碍自定义操作
 * 4. 盲操作状态层：状态徽标 + 中央超大字“当前 / 最近播报”
 * 5. 演示员控制面板（仅调试视图开启时）
 * 6. 模态层：紧急求助倒计时 / 结果、权限说明、免责声明、设置面板
 */
@Composable
fun AssistScreen(coordinator: AssistCoordinator) {
    val state by coordinator.state.collectAsStateWithLifecycle()
    val personal by coordinator.personal.state.collectAsStateWithLifecycle()
    val personalActive = personal.page != PersonalPage.CLOSED
    val lifecycleOwner = LocalLifecycleOwner.current
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var requestingPermission by remember { mutableStateOf(false) }
    // 角落性能调试 HUD 开关：仅内存状态（默认开启），不写入设置持久化
    var showHud by remember { mutableStateOf(RecognitionConfig.SHOW_DEBUG_HUD) }
    BackHandler(enabled = personalActive && state.emergency == EmergencyUiState.Idle) { coordinator.closePersonalItems() }

    DisposableEffect(lifecycleOwner) {
        coordinator.attachHost(lifecycleOwner) { previewView }
        onDispose { coordinator.detachHost() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        requestingPermission = false
        val prompt = coordinator.state.value.permissionPrompt ?: return@rememberLauncherForActivityResult
        coordinator.onPermissionResult(prompt.kind, result.values.any { it })
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // 1) 背景层：CameraX 实景预览（唯一感知来源）
        CameraPreviewLayer(
            onViewReady = { view ->
                previewView = view
                coordinator.onPreviewAttached(view)
            },
        )

        if (personalActive) {
            PersonalItemsScreen(
                personal, coordinator.personal, coordinator::closePersonalItems, coordinator::onLongPress, state.demoViewEnabled,
            )
        } else {
            // 2) 实时标注层（始终显示：框 + 类别/名称 + 方位 + 距离 + 置信度；不拦截触摸）
            //    演示员视图开启时显示信息更全的高对比度调试层
            if (state.demoViewEnabled) {
                DebugOverlay(state, Modifier.fillMaxSize())
            } else {
                LiveAnnotationOverlay(state, Modifier.fillMaxSize(), showHud = showHud)
            }

            // 3) 全屏盲操作手势热区
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .blindGestures(coordinator)
                    .semantics {
                        contentDescription = "避障操作区。" +
                            "单击重播或静音本条，双击暂停或恢复检测，长按紧急求助，" +
                            "左滑切换提醒距离，右滑静音，上下滑动调节语速"
                        customActions = listOf(
                            CustomAccessibilityAction("听取当前提示") { coordinator.onTap(); true },
                            CustomAccessibilityAction(if (state.paused) "恢复检测" else "暂停检测") { coordinator.onDoubleTap(); true },
                            CustomAccessibilityAction("紧急求助") { coordinator.onLongPress(); true },
                            CustomAccessibilityAction("找我的东西") { coordinator.openPersonalItems(); true },
                            CustomAccessibilityAction("切换提醒距离") { coordinator.onSwipeLeft(); true },
                            CustomAccessibilityAction(if (state.muted) "取消静音" else "静音") { coordinator.toggleMute(); true },
                            CustomAccessibilityAction("加快语速") { coordinator.onSwipeUp(); true },
                            CustomAccessibilityAction("减慢语速") { coordinator.onSwipeDown(); true },
                        )
                    },
            )

            // 4) 盲操作状态层
            BlindStatusLayer(state, coordinator::requestMotionPermission)

            // 4.5) 右上角性能调试 HUD 小按钮（仅非演示员视图显示；点击切换左下角「推理 ms · 检测 FPS」HUD，仅内存状态）
            if (state.disclaimerAccepted && !state.demoViewEnabled) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 30.dp, end = 10.dp)
                        .sizeIn(minWidth = 48.dp, minHeight = 40.dp)
                        .background(if (showHud) Color(0xCC16240A) else Color(0x99000000), RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { showHud = !showHud }
                        .semantics {
                            contentDescription = if (showHud) "性能调试信息已开启，点击关闭" else "性能调试信息已关闭，点击开启"
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (showHud) "HUD开" else "HUD关",
                        color = if (showHud) Color(0xFFB2FF59) else Color(0xFFB0BEC5),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // 5) 演示员控制面板
            if (state.demoViewEnabled) {
                DemoControlPanel(
                    state = state,
                    coordinator = coordinator,
                    onOpenSettings = { settingsOpen = true },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            if (state.disclaimerAccepted && state.emergency == EmergencyUiState.Idle && !state.demoViewEnabled) {
                Button(
                    onClick = coordinator::openPersonalItems,
                    modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                        .padding(end = 12.dp, bottom = 124.dp)
                        .sizeIn(minHeight = 48.dp).semantics { contentDescription = "找我的东西，打开离线物品库" },
                ) { Text("找我的东西") }
            }
        }

        // 6) 紧急求助遮罩
        when (val em = state.emergency) {
            is EmergencyUiState.Countdown -> EmergencyCountdownOverlay(
                em = em,
                onCancel = { coordinator.cancelEmergency("点击取消按钮或屏幕") },
                modifier = Modifier.fillMaxSize(),
            )
            is EmergencyUiState.Sent -> EmergencyResultOverlay(
                em = em,
                onDial = { coordinator.emergencyDialFirst() },
                onSms = { coordinator.emergencySmsFirst() },
                onDone = { coordinator.dismissEmergency() },
                modifier = Modifier.fillMaxSize(),
            )
            else -> Unit
        }

        // 首次启动安全免责声明
        if (state.loaded && !state.disclaimerAccepted) {
            DisclaimerDialog(onAccept = { coordinator.acceptDisclaimer() })
        }

        // 权限透明说明
        val prompt = state.permissionPrompt
        if (prompt != null && !requestingPermission) {
            PermissionRationaleDialog(
                prompt = prompt,
                onAllow = {
                    requestingPermission = true
                    try {
                        permissionLauncher.launch(prompt.permissions.toTypedArray())
                    } catch (_: Throwable) {
                        requestingPermission = false
                        coordinator.onPermissionResult(prompt.kind, false)
                    }
                },
                onDeny = { coordinator.denyPermissionPrompt() },
            )
        }

        // 设置面板
        if (settingsOpen) {
            SettingsSheet(state = state, coordinator = coordinator, onDismiss = { settingsOpen = false })
        }
    }
}

/** 盲操作手势：单击 / 双击 / 长按 + 四向滑动（阈值 90dp） */
private fun Modifier.blindGestures(coordinator: AssistCoordinator): Modifier = this
    .pointerInput(coordinator) {
        detectTapGestures(
            onTap = { coordinator.onTap() },
            onDoubleTap = { coordinator.onDoubleTap() },
            onLongPress = { coordinator.onLongPress() },
        )
    }
    .pointerInput(coordinator) {
        val threshold = 90.dp.toPx()
        var total = Offset.Zero
        detectDragGestures(
            onDragStart = { total = Offset.Zero },
            onDrag = { change, dragAmount ->
                change.consume()
                total += dragAmount
            },
            onDragEnd = {
                val dx = total.x
                val dy = total.y
                when {
                    abs(dx) > abs(dy) && abs(dx) >= threshold -> if (dx < 0) coordinator.onSwipeLeft() else coordinator.onSwipeRight()
                    abs(dy) > abs(dx) && abs(dy) >= threshold -> if (dy < 0) coordinator.onSwipeUp() else coordinator.onSwipeDown()
                }
                total = Offset.Zero
            },
            onDragCancel = { total = Offset.Zero },
        )
    }

/** 实景预览层：CameraX PreviewView（画面仅用于本地预览与端侧分析，不保存） */
@Composable
private fun CameraPreviewLayer(onViewReady: (PreviewView) -> Unit) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                onViewReady(this)
            }
        },
    )
}

/** 盲操作最小状态层：顶部状态徽标 + 中央超大字当前 / 最近播报 */
@Composable
private fun BlindStatusLayer(state: AssistUiState, onEnableMotion: () -> Unit) {
    val guidance = state.snapshot?.guidance
    val passage = guidance?.forwardPassage ?: ForwardPassageObservation.UNCONFIRMED
    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 34.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                !state.cameraPermissionGranted -> StateBadge("未授权相机", Color(0xFFFF9500))
                state.detectionUnavailable -> StateBadge("识别不可用", Color(0xFFFF9500))
                else -> StateBadge("实景检测", Color(0xFF00E5FF))
            }
            if (state.paused) StateBadge("已暂停", Color(0xFFFF3B30))
            if (state.muted) StateBadge("已静音", Color(0xFFFF9500))
            if (state.route.active) {
                StateBadge(
                    text = if (state.route.heldBack) "路线提示·避障优先挂起" else "路线引导 ${state.route.stepIndex}/${state.route.totalSteps}",
                    color = if (state.route.heldBack) Color(0xFFFFD60A) else Color(0xFF64D2FF),
                )
            }
        }

        if (state.disclaimerAccepted && !state.paused) {
            val cameraReference = if (state.cameraPermissionGranted && !state.detectionUnavailable &&
                state.frame?.quality == FrameQuality.GOOD
            ) "镜头参考：画面正中" else "镜头参考不可用"
            val motionText = buildString {
                append("${state.phoneMotion.label} · 行进方向无法判断\n$cameraReference")
                guidance?.cameraSideCoverage?.let { append("\n${it.message} · 通行未确认") }
            }
            Row(
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 92.dp, start = 8.dp, end = 8.dp)
                    .background(Color(0xED191D24), RoundedCornerShape(8.dp)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(motionText, color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                if (state.motionPermissionRequired) {
                    Text("启用步伐检测", color = Color(0xFFFFD760), fontSize = 12.sp,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onEnableMotion).sizeIn(minHeight = 48.dp).padding(8.dp))
                }
            }
        }

        val centerText: String = when {
            !state.disclaimerAccepted -> ""
            state.emergency is EmergencyUiState.Countdown -> ""
            state.emergency is EmergencyUiState.Sent -> ""
            state.paused -> "已暂停检测\n双击恢复"
            state.detectionUnavailable -> AlertPhraseBuilder.DETECTION_UNAVAILABLE
            state.muted -> "已静音\n右滑取消静音"
            else -> guidance?.degraded?.message
                ?: state.snapshot?.alerts?.firstOrNull { !it.stale }?.phrase
                ?: UNNAMED_CAMERA_AHEAD_WARNING.takeIf { state.unnamedCameraAheadObject }
                ?: if (state.frame == null) "正在检测…" else passage.message
        }

        if (!state.demoViewEnabled && !state.paused && !state.detectionUnavailable &&
            passage != ForwardPassageObservation.UNCONFIRMED
        ) {
            PassageObservationStrip(
                passage,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 64.dp),
            )
        }
        if (centerText.isNotEmpty()) {
            val compact = state.demoViewEnabled || centerText.length > 28
            Text(
                text = centerText,
                color = Color.White,
                fontSize = if (compact) 28.sp else 38.sp,
                lineHeight = if (compact) 36.sp else 48.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = if (state.demoViewEnabled) 320.dp else 0.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "当前提示：$centerText"
                    },
            )
        }

        // 盲操作手势提示（视障用户可借 TalkBack 探索，看屏的演示员也可快速对照）
        Text(
            text = "单击 重播/静音纠错 · 双击 暂停/恢复 · 长按 紧急求助\n上下滑 语速 · 左滑 提醒距离 · 右滑 静音",
            color = Color(0xB3FFFFFF),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (state.demoViewEnabled) 0.dp else 10.dp, start = 12.dp, end = 12.dp),
        )
    }
}

/** 按画面方向排列的检测证据，中央始终标明通行未确认。 */
@Composable
internal fun PassageObservationStrip(passage: ForwardPassageObservation, modifier: Modifier = Modifier) {
    val sidesDetected = passage == ForwardPassageObservation.OBJECTS_ON_BOTH_SIDES
    val sideText = if (sidesDetected) "检出物体" else "未确认"
    val centerLabel = if (passage == ForwardPassageObservation.CENTER_OBJECT) "中央检出物体" else "前方"
    val labels = listOf("左侧\n$sideText", "$centerLabel\n通行未确认", "右侧\n$sideText")
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { index, label ->
            val center = index == 1
            Text(
                text = label,
                color = if (center) Color(0xFFFFD760) else Color.White,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f)
                    .background(if (center) Color(0xED312711) else Color(0xE81D2A32), RoundedCornerShape(6.dp))
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun StateBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(Color(0xCC000000), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
