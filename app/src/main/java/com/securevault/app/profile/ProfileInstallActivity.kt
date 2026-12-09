package com.securevault.app.profile

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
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

        val paths: Array<String>? = intent?.getStringArrayExtra(EXTRA_APK_PATHS)
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: getString(R.string.container_install_unknown)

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
                    .putExtra(InstallResultReceiver.EXTRA_LABEL, labelFromIntent()),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(callback.intentSender)
        }
    }

    private fun labelFromIntent(): String =
        intent?.getStringExtra(EXTRA_LABEL) ?: getString(R.string.container_install_unknown)

    companion object {
        const val ACTION = "com.securevault.app.action.INSTALL_IN_CONTAINER"
        const val EXTRA_APK_PATHS = "com.securevault.app.extra.APK_PATHS"
        const val EXTRA_LABEL = "com.securevault.app.extra.LABEL"
    }
}

/** Получает итог установки из PackageInstaller и показывает его пользователю. */
class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(EXTRA_LABEL)
            ?: context.getString(R.string.container_install_unknown)

        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "install result: status=$status detail=$detail pkg=$label")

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

        val message = when (status) {
            PackageInstaller.STATUS_SUCCESS ->
                context.getString(R.string.container_install_ok, label)
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                context.getString(R.string.container_install_cancelled, label)
            else ->
                context.getString(R.string.container_install_error, detail ?: "unknown")
        }

        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_LABEL = "com.securevault.app.extra.LABEL"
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
