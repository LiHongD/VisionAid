package com.visionaid.assist

import com.visionaid.assist.phone.perception.OivLabelMapper
import com.visionaid.assist.phone.perception.RecognitionConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** OIV7（601 类）标签映射器：JSON 解析、中文回退、忽略名单、障碍本体与语音预警分流映射 */
class OivLabelMapperTest {

    @Before
    fun setUp() {
        OivLabelMapper.resetForTest()
    }

    @After
    fun tearDown() {
        OivLabelMapper.resetForTest()
    }

    @Test
    fun loadParsesEnglishArrayAndChineseMapByIndex() {
        assertTrue(OivLabelMapper.load(TestLabels.EN_JSON, TestLabels.ZH_JSON))
        assertTrue(OivLabelMapper.isLoaded)
        assertEquals(TestLabels.CLASS_COUNT, OivLabelMapper.classCount)
        assertEquals("Person", OivLabelMapper.rawNameAt(0))
        assertEquals("Chair", OivLabelMapper.rawNameAt(1))
        assertEquals("Stairs", OivLabelMapper.rawNameAt(2))
        assertEquals("Couch", OivLabelMapper.rawNameAt(20))
        assertNull(OivLabelMapper.rawNameAt(-1))
        assertNull(OivLabelMapper.rawNameAt(TestLabels.CLASS_COUNT))
        assertEquals(2, OivLabelMapper.indexOf("stairs"))
        assertEquals(-1, OivLabelMapper.indexOf("not-exist"))
        assertEquals(-1, OivLabelMapper.indexOf(null))
    }

    @Test
    fun handlesBomUnicodeEscapesAndMissingZhTable() {
        // \u5B50 = 子；带 BOM 前缀；中文表缺失时仍可加载
        assertTrue(OivLabelMapper.load("\uFEFF[\"A\",\"B\\u5B50\"]", null))
        assertEquals(2, OivLabelMapper.classCount)
        assertEquals("B子", OivLabelMapper.rawNameAt(1))
        assertNull(OivLabelMapper.zhName("A"))
        assertEquals("A", OivLabelMapper.displayName("A"))
    }

    @Test
    fun invalidJsonFailsGracefullyAndClearsState() {
        assertFalse(OivLabelMapper.load("[not json", null))
        assertFalse(OivLabelMapper.isLoaded)
        assertEquals(0, OivLabelMapper.classCount)
        assertFalse(OivLabelMapper.load("{}", null)) // 顶层应为数组
        assertFalse(OivLabelMapper.load("[]", null)) // 空数组不接受
    }

    @Test
    fun chineseLookupIsCaseInsensitiveAndFallsBackToEnglish() {
        OivLabelMapper.load(TestLabels.EN_JSON, TestLabels.ZH_JSON)
        assertEquals("楼梯", OivLabelMapper.zhName("Stairs"))
        assertEquals("楼梯", OivLabelMapper.zhName("STAIRS"))
        assertEquals("楼梯", OivLabelMapper.zhName("  stairs "))
        assertEquals("长椅", OivLabelMapper.displayName("Bench"))
        // 未命中中文 → 回退英文原名
        assertNull(OivLabelMapper.zhName("Zebra"))
        assertEquals("Zebra", OivLabelMapper.displayName("Zebra"))
        assertEquals("未知目标", OivLabelMapper.displayName(null))
        assertEquals("未知目标", OivLabelMapper.displayName("  "))
    }

    @Test
    fun humanPartLabelsAreIgnoredByDefaultAndSwitchable() {
        OivLabelMapper.load(TestLabels.EN_JSON, TestLabels.ZH_JSON)
        assertTrue(RecognitionConfig.IGNORE_HUMAN_PARTS)
        assertTrue(OivLabelMapper.isIgnored("Human eye"))
        assertTrue(OivLabelMapper.isIgnored("HUMAN HAND"))
        assertTrue(OivLabelMapper.isIgnored("human face"))
        assertTrue(OivLabelMapper.isIgnored("Human body"))
        // 完整人物标签保留
        assertFalse(OivLabelMapper.isIgnored("Person"))
        assertFalse(OivLabelMapper.isIgnored("Chair"))
        assertFalse(OivLabelMapper.isIgnored(null))

        OivLabelMapper.ignoreHumanPartsEnabled = false
        assertFalse(OivLabelMapper.isIgnored("Human eye"))
        OivLabelMapper.ignoreHumanPartsEnabled = true
        assertTrue(OivLabelMapper.isIgnored("Human eye"))
    }

    @Test
    fun voiceAlertSplitMapsPassageObstaclesOnly() {
        OivLabelMapper.load(TestLabels.EN_JSON, TestLabels.ZH_JSON)
        // 人 / 车辆 / 桌椅 / 楼梯 / 门 / 路面障碍 → 进入语音预警通道
        val expected = mapOf(
            "Person" to com.visionaid.perception.ObstacleClass.PERSON,
            "Car" to com.visionaid.perception.ObstacleClass.VEHICLE,
            "Stairs" to com.visionaid.perception.ObstacleClass.STAIRS,
            "Door" to com.visionaid.perception.ObstacleClass.DOOR,
            "Chair" to com.visionaid.perception.ObstacleClass.CHAIR,
            "Couch" to com.visionaid.perception.ObstacleClass.CHAIR,
            "Bench" to com.visionaid.perception.ObstacleClass.CHAIR,
            "Wheelchair" to com.visionaid.perception.ObstacleClass.CHAIR,
            "Dining table" to com.visionaid.perception.ObstacleClass.TABLE,
            "Fire hydrant" to com.visionaid.perception.ObstacleClass.OTHER,
            "Waste container" to com.visionaid.perception.ObstacleClass.OTHER,
            "Suitcase" to com.visionaid.perception.ObstacleClass.OTHER,
            "Cart" to com.visionaid.perception.ObstacleClass.OTHER,
            "Dog" to com.visionaid.perception.ObstacleClass.OTHER,
            "Cat" to com.visionaid.perception.ObstacleClass.OTHER,
        )
        for ((raw, cls) in expected) {
            assertEquals("raw=$raw 应映射到 $cls", cls, OivLabelMapper.toObstacleClass(raw))
            assertTrue("raw=$raw 应进入语音预警", OivLabelMapper.isVoiceAlert(raw))
        }
        // 普通日用品 / 服饰 / 背景物 → 只画框不预警
        for (raw in listOf("Banana", "Tie", "Balloon", "Refrigerator", "Zebra", null, "")) {
            assertNull("raw=$raw 不应进入语音预警", OivLabelMapper.toObstacleClass(raw))
            assertFalse(OivLabelMapper.isVoiceAlert(raw))
        }
        // 大小写与空白容错
        assertEquals(com.visionaid.perception.ObstacleClass.STAIRS, OivLabelMapper.toObstacleClass("  STAIRS "))
    }
}