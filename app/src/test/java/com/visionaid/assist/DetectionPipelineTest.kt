package com.visionaid.assist

import com.visionaid.assist.phone.perception.DetectionPostProcessor
import com.visionaid.assist.phone.perception.LetterboxTransform
import com.visionaid.assist.phone.perception.OivLabelMapper
import com.visionaid.assist.phone.perception.RawDetection
import com.visionaid.assist.phone.perception.RecognitionConfig
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.Detection
import com.visionaid.perception.ObstacleClass
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** letterbox 预处理 / 坐标反映射（纯 Kotlin，JVM 直接验证） */
class LetterboxTransformTest {

    @Test
    fun landscape4To3FrameIsPaddedTopAndBottom() {
        val t = LetterboxTransform.compute(640, 480, 320, 320)
        assertEquals(320, t.scaledWidth)
        assertEquals(240, t.scaledHeight)
        assertEquals(0, t.padLeft)
        assertEquals(40, t.padTop)
        // 等比缩放：不把 4:3 拉伸成 1:1
        assertEquals(320f / 640f, 240f / 480f, 1e-6f)
    }

    @Test
    fun yolo416InputScales640x480WithCenteredPadding() {
        val t = LetterboxTransform.compute(640, 480, 416, 416)
        assertEquals(416, t.scaledWidth)
        assertEquals(312, t.scaledHeight)
        assertEquals(0, t.padLeft)
        assertEquals(52, t.padTop)
    }

    @Test
    fun squareFrameNeedsNoPadding() {
        val t = LetterboxTransform.compute(320, 320, 320, 320)
        assertEquals(320, t.scaledWidth)
        assertEquals(320, t.scaledHeight)
        assertEquals(0, t.padLeft)
        assertEquals(0, t.padTop)
    }

    @Test
    fun portraitFrameIsPaddedLeftAndRight() {
        val t = LetterboxTransform.compute(480, 640, 320, 320)
        assertEquals(240, t.scaledWidth)
        assertEquals(320, t.scaledHeight)
        assertEquals(40, t.padLeft)
        assertEquals(0, t.padTop)
    }

    @Test
    fun large16To9FrameScalesByWidthAndPadsVertically() {
        val t = LetterboxTransform.compute(1280, 720, 320, 320)
        assertEquals(320, t.scaledWidth)
        assertEquals(180, t.scaledHeight)
        assertEquals(0, t.padLeft)
        assertEquals(70, t.padTop)
    }

    @Test
    fun frameBoxRoundTripsThroughInputSpace() {
        val t = LetterboxTransform.compute(640, 480, 320, 320)
        // 帧归一化 (0.25,0.25)-(0.75,0.75) → letterbox 输入空间：
        // x_in = x_frame；y_in = (y_frame * 240 + 40) / 320
        val xmin = 0.25f
        val xmax = 0.75f
        val ymin = (0.25f * 240f + 40f) / 320f
        val ymax = (0.75f * 240f + 40f) / 320f
        val out = t.toFrameBox(ymin, xmin, ymax, xmax)
        assertEquals(0.25f, out.left, 1e-4f)
        assertEquals(0.25f, out.top, 1e-4f)
        assertEquals(0.75f, out.right, 1e-4f)
        assertEquals(0.75f, out.bottom, 1e-4f)
        // 像素级宽高比保持不变（直接拉伸会把 4:3 帧压成 1:1，导致人/车横向被拉宽 4/3）
        val inputPixelAspect = ((xmax - xmin) * 320f) / ((ymax - ymin) * 320f)
        val framePixelAspect = (out.width * 640f) / (out.height * 480f)
        assertEquals(inputPixelAspect, framePixelAspect, 1e-3f)
        assertEquals(1f, out.width / out.height, 1e-4f)
    }

    @Test
    fun boxExtendingIntoPaddingIsClippedToFrame() {
        val t = LetterboxTransform.compute(640, 480, 320, 320)
        // 顶边落在上填充区（y_in=0.05 → (16-40)/240 < 0），底边落入有效区
        val out = t.toFrameBox(ymin = 0.05f, xmin = -0.1f, ymax = 0.5f, xmax = 0.5f)
        assertEquals(0f, out.top, 0f)
        assertEquals(0f, out.left, 0f)
        assertEquals(0.5f, out.right, 1e-4f)
        assertTrue(out.bottom > 0f && out.bottom <= 1f)
        assertEquals(1f.coerceAtMost(out.right), out.right, 1e-4f)
    }

    @Test
    fun boxInsideHorizontalFrameMapsLinearly() {
        val t = LetterboxTransform.compute(640, 480, 320, 320)
        // 有效区下沿：y_in = (240 + 40) / 320 = 0.875 → 帧底部 1.0
        val out = t.toFrameBox(ymin = 0.875f, xmin = 0f, ymax = 1f, xmax = 1f)
        assertEquals(1f, out.top, 1e-4f)
        assertEquals(1f, out.bottom, 1e-4f)
        assertEquals(0f, out.left, 0f)
        assertEquals(1f, out.right, 1e-4f)
    }

    @Test
    fun worksForOtherInputSizesSuchAs320Or448() {
        // 320 输入（卡顿时重导的轻量版本）与 448 输入同样自动适配
        val t320 = LetterboxTransform.compute(640, 480, 320, 320)
        assertEquals(320, t320.scaledWidth)
        assertEquals(240, t320.scaledHeight)
        assertEquals(40, t320.padTop)
        val t = LetterboxTransform.compute(640, 480, 448, 448)
        assertEquals(448, t.scaledWidth)
        assertEquals(336, t.scaledHeight)
        assertEquals(56, t.padTop)
        val out = t.toFrameBox(ymin = 56f / 448f, xmin = 0f, ymax = (56f + 336f) / 448f, xmax = 1f)
        assertEquals(0f, out.top, 1e-4f)
        assertEquals(1f, out.bottom, 1e-4f)
    }
}

/** 检测后处理：置信度阈值 0.38 / 类无关 NMS 0.45 / Top6 / 忽略名单 / 语音预警分流 */
class DetectionPostProcessorTest {

    @Before
    fun setUp() {
        OivLabelMapper.resetForTest()
        assertTrue(OivLabelMapper.load(TestLabels.EN_JSON, TestLabels.ZH_JSON))
    }

    @After
    fun tearDown() {
        OivLabelMapper.resetForTest()
    }

    private fun raw(label: String, conf: Float, l: Float = 0.4f, t: Float = 0.4f, r: Float = 0.6f, b: Float = 0.8f) =
        RawDetection(rawLabel = label, confidence = conf, box = BoundingBox(l, t, r, b))

    private fun box(l: Float, t: Float, r: Float, b: Float, conf: Float, label: String, rawLabel: String = label) =
        Detection(
            label = OivLabelMapper.toObstacleClass(rawLabel) ?: ObstacleClass.OTHER,
            confidence = conf,
            box = BoundingBox(l, t, r, b),
            rawLabel = rawLabel,
        )

    @Test
    fun configDefaultsMatchTunedValues() {
        assertEquals(0.38f, RecognitionConfig.CONF_THRESHOLD, 0f)
        assertEquals(0.45f, RecognitionConfig.NMS_IOU_THRESHOLD, 0f)
        assertEquals(6, RecognitionConfig.TOP_K)
        assertEquals(2, RecognitionConfig.STABLE_CONFIRM_FRAMES)
        assertEquals(1, RecognitionConfig.STABLE_KEEP_FRAMES)
        assertEquals(0.38f, DetectionPostProcessor.GLOBAL_SCORE_FLOOR, 0f)
        assertEquals(0.45f, DetectionPostProcessor.NMS_IOU_THRESHOLD, 0f)
        assertEquals(6, DetectionPostProcessor.DEFAULT_MAX_DETECTIONS)
    }

    @Test
    fun confidenceThresholdIs038ForAllClasses() {
        assertTrue(DetectionPostProcessor.process(listOf(raw("Person", 0.38f))).isNotEmpty())
        assertTrue(DetectionPostProcessor.process(listOf(raw("Person", 0.379f))).isEmpty())
        assertTrue(DetectionPostProcessor.process(listOf(raw("Chair", 0.39f))).isNotEmpty())
        assertTrue(DetectionPostProcessor.process(listOf(raw("Chair", 0.37f))).isEmpty())
        // NaN 置信度丢弃
        assertTrue(DetectionPostProcessor.process(listOf(raw("Person", Float.NaN))).isEmpty())
    }

    @Test
    fun voiceAlertSplitKeepsAllObjectsButFlagsOnlyPassageObstacles() {
        // 通行障碍：voiceAlert=true，并映射到正确障碍本体
        val stairs = DetectionPostProcessor.process(listOf(raw("Stairs", 0.80f)))
        assertEquals(1, stairs.size)
        assertEquals(ObstacleClass.STAIRS, stairs[0].label)
        assertTrue(stairs[0].voiceAlert)
        assertEquals("楼梯", stairs[0].displayName)
        assertEquals("Stairs", stairs[0].rawLabel)

        val door = DetectionPostProcessor.process(listOf(raw("Door", 0.80f)))
        assertEquals(ObstacleClass.DOOR, door[0].label)
        assertTrue(door[0].voiceAlert)
        assertEquals("门", door[0].displayName)

        val bench = DetectionPostProcessor.process(listOf(raw("Bench", 0.75f)))
        assertEquals(ObstacleClass.CHAIR, bench[0].label)
        assertTrue(bench[0].voiceAlert)
        assertEquals("长椅", bench[0].displayName)

        val hydrant = DetectionPostProcessor.process(listOf(raw("Fire hydrant", 0.75f)))
        assertEquals(ObstacleClass.OTHER, hydrant[0].label)
        assertTrue(hydrant[0].voiceAlert)
        assertEquals("消防栓", hydrant[0].displayName)

        val dog = DetectionPostProcessor.process(listOf(raw("Dog", 0.70f)))
        assertEquals(ObstacleClass.OTHER, dog[0].label)
        assertTrue(dog[0].voiceAlert)
        assertEquals("狗", dog[0].displayName)

        // 普通日用品/服饰：保留标注但不进入语音预警通道
        val banana = DetectionPostProcessor.process(listOf(raw("Banana", 0.95f)))
        assertEquals(1, banana.size)
        assertEquals(ObstacleClass.OTHER, banana[0].label)
        assertFalse(banana[0].voiceAlert)
        assertEquals("香蕉", banana[0].displayName)

        val tie = DetectionPostProcessor.process(listOf(raw("Tie", 0.90f)))
        assertEquals(1, tie.size)
        assertFalse(tie[0].voiceAlert)
        assertEquals(ObstacleClass.OTHER, tie[0].label)

        val balloon = DetectionPostProcessor.process(listOf(raw("Balloon", 0.90f)))
        assertEquals(1, balloon.size)
        assertFalse(balloon[0].voiceAlert)
    }

    @Test
    fun untranslatedChineseFallsBackToEnglishRawName() {
        val out = DetectionPostProcessor.process(listOf(raw("Zebra", 0.90f)))
        assertEquals(1, out.size)
        assertEquals("Zebra", out[0].displayName)
        assertEquals(ObstacleClass.OTHER, out[0].label)
        assertFalse(out[0].voiceAlert)
    }

    @Test
    fun humanPartLabelsAreFilteredBeforeNmsAndCanBeDisabled() {
        val parts = listOf(
            raw("Human eye", 0.95f, 0.10f, 0.10f, 0.40f, 0.40f),
            raw("Human hand", 0.92f, 0.50f, 0.40f, 0.70f, 0.70f),
        )
        assertTrue(DetectionPostProcessor.process(parts).isEmpty())

        OivLabelMapper.ignoreHumanPartsEnabled = false
        val kept = DetectionPostProcessor.process(parts)
        assertEquals(2, kept.size)
        assertTrue(kept.all { it.label == ObstacleClass.OTHER && !it.voiceAlert })
        assertEquals("人眼", kept.first { it.rawLabel == "Human eye" }.displayName)
    }

    @Test
    fun tinyNoiseBoxesAreDropped() {
        // 宽 1% 画面（< MIN_BOX_SIDE=0.015）→ 丢弃
        assertTrue(DetectionPostProcessor.process(listOf(raw("Person", 0.9f, l = 0.5f, r = 0.51f))).isEmpty())
        // 高 1% 画面 → 丢弃
        assertTrue(DetectionPostProcessor.process(listOf(raw("Person", 0.9f, t = 0.5f, b = 0.51f))).isEmpty())
        // 宽 2% 画面 → 保留
        assertEquals(1, DetectionPostProcessor.process(listOf(raw("Person", 0.9f, l = 0.5f, r = 0.52f))).size)
    }

    @Test
    fun nmsSuppressesNearDuplicateBoxesAndKeepsHigherConfidence() {
        val a = box(0.20f, 0.20f, 0.60f, 0.80f, conf = 0.88f, label = "person")
        val b = box(0.22f, 0.21f, 0.61f, 0.80f, conf = 0.48f, label = "person") // 与 a 的 IoU ≈ 0.86
        val kept = DetectionPostProcessor.nonMaxSuppression(listOf(b, a), 0.45f)
        assertEquals(1, kept.size)
        assertEquals(0.88f, kept[0].confidence, 0f)
    }

    @Test
    fun nmsIsClassAgnosticAcrossCategoriesKeepingHighestConfidence() {
        // 同一物体被同时识别为“沙发”和“人”，框几乎重合 → 只保留置信度更高的一条（忽略类别差异）
        val kept = DetectionPostProcessor.process(
            listOf(
                raw("Couch", 0.69f, 0.10f, 0.30f, 0.90f, 0.90f),
                raw("Person", 0.65f, 0.12f, 0.30f, 0.90f, 0.90f),
            ),
        )
        assertEquals(1, kept.size)
        assertEquals("Couch", kept[0].rawLabel)
        assertEquals(ObstacleClass.CHAIR, kept[0].label)
    }

    @Test
    fun nmsThresholdIs045() {
        // 两个框 IoU ≈ 0.33（< 0.45）→ 都保留
        val lowOverlap = DetectionPostProcessor.process(
            listOf(
                raw("Person", 0.80f, 0.10f, 0.10f, 0.50f, 0.50f),
                raw("Person", 0.70f, 0.30f, 0.10f, 0.70f, 0.50f),
            ),
        )
        assertEquals(2, lowOverlap.size)
        // 两个框 IoU = 0.60（≥ 0.45）→ 合并保留高分
        val highOverlap = DetectionPostProcessor.process(
            listOf(
                raw("Person", 0.80f, 0.10f, 0.10f, 0.50f, 0.50f),
                raw("Chair", 0.70f, 0.20f, 0.10f, 0.60f, 0.50f),
            ),
        )
        assertEquals(1, highOverlap.size)
        assertEquals("Person", highOverlap[0].rawLabel)
    }

    @Test
    fun processSortsByConfidenceAndRespectsTopK6() {
        // 12 个互不重叠的框（同一列上下排开，宽 5%）→ 截断 Top6
        val items = (0 until 12).map { i ->
            val t = 0.02f + i * 0.08f
            raw("Person", 0.40f + i * 0.03f, l = 0.4f, t = t, r = 0.46f, b = t + 0.05f)
        }
        val out = DetectionPostProcessor.process(items)
        assertEquals(6, out.size)
        for (i in 1 until out.size) assertTrue(out[i - 1].confidence >= out[i].confidence)
        assertEquals(0.73f, out[0].confidence, 1e-4f)
        // 默认参数即 Top6；显式传更小值也生效
        assertEquals(3, DetectionPostProcessor.process(items, maxDetections = 3).size)
    }

    @Test
    fun processDoesNotMutateInputAndKeepsRawLabel() {
        val input = listOf(raw("Refrigerator", 0.60f, 0.2f, 0.2f, 0.5f, 0.7f))
        val out = DetectionPostProcessor.process(input)
        assertEquals(1, out.size)
        assertEquals("Refrigerator", out[0].rawLabel)
        assertEquals(ObstacleClass.OTHER, out[0].label)
        assertEquals("冰箱", out[0].displayName)
        assertEquals(null, out[0].distanceMeters)
        assertNotNull(input[0].rawLabel)
    }
}