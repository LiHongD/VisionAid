package com.visionaid.assist.phone.route

import com.visionaid.decision.GuidanceCue

/**
 * 【手机端专属实现 · 轻量占位】路线引导演示脚本：
 * 按固定节奏演示两侧检测、画面间隔与通行未知的关系。
 * 真实相机警报可压制演示播报，演示步骤不使用相机数据。
 *
 * 未来眼镜端适配点：替换为真实室内导航 / 地图 SDK 的转向指令流，只需调用
 * DecisionEngine.submitRouteCue(RouteCue)，其余仲裁逻辑完全复用。
 */
object RouteDemoScript {

    data class Step(
        val cue: GuidanceCue,
        val phrase: String,
        /** 距上一步的延时（毫秒） */
        val delayMs: Long,
        val isFinal: Boolean = false,
    )

    val steps: List<Step> = listOf(
        Step(GuidanceCue.OBSERVE_SCENE, "路线演示，模拟画面左侧是椅子，右侧是茶吧机。", 1500L),
        Step(GuidanceCue.UNVERIFIED_PASSAGE, "路线演示，模拟画面中间有间隔。通道宽度和地面情况未核实。", 5000L),
        Step(GuidanceCue.ARRIVE, "路线演示，模拟场景结束。前方能否通行未确认。", 5000L, isFinal = true),
    )
}
