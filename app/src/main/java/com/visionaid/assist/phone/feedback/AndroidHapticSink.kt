package com.visionaid.assist.phone.feedback

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.visionaid.feedback.HapticCommand
import com.visionaid.feedback.HapticPattern
import com.visionaid.feedback.HapticSink

/**
 * 【手机端专属实现】Android 原生震动通道（HapticSink）：差异化震动节奏 + 强度缩放。
 *
 * 不同障碍等级对应不同节奏（波形/幅度）：
 * - 极近危险：单次强长震 420ms
 * - 警惕：双短震（120ms × 2）
 * - 注意：单短震 70ms
 * - 路线提示：微震 35ms
 * - 求助倒数：每秒“滴答”双微震；求助发出：900ms 长震
 *
 * 未来眼镜端适配点：实现同一个 [HapticSink]，替换为镜腿线性马达 / 骨传导振子即可。
 */
class AndroidHapticSink(context: Context) : HapticSink {

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (_: Throwable) {
        null
    }

    val isAvailable: Boolean = try {
        vibrator?.hasVibrator() == true
    } catch (_: Throwable) {
        false
    }

    override fun perform(command: HapticCommand) {
        val v = vibrator ?: return
        if (!isAvailable) return
        val effect = buildEffect(command) ?: return
        try {
            v.vibrate(effect)
        } catch (_: Throwable) {
            // 个别 ROM 在后台或省电模式下会拒绝震动，静默忽略，不影响主链路
        }
    }

    override fun cancel() {
        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
    }

    internal fun personalPulse(intensity: Float) {
        val motor = vibrator ?: return
        if (!isAvailable || intensity <= 0f) return
        runCatching {
            val amplitude = if (motor.hasAmplitudeControl()) (intensity.coerceAtMost(1f) * 255).toInt().coerceAtLeast(1)
                else VibrationEffect.DEFAULT_AMPLITUDE
            motor.vibrate(VibrationEffect.createOneShot(55L, amplitude))
        }
    }

    private fun buildEffect(command: HapticCommand): VibrationEffect? {
        val scale = command.intensity.coerceIn(0.05f, 1f)
        fun amp(factor: Float): Int = (255f * scale * factor).toInt().coerceIn(1, 255)

        // 每项：(timings 交替 on/off, amplitudes 与 timings 等长，off 段幅度为 0)
        val (timings, amps) = when (command.pattern) {
            HapticPattern.CRITICAL_PULSE -> longArrayOf(420L) to intArrayOf(amp(1.0f))
            HapticPattern.WARNING_DOUBLE -> longArrayOf(120L, 90L, 120L) to intArrayOf(amp(0.9f), 0, amp(0.9f))
            HapticPattern.NOTICE_SINGLE -> longArrayOf(70L) to intArrayOf(amp(0.85f))
            HapticPattern.ROUTE_TICK -> longArrayOf(35L) to intArrayOf(amp(0.65f))
            HapticPattern.ACTION_ACK -> longArrayOf(45L) to intArrayOf(amp(0.8f))
            HapticPattern.ACTION_DOUBLE -> longArrayOf(50L, 70L, 50L) to intArrayOf(amp(0.8f), 0, amp(0.8f))
            HapticPattern.SOS_COUNTDOWN_TICK -> longArrayOf(90L, 60L, 90L) to intArrayOf(amp(1.0f), 0, amp(1.0f))
            HapticPattern.SOS_SENT -> longArrayOf(900L) to intArrayOf(amp(1.0f))
            HapticPattern.ERROR -> longArrayOf(500L) to intArrayOf(amp(0.9f))
            HapticPattern.DEBOUNCE_CANCEL -> longArrayOf(40L, 50L, 40L) to intArrayOf(amp(0.6f), 0, amp(0.6f))
        }
        return try {
            VibrationEffect.createWaveform(timings, amps, -1)
        } catch (_: Throwable) {
            // 部分设备不支持幅度控制时退回默认强度
            VibrationEffect.createWaveform(timings, -1)
        }
    }
}
