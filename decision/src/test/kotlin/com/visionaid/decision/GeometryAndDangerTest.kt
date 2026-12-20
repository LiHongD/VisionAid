package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.ObstacleClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryMappersTest {

    private val direction = DirectionMapper(horizontalFovDegrees = 65f, centerHalfAngleDegrees = 12f, hysteresisDegrees = 3f)
    private val distance = DistanceMapper(horizontalFovDegrees = 65f)

    @Test
    fun frameCenterMapsToZeroDegrees() {
        assertEquals(0f, direction.angleDegrees(0.5f), 0.01f)
    }

    @Test
    fun rightSideIsPositiveAndLeftIsNegative() {
        assertTrue(direction.angleDegrees(0.8f) > 12f)
        assertTrue(direction.angleDegrees(0.2f) < -12f)
        assertEquals(direction.angleDegrees(0.2f), -direction.angleDegrees(0.8f), 0.01f)
    }

    @Test
    fun directionBucketsAtDefaultThresholds() {
        assertEquals(HorizontalDirection.LEFT, direction.direction(-20f))
        assertEquals(HorizontalDirection.CENTER, direction.direction(0f))
        assertEquals(HorizontalDirection.CENTER, direction.direction(10f))
        assertEquals(HorizontalDirection.RIGHT, direction.direction(20f))
    }

    @Test
    fun directionHysteresisKeepsPreviousBucketNearBoundary() {
        // 13.5° 已超过 12°，但上一帧是 CENTER 且在 12+3 的滞回带内 → 保持 CENTER
        assertEquals(HorizontalDirection.CENTER, direction.direction(13.5f, HorizontalDirection.CENTER))
        // 16° 超出滞回带 → 切换为 RIGHT
        assertEquals(HorizontalDirection.RIGHT, direction.direction(16f, HorizontalDirection.CENTER))
        // 上一帧 LEFT：-14° 仍在 -(12-3) 之外 → 保持 LEFT；回到 -8° 才切回 CENTER
        assertEquals(HorizontalDirection.LEFT, direction.direction(-14f, HorizontalDirection.LEFT))
        assertEquals(HorizontalDirection.CENTER, direction.direction(-8f, HorizontalDirection.LEFT))
    }

    @Test
    fun clockHourMapsAngleToClockFaceWithin10To2() {
        assertEquals(12, direction.clockHour(0f))
        assertEquals(12, direction.clockHour(9f))
        assertEquals(1, direction.clockHour(15f))   // 12° < 15° ≤ 22° → 右侧一级
        assertEquals(2, direction.clockHour(25f))   // > 22° → 右侧二级
        assertEquals(2, direction.clockHour(60f))
        assertEquals(11, direction.clockHour(-15f))
        assertEquals(10, direction.clockHour(-25f))
        assertEquals(10, direction.clockHour(-60f))
        // 极端角度仍夹取在 10–2 点之间
        assertEquals(2, direction.clockHour(89f))
        assertEquals(10, direction.clockHour(-89f))
    }

    @Test
    fun boundaryXRoundTripsToAngle() {
        val bx = direction.boundaryX(12f)
        assertEquals(12f, direction.angleDegrees(bx), 0.2f)
        assertEquals(1f - bx, direction.boundaryX(-12f), 0.001f)
        assertTrue(bx > 0.5f && bx < 0.75f)
    }

    @Test
    fun distanceBandBoundaries() {
        assertEquals(DistanceBand.IMMINENT, distance.bandOf(0.99f))
        assertEquals(DistanceBand.NEAR, distance.bandOf(1.0f))
        assertEquals(DistanceBand.NEAR, distance.bandOf(1.99f))
        assertEquals(DistanceBand.FAR, distance.bandOf(2.0f))
        assertEquals(DistanceBand.FAR, distance.bandOf(4.0f))
        assertEquals(DistanceBand.OUT_OF_RANGE, distance.bandOf(4.01f))
        assertTrue(DistanceBand.IMMINENT.isCloserThan(DistanceBand.NEAR))
        assertTrue(DistanceBand.NEAR.isCloserThan(DistanceBand.FAR))
        assertTrue(!DistanceBand.FAR.isCloserThan(DistanceBand.NEAR))
    }

    @Test
    fun monocularHeuristicUsesPinholeModel() {
        val focal = distance.focalLengthPx(640)
        val box = BoundingBox(0.4f, 0.5f, 0.6f, 0.8f) // height 0.3 → 144px
        val d = distance.estimateDistanceMeters(ObstacleClass.CHAIR, box, 640, 480)
        assertEquals(focal * 0.85f / 144f, d, 0.01f)
        // 框越大（离得越近）估算距离越小
        val near = distance.estimateDistanceMeters(ObstacleClass.CHAIR, BoundingBox(0.3f, 0.3f, 0.7f, 0.9f), 640, 480)
        assertTrue(near < d)
        // 结果被夹取在 [0.3, 15] 米
        assertTrue(distance.estimateDistanceMeters(ObstacleClass.CHAIR, BoundingBox(0f, 0f, 1f, 1f), 640, 480) >= 0.3f)
        assertTrue(distance.estimateDistanceMeters(ObstacleClass.CHAIR, BoundingBox(0.5f, 0.5f, 0.51f, 0.501f), 640, 480) <= 15f)
    }
}

class DangerPolicyTest {

    @Test
    fun imminentIsAlwaysCritical() {
        assertEquals(DangerLevel.CRITICAL, DangerPolicy.level(ObstacleClass.DOOR, DistanceBand.IMMINENT, HorizontalDirection.LEFT))
        assertEquals(DangerLevel.CRITICAL, DangerPolicy.level(ObstacleClass.PERSON, DistanceBand.IMMINENT, HorizontalDirection.CENTER))
    }

    @Test
    fun nearCenterOrHighRiskIsHigh() {
        assertEquals(DangerLevel.HIGH, DangerPolicy.level(ObstacleClass.CHAIR, DistanceBand.NEAR, HorizontalDirection.CENTER))
        assertEquals(DangerLevel.HIGH, DangerPolicy.level(ObstacleClass.PERSON, DistanceBand.NEAR, HorizontalDirection.LEFT))
        assertEquals(DangerLevel.HIGH, DangerPolicy.level(ObstacleClass.VEHICLE, DistanceBand.NEAR, HorizontalDirection.RIGHT))
        assertEquals(DangerLevel.HIGH, DangerPolicy.level(ObstacleClass.STAIRS, DistanceBand.NEAR, HorizontalDirection.LEFT))
    }

    @Test
    fun nearSideLowRiskIsMediumAndFarCenterHighRiskIsMedium() {
        assertEquals(DangerLevel.MEDIUM, DangerPolicy.level(ObstacleClass.CHAIR, DistanceBand.NEAR, HorizontalDirection.LEFT))
        assertEquals(DangerLevel.MEDIUM, DangerPolicy.level(ObstacleClass.PERSON, DistanceBand.FAR, HorizontalDirection.CENTER))
        assertEquals(DangerLevel.MEDIUM, DangerPolicy.level(ObstacleClass.STAIRS, DistanceBand.FAR, HorizontalDirection.CENTER))
    }

    @Test
    fun farLowRiskIsLow() {
        assertEquals(DangerLevel.LOW, DangerPolicy.level(ObstacleClass.CHAIR, DistanceBand.FAR, HorizontalDirection.CENTER))
        assertEquals(DangerLevel.LOW, DangerPolicy.level(ObstacleClass.DOOR, DistanceBand.FAR, HorizontalDirection.LEFT))
        assertEquals(DangerLevel.LOW, DangerPolicy.level(ObstacleClass.PERSON, DistanceBand.FAR, HorizontalDirection.RIGHT))
    }

    @Test
    fun scoreOrdersByProximityThenRiskThenDirection() {
        val s1 = DangerPolicy.score(ObstacleClass.VEHICLE, DistanceBand.IMMINENT, HorizontalDirection.CENTER)
        val s2 = DangerPolicy.score(ObstacleClass.CHAIR, DistanceBand.NEAR, HorizontalDirection.CENTER)
        val s3 = DangerPolicy.score(ObstacleClass.CHAIR, DistanceBand.FAR, HorizontalDirection.CENTER)
        val s4 = DangerPolicy.score(ObstacleClass.DOOR, DistanceBand.FAR, HorizontalDirection.LEFT)
        val s5 = DangerPolicy.score(ObstacleClass.CHAIR, DistanceBand.FAR, HorizontalDirection.LEFT)
        assertTrue(s1 > s2 && s2 > s3 && s3 > s5)
        assertTrue(s3 > s4)
        assertTrue(s1 <= 1.0001f)
    }
}