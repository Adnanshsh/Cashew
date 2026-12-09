package com.budget.tracker_app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.flutter.FlutterInjector
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugins.pathprovider.PathProviderPlugin
import io.flutter.plugins.sharedpreferences.SharedPreferencesPlugin

/** Owns one save at a time across the visible and headless Flutter engines. */
internal object VoiceCaptureWriter {
    private const val CHANNEL = "cashew/voice_capture"
    private val handler = Handler(Looper.getMainLooper())
    private var app: AppEndpoint? = null
    private var background: FlutterEngine? = null
    private var backgroundChannel: MethodChannel? = null
    private var pending: Write? = null
    private val waitingForBackground = mutableListOf<MethodChannel.Result>()

    private class AppEndpoint(val engine: FlutterEngine, val channel: MethodChannel) {
        var ready = false
    }

    private class Write(
        val context: Context,
        val id: String,
        val command: String,
        val completed: (String) -> Unit
    ) {
        var sent = false
        var finishing = false
    }

    fun attachApp(engine: FlutterEngine) {
        if (app?.engine === engine) return
        val endpoint = AppEndpoint(engine, MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL))
        app = endpoint
        endpoint.channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "awaitWriter" -> {
                    if (background == null) result.success(null)
                    else waitingForBackground.add(result)
                }
                "ready" -> {
                    endpoint.ready = true
                    result.success(null)
                    if (app === endpoint && background == null) dispatch()
                }
                else -> result.notImplemented()
            }
        }
    }

    fun detachApp(engine: FlutterEngine) {
        val endpoint = app ?: return
        if (endpoint.engine !== engine) return
        endpoint.channel.setMethodCallHandler(null)
        app = null
        if (background != null) return
        val write = pending ?: return
        if (write.sent) finish(write, "unavailable") else dispatch()
    }

    fun save(context: Context, id: String, command: String, completed: (String) -> Unit) {
        if (pending != null) {
            completed("busy")
            return
        }
        val write = Write(context.applicationContext, id, command, completed)
        pending = write
        handler.postAtTime({ finish(write, "unavailable") }, write, SystemClock.uptimeMillis() + 25_000L)
        dispatch()
    }

    private fun dispatch() {
        val write = pending ?: return
        if (write.sent || background != null) return
        val endpoint = app
        if (endpoint != null) {
            if (endpoint.ready) send(write, endpoint.channel)
            return
        }
        try {
            val engine = FlutterEngine(write.context, null, false)
            background = engine
            engine.plugins.add(PathProviderPlugin())
            engine.plugins.add(SharedPreferencesPlugin())
            val channel = MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL)
            backgroundChannel = channel
            channel.setMethodCallHandler { call, result ->
                if (call.method == "ready" && pending === write && !write.sent) {
                    result.success(null)
                    send(write, channel)
                } else {
                    result.notImplemented()
                }
            }
            val loader = FlutterInjector.instance().flutterLoader()
            engine.dartExecutor.executeDartEntrypoint(
                DartExecutor.DartEntrypoint(loader.findAppBundlePath(), "voiceCaptureMain")
            )
        } catch (_: RuntimeException) {
            finish(write, "unavailable")
        }
    }

    private fun send(write: Write, channel: MethodChannel) {
        write.sent = true
        try {
            channel.invokeMethod(
                "save", mapOf("id" to write.id, "command" to write.command),
                object : MethodChannel.Result {
                    override fun success(result: Any?) =
                        finish(write, result as? String ?: "unavailable")
                    override fun error(code: String, message: String?, details: Any?) =
                        finish(write, "unavailable")
                    override fun notImplemented() = finish(write, "unavailable")
                }
            )
        } catch (_: RuntimeException) {
            finish(write, "unavailable")
        }
    }

    private fun finish(write: Write, status: String) {
        if (pending !== write || write.finishing) return
        write.finishing = true
        handler.removeCallbacksAndMessages(write)
        val engine = background
        if (engine == null) {
            pending = null
            write.completed(status)
            return
        }
        // Tear down after returning from the Flutter platform message. The app
        // waits before opening its database if it starts during a cold capture.
        backgroundChannel?.setMethodCallHandler(null)
        handler.post {
            engine.destroy()
            background = null
            backgroundChannel = null
            pending = null
            waitingForBackground.forEach { it.success(null) }
            waitingForBackground.clear()
            write.completed(status)
        }
    }
}
