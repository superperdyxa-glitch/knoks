package com.securevault.app.vault

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.securevault.app.R
import com.securevault.app.autolock.LockBus
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivityVaultBinding
import com.securevault.app.lock.LockActivity
import java.util.concurrent.Executors

class VaultActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVaultBinding
    private lateinit var repository: VaultRepository
    private lateinit var adapter: VaultAdapter
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingImport: Uri? = null

    private val openDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            autoLock.endExternalWait()
            if (uri != null) promptImportMode(uri)
        }

    private val exportDocument =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            autoLock.endExternalWait()
            val uri = result.data?.data
            if (result.resultCode == RESULT_OK && uri != null) exportPending(uri)
        }

    private var pendingExport: VaultItem? = null

    /** Автоблокировка — через Application; на время внешних пикеров ставится пауза. */
    private val autoLock
        get() = (application as com.securevault.app.SecureVaultApp).autoLockManager

    private val lockedListener = { runOnUiThread { redirectToLock() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVaultBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Защита от скриншотов и съёмки экрана (FLAG_SECURE).
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        repository = VaultRepository(this)
        adapter = VaultAdapter(
            onOpen = { open(it) },
            onExport = { export(it) },
            onDelete = { confirmDelete(it) },
            onSend = { sendToContainer(it) }
        )

        binding.recyclerView.adapter = adapter
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.addButton.setOnClickListener {
            // Пауза автоблокировки: выбор файла может занять сколько угодно,
            // сейф не должен запираться и ронять импорт по возврату.
            autoLock.beginExternalWait()
            openDocument.launch(arrayOf("*/*"))
        }
        binding.noteButton.setOnClickListener { promptNote() }

        LockBus.addListener(lockedListener)
        com.securevault.app.util.Animations.pressFeedback(binding.addButton, binding.noteButton)
    }

    override fun onDestroy() {
        super.onDestroy()
        LockBus.removeListener(lockedListener)
    }

    override fun onResume() {
        super.onResume()
        if (!VaultSession.isUnlocked) {
            redirectToLock()
            return
        }
        // Возвращение из просмотрщика: временные расшифровки в cache/shared
        // больше не нужны — открытый текст живёт только на время просмотра.
        repository.clearCache()
        refresh()
    }

    private fun redirectToLock() {
        startActivity(Intent(this, LockActivity::class.java))
        finish()
    }

    private fun refresh() {
        if (!VaultSession.isUnlocked) return
        executor.execute {
            val items = runCatching { repository.list() }.getOrElse { emptyList() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                adapter.submitList(items)
                com.securevault.app.util.Animations.staggerEntrance(binding.recyclerView)
                binding.emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    // ------------------------------------------------------------- import

    /**
     * Перенос файла в рабочий профиль: временная расшифровка → межпрофильный
     * канал → «Загрузки» контейнера. Там файл видно файловым менеджерам
     * и другим приложениям защищённой папки.
     */
    private fun sendToContainer(item: VaultItem) {
        if (!VaultSession.isUnlocked) {
            redirectToLock()
            return
        }
        Thread {
            val result = runCatching { repository.openToCache(item) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { uri ->
                    val ok = com.securevault.app.profile.AppCloner.sendUriToContainer(this, uri, item.displayName)
                    val msg = if (ok) {
                        getString(R.string.container_send_ok)
                    } else {
                        getString(R.string.container_send_error, "intent")
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(
                        this,
                        getString(R.string.container_send_error, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    /** Зашифрованная заметка: быстрый способ хранить текст (пароли, номера). */
    private fun promptNote() {
        if (!VaultSession.isUnlocked) {
            redirectToLock()
            return
        }
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.note_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            minLines = 4
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_note)
            .setView(input)
            .setPositiveButton(R.string.action_apply) { _, _ ->
                val text = input.text?.toString().orEmpty()
                if (text.isBlank()) return@setPositiveButton
                val name = text.lineSequence().first().trim().take(40)
                Thread {
                    val result = runCatching { repository.importText(text, name) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess {
                            Toast.makeText(this, R.string.note_saved, Toast.LENGTH_SHORT).show()
                            refresh()
                        }.onFailure {
                            Toast.makeText(
                                this,
                                getString(R.string.vault_import_error, it.message ?: "unknown"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun promptImportMode(uri: Uri) {
        pendingImport = uri
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_import_mode_title)
            .setMessage(R.string.vault_import_mode_message)
            .setPositiveButton(R.string.vault_import_move) { _, _ -> doImport(VaultRepository.ImportMode.MOVE) }
            .setNegativeButton(R.string.vault_import_copy) { _, _ -> doImport(VaultRepository.ImportMode.COPY) }
            .setNeutralButton(R.string.action_cancel, null)
            .show()
    }

    private fun doImport(mode: VaultRepository.ImportMode) {
        val uri = pendingImport ?: return
        pendingImport = null
        // Страховка: если сейф всё же заперлся (например, экран выключился),
        // говорим об этом честно, а не «ошибка импорта».
        if (!VaultSession.isUnlocked) {
            Toast.makeText(this, R.string.vault_import_locked, Toast.LENGTH_LONG).show()
            return
        }
        executor.execute {
            val result = runCatching { repository.importFrom(uri, mode) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess {
                    val msg = if (mode == VaultRepository.ImportMode.MOVE && !it.sourceDeleted) {
                        getString(R.string.vault_import_moved_warn, it.item.displayName)
                    } else {
                        getString(R.string.vault_import_success, it.item.displayName)
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    refresh()
                }.onFailure {
                    Toast.makeText(
                        this,
                        getString(R.string.vault_import_error, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // ------------------------------------------------------------- export

    private fun export(item: VaultItem) {
        pendingExport = item
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = item.mimeType.ifEmpty { "application/octet-stream" }
            putExtra(Intent.EXTRA_TITLE, item.displayName)
        }
        autoLock.beginExternalWait()
        exportDocument.launch(intent)
    }

    private fun exportPending(uri: Uri) {
        val item = pendingExport ?: return
        pendingExport = null
        executor.execute {
            val result = runCatching { repository.exportTo(item, uri) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess {
                    Toast.makeText(this, R.string.vault_export_success, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(
                        this,
                        getString(R.string.vault_export_error, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // --------------------------------------------------------------- open

    private fun open(item: VaultItem) {
        executor.execute {
            val result = runCatching { repository.openToCache(item) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { uri ->
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, item.mimeType.ifEmpty { "*/*" })
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { startActivity(intent) }.onFailure {
                        Toast.makeText(this, it.message ?: "error", Toast.LENGTH_LONG).show()
                    }
                }.onFailure {
                    Toast.makeText(
                        this,
                        getString(R.string.vault_export_error, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // ------------------------------------------------------------- delete

    private fun confirmDelete(item: VaultItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_delete_title)
            .setMessage(getString(R.string.vault_delete_message, item.displayName))
            .setPositiveButton(R.string.vault_action_delete) { _, _ ->
                executor.execute {
                    runCatching { repository.delete(item) }
                    runOnUiThread { refresh() }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
