package com.budget.tracker_app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

internal fun deviceSpeechRecognizer(context: Context): SpeechRecognizer? {
    val configured = Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        ?.let(ComponentName::unflattenFromString)
    if (configured != null && configured.packageName != context.packageName) {
        return SpeechRecognizer.createSpeechRecognizer(context)
    }
    // The assistant role can point recognition back at Cashew on older Android
    // versions. Find the installed speech provider without binding to ourselves.
    val external = context.packageManager.queryIntentServices(
        Intent(RecognitionService.SERVICE_INTERFACE), 0
    ).firstOrNull { it.serviceInfo.packageName != context.packageName }?.serviceInfo
    return external?.let {
        SpeechRecognizer.createSpeechRecognizer(context, ComponentName(it.packageName, it.name))
    }
}

internal class ArabicSpeechCapture(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null

    fun listen(onReady: () -> Unit = {}, completed: (String?, String?) -> Unit) {
        release()
        try {
            val engine = deviceSpeechRecognizer(context)
            if (engine == null) {
                completed(null, "unavailable")
                return
            }
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (recognizer === engine) onReady()
                }

                override fun onResults(results: Bundle?) {
                    if (recognizer !== engine) return
                    val command = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    release()
                    completed(command, if (command == null) "no_match" else null)
                }

                override fun onError(error: Int) {
                    if (recognizer !== engine) return
                    release()
                    completed(null, when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "no_match"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
                        else -> "unavailable"
                    })
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: RuntimeException) {
            release()
            completed(null, "unavailable")
        }
    }

    fun release() {
        val active = recognizer
        recognizer = null
        active?.destroy()
    }
}
