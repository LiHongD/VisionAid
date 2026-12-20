package com.visionaid.assist.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visionaid.assist.assist.AssistUiState
import com.visionaid.assist.phone.perception.OivLabelMapper
import com.visionaid.assist.phone.perception.OverlayStabilizer
import com.visionaid.assist.phone.perception.RecognitionConfig
import com.visionaid.decision.AlertPhraseBuilder
import com.visionaid.decision.DistanceMapper
import com.visionaid.decision.DirectionMapper
import com.visionaid.perception.Detection
import com.visionaid.perception.FrameQuality
import java.util.Locale

/**
 * 实时标注层（始终显示在相机预览之上，不拦截触摸，不影响盲操作手势）：
 * - 画面全标 601 类：对**每一个**稳定显示的已识别物品实时画框，主标签为「中文名 87%」（未命中中文回退英文原名），
 *   第二行小字为方位（左/中/右 + 钟点）+ 距离（已确认警报用决策层距离与危险等级，其余为估算距离）；
 * - 已通过决策层防抖确认的警报使用危险等级配色（红/橙/黄/青）实线粗框；
 *   「画面全标、语音预警分流」下进入语音通道（voiceAlert）但尚在防抖确认中的目标用青色虚线框 + “待确认”；
 *   仅画面标注的普通物品（voiceAlert=false）用青色细实线框（只标注、不抢语音通道）；
 * - 画面叠加层使用 [OverlayStabilizer] 做轻量防抖：同一位置连续 2 帧才显示、短暂丢失 1 帧内保留，减少标签乱闪；
 * - 左上角一行实时摘要：识别到的目标数、FPS、单帧延迟；画质降级 / 暂停 / 未授权相机时给出对应状态条；
 * - 左下角性能调试 HUD（[showHud] 开启时，默认开启）：推理耗时 ms 与检测 FPS，运行时可由角落小按钮切换（仅内存状态）。
 *
 * 手机端按相机预览的居中裁剪方式投影检测框。
 * 未来眼镜端适配点：本层只是 [AssistUiState.frame] 的一个“可视化观察者”，眼镜端（无屏幕）不挂载即可；
 * 方位 / 距离换算复用决策层的 [DirectionMapper] / [DistanceMapper]，与语音播报口径保持一致。
 */
@Composable
fun LiveAnnotationOverlay(
    state: AssistUiState,
    modifier: Modifier = Modifier,
    showHud: Boolean = RecognitionConfig.SHOW_DEBUG_HUD,
) {
    val frame = state.frame
    val snapshot = state.snapshot
    // 与 DecisionConfig 默认几何参数保持一致（65° 水平视场角、正前 ±12°、滞回 3°）
    val directionMapper = remember { DirectionMapper(65f, 12f, 3f) }
    val distanceMapper = remember { DistanceMapper(65f) }
    // 叠加层轻量多帧稳定器（2 帧确认 / 1 帧保留），跨帧保留轨迹
    val stabilizer = remember { OverlayStabilizer() }
    // 顶部状态徽标位于“状态栏 + 34dp”处、高约 26dp → 摘要行放在“状态栏 + 64dp”下方，避免与徽标重叠
    val statusBarPx = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()

    // 每来一帧新画面才推进稳定器（暂停 / 空帧时清空轨迹，避免旧框残留）
    val stableDetections = remember(frame, state.paused, state.detectionUnavailable) {
        when {
            state.paused || state.detectionUnavailable || frame == null || frame.quality != FrameQuality.GOOD -> {
                stabilizer.reset()
                emptyList()
            }
            else -> stabilizer.update(frame.detections)
        }
    }

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val topPad = statusBarPx + 64.dp.toPx()
        val chipSize = 12.sp.toPx()

        // —— 顶部实时摘要 ——（位于顶部状态徽标下方）
        val quality = snapshot?.frameQuality ?: frame?.quality ?: FrameQuality.GOOD
        val summary: String
        val summaryColor: Int
        when {
            !state.disclaimerAccepted -> { summary = ""; summaryColor = 0xFF9EE7FF.toInt() }
            state.paused -> { summary = "⏸ 检测已暂停（双击恢复）"; summaryColor = 0xFFFFD60A.toInt() }
            !state.cameraPermissionGranted -> { summary = "未授权相机：允许相机权限后开始实时识别"; summaryColor = 0xFFFF9500.toInt() }
            state.detectionUnavailable -> {
                summary = frame?.detectionError ?: state.modelStatus
                summaryColor = 0xFFFF9500.toInt()
            }
            frame == null -> { summary = "等待相机画面…"; summaryColor = 0xFF9EE7FF.toInt() }
            quality != FrameQuality.GOOD -> {
                summary = "画质降级：${AlertPhraseBuilder.degradedMessage(quality)}"
                summaryColor = 0xFFFF3B30.toInt()
            }
            else -> {
                val n = frame.detections.size
                summary = if (n > 0) {
                    String.format(Locale.US, "实时识别 %d 个目标 · %.1f FPS · %.0f ms/帧", n, state.fps, state.latencyMs)
                } else {
                    String.format(Locale.US, "本帧未检出目标 · %.1f FPS · %.0f ms", state.fps, state.latencyMs)
                }
                summaryColor = 0xFFCCFF00.toInt()
            }
        }
        if (summary.isNotEmpty()) {
            drawLabel(summary, 8f, topPad, summaryColor, chipSize, bgColor = 0xCC000000.toInt(), maxX = w)
        }
        val minLabelY = topPad + chipSize * 1.9f

        // —— 左下角性能调试 HUD（推理耗时 ms / 检测 FPS；运行时开关，仅内存状态）——
        if (showHud && state.disclaimerAccepted && !state.paused && !state.detectionUnavailable && frame?.quality == FrameQuality.GOOD) {
            val hud = String.format(Locale.US, "推理 %.0f ms · 检测 %.1f FPS", state.latencyMs, state.fps)
            drawLabel(hud, 8f, (h - 40.dp.toPx()).coerceAtLeast(minLabelY), 0xFFB2FF59.toInt(), 11.sp.toPx(), bgColor = 0xCC000000.toInt(), maxX = w)
        }

        if (state.disclaimerAccepted && !state.paused && !state.detectionUnavailable && frame?.quality == FrameQuality.GOOD) {
            val mid = Offset(w / 2f, h / 2f)
            drawCircle(Color.White.copy(alpha = .78f), radius = 8.dp.toPx(), center = mid, style = Stroke(1.4.dp.toPx()))
        }

        if (stableDetections.isEmpty() || state.paused) return@Canvas

        val alerts = snapshot?.alerts.orEmpty()
        val projection = PreviewProjection(size, frame)
        val dashPending = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
        val chipColor = 0xE6001016.toInt()
        val secondSize = chipSize * 0.78f
        for (d in stableDetections) {
            val rect = projection.box(d.box)
            if (rect.isEmpty) continue
            // 与决策层警报匹配（同类别 + 原始标签兼容 + IoU ≥ 0.3），匹配上则按危险等级着色并显示危险等级
            val alert = alerts.firstOrNull {
                it.label == d.label && rawLabelMatches(it.rawLabel, d.rawLabel) && it.box.iou(d.box) >= 0.3f
            }
            val angle = directionMapper.angleDegrees(d.box.centerX)
            val direction = directionMapper.direction(angle)
            val clockHour = directionMapper.clockHour(angle)
            val estDistance = alert?.distanceMeters
                ?: distanceMapper.estimateDistanceMeters(
                    label = d.label,
                    box = d.box,
                    frameWidth = frame?.frameWidth ?: 640,
                    frameHeight = frame?.frameHeight ?: 480,
                )
            // 主标签：中文名 + 置信度百分比（如「椅子 87%」）
            val primary = "${itemName(d)} ${(d.confidence * 100).toInt()}%"
            // 第二行小字：方位 + 距离（已确认警报附带危险等级，待确认/仅标注附带 ≈ 估算标记）
            val secondary = if (alert != null) {
                "${alert.dangerLevel.label} · ${alert.direction.shortLabel}${alert.clockHour}点 · " +
                    String.format(Locale.US, "%.1fm", alert.distanceMeters)
            } else {
                val prefix = if (d.voiceAlert) "待确认 · " else ""
                prefix + direction.shortLabel + clockHour + "点 · " +
                    String.format(Locale.US, "≈%.1fm", estDistance)
            }

            val left = rect.left
            val top = rect.top
            val boxW = rect.width
            val boxH = rect.height

            val primaryY = (top - chipSize * 2.75f).coerceAtLeast(minLabelY)
            val secondaryY = primaryY + chipSize * 1.42f
            if (alert != null) {
                val color = dangerColor(alert.dangerLevel)
                // 已确认警报：危险色粗实线 + 黑色细内框，远看也能快速定位
                drawRect(color = color, topLeft = Offset(left, top), size = Size(boxW, boxH), style = Stroke(4.5f))
                drawRect(color = Color.Black.copy(alpha = 0.35f), topLeft = Offset(left, top), size = Size(boxW, boxH), style = Stroke(1.5f))
                drawLabel(primary, left, primaryY, argbOf(color), chipSize, bgColor = chipColor, maxX = w)
                drawLabel(secondary, left, secondaryY, argbOf(color), secondSize, bgColor = chipColor, maxX = w)
            } else if (d.voiceAlert) {
                // 进入语音预警通道但尚在防抖确认中：青色虚线框
                val color = Color(0xFF00E5FF)
                drawRect(
                    color = color.copy(alpha = 0.9f),
                    topLeft = Offset(left, top),
                    size = Size(boxW, boxH),
                    style = Stroke(2.5f, pathEffect = dashPending),
                )
                drawLabel(primary, left, primaryY, argbOf(color), chipSize * 0.92f, bgColor = chipColor, maxX = w)
                drawLabel(secondary, left, secondaryY, argbOf(color), secondSize, bgColor = chipColor, maxX = w)
            } else {
                // 「画面全标，语音预警分流」：普通物品只标注姓名与位置，不进入语音/触觉通道（青色细实线）
                val color = Color(0xFF7CF6FF)
                drawRect(
                    color = color.copy(alpha = 0.85f),
                    topLeft = Offset(left, top),
                    size = Size(boxW, boxH),
                    style = Stroke(2f),
                )
                drawLabel(primary, left, primaryY, argbOf(color), chipSize * 0.92f, bgColor = chipColor, maxX = w)
                drawLabel(secondary, left, secondaryY, argbOf(color), secondSize, bgColor = chipColor, maxX = w)
            }
        }
    }
}

/**
 * 物品中文名：优先查本地中文标签映射表（OIV7 601 类，如“长椅/轮椅/冰箱”），
 * 未命中中文时用映射器写入的 displayName（英文原标签名），最后回退障碍类通用名（如“椅子/障碍物”）。
 */
internal fun itemName(d: Detection): String {
    val zh = OivLabelMapper.zhName(d.rawLabel)
    val name = AlertPhraseBuilder.reportableName(zh ?: d.displayName ?: d.label.displayName, d.confidence)
    return if (name == null) "物体（名称未确认）" else "疑似$name"
}

/** 原始标签兼容判定（双方都非空时忽略大小写比较；任一方为空时退化为按障碍类匹配） */
internal fun rawLabelMatches(a: String?, b: String?): Boolean {
    val x = a?.trim()
    val y = b?.trim()
    if (x.isNullOrEmpty() || y.isNullOrEmpty()) return true
    return x.equals(y, ignoreCase = true)
}

private fun argbOf(color: Color): Int = android.graphics.Color.argb(
    (color.alpha * 255f + 0.5f).toInt(),
    (color.red * 255f + 0.5f).toInt(),
    (color.green * 255f + 0.5f).toInt(),
    (color.blue * 255f + 0.5f).toInt(),
)
