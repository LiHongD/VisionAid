package com.visionaid.assist.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visionaid.assist.assist.AssistCoordinator
import com.visionaid.assist.assist.AssistUiState
import java.util.Locale

/**
 * 个性化设置面板（本地 DataStore 持久化）：
 * 语速、音量、震动强度、提醒距离阈值、静音状态、演示员视图、路线演示、模拟求助、常用联系人。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    state: AssistUiState,
    coordinator: AssistCoordinator,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF121418),
        contentColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("个性化设置", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })

            SectionTitle("语音（TTS）")
            LabeledSlider(
                label = "语速",
                value = state.speechRate,
                range = 0.6f..1.8f,
                steps = 11,
                valueText = "${String.format(Locale.US, "%.1f", state.speechRate)} 倍",
                onChange = { coordinator.setSpeechRate(it) },
            )
            LabeledSlider(
                label = "音量",
                value = state.speechVolume,
                range = 0.3f..1.0f,
                steps = 6,
                valueText = "${(state.speechVolume * 100).toInt()}%",
                onChange = { coordinator.setSpeechVolume(it) },
            )
            SmallButton("试听当前语速与音量", "试听当前语速与音量设置") { coordinator.previewVoice() }

            HorizontalDivider(color = Color(0xFF2A2F36))
            SectionTitle("触觉（震动）")
            LabeledSlider(
                label = "震动强度",
                value = state.hapticIntensity,
                range = 0.2f..1.0f,
                steps = 7,
                valueText = "${(state.hapticIntensity * 100).toInt()}%",
                onChange = { coordinator.setHapticIntensity(it) },
            )
            SmallButton("测试震动（极近危险节奏）", "测试当前震动强度") { coordinator.previewHaptic() }

            HorizontalDivider(color = Color(0xFF2A2F36))
            SectionTitle("提醒与安全")
            LabeledSlider(
                label = "提醒距离阈值",
                value = state.reminderRangeMeters,
                range = 1.5f..4.0f,
                steps = 4,
                valueText = "${String.format(Locale.US, "%.1f", state.reminderRangeMeters)} 米",
                onChange = { coordinator.setReminderRange(it) },
            )
            ToggleRow("静音状态", "关闭避障播报与提示震动（紧急求助与手动操作仍可用）", state.muted) { coordinator.setMuted(it) }
            ToggleRow("演示员视图（高对比度调试视图）", "实时显示检测框、方位区、危险等级、播报队列与遥测指标", state.demoViewEnabled) { coordinator.setDemoViewEnabled(it) }
            ToggleRow("路线引导演示", "模拟直行纠偏 / 右转 / 到达终点，验证避障播报优先于路线提示", state.route.active) { coordinator.setRouteDemoEnabled(it) }
            ToggleRow("紧急求助：模拟发送", "开启时只在应用内展示摘要；关闭后调用系统拨号盘与短信应用", state.simulateEmergency) { coordinator.setSimulateEmergency(it) }

            HorizontalDivider(color = Color(0xFF2A2F36))
            SectionTitle("常用紧急联系人")
            if (state.contacts.isEmpty()) {
                Text("尚未配置联系人，求助时无法发送短信。", fontSize = 13.sp, color = Color(0xFFFFD60A))
            }
            state.contacts.forEachIndexed { index, contact ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("${contact.name}　${contact.phone}", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { coordinator.removeContact(index) },
                        modifier = Modifier.semantics { contentDescription = "删除联系人${contact.name}" },
                    ) { Text("删除", color = Color(0xFFFF6B6B)) }
                }
            }
            var newName by remember { mutableStateOf("") }
            var newPhone by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("姓名") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "新联系人姓名输入框" },
                )
                OutlinedTextField(
                    value = newPhone,
                    onValueChange = { newPhone = it },
                    label = { Text("手机号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.weight(1.2f).semantics { contentDescription = "新联系人手机号输入框" },
                )
            }
            SmallButton("添加联系人", "添加常用紧急联系人") {
                coordinator.addContact(newName, newPhone)
                newName = ""
                newPhone = ""
            }

            Spacer(Modifier.height(6.dp))
            Text(
                "隐私说明：所有识别均在手机端侧完成，原始画面不保存、不上传；本应用未申请联网权限。定位仅在紧急求助时调用一次。",
                fontSize = 12.sp,
                color = Color(0xFF90A4AE),
                lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        color = Color(0xFFCCFF00),
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    valueText: String,
    onChange: (Float) -> Unit,
) {
    var local by remember(value) { mutableStateOf(value.coerceIn(range.start, range.endInclusive)) }
    val text = "${String.format(Locale.US, "%.1f", local)}（${valueText}）"
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "$label：当前 $valueText" }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 15.sp)
            Text(valueText, fontSize = 15.sp, color = Color(0xFFCCFF00), fontWeight = FontWeight.Bold)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onChange(local) },
            valueRange = range,
            steps = steps,
            modifier = Modifier.semantics { contentDescription = "$label 滑动条，$text" },
        )
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = if (checked) "已开启" else "已关闭"
            },
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            Text(subtitle, fontSize = 12.sp, color = Color(0xFF90A4AE), lineHeight = 16.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = "$title 开关" },
        )
    }
}