package com.visionaid.assist.phone.emergency

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.visionaid.assist.phone.location.LocationProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 【手机端专属实现】紧急求助消息组装与系统拨号 / 短信分发。
 *
 * - 真实发送：ACTION_DIAL 打开系统拨号盘（号码已填好，由用户确认拨出，避免申请 CALL_PHONE 高危权限）；
 *            ACTION_SENDTO 打开系统短信应用（收件人 + 位置摘要正文已填好，由用户确认发送）。
 * - 模拟发送：Demo 默认模式，不离开应用，仅在应用内展示摘要并记录日志（可配置测试联系人）。
 * - 未来眼镜端适配点：替换为眼镜端蓝牙回连手机 / eSIM 短信 / 云端紧急联系人服务，摘要结构保持不变。
 */
class EmergencyMessenger(
    context: Context,
    private val locationProvider: LocationProvider,
) {
    private val appContext = context.applicationContext

    data class Summary(
        /** 完整摘要（界面展示 + 语音朗读） */
        val text: String,
        /** 短信正文（真实发送时填入短信应用） */
        val smsBody: String,
        /** 位置描述（"暂未获取到定位" 或经纬度+精度） */
        val locationText: String,
    )

    /** 倒计时结束后调用：获取一次位置并生成带位置摘要的求助文本 */
    suspend fun buildSummary(): Summary {
        val loc = locationProvider.getCurrentSummary()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        val locText = loc?.text() ?: "暂未获取到定位"
        val body = "【视障避障助手·紧急求助】我可能需要帮助，请尽快联系我或到我身边来。当前位置：$locText。时间：$time。"
        return Summary(text = "求助摘要：$body", smsBody = body, locationText = locText)
    }

    /** 打开系统拨号盘（预填号码） */
    fun openDialer(phone: String): Boolean {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return launch(intent)
    }

    /** 打开系统短信应用（预填收件人 + 正文） */
    fun openSms(phone: String, body: String): Boolean {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phone)}"))
            .putExtra("sms_body", body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return launch(intent)
    }

    private fun launch(intent: Intent): Boolean = try {
        appContext.startActivity(intent)
        true
    } catch (_: Throwable) {
        false
    }
}