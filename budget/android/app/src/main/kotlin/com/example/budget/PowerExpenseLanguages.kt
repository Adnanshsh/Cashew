package com.budget.tracker_app

import java.util.Locale

internal object PowerExpenseLanguages {
    fun isArabic(tag: String): Boolean =
        Locale.forLanguageTag(tag.replace('_', '-')).language == "ar"

    fun candidates(installed: List<String>): List<String> {
        val canonical = installed.filter(::isArabic).map {
            Locale.forLanguageTag(it.replace('_', '-')).toLanguageTag()
        }.sortedBy { if (it == "ar-LY") 0 else if (it == "ar") 2 else 1 }
        return (canonical + listOf("ar-LY", "ar-SA", "ar-EG", "ar")).distinct().take(12)
    }
}
