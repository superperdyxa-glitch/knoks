package com.securevault.app.util

import android.content.Context

/**
 * Настройки приложения. Хранятся открыто: это не секреты,
 * а поведенческие переключители (аналог настроек Secure Folder).
 */
class AppSettings(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var autoLockMode: Int
        get() = prefs.getInt(KEY_AUTOLOCK, AUTO_LOCK_15_SECONDS)
        set(value) = prefs.edit().putInt(KEY_AUTOLOCK, value).apply()

    var useBiometric: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC, true)
        set(value) = prefs.edit().putBoolean(KEY_BIOMETRIC, value).apply()

    var disguiseEnabled: Boolean
        get() = prefs.getBoolean(KEY_DISGUISE, false)
        set(value) = prefs.edit().putBoolean(KEY_DISGUISE, value).apply()

    var failedAttempts: Int
        get() = prefs.getInt(KEY_FAILS, 0)
        set(value) = prefs.edit().putInt(KEY_FAILS, value).apply()

    var lockoutUntil: Long
        get() = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_LOCKOUT_UNTIL, value).apply()

    /**
     * Стирать хранилище после [WIPE_ON_FAILS_THRESHOLD] неудачных попыток
     * разблокировки. Последний рубеж против брутфорса PIN; по умолчанию выкл.
     */
    var wipeOnFailures: Boolean
        get() = prefs.getBoolean(KEY_WIPE_ON_FAILS, false)
        set(value) = prefs.edit().putBoolean(KEY_WIPE_ON_FAILS, value).apply()

    /**
     * Прятать приложения папки, когда сейф заперт («автосон»: фон и
     * уведомления контейнера останавливаются). Открывается обратно
     * автоматически при входе в папку.
     */
    var sleepFolderOnLock: Boolean
        get() = prefs.getBoolean(KEY_SLEEP_FOLDER, true)
        set(value) = prefs.edit().putBoolean(KEY_SLEEP_FOLDER, value).apply()

    /** Через сколько миллисекунд после сворачивания блокировать. */
    fun autoLockDelayMs(): Long = when (autoLockMode) {
        AUTO_LOCK_IMMEDIATELY -> 0L
        AUTO_LOCK_15_SECONDS -> 15_000L
        AUTO_LOCK_1_MINUTE -> 60_000L
        AUTO_LOCK_5_MINUTES -> 300_000L
        AUTO_LOCK_SCREEN_OFF -> Long.MAX_VALUE
        else -> 15_000L
    }

    companion object {
        private const val PREFS = "sv_settings"
        private const val KEY_AUTOLOCK = "autolock"
        private const val KEY_BIOMETRIC = "biometric"
        private const val KEY_DISGUISE = "disguise"
        private const val KEY_FAILS = "fails"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"
        private const val KEY_WIPE_ON_FAILS = "wipe_on_fails"
        private const val KEY_SLEEP_FOLDER = "sleep_folder"

        const val AUTO_LOCK_IMMEDIATELY = 0
        const val AUTO_LOCK_15_SECONDS = 1
        const val AUTO_LOCK_1_MINUTE = 2
        const val AUTO_LOCK_5_MINUTES = 3
        const val AUTO_LOCK_SCREEN_OFF = 4

        const val MAX_FREE_ATTEMPTS = 5
        const val BASE_LOCKOUT_MS = 30_000L

        /** Порог автоуничтожения при включённом wipeOnFailures. */
        const val WIPE_ON_FAILS_THRESHOLD = 10
    }
}
