package com.securevault.app.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.securevault.app.R
import com.securevault.app.crypto.MasterKeyStore
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivitySettingsBinding
import com.securevault.app.lock.SetupActivity
import com.securevault.app.util.AppSettings
import com.securevault.app.vault.VaultRepository

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: AppSettings
    private lateinit var keyStore: MasterKeyStore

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
