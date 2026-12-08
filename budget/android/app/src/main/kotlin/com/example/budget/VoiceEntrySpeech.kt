package com.budget.tracker_app

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.flutter.plugin.common.MethodChannel

internal class VoiceEntrySpeech(private val activity: Activity) {
    private var response: MethodChannel.Result? = null
    private var recognizer: SpeechRecognizer? = null
    private var requestingPermission = false

    fun listen(result: MethodChannel.Result) {
        if (response != null || requestingPermission) {
            result.error("busy", null, null)
            return
        }
        if (activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
            result.error("locked", null, null)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            result.error("unavailable", null, null)
            return
        }
        response = result
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            requestingPermission = true
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
    }

    fun onPermissionResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != REQUEST_MIC) return
        requestingPermission = false
        if (response == null) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            finish(error = "permission")
        }
    }

    private fun start() {
        if (activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
            finish(error = "locked")
            return
        }
        try {
            val engine = SpeechRecognizer.createSpeechRecognizer(activity)
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (recognizer !== engine) return
                    val command = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    if (command == null) finish(error = "no_match") else finish(command)
                }

                override fun onError(error: Int) {
                    if (recognizer !== engine) return
                    finish(error = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "no_match"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
                        else -> "unavailable"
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
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: RuntimeException) {
            finish(error = "unavailable")
        }
    }

    fun onStop() {
        if (!requestingPermission) cancel()
    }

    fun cancel() {
        finish()
    }

    private fun finish(command: String? = null, error: String? = null) {
        val pending = response
        val engine = recognizer
        response = null
        recognizer = null
        engine?.destroy()
        if (error == null) pending?.success(command) else pending?.error(error, null, null)
    }

    private companion object {
        const val REQUEST_MIC = 1889
    }
}
