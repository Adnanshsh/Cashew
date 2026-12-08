package com.budget.tracker_app

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class VoiceExpenseTest {
    private lateinit var app: Application
    private lateinit var file: File

    @Before fun prepareLedger() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        file = File(app.getDir("flutter", Context.MODE_PRIVATE), "db.sqlite")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE wallets (wallet_pk TEXT PRIMARY KEY, name TEXT, currency TEXT)")
            db.execSQL("CREATE TABLE categories (category_pk TEXT PRIMARY KEY, name TEXT, income INTEGER, main_category_pk TEXT, date_time_modified INTEGER)")
            db.execSQL("CREATE TABLE associated_titles (title TEXT, category_fk TEXT)")
            db.execSQL("""CREATE TABLE transactions (transaction_pk TEXT PRIMARY KEY, name TEXT NOT NULL,
                amount REAL NOT NULL, note TEXT NOT NULL, category_fk TEXT NOT NULL, sub_category_fk TEXT, wallet_fk TEXT NOT NULL,
                date_created INTEGER NOT NULL, date_time_modified INTEGER, original_date_due INTEGER,
                income INTEGER NOT NULL, paid INTEGER NOT NULL, skip_paid INTEGER NOT NULL)""")
            db.execSQL("INSERT INTO wallets VALUES ('cash','كاش','LYD'), ('bank','مصرف شمال أفريقيا','LYD'), ('usd','Dollar','USD')")
            db.execSQL("INSERT INTO categories VALUES ('other','أخرى',0,NULL,0), ('car','سيارة',0,NULL,0)")
            db.execSQL("INSERT INTO categories VALUES ('fuel','وقود',0,'car',0), ('income','راتب',1,NULL,0)")
            db.execSQL("INSERT INTO associated_titles VALUES ('بنزين','car')")
        }
    }

    @Test fun firstTryUsesInstalledArabicLocaleNeverEnglish() {
        assertEquals(listOf("ar-LY", "ar-AE", "ar-SA", "ar-EG", "ar"),
            PowerExpenseLanguages.candidates(listOf("ar_AE", "en-US", "ar-LY", "ar-AE")))
        assertEquals(listOf("ar-LY", "ar-SA", "ar-EG", "ar"), PowerExpenseLanguages.candidates(emptyList()))
    }

    @Test fun powerExpenseRequiresUnambiguousWalletCategoryAndAmount() {
        val parsed = checkNotNull(PowerExpenseCommand.normalize(
            "سجّل عشرة دنانير مصروف بنزين من محفظة شمال أفريقيا"))
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "power-1", parsed, "", "", true))
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "power-1", parsed, "", "", true))
        val other = checkNotNull(PowerExpenseCommand.normalize("سجل ٢٥ دينار ونص قهوة من حساب كاش فئة أخرى"))
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "power-2", other, "", "", true))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT amount, wallet_fk, category_fk FROM transactions ORDER BY transaction_pk", null).use {
                assertEquals(2, it.count)
                assertTrue(it.moveToNext())
                assertEquals(-10.0, it.getDouble(0), 0.0)
                assertEquals("bank", it.getString(1))
                assertEquals("car", it.getString(2))
                assertTrue(it.moveToNext())
                assertEquals(-25.5, it.getDouble(0), 0.0)
                assertEquals("cash", it.getString(1))
                assertEquals("other", it.getString(2))
            }
        }
        for (bad in listOf(
            "سجل 25 دينار قهوة ونص من محفظة كاش",
            "سجل 10 جنيه بنزين من محفظة كاش",
            "سجل 2 دينار قهوة",
            "سجل 25.4 دينار ونص بنزين من محفظة كاش",
            "سجل 10 دينار قهوة من محفظة كاش من حساب الدولار",
        )) assertNull(bad, PowerExpenseCommand.normalize(bad))
        assertEquals(VoiceSaveResult.ACCOUNT, VoiceExpenseStore.record(file, "power-3",
            "2 دينار قهوة", "cash", "other", true))
        assertEquals(VoiceSaveResult.CATEGORY, VoiceExpenseStore.record(file, "power-4",
            "2 دينار قهوة من حساب كاش", "", "", true))
    }

    @Test fun parsesVoiceAndStructuredReplies() {
        assertEquals(VoiceExpense(25.5, "البنزين"), VoiceExpense.parse("صرفت ٢٥٫٥٠٠ دينار على البنزين", "LYD"))
        assertEquals(VoiceExpense(12.75, "باقة 4G"), VoiceExpense.parse("۱۲.۷۵ | باقة 4G", "LYD"))
        for (s in listOf("25", "-1 بنزين", "0 قهوة", "25 دولار بنزين", "1,500 قهوة", "25 بنزين و10 قهوة", "خصم 25 دينار")) {
            assertNull(s, VoiceExpense.parse(s, "LYD"))
        }
    }

    @Test fun inlineReplyCommitsWhileNoActivityExistsAndRejectsReplay() {
        assertTrue(VoiceExpenseInbox.configure(app, "cash", "other", true))
        val manager = app.getSystemService(NotificationManager::class.java)
        val note = manager.activeNotifications.single { it.id == VoiceExpenseInbox.ID }.notification
        val action = NotificationCompat.getAction(note, 0)!!
        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_REPLY, action.semanticAction)
        assertFalse(action.showsUserInterface)
        val reply = Intent(shadowOf(action.actionIntent).savedIntent)
        val firstToken = reply.data!!.schemeSpecificPart
        RemoteInput.addResultsToIntent(action.remoteInputs!!, reply,
            Bundle().apply { putCharSequence(VoiceExpenseReceiver.INPUT, "صرفت ٢٥ دينار بنزين") })
        VoiceExpenseReceiver().onReceive(app, reply)
        val prefs = VoiceExpenseInbox.preferences(app)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (prefs.getString(VoiceExpenseInbox.RECORDED, null) != firstToken && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(firstToken, prefs.getString(VoiceExpenseInbox.RECORDED, null))
        VoiceExpenseInbox.receive(app, firstToken, "25 بنزين")
        val next = prefs.getString("token", null)!!
        assertNotEquals(firstToken, next)
        VoiceExpenseInbox.receive(app, next, "25 بنزين")
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*),sum(amount),min(name),min(wallet_fk),min(category_fk),sum(paid),sum(income) FROM transactions", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(2, it.getInt(0)); assertEquals(-50.0, it.getDouble(1), 0.0)
                assertEquals("بنزين", it.getString(2)); assertEquals("cash", it.getString(3))
                assertEquals("car", it.getString(4)); assertEquals(2, it.getInt(5)); assertEquals(0, it.getInt(6))
            }
        }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun staleRepliesAndMissingAccountsCannotWriteAndCrashReplayIsIdempotent() {
        assertEquals(VoiceSaveResult.ACCOUNT, VoiceExpenseStore.record(file, "a", "25 قهوة", "gone", "other"))
        assertEquals(VoiceSaveResult.CATEGORY, VoiceExpenseStore.record(file, "a", "25 قهوة", "cash", "gone"))
        assertEquals(VoiceSaveResult.FORMAT, VoiceExpenseStore.record(file, "a", "25 دولار قهوة", "cash", "other"))
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "a", "25 قهوة", "cash", "other"))
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "a", "25 قهوة", "cash", "other"))
        assertTrue(VoiceExpenseInbox.configure(app, "cash", "other", true))
        val old = VoiceExpenseInbox.preferences(app).getString("token", null)!!
        assertTrue(VoiceExpenseInbox.configure(app, null, null, true))
        VoiceExpenseInbox.receive(app, old, "44 بنزين")
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*),min(category_fk) FROM transactions", null).use {
                assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)); assertEquals("other", it.getString(1))
            }
        }
    }

    @Test fun explicitChoicesRouteEachExpenseAndTakePriorityOverDefaults() {
        assertTrue(VoiceExpenseInbox.configure(app, "", "", true))
        val bank = "٢٥ بنزين من حساب شمال افريقيا، فئة سيارة / وقود"
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "bank", bank, "", ""))
        val cash = "5 قهوة | حساب: كاش | فئة: أخرى"
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "cash", cash, "bank", "car"))
        val dollar = "10 USD parking category سيارة from account Dollar"
        assertEquals(VoiceSaveResult.SAVED, VoiceExpenseStore.record(file, "dollar", dollar, "cash", "other"))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT wallet_fk, category_fk, sub_category_fk, name FROM transactions ORDER BY transaction_pk", null).use {
                assertTrue(it.moveToNext())
                assertEquals("bank", it.getString(0))
                assertEquals("car", it.getString(1))
                assertEquals("fuel", it.getString(2))
                assertEquals("بنزين", it.getString(3))
                assertTrue(it.moveToNext())
                assertEquals("cash", it.getString(0))
                assertEquals("other", it.getString(1))
                assertTrue(it.isNull(2))
                assertTrue(it.moveToNext())
                assertEquals("usd", it.getString(0))
                assertEquals("car", it.getString(1))
            }
        }
    }

    @Test fun unknownAmbiguousAndIncompleteChoicesNeverUseTheDefaults() {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO wallets VALUES ('duplicate','كاش','LYD')")
            db.execSQL("INSERT INTO categories VALUES ('duplicate','وقود',0,NULL,0)")
        }
        for (reply in listOf("5 قهوة من حساب مجهول", "5 قهوة من حساب كاش")) {
            assertEquals(VoiceSaveResult.ACCOUNT, VoiceExpenseStore.record(file, "a", reply, "bank", "other"))
        }
        for (reply in listOf("5 قهوة فئة مجهولة", "5 قهوة فئة راتب", "5 قهوة فئة وقود")) {
            assertEquals(VoiceSaveResult.CATEGORY, VoiceExpenseStore.record(file, "a", reply, "bank", "other"))
        }
        assertEquals(VoiceSaveResult.FORMAT, VoiceExpenseStore.record(file, "a", "5 قهوة من حساب", "bank", "other"))
        assertEquals(VoiceSaveResult.FORMAT, VoiceExpenseStore.record(file, "a", "5 USD قهوة من حساب شمال افريقيا", "bank", "other"))
        assertEquals(VoiceSaveResult.ACCOUNT, VoiceExpenseStore.record(file, "a", "5 قهوة", "", ""))
        assertEquals(VoiceSaveResult.CATEGORY, VoiceExpenseStore.record(file, "a", "5 قهوة من حساب شمال أفريقيا", "", ""))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*) FROM transactions", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }
}
