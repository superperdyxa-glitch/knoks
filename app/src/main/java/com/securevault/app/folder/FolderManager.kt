package com.securevault.app.folder

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.content.pm.LauncherApps
import android.net.Uri
import android.provider.Settings
import android.util.Log
import com.securevault.app.profile.AppCloner
import com.securevault.app.profile.FreezeActivity
import com.securevault.app.profile.InstalledApp

/**
 * Вся механика папки в одном месте — чтобы экран оставался простым.
 *
 * Ничего из этого пользователь не видит: создание пространства, разрешения,
 * пересылка приложений, скрытие. Он видит только сетку и кнопку «+».
 *
 * Замок реализован скрытием: при закрытой папке приложения внутри
 * перестают существовать для лаунчера и для запуска.
 */
class FolderManager(private val context: Context) {

    private val userManager = context.getSystemService(UserManager::class.java)
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val prefs = context.getSharedPreferences("sv_folder", Context.MODE_PRIVATE)

    /** Отдельное пользовательское пространство папки. */
    private val profileHandle: UserHandle?
        get() = runCatching {
            userManager.userProfiles.firstOrNull { it != Process.myUserHandle() }
        }.getOrNull()

    // ------------------------------------------------------------- состояние

    fun state(): FolderState = when {
        profileHandle == null -> FolderState.NEEDS_CONTAINER
        !context.packageManager.canRequestPackageInstalls() -> FolderState.NEEDS_INSTALL_PERMISSION
        !isRunning() -> FolderState.NEEDS_START
        else -> FolderState.READY
    }

    val isReady: Boolean
        get() = state() == FolderState.READY

    /**
     * Работает ли папка сейчас. Управление паузой доступно не на всех прошивках:
     * если разрешения нет, пользователь должен включить папку в настройках,
     * и приложение обязано прямо об этом сказать, а не молчать.
     */
    fun isRunning(): Boolean {
        val handle = profileHandle ?: return false
        if (!runCatching { userManager.isQuietModeEnabled(handle) }.getOrDefault(true)) return true
        return setLocked(false)
    }

    /** Закрыта ли папка сейчас. */
    val isLocked: Boolean
        get() = frozenLocked || (profileHandle?.let {
            runCatching { userManager.isQuietModeEnabled(it) }.getOrDefault(true)
        } ?: true)

    /** Заперта ли папка заморозкой (fallback, когда quiet mode не работает). */
    private var frozenLocked: Boolean
        get() = prefs.getBoolean("frozen_locked", false)
        set(value) = prefs.edit().putBoolean("frozen_locked", value).apply()

    // --------------------------------------------------------------- замок

    /**
     * Закрыть/открыть папку. Сначала пробуем quiet mode (штатный механизм,
     * вытесняет CE-ключи ядром). Если прошивка его не выполняет (TECNO и др.) —
     * замораживаем/размораживаем приложения контейнера через DPC.
     */
    fun setLocked(locked: Boolean): Boolean {
        val handle = profileHandle ?: return false
        val quietOk = runCatching {
            userManager.requestQuietModeEnabled(locked, handle)
            // Прошивка может принять вызов, но не выполнить его — проверяем факт.
            userManager.isQuietModeEnabled(handle) == locked
        }.getOrDefault(false)
        if (quietOk) {
            frozenLocked = false
            return true
        }

        // Fallback: заморозка. Та же семантика «замка скрытием» — приложения
        // исчезают из лаунчера и не запускаются, данные остаются на месте.
        val op = if (locked) FreezeActivity.ACTION_FREEZE else FreezeActivity.ACTION_UNFREEZE
        val ok = AppCloner.sendContainerOp(context, op)
        if (ok) frozenLocked = locked
        return ok
    }

    /** Пробудить папку. false — не вышло, нужен пользователь. */
    fun ensureUnlocked(): Boolean {
        if (frozenLocked) setLocked(false)
        return isRunning()
    }

    /** Куда отправить пользователя, если папку надо включить руками. */
    fun profileSettingsIntent(): Intent =
        Intent(Settings.ACTION_SYNC_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    // ------------------------------------------------------- создание папки

    fun createContainerIntent(): Intent {
        val admin = ComponentName(context, com.securevault.app.profile.AdminReceiver::class.java)
        return Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).apply {
            putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, admin)
        }
    }

    // -------------------------------------------------------- разрешения

    fun requestInstallPermissionIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )

    // ----------------------------------------------------------- приложения

    /** Приложения внутри папки. */
    fun listFolderApps(): List<FolderApp> {
        val handle = profileHandle ?: return emptyList()
        val density = context.resources.displayMetrics.densityDpi

        return runCatching {
            launcherApps.getActivityList(null, handle)
                .filter { (it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .filter { it.componentName.packageName != context.packageName }
                .map {
                    FolderApp(
                        label = it.label?.toString() ?: it.componentName.packageName,
                        packageName = it.componentName.packageName,
                        icon = runCatching { it.getIcon(density) }.getOrNull(),
                        componentName = it.componentName,
                        user = it.user
                    )
                }
        }.getOrDefault(emptyList()).sortedBy { it.label.lowercase() }
    }

    /** Запуск приложения прямо из папки. */
    fun launch(app: FolderApp): Boolean =
        runCatching {
            launcherApps.startMainActivity(app.componentName, app.user, null, null)
            true
        }.getOrDefault(false)

    /** Кандидаты на добавление: приложения основного профиля. */
    fun candidates(): List<InstalledApp> = AppCloner.listInstalledApps(context)

    /**
     * Добавление приложения. Открывает папку, если она была закрыта, и
     * отдаёт установку внутреннему обработчику.
     */
    fun addApp(app: InstalledApp): Boolean {
        if (!ensureUnlocked()) {
            // Отдельная точка диагностики: до sendToContainer дело вообще не дошло.
            Log.w(TAG, "addApp: container not running (locked/stopped), ${app.packageName} not sent")
            return false
        }
        prefs.edit().putBoolean("pref_" + app.packageName, true).apply()
        return AppCloner.sendToContainer(context, app)
    }

    /**
     * Удаляет приложение из папки: копия в контейнере удаляется, её данные
     * стираются системой. Удаление идёт через тот же межпрофильный канал,
     * что и установка; результат показывает обработчик внутри папки.
     */
    fun removeApp(app: FolderApp): Boolean {
        ensureUnlocked()
        prefs.edit().remove("pref_" + app.packageName).apply()
        return AppCloner.sendRemovalToContainer(context, app.packageName, app.label)
    }
}

private const val TAG = "SecureVaultClone"
