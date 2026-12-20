package com.visionaid.assist.settings

/** 紧急联系人 */
data class Contact(
    val name: String,
    val phone: String,
)

/**
 * 应用设置（本地 DataStore 持久化）。
 * 默认值即“首次安装后的演示状态”，无需任何云端配置。
 */
data class AppSettings(
    /** 是否已确认首次启动的安全免责声明 */
    val disclaimerAccepted: Boolean = false,
    /** TTS 语速 0.6–1.8 */
    val speechRate: Float = 1.0f,
    /** TTS 音量 0.3–1.0 */
    val speechVolume: Float = 1.0f,
    /** 震动强度 0.2–1.0 */
    val hapticIntensity: Float = 0.8f,
    /** 最大提醒距离（米）1.5–4.0 */
    val reminderRangeMeters: Float = 3.5f,
    /** 静音状态（关闭避障语音与提示震动） */
    val muted: Boolean = false,
    /** 高对比度调试/演示员视图开关 */
    val demoViewEnabled: Boolean = false,
    /** 紧急求助是否走“模拟发送”（Demo 默认 true；关闭后调用系统拨号与短信界面） */
    val simulateEmergency: Boolean = true,
    /** 常用紧急联系人 */
    val contacts: List<Contact> = listOf(Contact("演示联系人（请修改）", "13800000000")),
)