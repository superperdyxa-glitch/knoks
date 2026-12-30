package com.securevault.app.profile

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.securevault.app.R

/**
 * Заморозка/разморозка приложений контейнера — операция DPC ВНУТРИ профиля.
 *
 * Зачем: «Запереть» папку через quiet mode работает не на всех прошивках
 * (TECNO requestQuietModeEnabled принимает вызов, но не выполняет). Заморозка
 * через [DevicePolicyManager.setApplicationHidden] даёт ту же семантику:
 * приложения скрыты от лаунчера и не запускаются, данные остаются на месте.
 *
 * Вызывается только из основного профиля межпрофильным intent'ом —
 * тот же проверенный канал, что и установка/удаление приложений.
 */
class FreezeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!AppCloner.isInsideContainer(this)) {
            Log.w(TAG, "FreezeActivity started outside container — ignored")
            finish()
            return
        }

        if (intent?.action == ACTION_LAUNCH_APP) {
            handleLaunch(intent.getStringExtra(EXTRA_LAUNCH_PACKAGE))
            return
        }
        if (intent?.action == ACTION_SAVE_URI) {
            val uri = intent.data
            if (uri == null) {
                Log.w(TAG, "save: no uri in intent")
                finish()
                return
            }
            handleSave(uri, intent.getStringExtra(EXTRA_SAVE_NAME))
            return
        }

        val freeze = intent?.action == ACTION_FREEZE
        val explicit = intent?.getStringArrayExtra(EXTRA_PACKAGES)
        val packages = explicit?.toList() ?: enumeratePackages(freeze)

        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(this, AdminReceiver::class.java)

        var ok = 0
        var fail = 0
        packages.forEach { pkg ->
            val result = runCatching { dpm.setApplicationHidden(admin, pkg, freeze) }
            if (result.isSuccess) {
                ok++
            } else {
                fail++
                Log.w(TAG, "setApplicationHidden($pkg, hidden=$freeze) failed", result.exceptionOrNull())
            }
        }
        Log.i(TAG, "container freeze=$freeze ok=$ok fail=$fail total=${packages.size}")
        finish()
    }

    /**
     * Запуск приложения из папки: снять заморозку и открыть лаунчер-активность
     * пакета локально, внутри контейнера. Иконка существует только пока
     * приложение запущено — системная папка рабочего профиля не появляется.
     */
    private fun handleLaunch(pkg: String?) {
        if (pkg.isNullOrBlank()) {
            Log.w(TAG, "launch: no package in intent")
            finish()
            return
        }
        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(this, AdminReceiver::class.java)
        runCatching { dpm.setApplicationHidden(admin, pkg, false) }
            .onFailure { Log.w(TAG, "launch: unfreeze failed for $pkg", it) }

        // PMS нужно мгновение, чтобы «показать» пакет после разморозки.
        window.decorView.postDelayed({ tryLaunch(pkg, 1) }, 350)
    }

    /** Запуск с повторами: PMS может «показывать» пакет после разморозки с задержкой. */
    private fun tryLaunch(pkg: String, attempt: Int) {
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launch) }
                .onFailure { Log.w(TAG, "launch: start failed for $pkg", it) }
            finish()
        } else if (attempt < 3) {
            window.decorView.postDelayed({ tryLaunch(pkg, attempt + 1) }, 400)
        } else {
            Log.w(TAG, "launch: no launch intent for $pkg after $attempt attempts")
            finish()
        }
    }

    /**
     * Сохраняет переданный (расшифрованный) файл в «Загрузки» контейнера —
     * там его видно файловым менеджерам и другим приложениям папки.
     * URI приходит с грантом чтения через межпрофильный intent.
     */
    private fun handleSave(uri: Uri, name: String?) {
        Thread {
            val result = runCatching {
                val display = name?.takeIf { it.isNotBlank() } ?: "vault_${System.currentTimeMillis()}"
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, display)
                    put(
                        android.provider.MediaStore.Downloads.MIME_TYPE,
                        contentResolver.getType(uri) ?: "application/octet-stream"
                    )
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val target = contentResolver
                    .insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw java.io.IOException("Не удалось создать файл в контейнере")
                contentResolver.openInputStream(uri).use { src ->
                    contentResolver.openOutputStream(target).use { dst ->
                        if (src == null || dst == null) throw java.io.IOException("Поток недоступен")
                        src.copyTo(dst)
                    }
                }
                values.clear()
                values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(target, values, null, null)
                display
            }
            runOnUiThread {
                result.onSuccess {
                    Toast.makeText(this, getString(R.string.container_send_ok), Toast.LENGTH_LONG).show()
                }.onFailure {
                    Log.w(TAG, "save to container failed", it)
                    Toast.makeText(
                        this,
                        getString(R.string.container_send_error, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
                finish()
            }
        }.start()
    }

    /**
     * Список приложений контейнера. При разморозке нужны и скрытые
     * (setApplicationHidden прячет их из обычных запросов).
     */
    private fun enumeratePackages(freeze: Boolean): List<String> {
        val flags = if (freeze) 0 else PackageManager.MATCH_UNINSTALLED_PACKAGES
        @Suppress("DEPRECATION")
        return packageManager.getInstalledPackages(flags)
            .filter { it.packageName != packageName }
            .filter { info ->
                val app = info.applicationInfo ?: return@filter false
                (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
            }
            .map { it.packageName }
    }

    companion object {
        const val ACTION_FREEZE = "com.securevault.app.action.FREEZE_CONTAINER"
        const val ACTION_UNFREEZE = "com.securevault.app.action.UNFREEZE_CONTAINER"
        const val ACTION_LAUNCH_APP = "com.securevault.app.action.LAUNCH_APP"
        const val ACTION_SAVE_URI = "com.securevault.app.action.SAVE_URI_TO_CONTAINER"
        const val EXTRA_PACKAGES = "com.securevault.app.extra.PACKAGES"
        const val EXTRA_LAUNCH_PACKAGE = "com.securevault.app.extra.LAUNCH_PACKAGE"
        const val EXTRA_SAVE_NAME = "com.securevault.app.extra.SAVE_NAME"
    }
}

private const val TAG = "SecureVaultClone"
