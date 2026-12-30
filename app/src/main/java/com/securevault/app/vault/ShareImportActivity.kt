package com.securevault.app.vault

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.securevault.app.R
import com.securevault.app.crypto.VaultSession
import com.securevault.app.lock.LockActivity

/**
 * Приём «Поделиться → В сейф».
 *
 * Файлы из других приложений копируются в хранилище (COPY — источник
 * не трогается), текст становится зашифрованной заметкой. Если сейф
 * заперт — сначала замок, импорт продолжится автоматически по возврату.
 */
class ShareImportActivity : Activity() {

    private var imported = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!VaultSession.isUnlocked) {
            Toast.makeText(this, R.string.share_unlock_first, Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, LockActivity::class.java))
            return // onResume продолжит после разблокировки
        }
        importNow()
    }

    override fun onResume() {
        super.onResume()
        if (imported) {
            finish()
            return
        }
        if (VaultSession.isUnlocked) importNow()
    }

    private fun importNow() {
        imported = true
        val repo = VaultRepository(this)
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        val uris = collectUris(intent)

        Thread {
            var ok = 0
            if (!text.isNullOrBlank()) {
                runCatching { repo.importText(text, getString(R.string.share_note_name)) }
                    .onSuccess { ok++ }
                    .onFailure { runOnUiThread { Toast.makeText(this, it.message ?: "error", Toast.LENGTH_LONG).show() } }
            }
            uris.forEach { uri ->
                runCatching { repo.importFrom(uri, VaultRepository.ImportMode.COPY) }
                    .onSuccess { ok++ }
            }
            runOnUiThread {
                Toast.makeText(this, getString(R.string.share_import_ok, ok), Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    private fun collectUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val result = ArrayList<Uri>()
        runCatching {
            @Suppress("DEPRECATION")
            val single: Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)
            if (single != null) result.add(single)
        }
        runCatching {
            @Suppress("DEPRECATION")
            val many: ArrayList<Uri>? = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            many?.let { result.addAll(it) }
        }
        runCatching {
            val clip = intent.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { result.add(it) }
                }
            }
        }
        return result.distinct()
    }
}
