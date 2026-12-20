package com.visionaid.assist.phone.feedback

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.visionaid.feedback.SpeechRequest
import com.visionaid.feedback.SpeechSink
import java.util.Locale

/**
 * 【手机端专属实现】Android 原生 TTS 语音通道（SpeechSink）。
 *
 * - 通过 [TextToSpeech] 异步合成中文语音，音频属性设为无障碍辅助用途（USAGE_ASSISTANCE_ACCESSIBILITY）。
 * - 播报完成 / 被打断 / 出错时统一回调 onDone，由 [com.visionaid.feedback.AnnouncementQueue] 驱动下一条。
 * - 未来眼镜端适配点：实现同一个 [SpeechSink] 接口，替换为骨传导或开放式空间音频通道即可。
 */
class AndroidTtsSink(context: Context) : SpeechSink, TextToSpeech.OnInitListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var initFailed = false

    @Volatile
    var speechRate: Float = 1.0f

    @Volatile
    var volume: Float = 1.0f

    /** TTS 状态描述（演示员视图展示） */
    @Volatile
    var status: String = "TTS 初始化中…"
        private set

    var onStatusChanged: ((String) -> Unit)? = null

    private var currentId: String? = null
    private var currentOnDone: ((String) -> Unit)? = null
    private var buffered: Pair<SpeechRequest, (String) -> Unit>? = null

    init {
        tts = TextToSpeech(appContext, this)
    }

    override fun onInit(statusCode: Int) {
        if (statusCode != TextToSpeech.SUCCESS) {
            initFailed = true
            ready = false
            updateStatus("TTS 初始化失败（设备可能未安装语音引擎）")
            // 初始化失败也要回调，避免播报队列永远卡在“播报中”
            buffered?.let { (req, cb) ->
                buffered = null
                mainHandler.post { cb(req.id) }
            }
            return
        }
        val engine = tts ?: return
        val langResult = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
        val ok = langResult != TextToSpeech.LANG_MISSING_DATA && langResult != TextToSpeech.LANG_NOT_SUPPORTED
        if (!ok) {
            val fb = engine.setLanguage(Locale.CHINESE)
            updateStatus(if (fb >= 0) "TTS 就绪（中文）" else "TTS 不支持中文，请安装中文语音包")
        } else {
            updateStatus("TTS 就绪（中文）")
        }
        engine.setSpeechRate(speechRate)
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                mainHandler.post { finish(utteranceId) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post { finish(utteranceId) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post { finish(utteranceId) }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                mainHandler.post { finish(utteranceId) }
            }
        })
        ready = true
        buffered?.let { (req, cb) ->
            buffered = null
            speak(req, cb)
        }
    }

    override val isSpeaking: Boolean
        get() = currentId != null

    override fun speak(request: SpeechRequest, onDone: (String) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { speak(request, onDone) }
            return
        }
        if (!ready) {
            if (initFailed) {
                mainHandler.post { onDone(request.id) }
            } else {
                // 引擎尚未初始化完成：只缓存最新一条，初始化完成后立即播报
                buffered = request to onDone
            }
            return
        }
        val engine = tts ?: run {
            mainHandler.post { onDone(request.id) }
            return
        }
        val previousVoice = if (request.offlineVoiceOnly) runCatching { engine.voice }.getOrNull() else null
        val localVoice = if (request.offlineVoiceOnly) runCatching {
            engine.voices?.firstOrNull { voice ->
                voice.locale.language == "zh" && !voice.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
            }
        }.getOrNull() else null
        if (request.offlineVoiceOnly && (localVoice == null || previousVoice == null ||
                runCatching { engine.setVoice(localVoice) }.getOrDefault(TextToSpeech.ERROR) != TextToSpeech.SUCCESS)) {
            mainHandler.post { onDone(request.id) }
            return
        }
        currentId = request.id
        currentOnDone = onDone
        engine.setSpeechRate(speechRate.coerceIn(0.5f, 2.5f))
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
        }
        val result = try {
            engine.speak(request.text, TextToSpeech.QUEUE_FLUSH, params, request.id)
        } finally {
            if (previousVoice != null && previousVoice != localVoice) engine.setVoice(previousVoice)
        }
        if (result == TextToSpeech.ERROR) {
            mainHandler.post { finish(request.id) }
        }
    }

    override fun stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stop() }
            return
        }
        buffered = null
        tts?.stop()
        // stop() 之后系统会回调 onStop(currentId) → finish()；若引擎未在播报则无回调，不影响队列状态
    }

    /** 当前是否已就绪（测试/演示视图用） */
    val isReady: Boolean get() = ready

    private fun finish(utteranceId: String?) {
        if (utteranceId == null || utteranceId != currentId) return
        currentId = null
        val cb = currentOnDone
        currentOnDone = null
        cb?.invoke(utteranceId)
    }

    private fun updateStatus(text: String) {
        status = text
        val callback = onStatusChanged
        if (Looper.myLooper() == Looper.getMainLooper()) callback?.invoke(text) else mainHandler.post { callback?.invoke(text) }
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
    }
}
