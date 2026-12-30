package com.securevault.app.folder

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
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
import java.io.File
import java.io.FileOutputStream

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

    /**
     * Папка доступна? В «невидимом режиме» приложения остаются заморожеными
     * (без иконок в лаунчере) — разморозка идёт точечно при запуске из сетки.
     */
    fun ensureUnlocked(): Boolean = isRunning()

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

    /**
     * Приложения внутри папки.
     *
     * Источник истины — реестр (что добавил пользователь): он работает и когда
     * приложения заморожены, то есть без единой иконки в лаунчере. Живые данные
     * лаунчера обновляют метки и иконки, когда приложение не заморожено.
     */
    fun listFolderApps(): List<FolderApp> {
        val handle = profileHandle ?: return emptyList()
        val density = context.resources.displayMetrics.densityDpi

        val live = runCatching {
            launcherApps.getActivityList(null, handle)
                .filter { (it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .filter { it.componentName.packageName != context.packageName }
                .associateBy { it.componentName.packageName }
        }.getOrDefault(emptyMap())

        val marked = prefs.all.keys
            .filter { it.startsWith(KEY_PREF) }
            .map { it.removePrefix(KEY_PREF) }
            .filter { it != context.packageName }

        return (marked + live.keys).toSet().mapNotNull { pkg ->
            val info = live[pkg]
            if (info != null) {
                val label = info.label?.toString() ?: registryLabel(pkg) ?: pkg
                if (registryLabel(pkg) != label) saveToRegistry(pkg, label, null)
                FolderApp(
                    label = label,
                    packageName = pkg,
                    icon = runCatching { info.getIcon(density) }.getOrNull() ?: registryIcon(pkg),
                    componentName = info.componentName,
                    user = handle
                )
            } else {
                // Заморожено: показываем из реестра — сетка никогда не пустеет,
                // а лаунчер в это время не видит ни одной иконки.
                FolderApp(
                    label = registryLabel(pkg) ?: pkg,
                    packageName = pkg,
                    icon = registryIcon(pkg),
                    componentName = ComponentName(pkg, ""),
                    user = handle
                )
            }
        }.sortedBy { it.label.lowercase() }
    }

    /**
     * Запуск приложения из папки. Идёт через контейнер: тот размораживает
     * пакет и запускает его локально. Благодаря этому иконки не появляются
     * в лаунчере — и системной папке рабочего профиля не из чего создаваться.
     */
    fun launch(app: FolderApp): Boolean =
        AppCloner.sendContainerLaunch(context, app.packageName, app.label)

    /** Кандидаты на добавление: приложения основного профиля. */
    fun candidates(): List<InstalledApp> = AppCloner.listInstalledApps(context)

    /**
     * Добавление приложения: сохраняет запись реестра (метка + иконка —
     * они понадобятся, пока приложение заморожено) и отдаёт установку
     * внутреннему обработчику.
     */
    fun addApp(app: InstalledApp): Boolean {
        if (!ensureUnlocked()) {
            // Отдельная точка диагностики: до sendToContainer дело вообще не дошло.
            Log.w(TAG, "addApp: container not running (locked/stopped), ${app.packageName} not sent")
            return false
        }
        saveToRegistry(app.packageName, app.label, app.icon)
        return AppCloner.sendToContainer(context, app)
    }

    /**
     * Удаляет приложение из папки: копия в контейнере удаляется, её данные
     * стираются системой. Удаление идёт через тот же межпрофильный канал,
     * что и установка; результат показывает обработчик внутри папки.
     */
    fun removeApp(app: FolderApp): Boolean {
        dropFromRegistry(app.packageName)
        return AppCloner.sendRemovalToContainer(context, app.packageName, app.label)
    }

    // ------------------------------------------------------------- реестр

    private val registryDir = File(context.filesDir, "folder_registry")

    private fun registryLabel(pkg: String): String? = prefs.getString(KEY_LABEL + pkg, null)

    private fun registryIcon(pkg: String): Drawable? =
        runCatching {
            BitmapFactory.decodeFile(File(registryDir, "$pkg.png").absolutePath)
                ?.let { BitmapDrawable(context.resources, it) }
        }.getOrNull()

    /** Запись реестра: метка — в prefs, иконка — файлом (сохраняется однажды). */
    private fun saveToRegistry(pkg: String, label: String?, icon: Drawable?) {
        if (label != null && registryLabel(pkg) != label) {
            prefs.edit().putBoolean(KEY_PREF + pkg, true).putString(KEY_LABEL + pkg, label).apply()
        } else {
            prefs.edit().putBoolean(KEY_PREF + pkg, true).apply()
        }
        val iconFile = File(registryDir, "$pkg.png")
        if (icon != null && !iconFile.exists()) {
            runCatching {
                if (!registryDir.exists()) registryDir.mkdirs()
                val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                icon.setBounds(0, 0, 128, 128)
                icon.draw(canvas)
                FileOutputStream(iconFile).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 90, out) }
                bmp.recycle()
            }
        }
    }

    private fun dropFromRegistry(pkg: String) {
        prefs.edit().remove(KEY_PREF + pkg).remove(KEY_LABEL + pkg).apply()
        runCatching { File(registryDir, "$pkg.png").delete() }
    }
}

private const val KEY_PREF = "pref_"
private const val KEY_LABEL = "label_"
private const val TAG = "SecureVaultClone"
