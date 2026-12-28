package com.securevault.app.autolock

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.securevault.app.crypto.VaultSession
import com.securevault.app.util.AppSettings
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Автоблокировка хранилища.
 *
 * Реализует поведение «Auto lock» уровня приложения-обёртки:
 *   - сразу после сворачивания;
 *   - через N секунд;
 *   - при выключении экрана;
 *   - вручную.
 *
 * Это прикладная блокировка. Аппаратного вытеснения ключей из kernel keyring
 * (как у fscrypt work profile) здесь нет — см. README, раздел «Ограничения».
 */
class AutoLockManager(private val app: Application) : Application.ActivityLifecycleCallbacks {

    private val handler = Handler(Looper.getMainLooper())
    private val settings = AppSettings(app)
    private var startedCount = 0

    /** Счётчик «ждём результат извне» (SAF-пикер, файловый менеджер). */
    private var externalWaitCount = 0

    private val lockTask = Runnable {
        if (startedCount == 0 && externalWaitCount == 0 && VaultSession.isUnlocked) {
            VaultSession.lock()
            LockBus.fire()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Intent.ACTION_SCREEN_OFF == intent.action &&
                settings.autoLockMode == AppSettings.AUTO_LOCK_SCREEN_OFF &&
                VaultSession.isUnlocked
            ) {
                VaultSession.lock()
                LockBus.fire()
            }
        }
    }

    fun install() {
        app.registerActivityLifecycleCallbacks(this)
        ContextCompat.registerReceiver(
            app,
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    /** Немедленная блокировка из UI. */
    fun lockNow() {
        handler.removeCallbacks(lockTask)
        VaultSession.lock()
        LockBus.fire()
    }

    /**
     * Пауза автоблокировки на время внешнего экрана (выбор файла в SAF или
     * файловом менеджере). Без неё сейф запирается, пока пользователь выбирает
     * файл, и импорт по возврату падает — мастер-ключ уже обнулён.
     */
    fun beginExternalWait() {
        externalWaitCount++
        handler.removeCallbacks(lockTask)
    }

    fun endExternalWait() {
        externalWaitCount = (externalWaitCount - 1).coerceAtLeast(0)
        if (startedCount == 0) scheduleLock()
    }

    private fun scheduleLock() {
        handler.removeCallbacks(lockTask)
        val delay = settings.autoLockDelayMs()
        if (delay == Long.MAX_VALUE) return
        handler.postDelayed(lockTask, delay)
    }

    override fun onActivityStarted(activity: Activity) {
        startedCount++
        handler.removeCallbacks(lockTask)
    }

    override fun onActivityStopped(activity: Activity) {
        startedCount = (startedCount - 1).coerceAtLeast(0)
        if (startedCount == 0) scheduleLock()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Шина событий блокировки (LocalBroadcastManager устарел). */
object LockBus {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun fire() {
        listeners.forEach { runCatching { it() } }
    }
}
