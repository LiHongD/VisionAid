package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.ObstacleClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporalDebouncerTest {

    private fun candidate(
        label: ObstacleClass = ObstacleClass.CHAIR,
        cx: Float = 0.5f,
        distance: Float = 1.5f,
        conf: Float = 0.8f,
        w: Float = 0.2f,
        h: Float = 0.3f,
        bottom: Float = 0.9f,
    ): CandidateObstacle {
        val box = BoundingBox(cx - w / 2f, bottom - h, cx + w / 2f, bottom)
        val det = Detection(label = label, confidence = conf, box = box, distanceMeters = distance)
        // 用中心 x 粗略换算角度（cx=0.5→0°；cx=0.8→+24°；cx=0.2→-24°）
        val angle = (cx - 0.5f) * 80f
        return CandidateObstacle(det, angleDegrees = angle, distanceMeters = distance, distanceFromDepth = true)
    }

    private fun newDebouncer(confirm: Int = 3, release: Int = 3) = TemporalDebouncer(
        confirmFrames = confirm,
        releaseFrames = release,
        iouMatchThreshold = 0.25f,
        directionMapper = DirectionMapper(65f, 12f, 3f),
        distanceMapper = DistanceMapper(65f),
    )

    @Test
    fun singleFrameFlickerIsNeverConfirmedAndGetsReleased() {
        val d = newDebouncer()
        val r1 = d.update(listOf(candidate()))
        assertTrue(r1.confirmed.isEmpty())
        assertEquals(1, r1.pending.size)
        assertEquals(1, r1.suppressedByDebounce)
        assertFalse(r1.pending[0].confirmed)

        // 连续 4 帧（> releaseFrames=3）无检测 → 轨迹被释放
        repeat(4) { d.update(emptyList()) }
        assertEquals(0, d.activeTrackCount)
        // 闪烁再次出现时仍需从 1 开始累计
        val again = d.update(listOf(candidate()))
        assertTrue(again.confirmed.isEmpty())
        assertEquals(1, again.pending[0].hitFrames)
    }

    @Test
    fun requiresThreeConsecutiveFramesToConfirm() {
        val d = newDebouncer()
        assertTrue(d.update(listOf(candidate())).confirmed.isEmpty())
        assertTrue(d.update(listOf(candidate())).confirmed.isEmpty())
        val third = d.update(listOf(candidate()))
        assertEquals(1, third.confirmed.size)
        val t = third.confirmed[0]
        assertTrue(t.confirmed)
        assertEquals(3, t.hitFrames)
        assertEquals(1, t.trackId)

        // 继续命中：保持同一个 trackId 且仍为已确认
        val fourth = d.update(listOf(candidate(cx = 0.51f)))
        assertEquals(1, fourth.confirmed.size)
        assertEquals(1, fourth.confirmed[0].trackId)
        assertEquals(4, fourth.confirmed[0].hitFrames)
    }

    @Test
    fun hysteresisKeepsTrackConfirmedAcrossShortGapsButNotLongGaps() {
        val d = newDebouncer()
        repeat(3) { d.update(listOf(candidate())) }
        // 丢失 2 帧（≤ releaseFrames=3）：警报以“滞回保持（stale）”形式继续输出，不会闪烁
        repeat(2) {
            val gap = d.update(emptyList())
            assertEquals(1, gap.confirmed.size)
            assertTrue(gap.confirmed[0].stale)
            assertEquals(3, gap.confirmed[0].hitFrames)
        }
        assertEquals(1, d.activeTrackCount)
        // 重新命中：无需重新累计 3 帧，立即恢复为新鲜的已确认警报
        val back = d.update(listOf(candidate()))
        assertEquals(1, back.confirmed.size)
        assertFalse(back.confirmed[0].stale)
        assertEquals(4, back.confirmed[0].hitFrames)

        // 再丢失：第 1~3 帧仍为 stale 保持；第 4 帧（> releaseFrames）彻底释放
        repeat(3) { assertEquals(1, d.update(emptyList()).confirmed.size) }
        assertTrue(d.update(emptyList()).confirmed.isEmpty())
        assertEquals(0, d.activeTrackCount)
        // 释放后重新出现，需要重新累计 3 帧
        val again = d.update(listOf(candidate()))
        assertTrue(again.confirmed.isEmpty())
        assertEquals(1, again.pending.size)
    }

    @Test
    fun directionChangeKeepsSameTrackAndUsesHysteresis() {
        val d = newDebouncer()
        // 从右前方 (cx=0.80 → +24° → RIGHT) 开始，确认
        var r = DebounceResult(emptyList(), emptyList(), 0)
        repeat(3) { r = d.update(listOf(candidate(cx = 0.80f))) }
        assertEquals(HorizontalDirection.RIGHT, r.confirmed[0].direction)
        val trackId = r.confirmed[0].trackId

        // 目标平滑横穿（每帧位移 ≤0.10，IoU 始终 ≥0.33）：同一 trackId 全程保持已确认，
        // 方位按滞回带切换：+9.6°(cx=0.62) 仍为 RIGHT → +8.0°(cx=0.60) 切入 CENTER → -16° 切入 LEFT
        val path = listOf(0.75f, 0.70f, 0.65f, 0.62f, 0.60f, 0.55f, 0.45f, 0.35f, 0.30f, 0.25f, 0.20f)
        var last: TrackedObstacle? = null
        for (cx in path) {
            r = d.update(listOf(candidate(cx = cx)))
            val fresh = r.confirmed.firstOrNull { !it.stale } ?: error("轨迹应持续被确认 @cx=$cx")
            assertEquals(trackId, fresh.trackId)
            last = fresh
            if (cx == 0.62f) assertEquals(HorizontalDirection.RIGHT, fresh.direction)
            if (cx == 0.60f) assertEquals(HorizontalDirection.CENTER, fresh.direction)
            if (cx == 0.45f) assertEquals(HorizontalDirection.CENTER, fresh.direction)
            if (cx == 0.30f) assertEquals(HorizontalDirection.LEFT, fresh.direction)
        }
        // 终点在左前方 (cx=0.2 → -24°)：LEFT，钟表方位 10 点
        assertEquals(HorizontalDirection.LEFT, last!!.direction)
        assertEquals(10, last!!.clockHour)
    }

    @Test
    fun differentLabelAtSamePlaceIsANewTrack() {
        val d = newDebouncer()
        repeat(3) { d.update(listOf(candidate(label = ObstacleClass.CHAIR))) }
        // 同一位置换成 PERSON → 新轨迹，需重新累计 3 帧；旧 CHAIR 进入滞回保持（stale）
        val r1 = d.update(listOf(candidate(label = ObstacleClass.PERSON)))
        assertTrue(r1.pending.any { it.label == ObstacleClass.PERSON })
        assertTrue(r1.confirmed.none { it.label == ObstacleClass.PERSON })
        repeat(2) { d.update(listOf(candidate(label = ObstacleClass.PERSON))) }
        val r4 = d.update(listOf(candidate(label = ObstacleClass.PERSON)))
        assertEquals(1, r4.confirmed.size)
        assertEquals(ObstacleClass.PERSON, r4.confirmed[0].label)
        assertFalse(r4.confirmed[0].stale)
    }

    @Test
    fun distanceBandIsRecomputedEachFrame() {
        val d = newDebouncer(confirm = 1)
        val far = d.update(listOf(candidate(distance = 2.5f))).confirmed[0]
        assertEquals(DistanceBand.FAR, far.distanceBand)
        val near = d.update(listOf(candidate(distance = 1.5f))).confirmed[0]
        assertEquals(DistanceBand.NEAR, near.distanceBand)
        val imminent = d.update(listOf(candidate(distance = 0.8f))).confirmed[0]
        assertEquals(DistanceBand.IMMINENT, imminent.distanceBand)
        assertEquals(1, imminent.trackId)
    }

    @Test
    fun twoObstaclesAreTrackedIndependently() {
        val d = newDebouncer()
        val a = candidate(label = ObstacleClass.CHAIR, cx = 0.2f, distance = 2.5f)
        val b = candidate(label = ObstacleClass.PERSON, cx = 0.8f, distance = 1.2f)
        repeat(3) { d.update(listOf(a, b)) }
        val r = d.update(listOf(a, b))
        assertEquals(2, r.confirmed.size)
        assertEquals(setOf(ObstacleClass.CHAIR, ObstacleClass.PERSON), r.confirmed.map { it.label }.toSet())
        assertTrue(r.confirmed.first { it.label == ObstacleClass.CHAIR }.trackId != r.confirmed.first { it.label == ObstacleClass.PERSON }.trackId)
    }

    @Test
    fun resetClearsAllTracks() {
        val d = newDebouncer()
        repeat(3) { d.update(listOf(candidate())) }
        assertEquals(1, d.activeTrackCount)
        d.reset()
        assertEquals(0, d.activeTrackCount)
        assertTrue(d.update(listOf(candidate())).confirmed.isEmpty())
    }
}