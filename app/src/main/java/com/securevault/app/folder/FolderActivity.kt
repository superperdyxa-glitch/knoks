package com.securevault.app.folder

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.securevault.app.R
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivityFolderBinding
import com.securevault.app.lock.LockActivity

/**
 * Экран защищённой папки.
 *
 * Пользователь видит ровно три вещи: сетку приложений, кнопку «+»
 * и кнопку «Запереть». Всё остальное — создание пространства, разрешения,
 * пересылка приложений — приложение делает само, и ни одно из этих слов
 * не появляется в интерфейсе.
 */
class FolderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFolderBinding
    private lateinit var manager: FolderManager
    private lateinit var adapter: FolderAppAdapter

    private val provisioning =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // Папка готова — просто показываем сетку.
            render()
        }

    private val installPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Папка открывается только через замок (ярлык с рабочего стола
        // ведёт сюда же, поэтому гейт нужен и здесь).
        if (!VaultSession.isUnlocked) {
            startActivity(Intent(this, LockActivity::class.java))
            finish()
            return
        }

        binding = ActivityFolderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Защита от скриншотов и съёмки экрана (FLAG_SECURE).
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        manager = FolderManager(this)
        adapter = FolderAppAdapter(
            onClick = { app ->
                if (!manager.launch(app)) {
                    Toast.makeText(this, R.string.folder_launch_error, Toast.LENGTH_SHORT).show()
                }
            },
            onLongClick = { app -> confirmRemove(app) }
        )

        binding.grid.layoutManager = GridLayoutManager(this, 4)
        binding.grid.adapter = adapter

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.addButton.setOnClickListener { pickAppToAdd() }
        binding.lockButton.setOnClickListener { lockFolder() }
        com.securevault.app.util.Animations.pressFeedback(binding.lockButton, binding.addButton)
        binding.setupButton.setOnClickListener { runSetupAction() }
    }

    override fun onResume() {
        super.onResume()
        // Пробуем разбудить папку, но если прошивка не даёт — render() честно
        // покажет, что нужно сделать руками.
        manager.ensureUnlocked()
        render()
    }

    // --------------------------------------------------------------- вывод

    private fun render() {
        when (manager.state()) {
            FolderState.NEEDS_CONTAINER -> showSetup(
                R.string.folder_need_container,
                R.string.folder_create
            )

            FolderState.NEEDS_INSTALL_PERMISSION -> showSetup(
                R.string.folder_need_permission,
                R.string.folder_grant
            )

            FolderState.NEEDS_START -> showSetup(
                R.string.folder_need_start,
                R.string.folder_open_settings
            )

            FolderState.READY -> showGrid()
        }
    }

    private fun showSetup(message: Int, action: Int) {
        binding.setupView.visibility = View.VISIBLE
        binding.grid.visibility = View.GONE
        binding.emptyView.visibility = View.GONE
        binding.addButton.visibility = View.GONE
        binding.lockButton.visibility = View.GONE
        binding.setupMessage.setText(message)
        binding.setupButton.setText(action)
    }

    private fun showGrid() {
        binding.setupView.visibility = View.GONE
        binding.grid.visibility = View.VISIBLE
        binding.addButton.visibility = View.VISIBLE
        binding.lockButton.visibility = View.VISIBLE

        val apps = manager.listFolderApps()
        adapter.submitList(apps)
        com.securevault.app.util.Animations.staggerEntrance(binding.grid)

        val locked = manager.isLocked
        binding.lockButton.setText(if (locked) R.string.folder_unlock else R.string.folder_lock)
        if (apps.isEmpty()) {
            binding.emptyView.visibility = View.VISIBLE
            binding.emptyView.setText(if (locked) R.string.folder_locked_empty else R.string.folder_empty)
        } else {
            binding.emptyView.visibility = View.GONE
        }
    }

    // ------------------------------------------------------------- действия

    private fun runSetupAction() {
        when (manager.state()) {
            FolderState.NEEDS_CONTAINER ->
                runCatching { provisioning.launch(manager.createContainerIntent()) }
                    .onFailure {
                        Toast.makeText(this, R.string.folder_create_error, Toast.LENGTH_LONG).show()
                    }

            FolderState.NEEDS_INSTALL_PERMISSION ->
                runCatching { installPermission.launch(manager.requestInstallPermissionIntent()) }
                    .onFailure {
                        Toast.makeText(this, R.string.folder_permission_error, Toast.LENGTH_LONG).show()
                    }

            FolderState.NEEDS_START ->
                runCatching { startActivity(manager.profileSettingsIntent()) }
                    .onFailure {
                        Toast.makeText(this, R.string.folder_settings_error, Toast.LENGTH_LONG).show()
                    }

            FolderState.READY -> render()
        }
    }

    private fun pickAppToAdd() {
        if (!manager.ensureUnlocked()) {
            render()
            return
        }

        val candidates = manager.candidates()
        if (candidates.isEmpty()) {
            Toast.makeText(this, R.string.folder_nothing_to_add, Toast.LENGTH_SHORT).show()
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.folder_add)
            .setAdapter(
                com.securevault.app.profile.InstalledAppAdapter(layoutInflater, candidates)
            ) { _, which ->
                val app = candidates[which]
                Toast.makeText(this, getString(R.string.folder_adding, app.label), Toast.LENGTH_SHORT).show()
                if (!manager.addApp(app)) {
                    // Фильтры пересылки самовосстанавливаются при обновлении APK
                    // (PackageReplacedReceiver внутри папки). Раньше здесь был
                    // primeContainer() — он поднимал UI прямо в рабочем профиле.
                    Toast.makeText(this, R.string.folder_retry, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmRemove(app: FolderApp) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.folder_remove_title)
            .setMessage(getString(R.string.folder_remove_message, app.label))
            .setPositiveButton(R.string.folder_remove) { _, _ ->
                manager.removeApp(app)
                render()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun lockFolder() {
        // Кнопка — переключатель: заперта → разблокировать, иначе → запереть.
        if (manager.isLocked) {
            if (manager.setLocked(false)) {
                Toast.makeText(this, R.string.folder_unlocked_toast, Toast.LENGTH_SHORT).show()
                render()
            } else {
                Toast.makeText(this, R.string.folder_lock_error, Toast.LENGTH_LONG).show()
            }
            return
        }
        if (manager.setLocked(true)) {
            Toast.makeText(this, R.string.folder_locked_toast, Toast.LENGTH_SHORT).show()
            finish()
        } else {
            Toast.makeText(this, R.string.folder_lock_error, Toast.LENGTH_LONG).show()
        }
    }
}
