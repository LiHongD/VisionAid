package com.visionaid.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalItemsTest {
    private val selector = ForegroundCropSelector(.75f, .85f, .10f, .50f, .45f, .25f)

    @Test
    fun cosineFromNormalizedVectorsAndInvalidInput() {
        val a = floatArrayOf(3f, 4f)
        val b = floatArrayOf(10f, 0f)
        assertTrue(EmbeddingVectors.normalize(a))
        assertTrue(EmbeddingVectors.normalize(b))
        assertEquals(.6f, EmbeddingVectors.cosine(a, b), 1e-6f)
        assertEquals(1f, EmbeddingVectors.cosine(a, a), 1e-6f)
        assertFalse(EmbeddingVectors.normalize(floatArrayOf(0f, 0f)))
        assertFalse(EmbeddingVectors.normalize(floatArrayOf(Float.NaN, 1f)))
    }

    @Test
    fun enrollmentRejectsRepeatAndCopiesReusableBuffer() {
        val capture = PersonalEnrollment(2, 2, .94f)
        val frame = floatArrayOf(1f, 0f)
        assertTrue(capture.offer(frame))
        frame[1] = .15f
        assertFalse(capture.offer(frame))
        frame[0] = 0f
        assertTrue(capture.offer(frame))
        assertFalse(capture.offer(floatArrayOf(-1f, 0f)))
        val samples = capture.snapshot()
        assertEquals(1f, samples[0][0], 0f)
        assertEquals(1f, samples[1][1], 0f)
        samples[0][0] = 0f
        assertEquals(1f, capture.snapshot()[0][0], 0f)
    }

    @Test
    fun enrollmentPrefersCentralForegroundAndUsesPixelSquareAsFallback() {
        val hand = proposal(.42f, .58f, "Human hand")
        val person = proposal(.35f, .65f, "Person")
        val backdrop = PersonalProposal(BoundingBox(.01f, .01f, .99f, .99f), .95f, "Table")
        val cup = proposal(.5f, .7f, "Cup")
        val other = proposal(.10f, .25f, "Bottle")
        val crop = selector.enrollment(listOf(hand, person, backdrop, cup, other), 480, 640)
        assertEquals(.48f, crop.left, 1e-6f)
        assertEquals(.72f, crop.right, 1e-6f)
        val fallback = selector.enrollment(listOf(hand, person, backdrop), 480, 640)
        assertEquals(240f, fallback.width * 480, 1e-4f)
        assertEquals(240f, fallback.height * 640, 1e-4f)
        assertEquals(.5f, fallback.centerY, 1e-6f)
    }

    @Test
    fun reducedBudgetPreservesOneLocalizedBoxAndExplorationWindows() {
        val bottle = proposal(.08f, .23f, "Bottle")
        val cropped = selector.search(listOf(bottle), 480, 640, 6, 3)
        assertEquals(3, cropped.size)
        assertEquals(bottle.box, cropped.single { it.detectedObject != null }.detectedObject)
        assertEquals(.5f, cropped[0].bounds.centerX, 1e-6f)
        assertTrue(cropped[2].bounds.centerX > .5f)
        val fallback = selector.search(emptyList(), 480, 640, 6, 3)
        assertEquals(3, fallback.size)
        fallback.forEach { assertNull(it.detectedObject) }
        assertNotEquals(fallback[1], fallback[2])
    }

    private fun proposal(left: Float, right: Float, label: String) =
        PersonalProposal(BoundingBox(left, .35f, right, .65f), .8f, label)
}
