package com.budget.tracker_app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Binder
import android.os.Process
import java.io.File

/** Keep the system SQLite writer in a different process from Drift's bundled SQLite.
 * All inbox preferences are owned by this process, including when the Flutter UI configures it.
 */
class VoiceExpenseProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        return Bundle().apply {
            when (method) {
                "config" -> {
                    val p = VoiceExpenseInbox.preferences(app)
                    putBoolean("enabled", p.contains("token"))
                    for (key in listOf("wallet", "category", VoiceExpenseInbox.RECORDED)) putString(key, p.getString(key, null))
                }
                "configure" -> putBoolean("ok", VoiceExpenseInbox.configure(app, extras?.getString("wallet"),
                    extras?.getString("category"), extras?.getBoolean("arabic") == true))
                "savePowerExpense" -> {
                    val result = if (Binder.getCallingUid() != Process.myUid()) VoiceSaveResult.RETRY
                    else if (powerExpenseLocked(app)) VoiceSaveResult.LOCKED
                    else {
                        val command = extras?.getString("command")
                        val token = extras?.getString("token")
                        if (command == null || token == null ||
                            !Regex("[a-f0-9-]{36}").matches(token)) VoiceSaveResult.FORMAT
                        else try {
                            val file = File(app.getDir("flutter", Context.MODE_PRIVATE), "db.sqlite")
                            VoiceExpenseStore.record(file, token, command, "", "", requireAccount = true)
                        } catch (_: android.database.SQLException) {
                            VoiceSaveResult.RETRY
                        }
                    }
                    if (result == VoiceSaveResult.SAVED) {
                        app.contentResolver.notifyChange(uri(app), null, false)
                    }
                    putString("result", result.name)
                }
                "restore" -> VoiceExpenseInbox.restore(app)
                else -> throw IllegalArgumentException("Unknown voice expense setting")
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        fun uri(context: Context): Uri = Uri.Builder().scheme("content")
            .authority(context.packageName + ".voice-expenses").appendPath("state").build()
    }
}
