package com.securevault.app.profile

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Profile Owner (Device Policy Controller) рабочего профиля.
 *
 * Компонент установлен в оба профиля одним APK. Событие
 * PROFILE_PROVISIONING_COMPLETE доставляется в копию, работающую
 * внутри только что созданного контейнера.
 */
class AdminReceiver : DeviceAdminReceiver() {

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        Log.i(TAG, "Профиль создан, включаем контейнер")
        WorkProfileManager.onProvisioningComplete(context)
        AppCloner.registerCrossProfileFilters(context)
    }

    override fun onEnabled(context: Context, intent: Intent) {
        Log.i(TAG, "Device admin включён")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.i(TAG, "Device admin отключён")
    }

    private companion object {
        const val TAG = "SecureVaultAdmin"
    }
}
