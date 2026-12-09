package com.securevault.app.profile

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.content.pm.LauncherApps

/**
 * Управление контейнером приложений на базе рабочего профиля Android.
 *
 * Важно: контейнер реализован штатным механизмом Android Enterprise
 * (managed profile + Profile Owner), а не собственным TEE-контейнером.
 * Изоляцию обеспечивают ядро и SELinux: отдельные UID-диапазоны,
 * отдельные каталоги /data/user/<id>, /data/user_ce/<id>, /data/user_de/<id>,
 * отдельные ключи fscrypt CE/DE у каждого пользователя.
 */
class WorkProfileManager(private val context: Context) {

    private val userManager = context.getSystemService(UserManager::class.java)

    val adminComponent: ComponentName = ComponentName(context, AdminReceiver::class.java)

    /**
     * Идентификатор managed-профиля.
     * Устройство допускает один managed profile на основного пользователя,
     * поэтому выбираем первый профиль, не совпадающий с текущим процессом.
     */
    fun managedProfileHandle(): UserHandle? =
        runCatching {
            userManager.userProfiles.firstOrNull { it != Process.myUserHandle() }
        }.getOrNull()

    val isProvisioned: Boolean
        get() = managedProfileHandle() != null

    fun isProfileLocked(): Boolean {
        val handle = managedProfileHandle() ?: return true
        return runCatching { userManager.isQuietModeEnabled(handle) }.getOrDefault(true)
    }

    /**
     * Блокировка/разблокировка контейнера (quiet mode).
     * При блокировке профиль останавливается, а ключи шифрования CE-хранилища
     * вытесняются из kernel keyring — это штатное поведение Android.
     *
     * @return true, если операцию удалось выполнить.
     */
    fun setProfileLocked(locked: Boolean): Boolean {
        val handle = managedProfileHandle() ?: return false
        return runCatching {
            userManager.requestQuietModeEnabled(locked, handle)
            true
        }.getOrDefault(false)
    }

    fun buildProvisioningIntent(): Intent =
        Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).apply {
            putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
                adminComponent
            )
        }

    /** Список запускаемых приложений контейнера. */
    fun listProfileApps(): List<ProfileApp> {
        val handle = managedProfileHandle() ?: return emptyList()
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val density = context.resources.displayMetrics.densityDpi
        return runCatching {
            launcherApps.getActivityList(null, handle).map {
                ProfileApp(
                    label = it.label?.toString() ?: it.componentName.packageName,
                    packageName = it.componentName.packageName,
                    icon = runCatching { it.getIcon(density) }.getOrNull(),
                    componentName = it.componentName,
                    user = it.user
                )
            }
        }.getOrDefault(emptyList()).sortedBy { it.label.lowercase() }
    }

    fun startProfileApp(app: ProfileApp): Boolean {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        return runCatching {
            launcherApps.startMainActivity(app.componentName, app.user, null, null)
            true
        }.getOrDefault(false)
    }

    companion object {
        /**
         * Вызывается из [AdminReceiver] внутри нового профиля:
         * включает профильтрованный обмен файлами «родитель → контейнер».
         */
        fun onProvisioningComplete(context: Context) {
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            val admin = ComponentName(context, AdminReceiver::class.java)

            runCatching {
                val sendFilter = IntentFilter(Intent.ACTION_SEND).apply { addDataType("*/*") }
                dpm.addCrossProfileIntentFilter(
                    admin,
                    sendFilter,
                    DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
                )
            }

            runCatching { dpm.setProfileEnabled(admin) }
        }
    }
}

/** Описание приложения внутри контейнера. */
data class ProfileApp(
    val label: String,
    val packageName: String,
    val icon: android.graphics.drawable.Drawable?,
    val componentName: ComponentName,
    val user: UserHandle
)
