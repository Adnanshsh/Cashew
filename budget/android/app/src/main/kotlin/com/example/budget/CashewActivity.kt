package com.budget.tracker_app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class CashewActivity : FlutterFragmentActivity() {
    private var channel: MethodChannel? = null
    private var permissionResult: MethodChannel.Result? = null
    private var assistantSetupResult: MethodChannel.Result? = null
    private var pendingQuick = false
    private var pendingBankReview = false
    private var pendingVoice = false
    private var quickWindow = false
    private val voiceSpeech by lazy { VoiceEntrySpeech(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        acceptExpenseIntent(intent)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        VoiceCaptureWriter.attachApp(flutterEngine)
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "cashew/expense_tools")
        channel!!.setMethodCallHandler { call, result ->
            when (call.method) {
                "consumeLaunch" -> {
                    result.success(mapOf(
                        "quick" to pendingQuick, "bank" to pendingBankReview, "voice" to pendingVoice
                    ))
                    pendingQuick = false
                    pendingBankReview = false
                    pendingVoice = false
                }
                "listenForVoiceEntry" -> voiceSpeech.listen(result)
                "cancelVoiceEntry" -> {
                    voiceSpeech.cancel()
                    result.success(null)
                }
                "openAssistantSettings" -> prepareAssistantSettings(result)
                "pinVoiceEntry" -> result.success(pinVoiceEntry(call.argument<String>("label")))
                "quickWindow" -> {
                    quickWindow = call.argument<Boolean>("enabled") == true
                    applyWindowSize()
                    result.success(null)
                }
                "finishQuickWindow" -> {
                    quickWindow = false
                    applyWindowSize()
                    moveTaskToBack(true)
                    result.success(null)
                }
                "showBubble" -> {
                    if (!Settings.canDrawOverlays(this)) {
                        if (call.argument<Boolean>("requestPermission") != false) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")))
                        }
                        result.success(false)
                    } else {
                        val service = Intent(this, ExpenseBubbleService::class.java)
                        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service)
                        else startService(service)
                        result.success(true)
                    }
                }
                "backgroundApp" -> { moveTaskToBack(true); result.success(null) }
                "hideBubble" -> { stopService(Intent(this, ExpenseBubbleService::class.java)); result.success(null) }
                "smsPermission" -> result.success(checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED)
                "requestSmsPermission" -> {
                    if (checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED) result.success(true)
                    else if (permissionResult != null) result.error("busy", "Permission request already open", null)
                    else {
                        permissionResult = result
                        requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS), 1888)
                    }
                }
                "configureSms" -> {
                    BankSmsStore.preferences(this).edit()
                        .putBoolean("enabled", call.argument<Boolean>("enabled") == true)
                        .apply()
                    result.success(null)
                }
                "pendingSms" -> result.success(BankSmsStore.pending(this).toString())
                "dismissSms" -> {
                    BankSmsStore.remove(this, call.argument<List<String>>("ids") ?: emptyList())
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        }
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        VoiceCaptureWriter.detachApp(flutterEngine)
        super.cleanUpFlutterEngine(flutterEngine)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptExpenseIntent(intent)
        if (pendingQuick || pendingBankReview || pendingVoice) {
            channel?.invokeMethod("launchAvailable", null)
        }
    }

    private fun acceptExpenseIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_VOICE_ENTRY) {
            pendingVoice = true
            intent.action = Intent.ACTION_MAIN
        }
        if (intent.getBooleanExtra("quickExpense", false)) {
            pendingQuick = true
            intent.removeExtra("quickExpense")
        }
        if (intent.getBooleanExtra("bankReview", false)) {
            pendingBankReview = true
            intent.removeExtra("bankReview")
        }
    }

    override fun onResume() {
        super.onResume()
        applyWindowSize()
    }

    override fun onStop() {
        voiceSpeech.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        voiceSpeech.cancel()
        assistantSetupResult?.success(false)
        assistantSetupResult = null
        super.onDestroy()
    }

    private fun prepareAssistantSettings(result: MethodChannel.Result) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) {
            result.success(openAssistantSettings())
        } else if (assistantSetupResult == null) {
            assistantSetupResult = result
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_ASSISTANT_MIC)
        } else {
            result.success(false)
        }
    }

    private fun openAssistantSettings(): Boolean {
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_SETTINGS)) {
            try {
                startActivity(Intent(action))
                return true
            } catch (_: ActivityNotFoundException) {
                // Some devices only expose the general Settings screen.
            } catch (_: SecurityException) {
                // Some devices make the assistant picker private.
            }
        }
        return false
    }

    private fun pinVoiceEntry(label: String?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || label.isNullOrBlank()) return false
        val shortcuts = getSystemService(ShortcutManager::class.java)
        if (shortcuts?.isRequestPinShortcutSupported != true) return false
        return shortcuts.requestPinShortcut(
            ShortcutInfo.Builder(this, "cashew-voice-entry")
                .setShortLabel(label)
                .setIcon(Icon.createWithResource(this, R.drawable.ic_voice_entry))
                .setIntent(Intent(this, CashewActivity::class.java).setAction(ACTION_VOICE_ENTRY))
                .build(),
            null
        )
    }

    private fun applyWindowSize() {
        if (quickWindow) {
            val metrics = resources.displayMetrics
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes = window.attributes.apply { dimAmount = 0.35f; gravity = Gravity.CENTER }
            window.setLayout((metrics.widthPixels * 0.94).toInt(), (metrics.heightPixels * 0.87).toInt())
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        voiceSpeech.onPermissionResult(requestCode, grantResults)
        if (requestCode == REQUEST_ASSISTANT_MIC) {
            val pending = assistantSetupResult
            assistantSetupResult = null
            pending?.success(openAssistantSettings())
        }
        if (requestCode == 1888) {
            permissionResult?.success(grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED)
            permissionResult = null
        }
    }

    private companion object {
        const val ACTION_VOICE_ENTRY = "com.budget.tracker_app.VOICE_ENTRY"
        const val REQUEST_ASSISTANT_MIC = 1890
    }
}
