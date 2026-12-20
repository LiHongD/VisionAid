package com.visionaid.assist

import com.visionaid.assist.phone.perception.DetectionPostProcessor
import com.visionaid.assist.phone.perception.EfficientDetOutputDecoder
import com.visionaid.assist.phone.perception.LetterboxTransform
import com.visionaid.perception.ObstacleClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class EfficientDetOutputDecoderTest {
    private val assets = File("src/main/assets/models")
    private val labels = assets.resolve("efficientdet_labels.tsv").readLines()
    private val decoder = EfficientDetOutputDecoder(labels)
    private val transform = LetterboxTransform.compute(640, 480, 320, 320)

    @Test
    fun bundledLabelIndicesMatchModelMetadata() {
        val original = ZipFile(assets.resolve("efficientdet_lite0.tflite")).use { model ->
            model.getInputStream(model.getEntry("labelmap.txt")).bufferedReader().use { it.readLines() }
        }
        assertEquals(original, labels.map { it.substringBefore('\t') })
    }

    @Test
    fun preservesCocoGapsAndSeparatesAlertsFromEverydayObjects() {
        // COCO indices are sparse. A class ID is an index, including the unused slots.
        val boxes = arrayOf(
            floatArrayOf(.25f, .10f, .75f, .30f),
            floatArrayOf(.25f, .35f, .75f, .52f),
            floatArrayOf(.25f, .56f, .75f, .80f),
            floatArrayOf(.25f, .80f, .75f, .95f),
        )
        val raw = decoder.decode(boxes, floatArrayOf(0f, 11f, 61f, 51f), floatArrayOf(.90f, .99f, .82f, .61f), 4f, transform)
        val detections = DetectionPostProcessor.process(raw)
        assertEquals(listOf("人", "椅子", "香蕉"), detections.map { it.displayName })
        assertEquals(listOf(ObstacleClass.PERSON, ObstacleClass.CHAIR, ObstacleClass.OTHER), detections.map { it.label })
        assertTrue(detections[0].voiceAlert)
        assertTrue(detections[1].voiceAlert)
        assertFalse(detections[2].voiceAlert)
        assertEquals(1f / 6f, detections[0].box.top, 1e-6f)
        assertEquals(5f / 6f, detections[0].box.bottom, 1e-6f)
    }

    @Test
    fun ignoresUnusedRowsAndMalformedOutput() {
        val box = floatArrayOf(.3f, .1f, .7f, .8f)
        val boxes = arrayOf(box, box, floatArrayOf(Float.NaN, .1f, .7f, .8f), box)
        val classes = floatArrayOf(.5f, 5f, 0f, 0f)
        val scores = floatArrayOf(.98f, .85f, .99f, .93f)
        val raw = decoder.decode(boxes, classes, scores, 3f, transform)
        assertEquals(listOf("bus"), raw.map { it.rawLabel })
        assertTrue(decoder.decode(boxes, classes, scores, Float.NaN, transform).isEmpty())
    }

    @Test
    fun lowConfidenceProposalIsVisibleOnlyWithAnExplicitPrivateThreshold() {
        val boxes = arrayOf(floatArrayOf(.30f, .20f, .65f, .55f))
        val classes = floatArrayOf(61f)
        val scores = floatArrayOf(.28f)
        fun decodeDefault() = decoder.decode(boxes, classes, scores, 1f, transform)
        assertTrue(decodeDefault().isEmpty())
        val privateProposals = decoder.decode(boxes, classes, scores, 1f, transform, threshold = .20f)
        assertEquals(1, privateProposals.size)
        assertTrue(decodeDefault().isEmpty())
    }
}
