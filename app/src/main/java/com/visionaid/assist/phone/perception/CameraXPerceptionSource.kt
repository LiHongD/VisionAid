package com.visionaid.assist.phone.perception

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.visionaid.perception.DetectionBatch
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.FrameStats
import com.visionaid.perception.ObstacleDetector
import com.visionaid.perception.PerceptionError
import com.visionaid.perception.PerceptionFrame
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.PerceptionSource
import com.visionaid.perception.SensorCapabilities
import com.visionaid.perception.SensorSource
import com.visionaid.perception.analysis.LumaQualityAnalyzer
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 手机端相机帧：包装一帧 CameraX [ImageProxy]（仅在本帧分析期间有效）。
 * 隐私约束：帧数据只在内存中被读取一次，分析结束立即由 [CameraXPerceptionSource] close，不落盘、不上传。
 */
internal class CameraXFrame(
    private val image: ImageProxy,
    override val rotationDegrees: Int,
) : PerceptionFrame, BitmapFrameProvider {

    override val timestampNanos: Long = SystemClock.elapsedRealtimeNanos()
    override val source: SensorSource = SensorSource.MONOCULAR_RGB
    override val width: Int = image.width
    override val height: Int = image.height

    /**
     * 返回未旋转的原始帧位图（image.toBitmap 一次拷贝，仅内存中）。
     * 相机旋转（rotationDegrees）与 letterbox 等比缩放由检测器用一次 Matrix 直接绘制到输入画布完成，
     * 这里不再额外创建旋转中间位图；本帧位图由检测器在绘制完成后立即 recycle。
     */
    override fun toRawBitmap(): Bitmap? = image.toBitmap()
}

internal interface PrivateFrameAnalyzer : AutoCloseable {
    fun analyze(frame: CameraXFrame, quality: FrameQuality)
}

/**
 * 【手机端专属实现】CameraX 实景感知源：
 *
 *  相机预览（Preview）+ 实时分析（ImageAnalysis, KEEP_ONLY_LATEST, 目标 640×480）
 *    → 读 Y 平面做画质分类（遮挡 / 弱光 / 过曝 / 模糊，纯内存计算）
 *    → 画质 GOOD 时调用 [ObstacleDetector]，使用随包提供的离线模型
 *    → 预览与推理异步解耦：ImageAnalysis 使用 STRATEGY_KEEP_ONLY_LATEST，上一帧未推理完时新帧直接丢弃
 *      （绝不排队堆积，始终只推理最新一帧，避免画面延迟越来越大）；
 *    → 输出统一的 [PerceptionResult]（含全部已识别目标、实测 FPS 与单帧延迟）
 *
 * 隐私（手机端专属）：
 * - 原始帧只在内存中被读取一次，analyze() 的 finally 必定 `image.close()`；
 * - 不保存、不压缩、不写文件、不上传（App 未申请 INTERNET 权限）；
 * - 预览画面仅供使用者/演示员在屏幕上查看，不进入任何持久化路径。
 *
 * 未来眼镜端适配点：
 * - 眼镜端请实现 [PerceptionSource]（以及可选的 DepthCapableSource：双目 [StereoDepthAdapter] / ToF [TofDepthAdapter]），
 *   直接输出同一 [PerceptionResult] 契约（带 depth 与 Detection.distanceMeters），替换本类即可，
 *   决策层 / 反馈层 / UI 无需修改；
 * - attachPreview / PreviewView 仅用于手机屏幕，眼镜端无需实现 [PreviewAttachable]。
 */
internal class CameraXPerceptionSource(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    previewView: PreviewView?,
    private val detectorProvider: () -> ObstacleDetector,
    private val targetWidth: Int = 640,
    private val targetHeight: Int = 480,
    private val privateAnalyzer: PrivateFrameAnalyzer? = null,
) : PerceptionSource, PreviewAttachable {

    override val id: String = "camerax-tflite"

    override val capabilities: SensorCapabilities = SensorCapabilities(
        source = SensorSource.MONOCULAR_RGB,
        horizontalFovDegrees = 65f,
        verticalFovDegrees = 39f,
        providesMetricDepth = false,
        maxRangeMeters = 10f,
    )

    @Volatile
    override var isRunning: Boolean = false
        private set

    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private var previewView: PreviewView? = previewView
    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null

    @Volatile
    private var activeSession: Session? = null

    private class Session(val onResult: (PerceptionResult) -> Unit) {
        val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "visionaid-analysis") }
        var fpsEma = 0f
        var lastFrameNs = 0L
        var lumaBuffer = ByteArray(0)
    }

    /** CameraX 预览挂载：预览控件稍后创建（或重建）时也可重复调用 */
    override fun attachPreview(previewView: PreviewView) {
        this.previewView = previewView
        mainExecutor.execute {
            runCatching { preview?.setSurfaceProvider(previewView.surfaceProvider) }
        }
    }

    override fun start(
        onResult: (PerceptionResult) -> Unit,
        onError: (PerceptionError) -> Unit,
    ) {
        if (activeSession != null) return
        val session = Session(onResult)
        activeSession = session
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            if (activeSession !== session) return@addListener
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                val selector = CameraSelector.DEFAULT_BACK_CAMERA
                if (!provider.hasCamera(selector)) {
                    stop()
                    onError(PerceptionError.CameraUnavailable("设备没有可用的后置摄像头"))
                    return@addListener
                }
                val resolution = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(targetWidth, targetHeight), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    )
                    .build()
                val previewUseCase = Preview.Builder().build()
                previewView?.let { pv -> previewUseCase.setSurfaceProvider(pv.surfaceProvider) }
                val analysisUseCase = ImageAnalysis.Builder()
                    .setResolutionSelector(resolution)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                preview = previewUseCase
                analysis = analysisUseCase
                analysisUseCase.setAnalyzer(session.executor) { image -> analyze(image, session) }
                provider.bindToLifecycle(lifecycleOwner, selector, previewUseCase, analysisUseCase)
                isRunning = true
            } catch (se: SecurityException) {
                stop()
                onError(PerceptionError.PermissionDenied())
            } catch (t: Exception) {
                stop()
                onError(PerceptionError.CameraUnavailable(t.message ?: t.javaClass.simpleName))
            }
        }, mainExecutor)
    }

    /** 相机分析线程：单帧处理（画质 → 检测 → 组装结果），任何路径都在 finally 中释放帧 */
    private fun analyze(image: ImageProxy, session: Session) {
        try {
            if (activeSession !== session) return
            val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
            if (privateAnalyzer != null) {
                privateAnalyzer.analyze(CameraXFrame(image, rotation), analyzeLuma(image, session).second)
                return
            }
            val swapped = rotation == 90 || rotation == 270
            val uprightW = if (swapped) image.height else image.width
            val uprightH = if (swapped) image.width else image.height
            var stats = FrameStats()
            var quality = FrameQuality.GOOD
            val batch = try {
                val detector = detectorProvider()
                val luma = analyzeLuma(image, session)
                stats = luma.first
                quality = luma.second
                when {
                    !detector.info.isReady -> DetectionBatch(emptyList(), 0f, detector.info.statusMessage, hasError = true)
                    quality == FrameQuality.GOOD -> detector.detect(CameraXFrame(image, rotation))
                    else -> DetectionBatch(emptyList(), 0f, "${detector.info.statusMessage} · 画质降级，跳过推理")
                }
            } catch (e: Exception) {
                DetectionBatch(emptyList(), 0f, "相机帧处理失败：${e.message ?: e.javaClass.simpleName}", hasError = true)
            }

            val nowNs = SystemClock.elapsedRealtimeNanos()
            if (session.lastFrameNs != 0L) {
                val instFps = 1_000_000_000f / (nowNs - session.lastFrameNs).coerceAtLeast(1L)
                session.fpsEma = if (session.fpsEma <= 0f) instFps else session.fpsEma * 0.85f + instFps * 0.15f
            }
            session.lastFrameNs = nowNs

            val status = buildString {
                append("实景CameraX · ")
                append(batch.modelStatus)
                append(" · ")
                append(String.format(Locale.US, "%.1f", session.fpsEma)).append(" FPS")
            }
            if (activeSession !== session) return
            session.onResult(
                PerceptionResult(
                    timestampNanos = nowNs,
                    source = SensorSource.MONOCULAR_RGB,
                    frameWidth = uprightW,
                    frameHeight = uprightH,
                    detections = batch.detections,
                    depth = null,
                    quality = quality,
                    stats = stats,
                    inferenceLatencyMs = batch.latencyMs,
                    fps = session.fpsEma,
                    modelStatus = status,
                    detectionError = batch.modelStatus.takeIf { batch.hasError },
                ),
            )
        } catch (t: Exception) {
            Log.e("VisionAidCamera", "相机回调失败", t)
        } finally {
            // 隐私约束：原始帧只读一次，立即关闭释放；不保存、不压缩、不写文件
            image.close()
        }
    }

    /** 读取 Y 平面做画质分析（只拷 Y，不碰 U/V；复用缓冲区避免逐帧 GC） */
    private fun analyzeLuma(image: ImageProxy, session: Session): Pair<FrameStats, FrameQuality> {
        val plane = image.planes.firstOrNull() ?: return FrameStats() to FrameQuality.GOOD
        val w = image.width
        val h = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val needed = (h - 1) * rowStride + (w - 1) * pixelStride + 1
        val buffer = plane.buffer
        if (needed <= 0 || buffer.remaining() < needed) return FrameStats() to FrameQuality.GOOD
        if (session.lumaBuffer.size < needed) session.lumaBuffer = ByteArray(needed)
        buffer.duplicate().get(session.lumaBuffer, 0, needed)
        return LumaQualityAnalyzer.analyzeAndClassify(session.lumaBuffer, w, h, rowStride, pixelStride)
    }

    override fun stop() {
        isRunning = false
        val session = activeSession
        activeSession = null
        val provider = cameraProvider
        val useCases = listOfNotNull(preview, analysis).toTypedArray()
        analysis?.clearAnalyzer()
        cameraProvider = null
        preview = null
        analysis = null
        try {
            if (useCases.isNotEmpty()) provider?.unbind(*useCases)
        } finally {
            if (session != null && privateAnalyzer != null) {
                session.executor.execute { privateAnalyzer.close() }
            }
            session?.executor?.shutdown()
        }
    }
}
