package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.ObstacleClass
import com.visionaid.perception.PerceptionResult
import com.visionaid.perception.SensorSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 601 类适配后的决策层语义：语音预警分流 / 具体物体名播报 / rawLabel 维度 / 独立键 */
class DecisionVoiceSplitTest {
    @Test
    fun weakClassNameDoesNotRemoveTheObstacleWarning() {
        val detector = engine()
        val objectDetection = det(label = ObstacleClass.CHAIR, rawLabel = "chair", displayName = "椅子", distance = .8f)
            .copy(confidence = .55f)
        repeat(2) { detector.onResult(frame(listOf(objectDetection))) }
        val alert = detector.onResult(frame(listOf(objectDetection))).alerts.single()
        assertTrue(alert.shouldAnnounce)
        assertEquals(DangerLevel.CRITICAL, alert.dangerLevel)
        assertTrue(alert.phrase.contains("名称未确认"))
        assertTrue(alert.phrase.contains("停下"))
        assertFalse(alert.phrase.contains("椅子"))
    }

    private var nowMs = 100_000L

    private fun engine(config: DecisionConfig = DecisionConfig()) =
        DecisionEngine(config = config, clockMs = { nowMs })

    private fun det(
        label: ObstacleClass,
        rawLabel: String?,
        cx: Float = 0.5f,
        distance: Float? = 1.5f,
        conf: Float = 0.8f,
        w: Float = 0.06f,
        h: Float = 0.30f,
        voiceAlert: Boolean = true,
        displayName: String? = null,
    ) = Detection(
        label = label,
        confidence = conf,
        box = BoundingBox(cx - w / 2f, 0.90f - h, cx + w / 2f, 0.90f).clamped(),
        distanceMeters = distance,
        rawLabel = rawLabel,
        voiceAlert = voiceAlert,
        displayName = displayName,
    )

    private fun frame(detections: List<Detection>) = PerceptionResult(
        timestampNanos = nowMs * 1_000_000L,
        source = SensorSource.MONOCULAR_RGB,
        frameWidth = 640,
        frameHeight = 480,
        detections = detections,
        quality = com.visionaid.perception.FrameQuality.GOOD,
    )

    @Test
    fun voiceAlertFalseDetectionsAreIgnoredWithoutCountingAsSuppressed() {
        val e = engine()
        val banana = det(label = ObstacleClass.OTHER, rawLabel = "banana", conf = 0.95f, voiceAlert = false, displayName = "香蕉")
        repeat(5) {
            nowMs += 100L
            val s = e.onResult(frame(listOf(banana)))
            assertTrue("仅画面标注的普通物品不得产生警报", s.alerts.isEmpty())
            assertEquals(0, s.pendingDebounceCount)
            assertEquals(0, s.suppressedByConfidence)
        }
    }

    @Test
    fun sameObstacleClassWithDifferentRawLabelsGetsIndependentKeysAndNames() {
        val e = engine()
        val bench = det(label = ObstacleClass.OTHER, rawLabel = "bench", cx = 0.45f, distance = 2.2f, displayName = "长椅")
        val hydrant = det(label = ObstacleClass.OTHER, rawLabel = "fire hydrant", cx = 0.55f, distance = 2.2f, displayName = "消防栓")
        var last: DecisionSnapshot? = null
        repeat(4) {
            nowMs += 100L
            last = e.onResult(frame(listOf(bench, hydrant)))
        }
        val alerts = last!!.alerts
        assertEquals(2, alerts.size)
        val benchAlert = alerts.first { it.rawLabel == "bench" }
        val hydrantAlert = alerts.first { it.rawLabel == "fire hydrant" }
        assertEquals("OTHER|bench|CENTER", benchAlert.key)
        assertEquals("OTHER|fire hydrant|CENTER", hydrantAlert.key)
        assertEquals("长椅", benchAlert.displayName)
        assertEquals("消防栓", hydrantAlert.displayName)
        assertTrue(benchAlert.phrase.contains("长椅"))
        assertTrue(hydrantAlert.phrase.contains("消防栓"))

        // 静音纠错只抑制其中一个 key，另一个仍保持警报
        e.suppressKey(benchAlert.key, 10_000L)
        nowMs += 100L
        val after = e.onResult(frame(listOf(bench, hydrant)))
        assertEquals(1, after.alerts.size)
        assertEquals("fire hydrant", after.alerts[0].rawLabel)
    }

    @Test
    fun stairsAndDoorAreAnnouncedWithConcreteNamesAndFootHint() {
        val e = engine()
        val stairs = det(label = ObstacleClass.STAIRS, rawLabel = "Stairs", distance = 1.5f, displayName = "楼梯")
        var last: DecisionSnapshot? = null
        repeat(3) {
            nowMs += 100L
            last = e.onResult(frame(listOf(stairs)))
        }
        val alert = last!!.alerts.single()
        assertEquals(ObstacleClass.STAIRS, alert.label)
        assertEquals(DangerLevel.HIGH, alert.dangerLevel)
        assertTrue(alert.phrase, alert.phrase.startsWith("请先停下。镜头正前方疑似有楼梯，较近"))
        assertTrue(alert.phrase, alert.phrase.contains("注意脚下"))

        // 未提供 displayName 时回退障碍类通用名（台阶），仍带“注意脚下”
        val e2 = engine()
        val plainStairs = det(label = ObstacleClass.STAIRS, rawLabel = "Stairs", distance = 1.5f, displayName = null)
        var last2: DecisionSnapshot? = null
        repeat(3) {
            nowMs += 100L
            last2 = e2.onResult(frame(listOf(plainStairs)))
        }
        val a2 = last2!!.alerts.single()
        assertEquals(ObstacleClass.STAIRS.displayName, a2.displayName)
        assertTrue(a2.phrase, a2.phrase.contains("正前方疑似有台阶"))
        assertTrue(a2.phrase, a2.phrase.contains("注意脚下"))

        // 门：激活原占位类 DOOR
        val e3 = engine()
        val door = det(label = ObstacleClass.DOOR, rawLabel = "Door", cx = 0.20f, distance = 2.5f, displayName = "门")
        var last3: DecisionSnapshot? = null
        repeat(3) {
            nowMs += 100L
            last3 = e3.onResult(frame(listOf(door)))
        }
        val a3 = last3!!.alerts.single()
        assertEquals(ObstacleClass.DOOR, a3.label)
        assertEquals("门", a3.displayName)
        assertEquals(HorizontalDirection.LEFT, a3.direction)
        assertTrue(a3.phrase, a3.phrase.contains("左前方"))
        assertTrue(a3.phrase, a3.phrase.contains("门"))
    }

    @Test
    fun differentRawLabelsInSameClassDoNotShareDebounceTrack() {
        val e = engine()
        val chair = det(label = ObstacleClass.CHAIR, rawLabel = "chair", distance = 1.5f, displayName = "椅子")
        var snap: DecisionSnapshot? = null
        repeat(3) {
            nowMs += 100L
            snap = e.onResult(frame(listOf(chair)))
        }
        assertNotNull(snap!!.alerts.firstOrNull { it.rawLabel == "chair" })

        // 同一位置改为识别为“长椅”（仍属 CHAIR 类）：创建新轨迹，需重新累计 3 帧确认
        val bench = det(label = ObstacleClass.CHAIR, rawLabel = "bench", distance = 1.5f, displayName = "长椅")
        nowMs += 100L
        val s1 = e.onResult(frame(listOf(bench)))
        assertTrue("新 rawLabel 第 1 帧不应立即确认", s1.alerts.none { it.rawLabel == "bench" })
        nowMs += 100L
        val s2 = e.onResult(frame(listOf(bench)))
        assertTrue("新 rawLabel 第 2 帧仍待确认", s2.alerts.none { it.rawLabel == "bench" })
        nowMs += 100L
        val s3 = e.onResult(frame(listOf(bench)))
        val benchAlert = s3.alerts.firstOrNull { it.rawLabel == "bench" }
        assertNotNull("第 3 帧应确认为长椅警报", benchAlert)
        assertEquals("CHAIR|bench|CENTER", benchAlert!!.key)
        assertEquals("长椅", benchAlert.displayName)
        assertTrue(benchAlert.phrase.contains("椅子").not() || benchAlert.phrase.contains("长椅"))
    }
}
