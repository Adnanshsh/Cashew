package com.budget.tracker_app

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.widget.Toast

class VoiceCaptureService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val speech by lazy { ArabicSpeechCapture(this) }
    private var current: Capture? = null
    private var status: String? = null
    private var saving = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val capture = active
        if (capture == null || capture.id != intent?.getStringExtra(CAPTURE_ID)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (current != null) return START_NOT_STICKY
        current = capture
        capture.owner = this
        val error = captureError(this, capture.fromAssistantActivity)
        if (error != null) {
            finish(error)
            return START_NOT_STICKY
        }
        try {
            showListeningNotification()
        } catch (_: RuntimeException) {
            finish("unavailable")
            return START_NOT_STICKY
        }
        capture.onForeground?.invoke()
        handler.postDelayed({ finish("no_match") }, 18_000L)
        speech.listen(onReady = ::vibrateOnReady) { command, problem ->
            handler.removeCallbacksAndMessages(null)
            if (command == null || isLocked(this)) {
                finish(if (command == null) problem ?: "no_match" else "deviceLocked")
            } else {
                saving = true
                VoiceCaptureWriter.save(this, capture.id, command, ::finish)
            }
        }
        return START_NOT_STICKY
    }

    private fun showListeningNotification() {
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, getString(R.string.voice_capture_channel), NotificationManager.IMPORTANCE_LOW
                )
            )
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val built = notification
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.voice_capture_listening))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, built, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, built)
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrateOnReady() {
        val vibrator = getSystemService(Vibrator::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(35L, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(35L)
        }
    }

    private fun finish(result: String) {
        if (status != null || current == null) return
        status = result
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        speech.release()
        @Suppress("DEPRECATION")
        stopForeground(true)
        val capture = current
        current = null
        if (active === capture) active = null
        if (capture != null) {
            if (!capture.dismissed) feedback(this, status ?: "unavailable")
            capture.ended()
        }
        super.onDestroy()
    }

    private class Capture(
        val id: String,
        val fromAssistantActivity: Boolean,
        val onForeground: (() -> Unit)?,
        val ended: () -> Unit
    ) {
        var owner: VoiceCaptureService? = null
        var dismissed = false
    }

    companion object {
        private const val CAPTURE_ID = "captureId"
        private const val CHANNEL_ID = "cashew_voice_capture"
        private const val NOTIFICATION_ID = 43001
        private var active: Capture? = null

        internal fun begin(
            context: Context,
            id: String,
            fromAssistantActivity: Boolean = false,
            onForeground: (() -> Unit)? = null,
            ended: () -> Unit
        ) {
            val error = captureError(context, fromAssistantActivity)
                ?: if (active != null) "busy" else null
            if (error != null) {
                feedback(context, error)
                Handler(Looper.getMainLooper()).post(ended)
                return
            }
            active = Capture(id, fromAssistantActivity, onForeground, ended)
            val intent = Intent(context, VoiceCaptureService::class.java).putExtra(CAPTURE_ID, id)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: RuntimeException) {
                active = null
                feedback(context, "unavailable")
                Handler(Looper.getMainLooper()).post(ended)
            }
        }

        internal fun dismiss(context: Context, id: String) {
            val capture = active?.takeIf { it.id == id } ?: return
            capture.dismissed = true
            if (capture.owner?.saving == true) return
            if (capture.owner == null) active = null
            context.stopService(Intent(context, VoiceCaptureService::class.java))
        }

        private fun captureError(context: Context, fromAssistantActivity: Boolean): String? {
            if (isLocked(context)) return "deviceLocked"
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED) return "permission"
            val assistant = ComponentName(context, CashewAssistantService::class.java)
            if (VoiceInteractionService.isActiveService(context, assistant)) return null
            return if (fromAssistantActivity && selectedAsAssistant(context)) null else "unavailable"
        }

        private fun selectedAsAssistant(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                context.getSystemService(RoleManager::class.java)
                    ?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true) return true

            val selection = Settings.Secure.getString(context.contentResolver, "assistant")
                ?.let(ComponentName::unflattenFromString)
            return selection == ComponentName(context, MainActivity::class.java)
        }

        private fun isLocked(context: Context): Boolean =
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

        private fun feedback(context: Context, status: String) {
            val text = when (status) {
                "saved" -> R.string.voice_capture_saved
                "amount" -> R.string.voice_capture_amount
                "wallet" -> R.string.voice_capture_wallet
                "category" -> R.string.voice_capture_category
                "currency" -> R.string.voice_capture_currency
                "no_match" -> R.string.voice_capture_no_match
                "unsupported" -> R.string.voice_capture_unsupported
                "permission" -> R.string.voice_capture_permission
                "appLocked" -> R.string.voice_capture_app_locked
                "deviceLocked" -> R.string.voice_capture_device_locked
                "busy" -> return
                else -> R.string.voice_capture_unavailable
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }
}
