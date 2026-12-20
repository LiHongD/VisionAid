package com.visionaid.assist.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.visionaid.assist.phone.personal.PersonalPage
import com.visionaid.assist.phone.personal.PersonalSessionController
import com.visionaid.assist.phone.personal.PersonalUiState
import com.visionaid.perception.PersonalItem

@Composable
internal fun PersonalItemsScreen(
    state: PersonalUiState,
    controller: PersonalSessionController,
    onExit: () -> Unit,
    onEmergency: () -> Unit,
    debug: Boolean,
) {
    var pendingDelete by remember { mutableStateOf<PersonalItem?>(null) }
    val viewingCamera = state.page == PersonalPage.ENROLL || state.page == PersonalPage.SEARCH
    val canvasMatch = state.analysis?.takeIf { it.match != null && it.frameWidth > 0 && it.frameHeight > 0 }
    Box(Modifier.fillMaxSize()) {
        if (viewingCamera && canvasMatch != null) {
            Canvas(Modifier.fillMaxSize()) {
                val match = canvasMatch.match!!
                val box = PreviewProjection(size, canvasMatch.frameWidth, canvasMatch.frameHeight).box(match.match.region)
                val color = when {
                    !match.fresh -> Color.LightGray
                    match.match.detectedObject == null -> Color.Yellow
                    else -> Color.Cyan
                }
                if (!box.isEmpty) drawRect(color,
                    box.topLeft, box.size, style = Stroke(3.dp.toPx()))
            }
        }
        Surface(
            modifier = if (viewingCamera) Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                else Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            val scroll = if (state.page == PersonalPage.LIBRARY) Modifier else Modifier.verticalScroll(rememberScrollState())
            Column(Modifier.systemBarsPadding().imePadding().then(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("找我的东西", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text("实时避障已暂停，请停稳使用。")
                if (state.message.isNotEmpty()) {
                    Text(state.message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                when (state.page) {
                    PersonalPage.LIBRARY -> {
                        if (controller.voiceAvailable) {
                            PersonalButton(if (state.listening) "正在听取物品名称" else "说物品名开找", enabled = !state.listening) {
                                controller.useVoice(search = true)
                            }
                        }
                        PersonalButton("录入新物品") { controller.name() }
                        if (state.items.isEmpty()) Text("还没有录入物品。")
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.items, key = { it.id }) { item ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val image = remember(item.thumbnail) {
                                        BitmapFactory.decodeByteArray(item.thumbnail, 0, item.thumbnail.size)?.asImageBitmap()
                                    }
                                    if (image != null) Image(image, contentDescription = null, modifier = Modifier.size(48.dp))
                                    Text(item.name, style = MaterialTheme.typography.titleMedium)
                                }
                                PersonalButton("寻找${item.name}") { controller.search(item) }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { controller.name(item) }, modifier = Modifier.sizeIn(minHeight = 48.dp)
                                        .semantics { contentDescription = "重新录入${item.name}" }) { Text("重新录入") }
                                    OutlinedButton(onClick = { pendingDelete = item }, modifier = Modifier.sizeIn(minHeight = 48.dp)
                                        .semantics { contentDescription = "删除${item.name}" }) { Text("删除") }
                                }
                            }
                        }
                    }
                    PersonalPage.NAME -> {
                        OutlinedTextField(state.name, controller::setName, label = { Text("物品名称") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true)
                        if (controller.voiceAvailable) PersonalButton("说出物品名称", enabled = !state.listening) {
                            controller.useVoice(search = false)
                        }
                        PersonalButton("开始多视角录入", enabled = state.name.isNotBlank() && !state.listening, onClick = controller::enroll)
                        PersonalButton("返回物品列表") { controller.library() }
                    }
                    PersonalPage.ENROLL -> {
                        Text("${state.name} · 已记录 ${state.analysis?.samples ?: 0} 个视角")
                        PersonalButton("取消录入") { controller.library("已取消录入。") }
                    }
                    PersonalPage.SEARCH -> {
                        Text("当前目标 ${state.name}")
                        if (debug) PersonalDebugOverlay(state)
                        PersonalButton("停止寻找，返回物品列表") { controller.library() }
                    }
                    PersonalPage.CLOSED -> Unit
                }
                PersonalButton("返回实时避障", onClick = onExit)
                OutlinedButton(onClick = onEmergency, modifier = Modifier.sizeIn(minHeight = 48.dp)) { Text("紧急求助") }
            }
        }
    }
    pendingDelete?.let { item ->
        AlertDialog(onDismissRequest = { pendingDelete = null }, title = { Text("删除${item.name}？") },
            text = { Text("会删除此物品的名称、视角特征和缩略图。") },
            confirmButton = { TextButton(onClick = { pendingDelete = null; controller.delete(item) }) { Text("确认删除") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } })
    }
}

@Composable
private fun PersonalButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp)
        .semantics { contentDescription = label }) { Text(label) }
}
