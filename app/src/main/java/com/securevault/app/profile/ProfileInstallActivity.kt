package com.securevault.app.profile

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.util.Log
import com.securevault.app.R
import java.io.File

/**
 * Установка приложения внутрь контейнера (рабочего профиля).
 *
 * Эта Activity запускается ТОЛЬКО внутри контейнера: в основном профиле
 * компонент отключается из [com.securevault.app.SecureVaultApp],
 * поэтому неявный межпрофильный intent разрешается именно в рабочий профиль.
 *
 * APK передаётся списком файловых путей: у уже установленного приложения
 * `ApplicationInfo.publicSourceDir` указывает на world-readable файл в /data/app,
 * поэтому не нужны ни FileProvider, ни межпрофильные гранты на URI.
 */
class ProfileInstallActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val label = intent?.getStringExtra(EXTRA_LABEL) ?: getString(R.string.container_install_unknown)

        if (intent?.action == ACTION_REMOVE) {
            val pkg = intent.getStringExtra(EXTRA_REMOVE_PACKAGE)
            if (pkg.isNullOrEmpty()) {
                Log.w(TAG, "remove: no package in intent")
                finish()
                return
            }
            Toast.makeText(this, getString(R.string.container_remove_started, label), Toast.LENGTH_SHORT).show()
            remove(pkg, label)
            return
        }

        val paths: Array<String>? = intent?.getStringArrayExtra(EXTRA_APK_PATHS)

        if (paths.isNullOrEmpty()) {
            Toast.makeText(this, R.string.container_install_no_data, Toast.LENGTH_LONG).show()
            finish()
            return
        }

        Toast.makeText(this, getString(R.string.container_install_started, label), Toast.LENGTH_SHORT).show()

        Thread {
            val result = runCatching { install(paths) }
            runOnUiThread {
                result.onSuccess {
                    Toast.makeText(this, getString(R.string.container_install_ok, label), Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(
                        this,
                        getString(R.string.container_install_error, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
                finish()
            }
        }.start()
    }

    private fun install(paths: Array<String>) {
        val installer = packageManager.packageInstaller

        // Чистка зависших сессий: если прошлая установка прервалась на
        // подтверждении, её сессия остаётся висеть и может мешать новой.
        runCatching {
            installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
        }.onFailure { Log.w(TAG, "abandon stale sessions failed", it) }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)

        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            paths.forEachIndexed { index, path ->
                val file = File(path)
                if (!file.canRead()) throw SecurityException("Нет доступа к $path")

                val name = if (index == 0) "base.apk" else "split_$index.apk"
                session.openWrite(name, 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
            }

            val callback = PendingIntent.getBroadcast(
                this,
                sessionId,
                Intent(this, InstallResultReceiver::class.java)
                    .putExtra(InstallResultReceiver.EXTRA_LABEL, labelFromIntent())
                    .putExtra(EXTRA_PACKAGE_NAME, packageFromIntent()),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(callback.intentSender)
        }
    }

    private fun labelFromIntent(): String =
        intent?.getStringExtra(EXTRA_LABEL) ?: getString(R.string.container_install_unknown)

    /**
     * Удаляет копию приложения из контейнера.
     *
     * Мы — установщик пакета (сами его ставили), поэтому PackageInstaller
     * разрешает тихое удаление без диалога. Если пакет ставился не нами —
     * откатываемся на системный диалог удаления.
     */
    private fun remove(packageName: String, label: String) {
        val installer = packageManager.packageInstaller
        val callback = PendingIntent.getBroadcast(
            this,
            packageName.hashCode(),
            Intent(this, InstallResultReceiver::class.java)
                .putExtra(InstallResultReceiver.EXTRA_LABEL, label)
                .putExtra(InstallResultReceiver.EXTRA_REMOVE, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        val result = runCatching { installer.uninstall(packageName, callback.intentSender) }
        if (result.isFailure) {
            Log.w(TAG, "silent uninstall failed for $packageName, fallback to system dialog", result.exceptionOrNull())
            runCatching {
                startActivity(
                    Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { Log.w(TAG, "uninstall fallback failed for $packageName", it) }
        }
        finish()
    }

    private fun packageFromIntent(): String? = intent?.getStringExtra(EXTRA_PACKAGE_NAME)

    companion object {
        const val ACTION = "com.securevault.app.action.INSTALL_IN_CONTAINER"
        const val ACTION_REMOVE = "com.securevault.app.action.REMOVE_IN_CONTAINER"
        const val EXTRA_APK_PATHS = "com.securevault.app.extra.APK_PATHS"
        const val EXTRA_LABEL = "com.securevault.app.extra.LABEL"
        const val EXTRA_REMOVE_PACKAGE = "com.securevault.app.extra.REMOVE_PACKAGE"
        const val EXTRA_PACKAGE_NAME = "com.securevault.app.extra.PACKAGE_NAME"
    }
}

/** Получает итог установки из PackageInstaller и показывает его пользователю. */
class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(EXTRA_LABEL)
            ?: context.getString(R.string.container_install_unknown)

        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val isRemove = intent.getBooleanExtra(EXTRA_REMOVE, false)
        Log.i(TAG, "install result: status=$status detail=$detail pkg=$label remove=$isRemove")

        // Система требует подтверждения пользователя (STATUS_PENDING_USER_ACTION).
        // Статус приходит НАМ, и запуск диалога подтверждения — наша задача:
        // достаём EXTRA_INTENT и стартуем его. Без этого установка виснет,
        // потому что системный UI подтверждения никто не показывает.
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm == null) {
                Log.w(TAG, "pending user action: EXTRA_INTENT missing")
                return
            }
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(confirm) }
                .onFailure { Log.w(TAG, "pending user action: cannot start confirm UI", it) }
            return
        }

        if (status == PackageInstaller.STATUS_SUCCESS && !isRemove) {
            // Новое приложение сразу замораживается: иконка не появляется в
            // лаунчере — системной папке рабочего профиля не из чего создаваться.
            val pkg = intent.getStringExtra(ProfileInstallActivity.EXTRA_PACKAGE_NAME)
            if (pkg != null) {
                runCatching {
                    val dpm = context.getSystemService(android.app.admin.DevicePolicyManager::class.java)
                    dpm.setApplicationHidden(ComponentName(context, AdminReceiver::class.java), pkg, true)
                }.onFailure { Log.w(TAG, "freeze after install failed: $pkg", it) }
            }
        }

        val message = when {
            status == PackageInstaller.STATUS_SUCCESS ->
                context.getString(if (isRemove) R.string.container_remove_ok else R.string.container_install_ok, label)
            status == PackageInstaller.STATUS_FAILURE_ABORTED ->
                context.getString(if (isRemove) R.string.container_remove_cancelled else R.string.container_install_cancelled, label)
            else ->
                context.getString(if (isRemove) R.string.container_remove_error else R.string.container_install_error, detail ?: "unknown")
        }

        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_LABEL = "com.securevault.app.extra.LABEL"
        const val EXTRA_REMOVE = "com.securevault.app.extra.REMOVE"
    }
}

/** Приложение, доступное для клонирования в контейнер. */
data class InstalledApp(
    val label: String,
    val packageName: String,
    val icon: Drawable?,
    val apkPaths: Array<String>
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InstalledApp) return false
        return packageName == other.packageName
    }

    override fun hashCode(): Int = packageName.hashCode()
}

/** Адаптер списка приложений для выбора клонирования. */
class InstalledAppAdapter(
    private val inflater: LayoutInflater,
    private val items: List<InstalledApp>
) : BaseAdapter() {

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): InstalledApp = items[position]
    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: inflater.inflate(R.layout.item_profile_app, parent, false)
        val app = items[position]
        view.findViewById<ImageView>(R.id.iconView).setImageDrawable(app.icon)
        view.findViewById<TextView>(R.id.nameView).text = app.label
        view.findViewById<TextView>(R.id.packageView).text = app.packageName
        return view
    }
}

private const val TAG = "SecureVaultClone"
