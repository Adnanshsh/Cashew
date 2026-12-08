package com.budget.tracker_app

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import kotlin.math.abs

internal object OfflineExpenseNative {
    init { System.loadLibrary("cashew_offline_voice") }
    external fun transcribe(model: String, audio: FloatArray, threads: Int): ByteArray?
}

/** Audio is held only in memory. No service, network connection, or audio file is used. */
internal class OfflineExpenseAudio(private val context: Context) {
    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }

    @SuppressLint("MissingPermission")
    fun captureAndTranscribe(listening: () -> Unit, decoding: () -> Unit): String? {
        val model = preparePack()
        if (cancelled) return null
        val source = MediaRecorder.AudioSource.VOICE_RECOGNITION
        val channels = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val min = AudioRecord.getMinBufferSize(RATE, channels, format)
        check(min > 0)
        val rec = AudioRecord(source, RATE, channels, format, maxOf(min * 2, FRAME * 4))
        val buf = ShortArray(FRAME)
        val data = FloatArray(RATE * 10)
        try {
            var length = 0
            var voiced = 0
            var quiet = 0
            try {
                check(rec.state == AudioRecord.STATE_INITIALIZED)
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                listening()
                while (!cancelled && length + FRAME <= data.size) {
                    val read = rec.read(buf, 0, FRAME, AudioRecord.READ_BLOCKING)
                    if (read <= 0) break
                    var magnitude = 0L
                    for (i in 0 until read) {
                        magnitude += abs(buf[i].toInt())
                        data[length + i] = buf[i] / 32768f
                    }
                    length += read
                    if (magnitude / read >= SPEECH_LEVEL) {
                        voiced += read
                        quiet = 0
                    } else quiet += read
                    if (voiced >= RATE / 5 && quiet >= RATE * 8 / 10) break
                    if (voiced < RATE / 5 && length >= RATE * 4) break
                }
            } finally {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) runCatching { rec.stop() }
                rec.release()
                buf.fill(0)
            }
            if (cancelled || voiced < RATE / 5) return null
            decoding()
            val clip = data.copyOf(length)
            try {
                return OfflineExpenseNative.transcribe(model.path, clip, 4)
                    ?.toString(Charsets.UTF_8)?.trim()?.takeIf { !cancelled && it.isNotBlank() }
            } finally { clip.fill(0f) }
        } finally { data.fill(0f) }
    }

    private fun preparePack(): File = synchronized(OfflineExpenseAudio::class.java) {
        val model = File(context.noBackupFilesDir, MODEL)
        if (model.length() == MODEL_BYTES) return@synchronized model
        val tmp = File.createTempFile("cashew-voice-", ".tmp", context.noBackupFilesDir)
        try {
            context.assets.open("offline-voice/$MODEL").use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            check(tmp.length() == MODEL_BYTES && tmp.renameTo(model))
            model
        } finally { tmp.delete() }
    }

    private companion object {
        const val RATE = 16000
        const val FRAME = 320
        const val SPEECH_LEVEL = 180
        const val MODEL = "ggml-base-q5_1.bin"
        const val MODEL_BYTES = 59707625L
    }
}
