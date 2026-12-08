package com.budget.tracker_app

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import android.util.Xml
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class PowerExpenseAssistant : VoiceInteractionService()

// Older Android requires a recognition-service class in the assistant metadata.
// Actual capture uses only Android's explicit on-device recognizer.
class PowerExpenseLegacyRecognition : RecognitionService() {
    override fun onStartListening(intent: Intent, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }
    override fun onCancel(listener: Callback) {}
    override fun onStopListening(listener: Callback) {}
}

class PowerExpenseSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        object : VoiceInteractionSession(this) {
            override fun onCreate() {
                super.onCreate()
                setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
                setUiEnabled(false)
            }

            override fun onTaskFinished(intent: Intent?, taskId: Int) {
                finish()
            }

            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) {
                    finish()
                    return
                }
                try {
                    startAssistantActivity(Intent(this@PowerExpenseSessions, PowerExpenseActivity::class.java))
                } catch (_: RuntimeException) {
                    finish()
                }
            }
        }
}

/** Fail closed for locked devices and a Cashew protected by its own biometric lock.
 * Read current persisted Flutter settings, not a stale cross-process preferences cache.
 */
internal fun powerExpenseLocked(context: Context): Boolean {
    if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return true
    return runCatching {
        val prefs = File(context.applicationInfo.dataDir, "shared_prefs/FlutterSharedPreferences.xml")
        prefs.inputStream().use {
            val xml = Xml.newPullParser()
            xml.setInput(it, "UTF-8")
            while (xml.eventType != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "string" &&
                    xml.getAttributeValue(null, "name") == "flutter.userSettings") {
                    return@runCatching JSONObject(xml.nextText()).opt("requireAuth") != false
                }
                xml.next()
            }
            true
        }
    }.getOrDefault(true)
}

class PowerExpenseActivity : Activity(), RecognitionListener {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var message: TextView
    private var recognizer: SpeechRecognizer? = null
    private var handled = false
    private var started = false
    private var visible = false
    private var requesting = false
    private val token = UUID.randomUUID().toString()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        message = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 17f
            setPadding(32, 30, 32, 30)
            text = "مصروف كاشيو"
        }
        setContentView(message)
        handled = state != null
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("alreadyPresented", true)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (handled) { finish(); return }
        if (requesting || started) return
        if (Build.VERSION.SDK_INT < 31 ||
            getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) != true) {
            done("اختر كاشيو كمساعد افتراضي على أندرويد 12 أو أحدث.")
            return
        }
        if (powerExpenseLocked(this)) {
            done("التسجيل السريع مش متاح مع قفل الهاتف أو قفل كاشيو.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requesting = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 100)
        } else listen()
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code != 100) return
        requesting = false
        if (grants.firstOrNull() != PackageManager.PERMISSION_GRANTED) done("الميكروفون مش مسموح.")
        // The first launch grants permission only. A new, deliberate invocation starts recording.
        else done("تم إذن الميكروفون. اضغط الباور مرة ثانية للتسجيل.")
    }

    private fun listen() {
        started = true
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            done("التعرّف على الكلام بدون نت مش متاح في التلفون.")
            return
        }
        try {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).also {
                it.setRecognitionListener(this)
                it.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                })
            }
            message.text = "تفضل، قول المبلغ والمصروف والمحفظة والفئة"
        } catch (_: RuntimeException) { done("ما قدرناش نشغّل التعرّف الصوتي على الجهاز.") }
    }

    override fun onResults(results: Bundle?) {
        if (handled || !visible || isFinishing) return
        handled = true
        val raw = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        val command = raw?.let(PowerExpenseCommand::normalize)
        if (command == null) { done("ما سجلتش. قول المبلغ والعملة ووصف المصروف والمحفظة."); return }
        executor.execute {
            val result = runCatching {
                contentResolver.call(VoiceExpenseProvider.uri(this), "savePowerExpense", null,
                    Bundle().apply { putString("command", command); putString("token", token) })
                    ?.getString("result")
            }.getOrNull()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) done(when (result) {
                    "SAVED" -> "تم حفظ المصروف في كاشيو"
                    "ACCOUNT" -> "ما حفظتش. قول اسم المحفظة زي ما هو في كاشيو."
                    "CATEGORY" -> "ما حفظتش. قول اسم الفئة زي ما هو في كاشيو."
                    "LOCKED" -> "ما حفظتش. الهاتف أو كاشيو مقفّل."
                    "FORMAT" -> "ما حفظتش. راجع المبلغ والعملة ووصف المصروف."
                    else -> "ما قدرتش نأكد الحفظ. راجع كاشيو قبل ما تعيد الأمر."
                })
            }
        }
    }
    override fun onError(error: Int) {
        if (visible && !handled) done(if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
            error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) "العربية بدون نت مش متاحة على الجهاز."
            else "ما سمعتش أمر واضح. ما تسجّل شي.")
    }
    private fun done(text: String) {
        handled = true
        message.text = text
        message.announceForAccessibility(text)
        message.postDelayed({ if (!isFinishing) finish() }, 3000)
    }
    override fun onPause() {
        visible = false
        recognizer?.destroy()
        recognizer = null
        if (started && !handled) { handled = true; finish() }
        super.onPause()
    }
    override fun onDestroy() {
        recognizer?.destroy()
        executor.shutdown()
        super.onDestroy()
    }
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
