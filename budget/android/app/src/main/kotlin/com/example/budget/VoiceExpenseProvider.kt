package com.budget.tracker_app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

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
