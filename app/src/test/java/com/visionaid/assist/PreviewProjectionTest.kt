package com.visionaid.assist

import androidx.compose.ui.geometry.Size
import com.visionaid.assist.ui.PreviewProjection
import com.visionaid.perception.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewProjectionTest {
    @Test
    fun portraitPreviewClipsHorizontalEdgesAndPreservesCenter() {
        val projection = PreviewProjection(Size(360f, 800f), null)
        assertEquals(180f, projection.x(.5f), 0f)
        val centered = projection.box(BoundingBox(.25f, .25f, .75f, .75f))
        assertEquals(30f, centered.left, 1e-5f)
        assertEquals(330f, centered.right, 1e-5f)
        assertEquals(200f, centered.top, 1e-5f)
        assertTrue(projection.box(BoundingBox(0f, 0f, .1f, .2f)).isEmpty)
    }
}
