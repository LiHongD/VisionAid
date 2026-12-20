package com.visionaid.assist.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visionaid.assist.assist.AssistCoordinator
import com.visionaid.assist.assist.AssistUiState
import com.visionaid.decision.ForwardPassageObservation
import com.visionaid.decision.AlertPhraseBuilder
import java.util.Locale

/**
 * 演示员控制面板（仅当“演示员视图”开启时显示）：
 * 提供快捷操作按钮、相机权限重试、路线演示开关、警报队列 / 播报队列 / 遥测 / 事件日志。
 * 盲操作用户无需看屏幕，所有能力都能通过全屏手势完成；本面板只是给演示员 / 评委观察与兜底操作。
 */
@Composable
fun DemoControlPanel(
    state: AssistUiState,
    coordinator: AssistCoordinator,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color(0xF5101216),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
        border = BorderStroke(1.dp, Color(0xFF2A3A44)),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 400.dp)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .semantics { contentDescription = "演示员控制面板" },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // —— 第 1 行：标题 + 设置 ——
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("演示员控制面板", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCCFF00), modifier = Modifier.semantics { heading() })
                Spacer(Modifier.weight(1f))
                if (state.disclaimerAccepted) {
                    OutlinedButton(
                        onClick = coordinator::openPersonalItems,
                        modifier = Modifier.sizeIn(minHeight = 48.dp).semantics { contentDescription = "找我的东西，打开离线物品库" },
                    ) { Text("找我的东西", fontSize = 12.sp, color = Color.White) }
                }
                OutlinedButton(
                    onClick = onOpenSettings,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 36.dp).semantics { contentDescription = "打开个性化设置" },
                ) { Text("设置", fontSize = 12.sp, color = Color.White) }
            }

            // —— 第 2 行：遥测 ——
            Text(
                text = "FPS ${fmt1(state.fps)} · 单帧 ${fmt1(state.latencyMs)}ms · 播报队列 当前${if (state.queue.current != null) 1 else 0}/等待${state.queue.pending.size} · 累计 开始${state.queue.stats.started} 抢占${state.queue.stats.preempted} 丢弃${state.queue.stats.dropped}",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF9EE7FF),
            )
            Text(
                text = "模型：${state.modelStatus.ifEmpty { "—" }} ｜ ${state.ttsStatus.ifEmpty { "TTS —" }}",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFB0BEC5),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // —— 第 3 行：快捷操作（手势的等价按钮，供演示员兜底）——
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton("当前提示", "听取当前提示（等同单击）") { coordinator.onTap() }
                SmallButton(if (state.paused) "恢复" else "暂停", if (state.paused) "恢复检测（等同双击）" else "暂停检测（等同双击）") { coordinator.onDoubleTap() }
                SmallButton(if (state.muted) "取消静音" else "静音", if (state.muted) "取消静音（等同右滑）" else "静音（等同右滑）") { coordinator.toggleMute() }
                SmallButton("提醒距离", "循环切换提醒距离阈值（等同左滑）") { coordinator.onSwipeLeft() }
                SmallButton("紧急求助", "触发紧急求助 5 秒倒计时（等同长按）") { coordinator.onLongPress() }
                if (!state.cameraPermissionGranted || state.modelStatus.startsWith("未获得相机权限") || state.modelStatus.startsWith("相机不可用")) {
                    SmallButton("申请相机权限", "重新发起相机授权或启动相机检测") { coordinator.retryCameraStart() }
                }
            }

            Text("镜头画面观察", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            PassageObservationStrip(state.snapshot?.guidance?.forwardPassage ?: ForwardPassageObservation.UNCONFIRMED)

            // —— 路线引导演示 ——
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("路线引导演示", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCCFF00))
                Switch(
                    checked = state.route.active,
                    onCheckedChange = { coordinator.setRouteDemoEnabled(it) },
                    modifier = Modifier.semantics { contentDescription = "路线引导演示开关" },
                )
                if (state.route.active) {
                    val status = buildString {
                        append("${state.route.stepIndex}/${state.route.totalSteps}")
                        if (state.route.completed) append(" · 演示结束")
                        if (state.route.heldBack) append(" · 高危避障优先，路线提示挂起")
                    }
                    Text(status, fontSize = 11.sp, color = if (state.route.heldBack) Color(0xFFFFD60A) else Color(0xFF9EE7FF))
                } else {
                    Text("模拟椅子与茶吧机之间的通行待确认场景", fontSize = 11.sp, color = Color(0xFF90A4AE))
                }
            }

            // —— 第 6 行：当前已确认警报（按危险等级排序）——
            val alerts = state.snapshot?.alerts.orEmpty()
            Text("警报排序（危险等级优先）", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCCFF00))
            if (alerts.isEmpty()) {
                Text("（无已确认警报）", fontSize = 11.sp, color = Color(0xFF90A4AE))
            } else {
                alerts.take(3).forEachIndexed { index, a ->
                    Text(
                        text = "${index + 1}. [${a.dangerLevel.label}] ${a.direction.phrase}·${AlertPhraseBuilder.reportableName(a.displayName, a.confidence)?.let { "疑似$it" } ?: "名称未确认"} ${a.clockHour}点 ${fmt1(a.distanceMeters)}m 置信${fmt2(a.confidence)} 分${fmt2(a.dangerScore)} ${if (a.distanceFromDepth) "深度" else "估算"}${if (a.shouldAnnounce) " ▶本帧播报" else ""}",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = dangerColor(a.dangerLevel),
                    )
                }
            }

            // —— 第 7 行：播报队列 ——
            Text("播报队列", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCCFF00))
            Text(
                text = "当前：${state.queue.current?.let { "[${it.priority.name}] ${it.text}" } ?: "空闲"}",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "等待：${state.queue.pending.joinToString("；") { "[${it.priority.name}] ${it.text.take(16)}" }.ifEmpty { "无" }}",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFB0BEC5),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            // —— 第 8 行：事件日志 ——
            Text("事件日志（最新在前）", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCCFF00))
            Text(
                text = state.eventLog.take(6).joinToString("\n").ifEmpty { "（暂无事件）" },
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF9AA0A6),
            )
        }
    }
}

@Composable
internal fun SmallButton(label: String, description: String = label, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        border = BorderStroke(1.dp, Color(0xFF4A5A64)),
        modifier = Modifier.heightIn(min = 36.dp).semantics { contentDescription = description },
    ) { Text(label, fontSize = 12.sp, color = Color.White, maxLines = 1) }
}

@Composable
internal fun ChoiceChip(label: String, selected: Boolean, desc: String = label, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .background(if (selected) Color(0xFF2A3300) else Color(0xFF1A1D22), RoundedCornerShape(16.dp))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Color(0xFFCCFF00) else Color(0xFF4A5A64),
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = desc
                role = Role.Tab
                stateDescription = if (selected) "已选中" else "未选中"
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(label, fontSize = 12.sp, color = if (selected) Color(0xFFEEFFAA) else Color(0xFFCFD8DC))
    }
}

private fun fmt1(v: Float): String = String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)
