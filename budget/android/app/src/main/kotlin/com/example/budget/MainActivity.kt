package com.budget.tracker_app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import java.lang.ref.WeakReference
import java.util.UUID

/**
 * Android can retain this component as the selected assistant after an upgrade
 * from a version that used it for both the launcher and ACTION_ASSIST.
 */
class MainActivity : Activity() {
    private var shouldCapture = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launch = intent
        if (!isAssistantLaunch(launch)) {
            if (!launch.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                startActivity(Intent(launch).setClass(this, CashewActivity::class.java))
            }
            finish()
            return
        }

        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        )
        shouldCapture = true
    }

    override fun onPostResume() {
        super.onPostResume()
        if (!shouldCapture) return
        shouldCapture = false
        window.decorView.post {
            if (isFinishing || isDestroyed) return@post
            val activity = WeakReference(this)
            val close: () -> Unit = { activity.get()?.finish() }
            VoiceCaptureService.begin(
                this, UUID.randomUUID().toString(),
                fromAssistantActivity = true, onForeground = close, ended = close
            )
        }
    }

    private fun isAssistantLaunch(launch: Intent): Boolean = when (launch.action) {
        Intent.ACTION_ASSIST, ACTION_VOICE_ASSIST -> true
        Intent.ACTION_MAIN, null -> launch.data == null &&
            !launch.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            !launch.getBooleanExtra("quickExpense", false) &&
            !launch.getBooleanExtra("bankReview", false)
        else -> false
    }

    private companion object {
        const val ACTION_VOICE_ASSIST = "android.intent.action.VOICE_ASSIST"
    }
}
