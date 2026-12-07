package com.budget.tracker_app

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.Currency
import java.util.Locale

internal data class VoiceExpense(val amount: Double, val title: String) {
    companion object {
        private val number = Regex("""[0-9]+(?:[.٫,][0-9]{1,3})?""")
        private val verbs = Regex("""^(?:صرفت|دفعت|اشتريت|spent|paid)\s+""", RegexOption.IGNORE_CASE)
        private val currencies = mapOf("دينار ليبي" to "LYD", "دينار" to "LYD", "د.ل" to "LYD",
            "دولار" to "USD", "يورو" to "EUR", "ريال سعودي" to "SAR", "جنيه مصري" to "EGP")
        private val isoCodes = Currency.getAvailableCurrencies().map { it.currencyCode }.toSet()

        fun parse(input: String, currency: String): VoiceExpense? {
            if (input.length > 500) return null
            val normalized = input.trim().map { char ->
                val digit = Character.digit(char, 10)
                if (digit >= 0) ('0'.code + digit).toChar() else char
            }.joinToString("").replace(verbs, "").trim()
            val fields = normalized.split('|')
            val amountText: String
            var title: String
            if (fields.size == 2) {
                amountText = fields[0].trim()
                title = fields[1].trim()
            } else {
                if (fields.size != 1) return null
                val first = number.find(normalized) ?: return null
                if (first.range.first != 0) return null
                val rest = normalized.substring(first.range.last + 1)
                if (rest.isEmpty() || !rest.first().isWhitespace() || rest.any { it.isDigit() }) return null
                amountText = first.value
                title = rest.trim()
            }
            if (!number.matches(amountText)) return null
            // A comma followed by three digits could mean either thousands or thousandths.
            if (amountText.contains(',') && amountText.substringAfter(',').length == 3) return null
            var amount = amountText.replace('٫', '.').replace(',', '.').toBigDecimalOrNull() ?: return null
            val firstWord = title.substringBefore(' ')
            val named = currencies.keys.firstOrNull { title == it || title.startsWith("$it ") }
            val iso = firstWord.uppercase(Locale.ROOT).takeIf { it in isoCodes }
            if (named != null || iso != null) {
                if (!(currencies[named] ?: iso).equals(currency, ignoreCase = true)) return null
                title = title.substring((named ?: firstWord).length).trim()
            }
            val fractions = mapOf("ونص " to "0.5", "ونصف " to "0.5", "وربع " to "0.25")
            val fraction = fractions.entries.firstOrNull { title.startsWith(it.key) }
            if (fraction != null) {
                if (amount.scale() != 0) return null
                amount += fraction.value.toBigDecimal()
                title = title.removePrefix(fraction.key)
            }
            if (Regex("""^(?:ألف|الف|آلاف|الاف|مليون|مئة|مية|thousand|million)(?:\s|$)""",
                    RegexOption.IGNORE_CASE).containsMatchIn(title)) return null
            if (amount.signum() <= 0 || amount > 999999999999L.toBigDecimal()) return null
            title = title.removePrefix("على ").removePrefix("ع ").trim()
            if (title.isBlank() || title.length > 250 || title.none { it.isLetter() } ||
                title.any { it.isISOControl() }) return null
            return VoiceExpense(amount.toDouble(), title)
        }
    }
}

internal enum class VoiceSaveResult { SAVED, FORMAT, ACCOUNT, RETRY }

internal object VoiceExpenseStore {
    // Use the same SQLite file as Drift. Never create an empty ledger from a receiver.
    fun record(file: File, token: String, text: String, wallet: String, fallback: String): VoiceSaveResult {
        if (!file.isFile) return VoiceSaveResult.ACCOUNT
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        return SQLiteDatabase.openDatabase(file.path, null, flags).use { db ->
            db.beginTransaction()
            try {
                val result = insert(db, token, text, wallet, fallback)
                db.setTransactionSuccessful()
                result
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun insert(db: SQLiteDatabase, token: String, text: String, wallet: String, fallback: String): VoiceSaveResult {
        val key = "voice-$token"
        if (db.stringValue("SELECT transaction_pk FROM transactions WHERE transaction_pk = ?", key) != null) {
            return VoiceSaveResult.SAVED
        }
        val currency = db.stringValue("SELECT currency FROM wallets WHERE wallet_pk = ?", wallet)
            ?: return VoiceSaveResult.ACCOUNT
        val expense = VoiceExpense.parse(text, currency) ?: return VoiceSaveResult.FORMAT
        val category = db.rawQuery("""
            SELECT DISTINCT c.category_pk FROM categories c
            LEFT JOIN associated_titles a ON a.category_fk = c.category_pk
            WHERE c.income = 0 AND c.category_pk <> '0' AND c.main_category_pk IS NULL
              AND (c.name = ? COLLATE NOCASE OR a.title = ? COLLATE NOCASE)
            LIMIT 2
        """.trimIndent(), arrayOf(expense.title, expense.title)).use {
            if (it.count == 1 && it.moveToFirst()) it.getString(0) else null
        } ?: db.stringValue("""
            SELECT category_pk FROM categories WHERE category_pk = ? AND income = 0
            AND category_pk <> '0' AND main_category_pk IS NULL
        """.trimIndent(), fallback) ?: return VoiceSaveResult.ACCOUNT
        // Drift stores DateTime as whole Unix seconds. Match a normal paid expense and
        // touch the category for Cashew's existing change tracking.
        val now = System.currentTimeMillis() / 1000
        val values = ContentValues().apply {
            put("transaction_pk", key)
            put("name", expense.title)
            put("amount", -expense.amount)
            put("note", "")
            put("category_fk", category)
            put("wallet_fk", wallet)
            put("date_created", now)
            put("date_time_modified", now)
            putNull("original_date_due")
            put("income", 0)
            put("paid", 1)
            put("skip_paid", 0)
        }
        db.insertOrThrow("transactions", null, values)
        db.execSQL("UPDATE categories SET date_time_modified = ? WHERE category_pk = ?", arrayOf(now, category))
        return VoiceSaveResult.SAVED
    }

    private fun SQLiteDatabase.stringValue(sql: String, arg: String): String? =
        rawQuery(sql, arrayOf(arg)).use { if (it.moveToFirst()) it.getString(0) else null }
}
