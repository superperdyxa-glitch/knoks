package com.securevault.app.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.securevault.app.R
import com.securevault.app.crypto.MasterKeyStore
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivitySettingsBinding
import com.securevault.app.lock.SetupActivity
import com.securevault.app.util.AppSettings
import com.securevault.app.util.Support
import com.securevault.app.vault.VaultRepository

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: AppSettings
    private lateinit var keyStore: MasterKeyStore

    /** PIN архива, введённый перед выбором файла. */
    private var pendingBackupPin: String? = null

    private val backupExportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            (application as com.securevault.app.SecureVaultApp).autoLockManager.endExternalWait()
            val pin = pendingBackupPin ?: return@registerForActivityResult
            pendingBackupPin = null
            if (uri == null) return@registerForActivityResult
            Thread {
                val result = runCatching {
                    contentResolver.openOutputStream(uri, "wt").use { out ->
                        if (out == null) throw java.io.IOException("Не удалось открыть назначение")
                        VaultRepository(this).exportBackup(out, pin)
                    }
                }
                runOnUiThread {
                    result.onSuccess {
                        Toast.makeText(this, R.string.backup_export_ok, Toast.LENGTH_LONG).show()
                    }.onFailure {
                        Toast.makeText(this, getString(R.string.backup_error, it.message ?: "unknown"), Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

    private val backupImportLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            (application as com.securevault.app.SecureVaultApp).autoLockManager.endExternalWait()
            val pin = pendingBackupPin ?: return@registerForActivityResult
            pendingBackupPin = null
            if (uri == null) return@registerForActivityResult
            if (!VaultSession.isUnlocked) {
                Toast.makeText(this, R.string.error_locked, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            Thread {
                val result = runCatching {
                    contentResolver.openInputStream(uri).use { input ->
                        if (input == null) throw java.io.IOException("Не удалось открыть архив")
                        VaultRepository(this).importBackup(input, pin)
                    }
                }
                runOnUiThread {
                    result.onSuccess {
                        Toast.makeText(this, getString(R.string.backup_import_ok, it), Toast.LENGTH_LONG).show()
                    }.onFailure {
                        Toast.makeText(this, getString(R.string.backup_error, it.message ?: "unknown"), Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = AppSettings(this)
        keyStore = MasterKeyStore(this)

        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.autolockCard.setOnClickListener { pickAutoLock() }
        binding.disguiseSwitch.isChecked = settings.disguiseEnabled
        binding.disguiseSwitch.setOnCheckedChangeListener { _, checked ->
            settings.disguiseEnabled = checked
            IconMasking.apply(this, checked)
            Toast.makeText(
                this,
                if (checked) R.string.settings_disguise_done else R.string.settings_disguise_reverted,
                Toast.LENGTH_SHORT
            ).show()
        }

        val bioAvailable = BiometricManager.from(this).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS

        binding.biometricSwitch.isEnabled = bioAvailable
        binding.biometricSwitch.isChecked = settings.useBiometric && bioAvailable
        binding.biometricSwitch.setOnCheckedChangeListener { _, checked ->
            if (!bioAvailable) {
                Toast.makeText(this, R.string.settings_biometric_unavailable, Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            settings.useBiometric = checked
            if (!checked) keyStore.removeBiometricProtector()
        }

        binding.wipeLockSwitch.isChecked = settings.wipeOnFailures
        binding.wipeLockSwitch.setOnCheckedChangeListener { _, checked ->
            settings.wipeOnFailures = checked
        }

        binding.sleepFolderSwitch.isChecked = settings.sleepFolderOnLock
        binding.sleepFolderSwitch.setOnCheckedChangeListener { _, checked ->
            settings.sleepFolderOnLock = checked
        }

        binding.backupExportButton.setOnClickListener { promptBackupPin(export = true) }
        binding.backupImportButton.setOnClickListener { promptBackupPin(export = false) }
        binding.supportButton.setOnClickListener { showSupport() }
        binding.recoveryButton.setOnClickListener { createRecovery() }

        com.securevault.app.util.Animations.staggerChildren(binding.contentView)
        com.securevault.app.util.Animations.pressFeedback(
            binding.autolockCard, binding.changePinButton, binding.backupExportButton,
            binding.backupImportButton, binding.supportButton, binding.wipeButton, binding.recoveryButton
        )

        binding.changePinButton.setOnClickListener { changePin() }
        binding.wipeButton.setOnClickListener { confirmWipe() }

        renderAutoLockSummary()
    }

    // ------------------------------------------------------------- autolock

    private fun pickAutoLock() {
        val labels = arrayOf(
            getString(R.string.settings_autolock_immediately),
            getString(R.string.settings_autolock_15s),
            getString(R.string.settings_autolock_1m),
            getString(R.string.settings_autolock_5m),
            getString(R.string.settings_autolock_screen_off)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_autolock_title)
            .setSingleChoiceItems(labels, settings.autoLockMode) { dialog, which ->
                settings.autoLockMode = which
                renderAutoLockSummary()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun renderAutoLockSummary() {
        val label = when (settings.autoLockMode) {
            AppSettings.AUTO_LOCK_IMMEDIATELY -> getString(R.string.settings_autolock_immediately)
            AppSettings.AUTO_LOCK_15_SECONDS -> getString(R.string.settings_autolock_15s)
            AppSettings.AUTO_LOCK_1_MINUTE -> getString(R.string.settings_autolock_1m)
            AppSettings.AUTO_LOCK_5_MINUTES -> getString(R.string.settings_autolock_5m)
            else -> getString(R.string.settings_autolock_screen_off)
        }
        binding.autolockSummary.text = getString(R.string.settings_autolock_summary, label)
    }

    // ------------------------------------------------------------- change PIN

    // -------------------------------------------------------------- backup

    /** Спрашивает PIN архива, затем открывает пикер экспорта/импорта. */
    private fun promptBackupPin(export: Boolean) {
        if (!export && !VaultSession.isUnlocked) {
            Toast.makeText(this, R.string.error_locked, Toast.LENGTH_SHORT).show()
            return
        }
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.backup_pin_hint)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (export) R.string.settings_backup_export else R.string.settings_backup_import)
            .setMessage(if (export) R.string.backup_pin_export_message else R.string.backup_pin_import_message)
            .setView(input)
            .setPositiveButton(R.string.action_apply) { _, _ ->
                val pin = input.text?.toString().orEmpty()
                if (pin.isEmpty()) return@setPositiveButton
                pendingBackupPin = pin
                // Пауза автоблокировки: выбор файла может занять время.
                (application as com.securevault.app.SecureVaultApp).autoLockManager.beginExternalWait()
                if (export) {
                    backupExportLauncher.launch("privatesafe-backup.svbk")
                } else {
                    backupImportLauncher.launch(arrayOf("*/*"))
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ------------------------------------------------------------- support

    private fun showSupport() {
        if (!Support.hasAny) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_support)
                .setMessage(R.string.support_message_empty)
                .setPositiveButton(R.string.action_apply, null)
                .show()
            return
        }

        val options = ArrayList<Pair<String, () -> Unit>>()
        if (Support.hasCard) {
            val shown = if (Support.CARD_HOLDER.isNotBlank()) {
                getString(R.string.support_copy_card, "${Support.CARD_NUMBER} (${Support.CARD_HOLDER})")
            } else {
                getString(R.string.support_copy_card, Support.CARD_NUMBER)
            }
            options.add(shown to {
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("card", Support.CARD_NUMBER))
                Toast.makeText(this, R.string.support_copied, Toast.LENGTH_SHORT).show()
            })
        }
        if (Support.hasLink) {
            options.add(getString(R.string.support_open_link) to {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Support.DONATION_URL)))
                }.onFailure {
                    Toast.makeText(this, it.message ?: "error", Toast.LENGTH_SHORT).show()
                }
            })
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_support)
            .setMessage(R.string.support_message)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Создаёт (или пересоздаёт) код восстановления для уже существующего сейфа. */
    private fun createRecovery() {
        if (!VaultSession.isUnlocked) {
            Toast.makeText(this, R.string.error_locked, Toast.LENGTH_SHORT).show()
            return
        }
        val code = (0 until 3).joinToString("-") {
            String.format("%04X", java.security.SecureRandom().nextInt(0x10000))
        }
        runCatching { keyStore.createRecoveryProtector(VaultSession.requireKey(), code) }
            .onFailure {
                Toast.makeText(this, it.message ?: "error", Toast.LENGTH_LONG).show()
                return
            }
        val shown = android.widget.TextView(this).apply {
            text = code
            textSize = 24f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            setPadding(48, 32, 48, 32)
            setTextIsSelectable(true)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recovery_title)
            .setMessage(R.string.recovery_message)
            .setView(shown)
            .setNeutralButton(R.string.recovery_copied) { _, _ ->
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("recovery", code))
                Toast.makeText(this, R.string.recovery_copied, Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton(R.string.recovery_done, null)
            .show()
    }

    private fun changePin() {
        if (!VaultSession.isUnlocked) {
            Toast.makeText(this, R.string.error_locked, Toast.LENGTH_SHORT).show()
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_change_pin, null)
        val current = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.currentPinInput)
        val next = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.newPinInput)
        val confirm = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.confirmPinInput)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_change_pin)
            .setView(view)
            .setPositiveButton(R.string.action_apply) { _, _ ->
                val cur = current.text?.toString().orEmpty()
                val new = next.text?.toString().orEmpty()
                val conf = confirm.text?.toString().orEmpty()

                if (!keyStore.verifyPin(cur)) {
                    Toast.makeText(this, R.string.lock_error_pin, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (new.length < 4 || new != conf) {
                    Toast.makeText(this, R.string.setup_error_pin_mismatch, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                keyStore.changePin(VaultSession.requireKey(), new)
                Toast.makeText(this, R.string.settings_change_pin_done, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ wipe

    private fun confirmWipe() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_wipe_confirm_title)
            .setMessage(R.string.settings_wipe_confirm_message)
            .setPositiveButton(R.string.settings_wipe_title) { _, _ -> wipe() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun wipe() {
        VaultRepository(this).wipeAll()
        keyStore.wipe()
        VaultSession.lock()
        Toast.makeText(this, R.string.settings_wipe_done, Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, SetupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }
}
