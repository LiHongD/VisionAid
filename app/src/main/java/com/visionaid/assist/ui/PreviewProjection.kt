package com.visionaid.assist.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.PerceptionResult

/** 用与 PreviewView.FILL_CENTER 相同的等比缩放与居中裁剪投影分析帧。 */
internal class PreviewProjection(private val view: Size, frameWidth: Int, frameHeight: Int) {
    constructor(view: Size, frame: PerceptionResult?) : this(view, frame?.frameWidth ?: 480, frame?.frameHeight ?: 640)

    private val width = frameWidth.coerceAtLeast(1)
    private val height = frameHeight.coerceAtLeast(1)
    private val scale = maxOf(view.width / width, view.height / height)
    private val imageWidth = width * scale
    private val imageHeight = height * scale
    private val left = (view.width - imageWidth) / 2f
    private val top = (view.height - imageHeight) / 2f

    fun x(normalized: Float): Float = (left + imageWidth * normalized).coerceIn(0f, view.width)

    private fun y(normalized: Float): Float = (top + imageHeight * normalized).coerceIn(0f, view.height)

    fun box(bounds: BoundingBox): Rect = Rect(x(bounds.left), y(bounds.top), x(bounds.right), y(bounds.bottom))
}
