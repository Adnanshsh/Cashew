package com.budget.tracker_app

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.pm.PackageManager
import io.flutter.plugin.common.MethodChannel

internal class VoiceEntrySpeech(private val activity: Activity) {
    private var response: MethodChannel.Result? = null
    private val capture = ArabicSpeechCapture(activity)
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
        capture.listen(completed = ::finish)
    }

    fun onStop() {
        if (!requestingPermission) cancel()
    }

    fun cancel() {
        finish()
    }

    private fun finish(command: String? = null, error: String? = null) {
        val pending = response
        response = null
        capture.release()
        if (error == null) pending?.success(command) else pending?.error(error, null, null)
    }

    private companion object {
        const val REQUEST_MIC = 1889
    }
}
