package dev.clawd.companion

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.compositionLocalOf

internal sealed interface VoiceResult {
    data class Transcript(val text: String) : VoiceResult
    data object NoSpeech : VoiceResult
    data object Unavailable : VoiceResult
    data object TooLong : VoiceResult
}

internal interface VoiceRecognizer {
    fun available(context: Context): Boolean
    fun start(context: Context, language: String, result: (VoiceResult) -> Unit): AutoCloseable
}

internal val LocalVoiceRecognizer = compositionLocalOf<VoiceRecognizer> { DeviceVoiceRecognizer }

private object DeviceVoiceRecognizer : VoiceRecognizer {
    override fun available(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 &&
        runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    override fun start(context: Context, language: String, result: (VoiceResult) -> Unit): AutoCloseable {
        check(Build.VERSION.SDK_INT >= 31 && available(context))
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        var active = true
        val session = AutoCloseable {
            if (active) {
                active = false
                try { recognizer.cancel() } finally { recognizer.destroy() }
            }
        }
        try {
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (!active) return
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    result(when {
                        text.isNullOrBlank() -> VoiceResult.NoSpeech
                        text.length > 4000 -> VoiceResult.TooLong
                        canSendText(text) -> VoiceResult.Transcript(text)
                        else -> VoiceResult.Unavailable
                    })
                }

                override fun onError(error: Int) {
                    if (active) result(when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceResult.NoSpeech
                        else -> VoiceResult.Unavailable
                    })
                }

                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (error: RuntimeException) {
            runCatching { session.close() }
            throw error
        }
        return session
    }
}
