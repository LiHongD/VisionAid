package com.visionaid.assist

import com.visionaid.assist.phone.perception.LetterboxTransform
import com.visionaid.assist.phone.perception.OivLabelMapper
import com.visionaid.assist.phone.perception.RecognitionConfig
import com.visionaid.assist.phone.perception.YoloLayout
import com.visionaid.assist.phone.perception.YoloOutputDecoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** YOLOv8 单输出张量解码：布局判定 / 坐标单位自适应 / 每 anchor 最高分类别 / 忽略名单 / 端到端 NMS 输出 */
class YoloOutputDecoderTest {

    private val classCount = TestLabels.CLASS_COUNT // 21
    private val inputSize = 416
    private val decoder = YoloOutputDecoder(classCount, inputSize, inputSize)
    private val transform = LetterboxTransform.compute(640, 480, 416, 416)
    private val channels = 4 + classCount // 25

    @Before
    fun setUp() {
        OivLabelMapper.resetForTest()
        assertTrue(OivLabelMapper.load(TestLabels.EN_JSON, TestLabels.ZH_JSON))
    }

    @After
    fun tearDown() {
        OivLabelMapper.resetForTest()
    }

    private fun decode(
        data: FloatArray,
        shape: IntArray,
        threshold: Float = RecognitionConfig.CONF_THRESHOLD,
        ignored: (String) -> Boolean = { OivLabelMapper.isIgnored(it) },
    ) = decoder.decode(
        data = data,
        shape = shape,
        transform = transform,
        confidenceThreshold = threshold,
        labelNameAt = { idx -> OivLabelMapper.rawNameAt(idx) },
        ignored = ignored,
    )

    @Test
    fun detectsLayoutsDynamicallyFromShape() {
        // 601 类真实形状：4 + 601 = 605 通道；416 输入 anchor 数 3549
        val real = YoloOutputDecoder(601, 416, 416)
        assertEquals(YoloLayout.CHANNEL_FIRST, real.detectLayout(intArrayOf(1, 605, 3549)))
        assertEquals(YoloLayout.ANCHOR_FIRST, real.detectLayout(intArrayOf(1, 3549, 605)))
        assertEquals(YoloLayout.END2END_NMS, real.detectLayout(intArrayOf(1, 300, 6)))
        assertNull(real.detectLayout(intArrayOf(1, 604, 3549))) // 通道数不匹配
        assertNull(real.detectLayout(intArrayOf(605, 3549))) // 维度不对
        assertNull(real.detectLayout(intArrayOf(1, 1, 605, 3549))) // 4 维不支持（多输出 NMS 模型）

        // 320 输入同样按通道数判定，不依赖输入尺寸
        assertEquals(YoloLayout.CHANNEL_FIRST, real.detectLayout(intArrayOf(1, 605, 2100)))
        // 测试用小表
        assertEquals(YoloLayout.CHANNEL_FIRST, decoder.detectLayout(intArrayOf(1, channels, 3)))
    }

    @Test
    fun channelFirstDecodesNormalizedCoordinatesAndMapsThroughLetterbox() {
        val n = 3
        val data = FloatArray(channels * n)
        // anchor 1：Stairs(2) 置信 0.90，归一化坐标 (0.5,0.5,0.25,0.25)
        val i = 1
        data[0 * n + i] = 0.5f
        data[1 * n + i] = 0.5f
        data[2 * n + i] = 0.25f
        data[3 * n + i] = 0.25f
        data[(4 + TestLabels.IDX_STAIRS) * n + i] = 0.90f
        // 另一个较低类别分数不应覆盖最高分
        data[(4 + TestLabels.IDX_PERSON) * n + i] = 0.50f

        val out = decode(data, intArrayOf(1, channels, n))
        assertEquals(1, out.size)
        assertEquals("Stairs", out[0].rawLabel)
        assertEquals(0.90f, out[0].confidence, 1e-5f)
        // 416×312 居中 padding top=52：x 不变；y = (y*416-52)/312
        assertEquals(0.375f, out[0].box.left, 1e-4f)
        assertEquals(0.625f, out[0].box.right, 1e-4f)
        assertEquals(104f / 312f, out[0].box.top, 1e-4f)
        assertEquals(208f / 312f, out[0].box.bottom, 1e-4f)
    }

    @Test
    fun channelFirstAutoDetectsPixelCoordinates() {
        val n = 3
        val data = FloatArray(channels * n)
        val i = 2
        // 像素坐标：cx=208, cy=208, w=104, h=104（等价于归一化 0.5/0.5/0.25/0.25）
        data[0 * n + i] = 208f
        data[1 * n + i] = 208f
        data[2 * n + i] = 104f
        data[3 * n + i] = 104f
        data[(4 + TestLabels.IDX_CHAIR) * n + i] = 0.80f

        val out = decode(data, intArrayOf(1, channels, n))
        assertEquals(1, out.size)
        assertEquals("Chair", out[0].rawLabel)
        assertEquals(0.375f, out[0].box.left, 1e-4f)
        assertEquals(0.625f, out[0].box.right, 1e-4f)
        assertEquals(104f / 312f, out[0].box.top, 1e-4f)
        assertEquals(208f / 312f, out[0].box.bottom, 1e-4f)
    }

    @Test
    fun channelFirstKeepsPerAnchorBestClassAndRespectsThresholdAndNan() {
        val n = 4
        val data = FloatArray(channels * n)
        fun setBox(i: Int, cx: Float, cy: Float, w: Float, h: Float) {
            data[0 * n + i] = cx; data[1 * n + i] = cy; data[2 * n + i] = w; data[3 * n + i] = h
        }
        // anchor 0：Person 0.9 > Chair 0.6 → Person
        setBox(0, 0.30f, 0.50f, 0.10f, 0.10f)
        data[(4 + TestLabels.IDX_PERSON) * n + 0] = 0.90f
        data[(4 + TestLabels.IDX_CHAIR) * n + 0] = 0.60f
        // anchor 1：Chair 0.8 → Chair（最高分类别不被 anchor 0 的结果串扰）
        setBox(1, 0.60f, 0.50f, 0.10f, 0.10f)
        data[(4 + TestLabels.IDX_CHAIR) * n + 1] = 0.80f
        // anchor 2：最高分 0.37 < 0.38 → 丢弃
        setBox(2, 0.80f, 0.50f, 0.10f, 0.10f)
        data[(4 + TestLabels.IDX_PERSON) * n + 2] = 0.37f
        // anchor 3：分数 NaN → 丢弃
        setBox(3, 0.50f, 0.20f, 0.10f, 0.10f)
        data[(4 + TestLabels.IDX_DOOR) * n + 3] = Float.NaN

        val out = decode(data, intArrayOf(1, channels, n))
        assertEquals(2, out.size)
        assertEquals("Person", out.first { it.rawLabel == "Person" }.rawLabel)
        assertEquals("Chair", out.first { it.rawLabel == "Chair" }.rawLabel)
        assertTrue(out.none { it.rawLabel == "Door" })
    }

    @Test
    fun ignoredLabelsAreFilteredInsideDecoder() {
        val n = 1
        val data = FloatArray(channels * n)
        data[0] = 0.5f; data[1] = 0.5f; data[2] = 0.3f; data[3] = 0.3f
        data[(4 + TestLabels.IDX_HUMAN_EYE) * n] = 0.95f

        // 默认忽略 Human eye → 不解码
        assertTrue(decode(data, intArrayOf(1, channels, n)).isEmpty())
        // 关闭忽略名单后可见
        OivLabelMapper.ignoreHumanPartsEnabled = false
        val out = decode(data, intArrayOf(1, channels, n))
        assertEquals(1, out.size)
        assertEquals("Human eye", out[0].rawLabel)
    }

    @Test
    fun anchorFirstLayoutDecodesTransposedOutput() {
        val n = 2
        val stride = channels
        val data = FloatArray(n * stride)
        // anchor 0：Person 0.8，Door 0.5 → Person；归一化坐标 (0.5,0.5,0.25,0.25)
        val r0 = 0
        data[r0] = 0.5f; data[r0 + 1] = 0.5f; data[r0 + 2] = 0.25f; data[r0 + 3] = 0.25f
        data[r0 + 4 + TestLabels.IDX_PERSON] = 0.80f
        data[r0 + 4 + TestLabels.IDX_DOOR] = 0.50f
        // anchor 1：Door 0.6 → Door，框在左半区
        val r1 = stride
        data[r1] = 0.20f; data[r1 + 1] = 0.50f; data[r1 + 2] = 0.10f; data[r1 + 3] = 0.10f
        data[r1 + 4 + TestLabels.IDX_DOOR] = 0.60f

        val out = decode(data, intArrayOf(1, n, stride))
        assertEquals(2, out.size)
        val person = out.first { it.rawLabel == "Person" }
        assertEquals(0.80f, person.confidence, 1e-5f)
        assertEquals(0.375f, person.box.left, 1e-4f)
        assertEquals(0.625f, person.box.right, 1e-4f)
        assertEquals(104f / 312f, person.box.top, 1e-4f)
        val door = out.first { it.rawLabel == "Door" }
        assertEquals(0.20f, door.box.centerX, 1e-4f)
    }

    @Test
    fun endToEndNmsOutputSupportsNormalizedAndPixelCoordinates() {
        // [1, 2, 6]：x1,y1,x2,y2,score,class
        val norm = floatArrayOf(
            0.375f, 0.375f, 0.625f, 0.625f, 0.85f, TestLabels.IDX_DOOR.toFloat(),
            0.100f, 0.100f, 0.200f, 0.200f, 0.30f, TestLabels.IDX_PERSON.toFloat(), // 低于阈值
        )
        val out = decode(norm, intArrayOf(1, 2, 6))
        assertEquals(1, out.size)
        assertEquals("Door", out[0].rawLabel)
        assertEquals(0.85f, out[0].confidence, 1e-5f)
        assertEquals(0.375f, out[0].box.left, 1e-4f)
        assertEquals(104f / 312f, out[0].box.top, 1e-4f)
        assertEquals(208f / 312f, out[0].box.bottom, 1e-4f)

        // 同一框用输入像素坐标表示（×416）
        val px = floatArrayOf(
            156f, 156f, 260f, 260f, 0.85f, TestLabels.IDX_DOOR.toFloat(),
        )
        val outPx = decode(px, intArrayOf(1, 1, 6))
        assertEquals(1, outPx.size)
        assertEquals(out[0].box.left, outPx[0].box.left, 1e-4f)
        assertEquals(out[0].box.top, outPx[0].box.top, 1e-4f)
        assertEquals(out[0].box.bottom, outPx[0].box.bottom, 1e-4f)
    }

    @Test
    fun tooShortDataOrUnknownLayoutReturnsEmpty() {
        assertTrue(decode(FloatArray(10), intArrayOf(1, channels, 3)).isEmpty())
        assertTrue(decode(FloatArray(channels * 3), intArrayOf(1, channels + 1, 3)).isEmpty())
        assertTrue(decode(FloatArray(channels * 3), intArrayOf(1, 3, 3)).isEmpty())
    }
}