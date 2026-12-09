package com.securevault.app.util

import java.util.Locale

/** Форматирование размеров и служебных подписей. */
object Formats {

    fun size(bytes: Long): String {
        val locale = Locale.getDefault()
        return when {
            bytes < 1024L -> String.format(locale, "%d Б", bytes)
            bytes < 1024L * 1024 -> String.format(locale, "%.1f КБ", bytes / 1024.0)
            bytes < 1024L * 1024 * 1024 -> String.format(locale, "%.1f МБ", bytes / (1024.0 * 1024))
            else -> String.format(locale, "%.2f ГБ", bytes / (1024.0 * 1024 * 1024))
        }
    }
}
