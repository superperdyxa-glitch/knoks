package com.securevault.app.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Маскировка иконки приложения.
 *
 * В манифесте объявлены два launcher-алиаса, ведущих на одну и ту же Activity:
 * настоящий (`ic_launcher`, «Secure Vault») и камуфляжный (`ic_disguise`, «Калькулятор»).
 * Переключение реализуется через setComponentEnabledSetting.
 *
 * Порядок важен: сначала включаем новый компонент и только потом выключаем старый,
 * иначе лаунчер на части прошивок теряет ярлык.
 */
object IconMasking {

    private const val REAL_ALIAS = "com.securevault.app.LauncherReal"
    private const val DISGUISE_ALIAS = "com.securevault.app.LauncherDisguise"

    fun apply(context: Context, disguised: Boolean) {
        val pm = context.packageManager
        val real = ComponentName(context.packageName, REAL_ALIAS)
        val fake = ComponentName(context.packageName, DISGUISE_ALIAS)

        val enable = if (disguised) fake else real
        val disable = if (disguised) real else fake

        setState(pm, enable, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        setState(pm, disable, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }

    private fun setState(pm: PackageManager, component: ComponentName, state: Int) {
        pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
    }
}
