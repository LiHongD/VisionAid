package com.visionaid.assist

import com.visionaid.assist.phone.perception.OverlayStabilizer
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.ObstacleClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画面叠加层轻量防抖：2 帧确认 / 1 帧保留 / 跨标签隔离 / TopK / reset */
class OverlayStabilizerTest {

    private fun det(
        raw: String = "Chair",
        conf: Float = 0.80f,
        l: Float = 0.40f,
        t: Float = 0.40f,
        r: Float = 0.60f,
        b: Float = 0.80f,
    ) = Detection(
        label = ObstacleClass.CHAIR,
        confidence = conf,
        box = BoundingBox(l, t, r, b),
        rawLabel = raw,
        displayName = raw,
    )

    @Test
    fun requiresTwoConsecutiveFramesBeforeShowing() {
        val s = OverlayStabilizer()
        assertTrue(s.update(listOf(det())).isEmpty())
        val second = s.update(listOf(det(conf = 0.85f)))
        assertEquals(1, second.size)
        assertEquals(0.85f, second[0].confidence, 0f)
        assertEquals(1, s.trackCount)
    }

    @Test
    fun singleFrameGlitchNeverShows() {
        val s = OverlayStabilizer()
        assertTrue(s.update(listOf(det()).take(1)).isEmpty())
        // 下一帧消失：未确认轨迹直接淘汰
        assertTrue(s.update(emptyList()).isEmpty())
        assertEquals(0, s.trackCount)
    }

    @Test
    fun confirmedTrackSurvivesOneMissedFrameThenIsDropped() {
        val s = OverlayStabilizer()
        s.update(listOf(det()))
        assertEquals(1, s.update(listOf(det())).size)
        // 丢失 1 帧：保留旧框（沿用最后一次位置与置信度）
        val kept = s.update(emptyList())
        assertEquals(1, kept.size)
        assertEquals(0.80f, kept[0].confidence, 0f)
        // 连续丢失第 2 帧：移除
        assertTrue(s.update(emptyList()).isEmpty())
        assertEquals(0, s.trackCount)
    }

    @Test
    fun staleTrackCanBeRevivedWithinKeepWindow() {
        val s = OverlayStabilizer()
        s.update(listOf(det()))
        s.update(listOf(det()))
        assertTrue(s.update(emptyList()).isEmpty().not()) // 保留 1 帧
        val revived = s.update(listOf(det(conf = 0.90f)))
        assertEquals(1, revived.size)
        assertEquals(0.90f, revived[0].confidence, 0f)
    }

    @Test
    fun differentLabelsAtSamePlaceDoNotShareTrack() {
        val s = OverlayStabilizer()
        assertTrue(s.update(listOf(det(raw = "Chair"))).isEmpty())
        // 同一位置换成 Couch：不能复用 Chair 的轨迹直接确认
        assertTrue(s.update(listOf(det(raw = "Couch"))).isEmpty())
        // 再出现 Couch 才确认
        val out = s.update(listOf(det(raw = "Couch")))
        assertEquals(1, out.size)
        assertEquals("Couch", out[0].rawLabel)
    }

    @Test
    fun lowIouMovementNeedsReconfirmation() {
        val s = OverlayStabilizer()
        s.update(listOf(det(l = 0.05f, r = 0.25f)))
        // 同一标签但位置跳到完全不相交的地方 → 视为新轨迹，不确认
        val moved = s.update(listOf(det(l = 0.70f, r = 0.90f)))
        assertTrue(moved.isEmpty())
        // 稳定后确认
        val confirmed = s.update(listOf(det(l = 0.70f, r = 0.90f, conf = 0.88f)))
        assertEquals(1, confirmed.size)
        assertEquals(0.88f, confirmed[0].confidence, 0f)
    }

    @Test
    fun outputIsSortedByConfidenceAndTruncatedToTopK() {
        val s = OverlayStabilizer(topK = 6)
        val items = (0 until 9).map { i ->
            val t = 0.01f + i * 0.10f
            det(raw = "Thing$i", conf = 0.40f + i * 0.05f, l = 0.1f, t = t, r = 0.3f, b = t + 0.06f)
        }
        assertTrue(s.update(items).isEmpty()) // 第 1 帧全部待确认
        val out = s.update(items)
        assertEquals(6, out.size)
        for (i in 1 until out.size) assertTrue(out[i - 1].confidence >= out[i].confidence)
        assertEquals(0.80f, out[0].confidence, 1e-4f) // Thing8: 0.40 + 8*0.05
    }

    @Test
    fun resetClearsAllTracks() {
        val s = OverlayStabilizer()
        s.update(listOf(det()))
        s.update(listOf(det()))
        assertEquals(1, s.trackCount)
        s.reset()
        assertEquals(0, s.trackCount)
        assertTrue(s.update(listOf(det())).isEmpty())
    }
}