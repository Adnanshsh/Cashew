package com.budget.tracker_app

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import java.util.UUID

class CashewAssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        setDisabledShowContext(
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
        )
    }
}

class CashewAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = CashewAssistantSession(this)
}

private class CashewAssistantSession(private val serviceContext: Context) :
    VoiceInteractionSession(serviceContext) {
    private var captureId: String? = null

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (captureId != null) return
        val id = UUID.randomUUID().toString()
        captureId = id
        VoiceCaptureService.begin(serviceContext, id) {
            if (captureId == id) {
                captureId = null
                hide()
            }
        }
    }

    override fun onHide() {
        dismissCapture()
        super.onHide()
    }

    override fun onDestroy() {
        dismissCapture()
        super.onDestroy()
    }

    private fun dismissCapture() {
        val id = captureId ?: return
        captureId = null
        VoiceCaptureService.dismiss(serviceContext, id)
    }
}
