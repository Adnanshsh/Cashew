package com.budget.tracker_app

import android.content.Intent
import android.content.ContextParams
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Provides the recognizer required by the assistant role using Android's speech provider. */
class CashewRecognitionService : RecognitionService() {
    private var recognizer: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        release()
        try {
            val context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                createContext(ContextParams.Builder()
                    .setNextAttributionSource(listener.callingAttributionSource)
                    .build())
            } else this
            val engine = deviceSpeechRecognizer(context)
            if (engine == null) {
                listener.error(SpeechRecognizer.ERROR_CLIENT)
                return
            }
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = forward { listener.readyForSpeech(params) }
                override fun onBeginningOfSpeech() = forward(listener::beginningOfSpeech)
                override fun onRmsChanged(rmsdB: Float) = forward { listener.rmsChanged(rmsdB) }
                override fun onBufferReceived(buffer: ByteArray?) = forward { listener.bufferReceived(buffer) }
                override fun onEndOfSpeech() = forward(listener::endOfSpeech)
                override fun onPartialResults(partialResults: Bundle?) =
                    forward { listener.partialResults(partialResults ?: Bundle()) }

                override fun onError(error: Int) {
                    if (recognizer !== engine) return
                    release()
                    forward { listener.error(error) }
                }

                override fun onResults(results: Bundle?) {
                    if (recognizer !== engine) return
                    release()
                    forward { listener.results(results ?: Bundle()) }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            engine.startListening(recognizerIntent)
        } catch (_: RuntimeException) {
            release()
            forward { listener.error(SpeechRecognizer.ERROR_CLIENT) }
        } catch (_: RemoteException) {
            release()
        }
    }

    override fun onStopListening(listener: Callback) {
        recognizer?.stopListening()
    }

    override fun onCancel(listener: Callback) = release()

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        val engine = recognizer
        recognizer = null
        engine?.destroy()
    }

    private fun forward(send: () -> Unit) {
        try {
            send()
        } catch (_: RemoteException) {
            release()
        }
    }
}
