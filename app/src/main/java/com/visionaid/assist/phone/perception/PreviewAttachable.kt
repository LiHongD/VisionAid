package com.visionaid.assist.phone.perception

import androidx.camera.view.PreviewView

/**
 * 可选能力接口：感知源若需要把实时画面显示到预览控件上，实现本接口。
 * 仅 CameraX 感知源实现（未来眼镜端没有屏幕预览，不需要实现）。
 */
interface PreviewAttachable {
    fun attachPreview(previewView: PreviewView)
}