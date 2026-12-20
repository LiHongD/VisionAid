package com.visionaid.assist.phone.perception

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import com.visionaid.perception.DetectionBatch
import com.visionaid.perception.DetectorInfo
import com.visionaid.perception.ObstacleDetector
import com.visionaid.perception.PerceptionFrame
import com.visionaid.perception.PersonalProposal
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/** 位图保持相机原始方向，交给检测器旋转。检测器负责回收。 */
interface BitmapFrameProvider {
    fun toRawBitmap(): Bitmap?
}

/** 优先使用随包提供的 YOLO 模型，加载失败时使用内置的 EfficientDet-Lite0。 */
class TfliteObstacleDetector(
    private val context: Context,
    private val assetPath: String = RecognitionConfig.MODEL_ASSET,
    private val numThreads: Int = RecognitionConfig.NUM_THREADS,
    private val maxDetections: Int = RecognitionConfig.TOP_K,
) : ObstacleDetector {

    private data class DecodePolicy(val threshold: Float, val allowHand: Boolean = false)

    private class Model(
        val interpreter: Interpreter,
        val name: String,
        val width: Int,
        val height: Int,
        val inputType: DataType,
        val channelValues: IntArray,
        val input: ByteBuffer,
        val bitmap: Bitmap,
        val readOutput: (ByteBuffer, LetterboxTransform, DecodePolicy) -> List<RawDetection>,
    ) {
        val canvas = Canvas(bitmap)
        val pixels = IntArray(width * height)
    }

    private var model: Model? = null
    private val drawMatrix = Matrix()
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paddingColor = LetterboxTransform.PAD_COLOR_GRAY.let { Color.rgb(it, it, it) }

    override var info = DetectorInfo("端侧检测", VERSION, 0, false, "识别模型无法加载")
        private set

    init {
        val selected = try {
            openPreferredModel()
        } catch (failure: Exception) {
            Log.e(TAG, "内置模型加载失败", failure)
            info = info.copy(statusMessage = "识别模型无法加载：${failure.message ?: failure.javaClass.simpleName}")
            null
        } catch (native: LinkageError) {
            Log.e(TAG, "TFLite 运行库加载失败", native)
            info = info.copy(statusMessage = "识别运行库无法加载")
            null
        }
        if (selected != null) {
            model = selected
            info = DetectorInfo(
                selected.name,
                VERSION,
                selected.width,
                true,
                "${selected.name} · ${selected.width}×${selected.height} · ${selected.inputType}",
            )
        }
    }

    private fun openPreferredModel(): Model = try {
        openModel(assetPath, efficientDet = false)
    } catch (primary: Exception) {
        Log.i(TAG, "YOLOv8n-OIV7 未启用：${primary.message}")
        openModel(RecognitionConfig.FALLBACK_MODEL_ASSET, efficientDet = true)
    }

    private fun openModel(path: String, efficientDet: Boolean): Model {
        val mapped = context.assets.openFd(path).use { afd ->
            FileInputStream(afd.fileDescriptor).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
            }
        }
        val interpreter = Interpreter(mapped, Interpreter.Options().setNumThreads(numThreads).setUseXNNPACK(true))
        try {
            require(interpreter.inputTensorCount == 1) { "模型需有且仅有一个输入张量" }
            val tensor = interpreter.getInputTensor(0)
            val shape = tensor.shape()
            require(shape.size == 4 && shape[0] == 1 && shape[1] > 0 && shape[2] > 0 && shape[3] == 3) {
                "不支持的输入形状 ${shape.contentToString()}"
            }
            val type = tensor.dataType()
            require(type == DataType.FLOAT32 || type == DataType.UINT8 || type == DataType.INT8) {
                "不支持的输入类型 $type"
            }
            if (efficientDet) {
                require(type == DataType.UINT8 && shape[1] == 320 && shape[2] == 320) {
                    "内置模型需接收 320×320 UINT8 RGB"
                }
            }
            // EfficientDet-Lite0 要求 RGB 原始字节；可选 YOLO 的输入语义是 RGB / 255。
            val channels = when {
                efficientDet || type == DataType.FLOAT32 -> IntArray(256) { it }
                else -> {
                    val q = tensor.quantizationParams()
                    require(q.scale.isFinite() && q.scale > 0f) { "模型输入缺少有效量化参数" }
                    val range = if (type == DataType.INT8) -128..127 else 0..255
                    IntArray(256) { ((it / 255f) / q.scale + q.zeroPoint).roundToInt().coerceIn(range) }
                }
            }
            val readOutput = if (efficientDet) efficientDetOutput(interpreter) else yoloOutput(interpreter, shape[2], shape[1])
            return Model(
                interpreter = interpreter,
                name = if (efficientDet) "EfficientDet-Lite0 · COCO 80 类" else "YOLOv8n-OIV7 · ${OivLabelMapper.classCount} 类",
                width = shape[2],
                height = shape[1],
                inputType = type,
                channelValues = channels,
                input = directBuffer(tensor.numBytes()),
                bitmap = Bitmap.createBitmap(shape[2], shape[1], Bitmap.Config.ARGB_8888),
                readOutput = readOutput,
            )
        } catch (failure: Throwable) {
            interpreter.close()
            throw failure
        }
    }

    private fun efficientDetOutput(interpreter: Interpreter): (ByteBuffer, LetterboxTransform, DecodePolicy) -> List<RawDetection> {
        val names = listOf("StatefulPartitionedCall:3", "StatefulPartitionedCall:2", "StatefulPartitionedCall:1", "StatefulPartitionedCall:0")
        val tensors = (0 until interpreter.outputTensorCount).associateBy { interpreter.getOutputTensor(it).name() }
        require(tensors.keys.containsAll(names)) { "内置模型的框、类别、分数或数量张量缺失" }
        val indices = names.map(tensors::getValue)
        val capacity = interpreter.getOutputTensor(indices[0]).shape().getOrNull(1) ?: 0
        val expected = listOf(intArrayOf(1, capacity, 4), intArrayOf(1, capacity), intArrayOf(1, capacity), intArrayOf(1))
        require(capacity > 0 && indices.zip(expected).all { (index, shape) ->
            val tensor = interpreter.getOutputTensor(index)
            tensor.dataType() == DataType.FLOAT32 && tensor.shape().contentEquals(shape)
        }) { "内置模型输出张量类型或形状不匹配" }

        val boxes = Array(1) { Array(capacity) { FloatArray(4) } }
        val classes = Array(1) { FloatArray(capacity) }
        val scores = Array(1) { FloatArray(capacity) }
        val count = FloatArray(1)
        val outputs = mapOf(indices[0] to boxes, indices[1] to classes, indices[2] to scores, indices[3] to count)
        val labels = context.assets.open(RecognitionConfig.FALLBACK_LABELS_ASSET).bufferedReader().use { it.readLines() }
        val decoder = EfficientDetOutputDecoder(labels)
        return { input, transform, policy ->
            interpreter.runForMultipleInputsOutputs(arrayOf(input), outputs)
            decoder.decode(boxes[0], classes[0], scores[0], count[0], transform, policy.threshold)
        }
    }

    private fun yoloOutput(interpreter: Interpreter, width: Int, height: Int): (ByteBuffer, LetterboxTransform, DecodePolicy) -> List<RawDetection> {
        check(OivLabelMapper.loadFromContext(context) && OivLabelMapper.classCount >= 2) {
            "YOLO 标签未加载：${OivLabelMapper.loadError ?: "类别数不足"}"
        }
        val decoder = YoloOutputDecoder(OivLabelMapper.classCount, width, height)
        val index = (0 until interpreter.outputTensorCount).firstOrNull {
            decoder.detectLayout(interpreter.getOutputTensor(it).shape()) != null
        } ?: error("无法识别 YOLO 输出张量")
        val tensor = interpreter.getOutputTensor(index)
        val shape = tensor.shape()
        val type = tensor.dataType()
        val quantized = type == DataType.INT8 || type == DataType.UINT8
        require(type == DataType.FLOAT32 || quantized) { "不支持的 YOLO 输出类型 $type" }
        val q = tensor.quantizationParams()
        require(!quantized || (q.scale.isFinite() && q.scale > 0f)) { "YOLO 输出缺少有效量化参数" }
        val buffer = directBuffer(tensor.numBytes())
        val floats = FloatArray(tensor.numElements())
        val outputs = mapOf(index to buffer)
        return { input, transform, policy ->
            buffer.rewind()
            interpreter.runForMultipleInputsOutputs(arrayOf(input), outputs)
            buffer.rewind()
            if (type == DataType.FLOAT32) {
                buffer.asFloatBuffer().get(floats)
            } else {
                for (i in floats.indices) {
                    val byte = buffer.get().toInt()
                    val value = if (type == DataType.UINT8) byte and 0xFF else byte
                    floats[i] = (value - q.zeroPoint) * q.scale
                }
            }
            decoder.decode(
                data = floats,
                shape = shape,
                transform = transform,
                confidenceThreshold = policy.threshold,
                labelNameAt = OivLabelMapper::rawNameAt,
                ignored = { label -> OivLabelMapper.isIgnored(label) && !(policy.allowHand && label.equals("human hand", true)) },
            )
        }
    }

    @Synchronized
    override fun detect(frame: PerceptionFrame): DetectionBatch {
        val active = model ?: return DetectionBatch(emptyList(), 0f, info.statusMessage, hasError = true)
        val start = SystemClock.elapsedRealtimeNanos()
        return try {
            val src = (frame as? BitmapFrameProvider)?.toRawBitmap() ?: error("无法读取相机帧")
            val transform = try {
                drawInput(active, src, frame.rotationDegrees)
            } finally {
                src.recycle()
            }
            fillInput(active)
            val raw = active.readOutput(active.input, transform, OBSTACLE_POLICY)
            val detections = DetectionPostProcessor.process(raw, maxDetections)
            DetectionBatch(detections, elapsedMs(start), info.statusMessage)
        } catch (error: Exception) {
            DetectionBatch(emptyList(), elapsedMs(start), "识别处理失败：${error.message ?: error.javaClass.simpleName}", hasError = true)
        }
    }

    /** Borrowed bitmap. Private search never modifies the obstacle decoder policy or the global hand filter. */
    @Synchronized
    internal fun personalProposals(
        src: Bitmap, rotation: Int, threshold: Float, allowHand: Boolean, scanLimit: Int, nmsIou: Float,
    ): List<PersonalProposal> {
        val active = model ?: return emptyList()
        val transform = drawInput(active, src, rotation)
        fillInput(active)
        return active.readOutput(active.input, transform, DecodePolicy(threshold, allowHand))
            .filter { it.box.area > 0f && it.confidence.isFinite() && it.confidence in threshold..1f }
            .sortedByDescending { it.confidence }
            .let { ranked ->
                buildList {
                    for (detection in ranked) {
                        if (size >= scanLimit) break
                        if (none { it.rawLabel.equals(detection.rawLabel, true) && it.box.iou(detection.box) > nmsIou }) {
                            add(PersonalProposal(detection.box, detection.confidence, detection.rawLabel))
                        }
                    }
                }
            }
    }

    private fun drawInput(model: Model, src: Bitmap, rotation: Int): LetterboxTransform {
        val degrees = Math.floorMod(rotation, 360)
        val swapped = degrees == 90 || degrees == 270
        val width = if (swapped) src.height else src.width
        val height = if (swapped) src.width else src.height
        val transform = LetterboxTransform.compute(width, height, model.width, model.height)

        model.canvas.drawColor(paddingColor)
        drawMatrix.setTranslate(-src.width / 2f, -src.height / 2f)
        drawMatrix.postRotate(degrees.toFloat())
        drawMatrix.postScale(transform.scaledWidth.toFloat() / width, transform.scaledHeight.toFloat() / height)
        drawMatrix.postTranslate(
            transform.padLeft + transform.scaledWidth / 2f,
            transform.padTop + transform.scaledHeight / 2f,
        )
        model.canvas.drawBitmap(src, drawMatrix, drawPaint)
        return transform
    }

    private fun fillInput(model: Model) {
        model.bitmap.getPixels(model.pixels, 0, model.width, 0, 0, model.width, model.height)
        val input = model.input
        input.rewind()
        if (model.inputType == DataType.FLOAT32) {
            val floats = input.asFloatBuffer()
            for (pixel in model.pixels) {
                floats.put(Color.red(pixel) / 255f)
                floats.put(Color.green(pixel) / 255f)
                floats.put(Color.blue(pixel) / 255f)
            }
        } else {
            val values = model.channelValues
            for (pixel in model.pixels) {
                input.put(values[Color.red(pixel)].toByte())
                input.put(values[Color.green(pixel)].toByte())
                input.put(values[Color.blue(pixel)].toByte())
            }
        }
        input.rewind()
    }

    @Synchronized
    override fun close() {
        model?.let {
            it.interpreter.close()
            it.bitmap.recycle()
        }
        model = null
        info = info.copy(isReady = false, statusMessage = "识别模型已关闭")
    }

    private fun directBuffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

    private fun elapsedMs(start: Long): Float = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000f

    companion object {
        private val OBSTACLE_POLICY = DecodePolicy(RecognitionConfig.CONF_THRESHOLD)
        private const val TAG = "VisionAidDetector"
        private const val VERSION = "tflite-3"
    }
}
