package com.budget.tracker_app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** Android delivers the inline reply here even when no Cashew activity or Flutter engine exists. */
class VoiceExpenseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != REPLY && action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val token = intent.data?.schemeSpecificPart
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT)?.toString()
        val pending = goAsync()
        executor.execute {
            try {
                if (action == REPLY) {
                    if (token != null && text != null) VoiceExpenseInbox.receive(context, token, text)
                } else {
                    VoiceExpenseInbox.restore(context)
                }
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        internal const val REPLY = "com.budget.tracker_app.VOICE_EXPENSE_REPLY"
        internal const val INPUT = "expense"
        private val executor = Executors.newSingleThreadExecutor()
    }
}

internal object VoiceExpenseInbox {
    private const val CHANNEL = "voice_expense_reply"
    private const val SHORTCUT = "cashew-expense-conversation"
    internal const val ID = 600000021
    const val RECORDED = "lastRecorded"
    fun preferences(context: Context) = context.getSharedPreferences("voice_expense", Context.MODE_PRIVATE)

    @Synchronized
    fun configure(context: Context, wallet: String?, category: String?, arabic: Boolean): Boolean {
        val p = preferences(context)
        if (wallet == null || category == null) {
            if (!p.edit().remove("token").remove("wallet").remove("category").commit()) return false
            NotificationManagerCompat.from(context).cancel(ID)
            if (Build.VERSION.SDK_INT >= 30) {
                context.getSystemService(ShortcutManager::class.java).removeLongLivedShortcuts(listOf(SHORTCUT))
            }
            return true
        }
        if (!notificationsAvailable(context, arabic)) return false
        val token = p.getString("token", null) ?: UUID.randomUUID().toString()
        if (!p.edit().putString("wallet", wallet).putString("category", category)
                .putBoolean("arabic", arabic).putString("token", token).commit()) return false
        post(context, token, arabic)
        return true
    }

    @Synchronized
    fun restore(context: Context) {
        val p = preferences(context)
        val token = p.getString("token", null) ?: return
        val arabic = p.getBoolean("arabic", true)
        if (notificationsAvailable(context, arabic)) post(context, token, arabic)
    }

    @Synchronized
    fun receive(context: Context, token: String, input: String) {
        val p = preferences(context)
        if (p.getString("token", null) != token) return
        val wallet = p.getString("wallet", null) ?: return
        val category = p.getString("category", null) ?: return
        val arabic = p.getBoolean("arabic", true)
        // path_provider's Android documents directory is Context.getDir("flutter").
        val file = File(context.getDir("flutter", Context.MODE_PRIVATE), "db.sqlite")
        val result = try {
            VoiceExpenseStore.record(file, token, input, wallet, category)
        } catch (_: android.database.SQLException) {
            VoiceSaveResult.RETRY
        }
        var next = token
        if (result == VoiceSaveResult.SAVED) {
            val fresh = UUID.randomUUID().toString()
            if (p.edit().putString("token", fresh).putString(RECORDED, token).commit()) {
                next = fresh
                context.contentResolver.notifyChange(VoiceExpenseProvider.uri(context), null, false)
            }
        }
        if (notificationsAvailable(context, arabic)) post(context, next, arabic, result)
    }

    private fun notificationsAvailable(context: Context, arabic: Boolean): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(CHANNEL, if (arabic) "مصروفات كاشيو" else "Cashew expenses",
                NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
            return manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        return true
    }

    private fun post(context: Context, token: String, arabic: Boolean, result: VoiceSaveResult? = null) {
        fun label(ar: String, en: String) = if (arabic) ar else en
        val name = label("مصروفات كاشيو", "Cashew expenses")
        val hint = when (result) {
            VoiceSaveResult.SAVED -> label("تم حفظ المصروف في كاشيو. تقدر تسجّل مصروف ثاني.", "Expense saved in Cashew. Ready for the next expense.")
            VoiceSaveResult.FORMAT -> label("لم يُحفظ. تأكد من المبلغ والعملة، واذكر الحساب والفئة مرة واحدة.", "Not saved. Check the amount and currency, and name the account and category once.")
            VoiceSaveResult.ACCOUNT -> label("لم يُحفظ. اذكر اسم الحساب كما يظهر في كاشيو، مثل «من حساب شمال أفريقيا».", "Not saved. Name exactly one existing account, for example “from account Cash”.")
            VoiceSaveResult.CATEGORY -> label("لم يُحفظ. اذكر اسم فئة المصروف كما تظهر في كاشيو، مثل «فئة سيارة».", "Not saved. Name exactly one existing expense category, for example “category Transport”.")
            VoiceSaveResult.LOCKED -> label("افتح قفل الجهاز.", "Unlock the device.")
            VoiceSaveResult.RETRY -> label("لم يُحفظ. جرّب إرسال المبلغ والوصف من جديد.", "Not saved. Send the amount and description again.")
            null -> label("مثال: 25 بنزين من حساب شمال أفريقيا، فئة سيارة.", "Example: 25 fuel from account Cash, category Transport.")
        }
        val intent = Intent(context, VoiceExpenseReceiver::class.java)
            .setAction(VoiceExpenseReceiver.REPLY).setData(Uri.fromParts("cashew-voice", token, null))
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pending = PendingIntent.getBroadcast(context, ID, intent, flags)
        val reply = label("رد", "Reply")
        val action = NotificationCompat.Action.Builder(R.drawable.notification_icon_android2, reply, pending)
            .addRemoteInput(RemoteInput.Builder(VoiceExpenseReceiver.INPUT).setLabel(reply).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setAllowGeneratedReplies(false).setShowsUserInterface(false).build()
        val sender = Person.Builder().setName(name).setKey("cashew-expenses").build()
        val me = Person.Builder().setName(label("أنا", "Me")).build()
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.notification_icon_android2).setContentTitle(name).setContentText(hint)
            .setStyle(NotificationCompat.MessagingStyle(me).addMessage(hint, System.currentTimeMillis(), sender))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setSilent(true).setOngoing(true).addAction(action)
        if (Build.VERSION.SDK_INT >= 30 && ensureConversationShortcut(context, name)) builder.setShortcutId(SHORTCUT)
        NotificationManagerCompat.from(context).notify(ID, builder.build())
    }

    @android.annotation.TargetApi(30)
    private fun ensureConversationShortcut(context: Context, name: String): Boolean {
        try {
            val manager = context.getSystemService(ShortcutManager::class.java)
            val active = manager.dynamicShortcuts
            if (active.any { it.id == SHORTCUT }) return true
            if (active.size >= manager.maxShortcutCountPerActivity || manager.isRateLimitingActive) return false
            val shortcut = ShortcutInfo.Builder(context, SHORTCUT)
                .setShortLabel(name).setLongLived(true)
                .setPerson(android.app.Person.Builder().setName(name).setKey("cashew-expenses").build())
                .setIcon(Icon.createWithResource(context, R.drawable.notification_icon_android2))
                .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                    .putExtra("quickExpense", true)).build()
            return manager.addDynamicShortcuts(listOf(shortcut))
        } catch (_: IllegalStateException) {
            // Some launchers temporarily disallow shortcut changes during boot.
            return false
        } catch (_: IllegalArgumentException) {
            return false
        }
    }
}
