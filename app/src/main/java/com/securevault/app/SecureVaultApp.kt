package com.securevault.app

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import com.securevault.app.autolock.AutoLockManager
import com.securevault.app.autolock.LockBus
import com.securevault.app.profile.AppCloner
import com.securevault.app.profile.ProfileInstallActivity
import com.securevault.app.util.AppSettings

class SecureVaultApp : Application() {

    lateinit var autoLockManager: AutoLockManager
        private set

    override fun onCreate() {
        super.onCreate()
        autoLockManager = AutoLockManager(this)
        autoLockManager.install()

        // «Автосон» папки: когда сейф запирается, приложения контейнера
        // прячутся — их фон и уведомления останавливаются. Открываются
        // обратно автоматически при входе в папку (FolderManager.ensureUnlocked).
        LockBus.addListener {
            if (AppSettings(this).sleepFolderOnLock) {
                runCatching { com.securevault.app.folder.FolderManager(this).setLocked(true) }
            }
        }

        // В основном профиле отключаем обработчики контейнера: иначе неявные
        // intent'ы (установка, удаление, заморозка, запуск) разрешаются ЛОКАЛЬНО
        // — в свой профиль — и не долетают до контейнера. С отключёнными
        // компонентами разрешение идёт через cross-profile фильтр в рабочий профиль.
        if (!AppCloner.isInsideContainer(this)) {
            runCatching {
                listOf(
                    ProfileInstallActivity::class.java,
                    com.securevault.app.profile.FreezeActivity::class.java
                ).forEach { cls ->
                    packageManager.setComponentEnabledSetting(
                        ComponentName(this, cls),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
        } else {
            // Внутри контейнера наше приложение не должно иметь launcher-иконок:
            // лаунчер видит их как рабочие приложения и создаёт на рабочем
            // столе системную папку рабочего профиля — пользователю это не нужно.
            // Вход в папку идёт через иконку основного профиля.
            runCatching {
                listOf(
                    "com.securevault.app.LauncherReal",
                    "com.securevault.app.LauncherDisguise",
                    "com.securevault.app.LauncherFolder"
                ).forEach { alias ->
                    packageManager.setComponentEnabledSetting(
                        ComponentName(this, alias),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
        }
    }
}
