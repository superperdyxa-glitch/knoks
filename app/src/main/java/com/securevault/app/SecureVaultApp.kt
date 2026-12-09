package com.securevault.app

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import com.securevault.app.autolock.AutoLockManager
import com.securevault.app.profile.AppCloner
import com.securevault.app.profile.ProfileInstallActivity

class SecureVaultApp : Application() {

    lateinit var autoLockManager: AutoLockManager
        private set

    override fun onCreate() {
        super.onCreate()
        autoLockManager = AutoLockManager(this)
        autoLockManager.install()

        // В основном профиле отключаем приёмник установки: межпрофильный
        // неявный intent должен разрешаться ТОЛЬКО в рабочий профиль,
        // иначе система предложит выбрать между копиями в обоих профилях.
        if (!AppCloner.isInsideContainer(this)) {
            runCatching {
                packageManager.setComponentEnabledSetting(
                    ComponentName(this, ProfileInstallActivity::class.java),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}
