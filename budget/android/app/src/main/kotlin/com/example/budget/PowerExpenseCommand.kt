package com.budget.tracker_app

internal object PowerExpenseCommand {
    private val command = Regex("""^(?:سجل|صرفت|دفعت)\s+(.+)$""")
    private val amount = Regex(
        """^(\d+(?:[.٫]\d{1,3})?|عشرة|عشر|خمسة|خمس|سبعة|سبع|واحد|ثلاثة|ثلاث|اربعة|اربع|عشرين|عشرون|خمسين|خمسون|مئة|مائة|مية)\s+(دينار ليبي|دنانير ليبية|دينار|دنانير)(?:\s+(ونص|ونصف|وربع))?\s+(.+)$""")
    private val account = Regex("""(?<!\S)من\s+(?:محفظة|حساب)\s+""")
    private val strayFraction = Regex("""(?<!\S)(?:ونص|ونصف|وربع|نص|نصف|ربع|الف|مليون)(?!\S)""")
    private val words = mapOf("عشرة" to 10, "عشر" to 10, "خمسة" to 5, "خمس" to 5, "سبعة" to 7,
        "سبع" to 7, "واحد" to 1, "ثلاثة" to 3, "ثلاث" to 3, "اربعة" to 4, "اربع" to 4,
        "عشرين" to 20, "عشرون" to 20, "خمسين" to 50, "خمسون" to 50,
        "مئة" to 100, "مائة" to 100, "مية" to 100)

    fun normalize(raw: String): String? {
        if (raw.length > 350 || raw.any { it.isISOControl() || it == '|' }) return null
        val text = raw.map { c -> Character.digit(c, 10).let { if (it >= 0) ('0'.code + it).toChar() else c } }
            .joinToString("").replace(Regex("[\u064B-\u065F\u0670\u0640]"), "")
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace(Regex("""\s+"""), " ").trim().trimEnd('.', '،', '؟')
        val body = command.matchEntire(text)?.groupValues?.get(1) ?: return null
        val parts = amount.matchEntire(body)?.groupValues ?: return null
        val number = (words[parts[1]]?.toString() ?: parts[1].replace('٫', '.')).toBigDecimalOrNull() ?: return null
        val fraction = parts[3]
        if (fraction.isNotEmpty() && number.scale() > 0) return null
        val value = number + when (fraction) {
            "ونص", "ونصف" -> "0.5".toBigDecimal()
            "وربع" -> "0.25".toBigDecimal()
            else -> java.math.BigDecimal.ZERO
        }
        if (value.signum() <= 0 || value > "999999999999".toBigDecimal()) return null
        val details = parts[4].removePrefix("مصروف ").trim()
        if (strayFraction.containsMatchIn(details) || account.findAll(details).count() != 1) return null
        return "${value.toPlainString()} دينار " + account.replace(details, "من حساب ")
    }
}
