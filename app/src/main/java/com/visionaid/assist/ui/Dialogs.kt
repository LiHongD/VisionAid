package com.visionaid.assist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visionaid.assist.assist.EmergencyUiState
import com.visionaid.assist.assist.PermissionPrompt

/** 首次启动：安全免责声明（必须点击同意，同时由 TTS 朗读） */
@Composable
fun DisclaimerDialog(onAccept: () -> Unit) {
    AlertDialog(
        onDismissRequest = { /* 必须明确确认，不允许点击外部关闭 */ },
        containerColor = Color(0xFF141414),
        titleContentColor = Color(0xFFFFD60A),
        textContentColor = Color(0xFFE8E8E8),
        title = { Text("安全免责声明（请务必阅读）", fontWeight = FontWeight.Bold, fontSize = 20.sp) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "1. 本应用是“视障避障手机端 App Demo”，仅用于验证核心避障与盲操作交互，属于辅助工具。\n\n" +
                        "2. 它不能替代盲杖、导盲犬或任何专业助行设备。出行时请始终以盲杖、导盲犬和自身判断为准，并根据环境谨慎慢行。\n\n" +
                        "3. 识别结果受光照、遮挡和模型能力限制，可能出现漏报或误报。紧急求助流程在 Demo 阶段默认模拟发送，请勿在真实危险中依赖本应用。\n\n" +
                        "4. 隐私：检测全部在手机端侧完成，原始画面不保存、不上传；本应用未申请联网权限。定位仅在您发起紧急求助时调用一次。\n\n" +
                        "5. 点击“我已阅读并同意”，即表示您理解并接受以上内容。",
                    fontSize = 15.sp,
                    lineHeight = 23.sp,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFCCFF00), contentColor = Color.Black),
                modifier = Modifier.heightIn(min = 56.dp).semantics { contentDescription = "我已阅读并同意安全免责声明" },
            ) { Text("我已阅读并同意", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        },
    )
}

/** 权限申请前的透明说明弹窗（同时由 TTS 朗读） */
@Composable
fun PermissionRationaleDialog(prompt: PermissionPrompt, onAllow: () -> Unit, onDeny: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDeny,
        containerColor = Color(0xFF161616),
        titleContentColor = Color.White,
        textContentColor = Color(0xFFDDDDDD),
        title = { Text(prompt.title, fontWeight = FontWeight.Bold) },
        text = { Text(prompt.rationale, fontSize = 15.sp, lineHeight = 23.sp) },
        confirmButton = {
            Button(
                onClick = onAllow,
                modifier = Modifier.semantics { contentDescription = "继续授权，${prompt.title}" },
            ) { Text("继续授权") }
        },
        dismissButton = {
            TextButton(onClick = onDeny, modifier = Modifier.semantics { contentDescription = "暂不授权" }) { Text("暂不") }
        },
    )
}

/** 紧急求助：5 秒倒计时遮罩（单击任意位置 / 大按钮取消；震动倒数由协调器驱动） */
@Composable
fun EmergencyCountdownOverlay(
    em: EmergencyUiState.Countdown,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(Color(0xF2080000))
            .pointerInput(em.secondsLeft > 0) { detectTapGestures { onCancel() } }
            .semantics {
                liveRegion = LiveRegionMode.Assertive
                contentDescription = "紧急求助倒计时，还剩 ${em.secondsLeft} 秒，单击任意位置取消"
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text("紧急求助", color = Color(0xFFFFD60A), fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Text(
                text = if (em.secondsLeft > 0) "${em.secondsLeft}" else "…",
                color = Color(0xFFFF3B30),
                fontSize = 150.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.semantics { contentDescription = "剩余 ${em.secondsLeft} 秒" },
            )
            Text(
                text = if (em.secondsLeft > 0) "${em.secondsLeft} 秒后向紧急联系人发送带位置摘要的求助短信" else "正在获取位置并发送求助…",
                color = Color.White,
                fontSize = 20.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFCCFF00), contentColor = Color.Black),
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .height(88.dp)
                    .semantics { contentDescription = "取消紧急求助" },
            ) { Text("取消求助", fontSize = 28.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(12.dp))
            Text("单击屏幕任意位置也可取消", color = Color(0xCCFFFFFF), fontSize = 16.sp)
        }
    }
}

/** 紧急求助：结果面板（摘要 + 打开系统拨号 / 短信 + 完成） */
@Composable
fun EmergencyResultOverlay(
    em: EmergencyUiState.Sent,
    onDial: () -> Unit,
    onSms: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(Color(0xF5000000))
            .padding(20.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when {
                    em.simulated -> "求助已模拟发送"
                    em.dispatched -> "已打开拨号与短信界面"
                    else -> "求助未发出"
                },
                color = Color(0xFFCCFF00),
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (em.simulated) "（Demo 模拟发送：未真实拨号或发送短信）" else "请在弹出的系统界面中确认拨号与发送",
                color = Color(0xFFBBBBBB),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .background(Color(0xFF151515), RoundedCornerShape(12.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
                    .semantics { contentDescription = "求助摘要内容：${em.summaryText}" },
            ) {
                Text(em.summaryText, color = Color.White, fontSize = 16.sp, lineHeight = 24.sp)
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onDial,
                    modifier = Modifier.height(56.dp).semantics { contentDescription = "打开系统拨号盘联系第一位紧急联系人" },
                ) { Text("打开拨号盘", fontSize = 16.sp) }
                Button(
                    onClick = onSms,
                    modifier = Modifier.height(56.dp).semantics { contentDescription = "打开短信应用发送带位置摘要的求助短信" },
                ) { Text("打开短信", fontSize = 16.sp) }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onDone,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFCCFF00), contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "完成并关闭求助结果" },
            ) { Text("完成", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        }
    }
}