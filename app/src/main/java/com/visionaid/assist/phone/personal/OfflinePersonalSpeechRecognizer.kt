package com.visionaid.assist.phone.personal

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

internal class OfflinePersonalSpeechRecognizer(private val context: Context) : AutoCloseable {
    private var recognizer: SpeechRecognizer? = null
    fun supported(): Boolean = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun listen(onResult: (List<String>) -> Unit) {
        close()
        if (!supported()) { onResult(emptyList()); return }
        try {
            val listener = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = listener
            listener.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) = finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
                override fun onError(error: Int) = finish(emptyList())
                private fun finish(names: List<String>) {
                    if (recognizer !== listener) return
                    close()
                    onResult(names)
                }
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            listener.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true))
        } catch (_: Exception) {
            close()
            onResult(emptyList())
        }
    }

    override fun close() {
        val current = recognizer
        recognizer = null
        current?.destroy()
    }
}
