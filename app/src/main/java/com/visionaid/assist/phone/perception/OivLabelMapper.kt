package com.visionaid.assist.phone.perception

import android.content.Context
import com.visionaid.perception.ObstacleClass

/**
 * 【手机端专属实现】OIV7（Open Images V7 · 601 类）标签映射器（纯 Kotlin，无 Android 依赖，可在 JVM 单测中直接验证）：
 *
 * 职责：
 * 1. 从 assets 加载 `labels_en.json`（JSON 数组，下标 = 模型类别索引 0..600）与
 *    `labels_zh.json`（JSON 对象 {英文原标签: 中文名}），**严格按模型原始索引对齐，绝不手写类别表**；
 * 2. 提供中文展示名：[zhName] 未命中时 [displayName] 自动回退英文原名；
 * 3. 提供「画面全标，语音预警分流」的障碍本体映射 [toObstacleClass]：
 *    - 返回非 null → 影响通行的障碍（人、车辆、桌椅、楼梯、门、路面障碍等），进入决策层语音/触觉预警；
 *    - 返回 null → 普通日用品/服饰/背景物，只画框不占用语音播报通道（[Detection.voiceAlert] = false）；
 *    - 映射到障碍时优先念具体中文标签名（如“楼梯”“门”“轮椅”），而不是笼统的“障碍物”；
 * 4. 内置可开关的 OIV7 人体拆件忽略名单（[RecognitionConfig.IGNORED_RAW_LABELS]），
 *    防止拍到人时 Human eye/hand/face 等局部小框绕过类无关 NMS 占满 TopK。
 *
 * 为什么自带轻量 JSON 解析：本工程单测运行在纯 JVM（org.json 在 local unit test 中是空桩），
 * 自写解析器使标签加载逻辑可以在电脑上直接单元测试，不依赖 Android 运行时。
 *
 * 未来眼镜端适配点：眼镜端只需把同一份 labels_en.json / labels_zh.json 放进其资源目录并调用 [load]，
 * 障碍本体映射与忽略名单策略完全复用，无需改决策层。
 */
object OivLabelMapper {

    /** 英文原始标签表（下标 = 类别索引） */
    @Volatile
    private var namesEn: List<String> = emptyList()

    /** 中文映射：key = 英文原标签小写，value = 中文名 */
    @Volatile
    private var zhByLower: Map<String, String> = emptyMap()

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var lastError: String? = null

    /** 人体拆件忽略名单开关（默认取 [RecognitionConfig.IGNORE_HUMAN_PARTS]；运行时/单测可临时关闭） */
    @Volatile
    var ignoreHumanPartsEnabled: Boolean = RecognitionConfig.IGNORE_HUMAN_PARTS

    val isLoaded: Boolean get() = loaded
    val classCount: Int get() = namesEn.size
    val loadError: String? get() = lastError

    /**
     * 解析并载入标签表（纯字符串输入，便于单测）。
     * @param enJson labels_en.json 全文（JSON 数组）
     * @param zhJson labels_zh.json 全文（JSON 对象，可为 null / 空串）
     * @return 是否加载成功
     */
    @Synchronized
    fun load(enJson: String, zhJson: String?): Boolean {
        return try {
            val en = JsonReader(enJson).readStringArray()
            require(en.isNotEmpty()) { "labels_en.json 为空数组" }
            val zh = if (zhJson.isNullOrBlank()) emptyMap() else parseZh(zhJson)
            namesEn = en
            zhByLower = zh
            loaded = true
            lastError = null
            true
        } catch (t: Throwable) {
            namesEn = emptyList()
            zhByLower = emptyMap()
            loaded = false
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    /** 从 APK assets 加载标签（英文表必需，中文表可选） */
    @Synchronized
    fun loadFromContext(context: Context): Boolean {
        val enJson = try {
            context.assets.open(RecognitionConfig.LABELS_EN_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (t: Throwable) {
            namesEn = emptyList()
            zhByLower = emptyMap()
            loaded = false
            lastError = "缺少 assets/${RecognitionConfig.LABELS_EN_ASSET}（${t.message ?: t.javaClass.simpleName}）"
            return false
        }
        val zhJson = try {
            context.assets.open(RecognitionConfig.LABELS_ZH_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (t: Throwable) {
            null // 中文表缺失不致命：全部回退显示英文
        }
        return load(enJson, zhJson)
    }

    /** 仅用于测试：清空已加载的标签并恢复默认开关 */
    @Synchronized
    fun resetForTest() {
        namesEn = emptyList()
        zhByLower = emptyMap()
        loaded = false
        lastError = null
        ignoreHumanPartsEnabled = RecognitionConfig.IGNORE_HUMAN_PARTS
    }

    /** 按模型原始索引取英文标签名；越界返回 null */
    fun rawNameAt(index: Int): String? = namesEn.getOrNull(index)

    /** 按英文原标签查索引（大小写不敏感）；未找到返回 -1 */
    fun indexOf(rawLabel: String?): Int {
        val key = rawLabel?.trim()?.lowercase() ?: return -1
        return namesEn.indexOfFirst { it.lowercase() == key }
    }

    /** 中文标签名；未配置中文时返回 null（调用方用 [displayName] 回退英文） */
    fun zhName(rawLabel: String?): String? {
        val key = rawLabel?.trim()?.lowercase() ?: return null
        if (key.isEmpty()) return null
        val zh = zhByLower[key]?.trim()
        return if (zh.isNullOrEmpty()) null else zh
    }

    /** 对外展示名：中文名 → 英文原名 → “未知目标” */
    fun displayName(rawLabel: String?): String {
        val raw = rawLabel?.trim()
        if (raw.isNullOrEmpty()) return "未知目标"
        return zhName(raw) ?: raw
    }

    /** 是否属于默认忽略的人体局部拆件标签（开关关闭时恒为 false） */
    fun isIgnored(rawLabel: String?): Boolean {
        if (!ignoreHumanPartsEnabled) return false
        val key = rawLabel?.trim()?.lowercase() ?: return false
        if (key.isEmpty()) return false
        return key in RecognitionConfig.IGNORED_RAW_LABELS
    }

    /**
     * 障碍本体映射（语音/触觉预警分流的核心）：
     * - 返回非 null：进入决策层，参与防抖、危险排序与播报；
     * - 返回 null：仅画面标注的普通物品（日用品、服饰、背景物等）。
     */
    fun toObstacleClass(rawLabel: String?): ObstacleClass? {
        val key = rawLabel?.trim()?.lowercase() ?: return null
        if (key.isEmpty()) return null
        return OBSTACLE_MAP[key]
    }

    /** 是否应进入语音/触觉预警通道 */
    fun isVoiceAlert(rawLabel: String?): Boolean = toObstacleClass(rawLabel) != null

    // ---------------------------------------------------------------------
    // OIV7 英文标签（小写）→ 障碍本体映射表
    // 设计原则：只纳入确实影响通行的类别；高度/风险与 ObstacleClass 的先验匹配，宁缺毋滥。
    // ---------------------------------------------------------------------
    private val OBSTACLE_MAP: Map<String, ObstacleClass> = mapOf(
        // 人（完整人物标签；人体局部拆件在忽略名单中，不会走到这里）
        "person" to ObstacleClass.PERSON,
        "man" to ObstacleClass.PERSON,
        "woman" to ObstacleClass.PERSON,
        "boy" to ObstacleClass.PERSON,
        "girl" to ObstacleClass.PERSON,

        // 车辆与骑行工具
        "car" to ObstacleClass.VEHICLE,
        "bus" to ObstacleClass.VEHICLE,
        "truck" to ObstacleClass.VEHICLE,
        "van" to ObstacleClass.VEHICLE,
        "taxi" to ObstacleClass.VEHICLE,
        "ambulance" to ObstacleClass.VEHICLE,
        "motorcycle" to ObstacleClass.VEHICLE,
        "bicycle" to ObstacleClass.VEHICLE,
        "bike" to ObstacleClass.VEHICLE,
        "train" to ObstacleClass.VEHICLE,

        // 楼梯 / 台阶（激活原占位类 STAIRS，会额外播报“注意脚下”）
        "stairs" to ObstacleClass.STAIRS,
        "stairway" to ObstacleClass.STAIRS,
        "escalator" to ObstacleClass.STAIRS,

        // 门（激活原占位类 DOOR）
        "door" to ObstacleClass.DOOR,
        "door handle" to ObstacleClass.DOOR,

        // 椅子/沙发/长椅/轮椅（按人体坐姿高度 ~0.85m 归 CHAIR，距离估算更准）
        "chair" to ObstacleClass.CHAIR,
        "couch" to ObstacleClass.CHAIR,
        "sofa" to ObstacleClass.CHAIR,
        "bench" to ObstacleClass.CHAIR,
        "wheelchair" to ObstacleClass.CHAIR,

        // 桌子
        "table" to ObstacleClass.TABLE,
        "desk" to ObstacleClass.TABLE,
        "coffee table" to ObstacleClass.TABLE,
        "kitchen & dining room table" to ObstacleClass.TABLE,
        "dining table" to ObstacleClass.TABLE,
        "bedside table" to ObstacleClass.TABLE,

        // 墙 / 柱
        "wall" to ObstacleClass.WALL_PILLAR,
        "column" to ObstacleClass.WALL_PILLAR,

        // 常见路面 / 通道障碍（先验高度 ~1.0m，归 OTHER；播报时念具体中文标签名）
        "fire hydrant" to ObstacleClass.OTHER,
        "waste container" to ObstacleClass.OTHER,
        "trash can" to ObstacleClass.OTHER,
        "suitcase" to ObstacleClass.OTHER,
        "luggage" to ObstacleClass.OTHER,
        "cart" to ObstacleClass.OTHER,
        "shopping cart" to ObstacleClass.OTHER,
        "trolley" to ObstacleClass.OTHER,
        "dog" to ObstacleClass.OTHER,
        "cat" to ObstacleClass.OTHER,
        "traffic cone" to ObstacleClass.OTHER,
        "bollard" to ObstacleClass.OTHER,
        "barrier" to ObstacleClass.OTHER,
        "fence" to ObstacleClass.OTHER,
        "guard rail" to ObstacleClass.OTHER,
        "railing" to ObstacleClass.OTHER,
        "handrail" to ObstacleClass.OTHER,
        "stroller" to ObstacleClass.OTHER,
        "baby stroller" to ObstacleClass.OTHER,
    )

    // ---------------------------------------------------------------------
    // 轻量 JSON 解析（仅支持本工程需要的两种形状：字符串数组 / 字符串映射）
    // ---------------------------------------------------------------------
    private fun parseZh(json: String): Map<String, String> =
        JsonReader(json).readStringMap().entries.associate { (k, v) -> k.trim().lowercase() to v }

    private class JsonReader(input: String) {
        private val s: String = input.removePrefix("\uFEFF")
        private var i: Int = 0

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun err(msg: String): Nothing =
            throw IllegalArgumentException("JSON 解析失败($msg) @$i")

        private fun readString(): String {
            skipWs()
            if (i >= s.length || s[i] != '"') err("期望字符串")
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) err("转义不完整")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) err("\\u 转义不完整")
                                val hex = s.substring(i, i + 4)
                                i += 4
                                val code = hex.toIntOrNull(16) ?: err("非法 \\u 转义: $hex")
                                sb.append(code.toChar())
                            }
                            else -> err("不支持的转义 \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            err("字符串未闭合")
        }

        fun readStringArray(): List<String> {
            skipWs()
            if (i >= s.length || s[i] != '[') err("期望 [")
            i++
            val out = ArrayList<String>()
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return out
            }
            while (true) {
                out.add(readString())
                skipWs()
                if (i >= s.length) err("数组未闭合")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return out
                    }
                    else -> err("数组中期望 , 或 ]")
                }
            }
        }

        fun readStringMap(): Map<String, String> {
            skipWs()
            if (i >= s.length || s[i] != '{') err("期望 {")
            i++
            val out = LinkedHashMap<String, String>()
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return out
            }
            while (true) {
                val key = readString()
                skipWs()
                if (i >= s.length || s[i] != ':') err("期望 :")
                i++
                val value = readString()
                out[key] = value
                skipWs()
                if (i >= s.length) err("对象未闭合")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return out
                    }
                    else -> err("对象中期望 , 或 }")
                }
            }
        }
    }
}