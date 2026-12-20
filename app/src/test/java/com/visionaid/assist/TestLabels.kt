package com.visionaid.assist

/**
 * 单测共用的小型标签表（模拟 tools/export_yolov8n_oiv7.py 产出的 labels_en.json / labels_zh.json 格式）。
 * 索引即类别 id，与 OivLabelMapper.load(enJson, zhJson) 的输入约定一致。
 */
internal object TestLabels {
    const val EN_JSON: String = """[
 "Person","Chair","Stairs","Door","Car","Bench","Wheelchair","Fire hydrant",
 "Waste container","Suitcase","Cart","Dog","Cat","Banana","Tie","Balloon",
 "Human eye","Human hand","Refrigerator","Dining table","Couch"
]"""

    const val ZH_JSON: String = """{
 "Person":"人","Chair":"椅子","Stairs":"楼梯","Door":"门","Car":"汽车","Bench":"长椅",
 "Wheelchair":"轮椅","Fire hydrant":"消防栓","Waste container":"垃圾桶","Suitcase":"行李箱",
 "Cart":"手推车","Dog":"狗","Cat":"猫","Banana":"香蕉","Tie":"领带","Balloon":"气球",
 "Human eye":"人眼","Human hand":"手","Refrigerator":"冰箱","Dining table":"餐桌","Couch":"沙发"
}"""

    const val CLASS_COUNT: Int = 21

    // 类别索引常量（与 EN_JSON 顺序一一对应）
    const val IDX_PERSON = 0
    const val IDX_CHAIR = 1
    const val IDX_STAIRS = 2
    const val IDX_DOOR = 3
    const val IDX_CAR = 4
    const val IDX_COUCH = 20
    const val IDX_HUMAN_EYE = 16
    const val IDX_BANANA = 13
}