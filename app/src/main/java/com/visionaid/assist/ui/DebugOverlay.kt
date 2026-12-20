package com.visionaid.assist.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visionaid.assist.assist.AssistUiState
import com.visionaid.assist.phone.perception.RecognitionConfig
import com.visionaid.assist.phone.personal.PersonalUiState
import androidx.compose.material3.Text
import com.visionaid.decision.AlertPhraseBuilder
import com.visionaid.decision.DangerLevel
import com.visionaid.decision.DirectionMapper
import com.visionaid.perception.FrameQuality
import java.util.Locale

@Composable
internal fun PersonalDebugOverlay(state: PersonalUiState) {
    val report = state.analysis ?: return
    val score = report.bestScore?.let { String.format(Locale.US, "%.3f", it) } ?: "—"
    Text(
        "${state.name} · 相似度 $score · 候选 ${report.candidates}/${report.budget} · 特征 ${report.embeddingMs.toInt()} ms · 整帧 ${report.totalMs.toInt()} ms",
        fontSize = 12.sp,
    )
}

/** 危险等级 → 高对比度颜色（红 / 橙 / 黄 / 青） */
internal fun dangerColor(level: DangerLevel): Color = when (level) {
    DangerLevel.CRITICAL -> Color(0xFFFF3B30)
    DangerLevel.HIGH -> Color(0xFFFF9500)
    DangerLevel.MEDIUM -> Color(0xFFFFD60A)
    DangerLevel.LOW -> Color(0xFF64D2FF)
}

/**
 * 高对比度调试 / 演示员视图（Canvas 叠加层，不拦截触摸，不影响盲操作）：
 * - 方位扇区：正前 12 点扇区（±12°，虚线）、左右 11 点 / 1 点分界（±30°，细线）
 * - 原始检测框（灰虚线，标注 置信度 / 待确认）
 * - 已确认警报框（按危险等级着色，标注 等级·类别·钟点方位·距离·置信度·是否本帧播报 ▶）
 * - 顶部遥测：FPS、单帧延迟、画质、阈值、防抖帧数、提醒距离
 */
@Composable
fun DebugOverlay(state: AssistUiState, modifier: Modifier = Modifier) {
    val snapshot = state.snapshot
    val frame = state.frame
    val mapper = remember { DirectionMapper(65f, 12f, 3f) }
    val leftBoundary = mapper.boundaryX(-12f)
    val rightBoundary = mapper.boundaryX(12f)
    val line30Left = mapper.boundaryX(-30f)
    val line30Right = mapper.boundaryX(30f)

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val projection = PreviewProjection(size, frame)
        val leftX = projection.x(leftBoundary)
        val rightX = projection.x(rightBoundary)
        // 半透明压暗，保证叠加文字在实景画面上可读
        drawRect(Color.Black.copy(alpha = 0.30f))

        // —— 方位扇区 ——
        val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
        drawLine(Color(0xFF00E5FF).copy(alpha = 0.9f), Offset(leftX, 0f), Offset(leftX, h), 2.5f, pathEffect = dash)
        drawLine(Color(0xFF00E5FF).copy(alpha = 0.9f), Offset(rightX, 0f), Offset(rightX, h), 2.5f, pathEffect = dash)
        drawLine(Color(0x6633AACC), Offset(projection.x(line30Left), 0f), Offset(projection.x(line30Left), h), 1.5f)
        drawLine(Color(0x6633AACC), Offset(projection.x(line30Right), 0f), Offset(projection.x(line30Right), h), 1.5f)

        val labelSize = 12.sp.toPx()
        val topPad = 34.dp.toPx()
        drawLabel("← 左 10–11点", w * 0.012f, topPad, 0xFF00E5FF.toInt(), labelSize, maxX = leftX)
        drawLabel("正前 12点", leftX + 6f, topPad, 0xFFCCFF00.toInt(), labelSize, maxX = rightX)
        drawLabel("右 1–2点 →", rightX + 8f, topPad, 0xFF00E5FF.toInt(), labelSize, maxX = w)

        // —— 顶部遥测 ——
        val quality = snapshot?.frameQuality ?: frame?.quality ?: FrameQuality.GOOD
        val fps = String.format(Locale.US, "%.1f", state.fps)
        val latency = String.format(Locale.US, "%.1f", state.latencyMs)
        val range = String.format(Locale.US, "%.1f", state.reminderRangeMeters)
        val telemetry = "FPS $fps · 单帧 ${latency}ms · 画质 $quality · 置信≥${RecognitionConfig.CONF_THRESHOLD} · NMS${RecognitionConfig.NMS_IOU_THRESHOLD} · Top${RecognitionConfig.TOP_K} · 标注防抖${RecognitionConfig.STABLE_CONFIRM_FRAMES}帧 · 决策防抖3帧 · 提醒${range}m"
        drawLabel(telemetry, 8f, topPad + labelSize + 12f, 0xFFB0BEC5.toInt(), 11.sp.toPx(), maxX = w)
        var infoY = topPad + labelSize * 2 + 22f
        if (quality != FrameQuality.GOOD) {
            drawLabel("画质降级：${AlertPhraseBuilder.degradedMessage(quality)}", 8f, infoY, 0xFFFF3B30.toInt(), 13.sp.toPx(), maxX = w)
            infoY += 24.sp.toPx()
        }
        val stats = "待确认 ${snapshot?.pendingDebounceCount ?: 0} · 置信过滤 ${snapshot?.suppressedByConfidence ?: 0} · 超距忽略 ${snapshot?.suppressedByRange ?: 0}"
        drawLabel(stats, 8f, infoY, 0xFF90A4AE.toInt(), 11.sp.toPx(), maxX = w)
        infoY += 22.sp.toPx()
        if (state.paused || state.muted) {
            drawLabel(
                if (state.paused) "⏸ 检测已暂停（双击恢复）" else "🔇 已静音（右滑取消）",
                8f, infoY, 0xFFFFD60A.toInt(), 14.sp.toPx(), maxX = w,
            )
        }

        // —— 原始检测框（未进入已确认警报的：被阈值过滤 / 超距 / 防抖待确认）——
        val alerts = snapshot?.alerts.orEmpty()
        val raw = if (state.paused) emptyList() else frame?.detections.orEmpty()
        val dashGray = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
        for (d in raw) {
            val matched = alerts.any { it.label == d.label && rawLabelMatches(it.rawLabel, d.rawLabel) && it.box.iou(d.box) >= 0.3f }
            if (matched) continue
            val rect = projection.box(d.box)
            if (rect.isEmpty) continue
            val boxColor = Color(0xFF9E9E9E)
            drawRect(
                color = boxColor.copy(alpha = 0.8f),
                topLeft = rect.topLeft,
                size = rect.size,
                style = Stroke(2f, pathEffect = dashGray),
            )
            val distText = d.distanceMeters?.let { String.format(Locale.US, " %.1fm", it) } ?: ""
            val rawName = itemName(d)
            val tag = if (d.voiceAlert) "待确认/被过滤" else "仅标注"
            val label = "$rawName ${String.format(Locale.US, "%.2f", d.confidence)}$distText · $tag"
            drawLabel(label, rect.left, (rect.top - 20.sp.toPx()).coerceAtLeast(0f), 0xFFCFD8DC.toInt(), 10.sp.toPx(), bgColor = 0xCC202020.toInt(), maxX = w)
        }

        // —— 已确认警报框 ——
        for (a in alerts) {
            val color = dangerColor(a.dangerLevel)
            val rect = projection.box(a.box)
            if (rect.isEmpty) continue
            drawRect(color = color, topLeft = rect.topLeft, size = rect.size, style = Stroke(5f))
            val src = (if (a.distanceFromDepth) "深度" else "单目估算") + if (a.stale) " 保持" else ""
            val name = AlertPhraseBuilder.reportableName(a.displayName, a.confidence)?.let { "疑似$it" } ?: "名称未确认"
            val text = "${a.dangerLevel.label}·$name ${a.clockHour}点 ${String.format(Locale.US, "%.1f", a.distanceMeters)}m 置${String.format(Locale.US, "%.2f", a.confidence)} $src${if (a.shouldAnnounce) " ▶播报" else ""}"
            val labelY = (rect.top - 22.sp.toPx()).coerceAtLeast(0f)
            drawLabel(text, rect.left, labelY, color.toArgb(), 12.sp.toPx(), bgColor = 0xE6000000.toInt(), maxX = w)
        }
    }
}

/** 在 Canvas 上绘制“带底色的等宽文字标签”，自动夹取到屏幕范围内（实时标注层与调试视图共用） */
internal fun DrawScope.drawLabel(
    text: String,
    x: Float,
    y: Float,
    textColor: Int,
    textSizePx: Float,
    bgColor: Int = 0xCC000000.toInt(),
    maxX: Float = Float.MAX_VALUE,
) {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.textSize = textSizePx
        this.color = textColor
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
    }
    val fm = paint.fontMetrics
    val textWidth = paint.measureText(text)
    val padX = textSizePx * 0.35f
    val padY = textSizePx * 0.2f
    val boxW = textWidth + padX * 2
    val boxH = (fm.descent - fm.ascent) + padY * 2
    val left = x.coerceIn(2f, (maxX - boxW).coerceAtLeast(2f))
    val top = y.coerceAtLeast(2f)
    val canvas = drawContext.canvas.nativeCanvas
    canvas.drawRect(left, top, left + boxW, top + boxH, android.graphics.Paint().apply { color = bgColor })
    canvas.drawText(text, left + padX, top + padY - fm.ascent, paint)
}
