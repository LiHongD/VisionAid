package com.visionaid.perception

import com.visionaid.perception.analysis.LumaQualityAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundingBoxTest {

    @Test
    fun iouOfIdenticalBoxesIsOne() {
        val b = BoundingBox(0.1f, 0.2f, 0.5f, 0.8f)
        assertEquals(1f, b.iou(b), 1e-5f)
    }

    @Test
    fun iouOfDisjointBoxesIsZero() {
        val a = BoundingBox(0f, 0f, 0.2f, 0.2f)
        val b = BoundingBox(0.5f, 0.5f, 0.8f, 0.8f)
        assertEquals(0f, a.iou(b), 1e-5f)
    }

    @Test
    fun iouOfHalfOverlapIsComputedCorrectly() {
        val a = BoundingBox(0f, 0f, 0.4f, 0.2f) // area 0.08
        val b = BoundingBox(0.2f, 0f, 0.6f, 0.2f) // area 0.08, intersection 0.2*0.2=0.04
        assertEquals(0.04f / 0.12f, a.iou(b), 1e-4f)
    }

    @Test
    fun geometryGettersAndClamp() {
        val b = BoundingBox(-0.2f, 0.5f, 0.4f, 1.3f)
        assertEquals(0.6f, b.width, 1e-5f)
        assertEquals(0.1f, b.centerX, 1e-5f)
        assertEquals(0.9f, b.centerY, 1e-5f)
        val c = b.clamped()
        assertEquals(BoundingBox(0f, 0.5f, 0.4f, 1f), c)
    }
}

class LumaQualityAnalyzerTest {

    private fun frame(w: Int, h: Int, rowStride: Int = w, f: (Int, Int) -> Int): ByteArray {
        val a = ByteArray(rowStride * h)
        for (y in 0 until h) for (x in 0 until w) a[y * rowStride + x] = f(x, y).coerceIn(0, 255).toByte()
        return a
    }

    private fun qualityOf(a: ByteArray, w: Int, h: Int, rowStride: Int = w, pixelStride: Int = 1): FrameQuality =
        LumaQualityAnalyzer.analyzeAndClassify(a, w, h, rowStride, pixelStride).second

    @Test
    fun flatGrayFrameIsOccluded() {
        val a = frame(64, 64) { _, _ -> 128 }
        assertEquals(FrameQuality.OCCLUDED, qualityOf(a, 64, 64))
    }

    @Test
    fun nearlyBlackFrameIsTooDark() {
        val a = frame(64, 64) { _, _ -> 8 }
        assertEquals(FrameQuality.TOO_DARK, qualityOf(a, 64, 64))
    }

    @Test
    fun nearlyWhiteFrameIsTooBright() {
        val a = frame(64, 64) { _, _ -> 250 }
        assertEquals(FrameQuality.TOO_BRIGHT, qualityOf(a, 64, 64))
    }

    @Test
    fun texturedFrameIsGood() {
        val a = frame(64, 64) { x, y -> ((x * 7 + y * 5) % 180) + 30 }
        val (stats, quality) = LumaQualityAnalyzer.analyzeAndClassify(a, 64, 64)
        assertTrue("mean=${stats.meanLuma}", stats.meanLuma > 60f)
        assertTrue("std=${stats.lumaStdDev}", stats.lumaStdDev > 20f)
        assertEquals(FrameQuality.GOOD, quality)
    }

    @Test
    fun lowGradientHalfSplitFrameIsBlurry() {
        // 左右两块常数，只有中间一条突变：方差足够大（不是遮挡），但整体几乎没有梯度 → 模糊
        val a = frame(64, 64) { x, _ -> if (x < 32) 100 else 160 }
        assertEquals(FrameQuality.BLURRY, qualityOf(a, 64, 64))
    }

    @Test
    fun paddedRowStrideIsHandled() {
        val w = 64
        val h = 64
        val stride = w + 10
        val a = frame(w, h, stride) { x, y -> ((x * 7 + y * 5) % 180) + 30 }
        val plain = frame(w, h, w) { x, y -> ((x * 7 + y * 5) % 180) + 30 }
        val paddedStats = LumaQualityAnalyzer.analyze(a, w, h, stride, 1)
        val plainStats = LumaQualityAnalyzer.analyze(plain, w, h, w, 1)
        assertEquals(plainStats.meanLuma, paddedStats.meanLuma, 0.01f)
        assertEquals(plainStats.lumaStdDev, paddedStats.lumaStdDev, 0.01f)
        assertEquals(plainStats.sharpness, paddedStats.sharpness, 0.01f)
    }
}