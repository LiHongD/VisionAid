package com.visionaid.assist.phone.personal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.EmbeddingVectors
import com.visionaid.perception.ImageEmbedder
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.min

internal data class EmbedderFrame(val bitmap: Bitmap, val rotation: Int, val uprightWidth: Int, val uprightHeight: Int)

/** Every instance is owned by its camera analysis worker. */
internal class TfliteImageEmbedder(context: Context) : ImageEmbedder<EmbedderFrame> {
    private val size = PersonalSearchConfig.MODEL_SIZE
    private val input = ByteBuffer.allocateDirect(size * size * 3 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    private val pixels = IntArray(size * size)
    private val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(image)
    private val transform = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val inputFloats = input.asFloatBuffer()
    private val interpreter: Interpreter
    private val output: ByteBuffer
    private val outputFloats: java.nio.FloatBuffer
    override val modelId: String
    override val dimensions: Int

    init {
        try {
            val model = context.assets.openFd(PersonalSearchConfig.MODEL_ASSET).use { afd ->
                FileInputStream(afd.fileDescriptor).use { stream ->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(model.asReadOnlyBuffer())
            modelId = digest.digest().joinToString("") { "%02x".format(it) }
            interpreter = Interpreter(model, Interpreter.Options().setNumThreads(PersonalSearchConfig.THREADS).setUseXNNPACK(true))
            try {
                require(interpreter.inputTensorCount == 1 && interpreter.outputTensorCount == 1)
                val source = interpreter.getInputTensor(0)
                val target = interpreter.getOutputTensor(0)
                require(source.dataType() == DataType.FLOAT32 && source.shape().contentEquals(intArrayOf(1, size, size, 3)))
                val shape = target.shape()
                require(target.dataType() == DataType.FLOAT32 && shape.size == 2 && shape[0] == 1 && shape[1] in 2..2048)
                dimensions = shape[1]
                output = ByteBuffer.allocateDirect(target.numBytes()).order(ByteOrder.nativeOrder())
                outputFloats = output.asFloatBuffer()
            } catch (e: Throwable) {
                interpreter.close()
                throw e
            }
        } catch (e: Throwable) {
            image.recycle()
            throw e
        }
    }

    override fun embed(image: EmbedderFrame, crop: BoundingBox, output: FloatArray): Boolean {
        require(output.size == dimensions)
        val w = crop.width * image.uprightWidth
        val h = crop.height * image.uprightHeight
        if (w < 2 || h < 2) return false
        val zoom = min(size / w, size / h)
        val dx = (size - w * zoom) / 2f
        val dy = (size - h * zoom) / 2f
        val bitmap = image.bitmap
        canvas.drawColor(Color.rgb(114, 114, 114))
        transform.setTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
        transform.postRotate(image.rotation.toFloat())
        transform.postTranslate(image.uprightWidth / 2f - crop.left * image.uprightWidth,
            image.uprightHeight / 2f - crop.top * image.uprightHeight)
        transform.postScale(zoom, zoom)
        transform.postTranslate(dx, dy)
        val save = canvas.save()
        canvas.clipRect(dx, dy, dx + w * zoom, dy + h * zoom)
        canvas.drawBitmap(bitmap, transform, paint)
        canvas.restoreToCount(save)

        this.image.getPixels(pixels, 0, size, 0, 0, size, size)
        inputFloats.clear()
        for (pixel in pixels) {
            inputFloats.put(((pixel shr 16) and 255).toFloat())
            inputFloats.put(((pixel shr 8) and 255).toFloat())
            inputFloats.put((pixel and 255).toFloat())
        }
        input.rewind()
        this.output.rewind()
        interpreter.run(input, this.output)
        outputFloats.rewind()
        outputFloats.get(output)
        return EmbeddingVectors.normalize(output)
    }

    fun thumbnail(): ByteArray {
        val thumb = Bitmap.createScaledBitmap(image, PersonalSearchConfig.THUMB_SIZE, PersonalSearchConfig.THUMB_SIZE, true)
        return try {
            ByteArrayOutputStream().use {
                check(thumb.compress(Bitmap.CompressFormat.JPEG, 80, it))
                it.toByteArray()
            }
        } finally {
            thumb.recycle()
        }
    }

    override fun close() {
        interpreter.close()
        image.recycle()
    }
}
