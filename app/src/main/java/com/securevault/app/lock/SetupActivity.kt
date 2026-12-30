package com.securevault.app.lock

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import com.securevault.app.MainActivity
import com.securevault.app.R
import com.securevault.app.crypto.MasterKeyStore
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivitySetupBinding
import com.securevault.app.util.AppSettings
import com.securevault.app.util.Biometrics
import java.util.concurrent.Executors

/**
 * Первоначальная настройка хранилища:
 * PIN-протектор создаётся обязательно, био-протектор — по желанию.
 */
class SetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupBinding
    private lateinit var keyStore: MasterKeyStore
    private lateinit var settings: AppSettings
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Защита от скриншотов и съёмки экрана (FLAG_SECURE).
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        keyStore = MasterKeyStore(this)
        settings = AppSettings(this)

        val bioAvailable = BiometricManager.from(this)
            .canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            ) == BiometricManager.BIOMETRIC_SUCCESS

        binding.biometricSwitch.isChecked = bioAvailable
        binding.biometricSwitch.isEnabled = bioAvailable

        binding.createButton.setOnClickListener { create() }
    }

    private fun create() {
        val pin = binding.pinInput.text?.toString().orEmpty()
        val confirm = binding.pinConfirmInput.text?.toString().orEmpty()

        if (pin.length < MIN_PIN) {
            binding.pinLayout.error = getString(R.string.setup_error_pin_short)
            return
        }
        if (pin != confirm) {
            binding.pinConfirmLayout.error = getString(R.string.setup_error_pin_mismatch)
            return
        }
        binding.pinLayout.error = null
        binding.pinConfirmLayout.error = null

        binding.createButton.isEnabled = false
        executor.execute {
            val result = runCatching { keyStore.createVault(pin) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { masterKey ->
                    VaultSession.unlock(masterKey)
                    settings.useBiometric = binding.biometricSwitch.isChecked
                    // Третий протектор — код восстановления: страховка от забытого PIN.
                    val code = generateRecoveryCode()
                    runCatching { keyStore.createRecoveryProtector(masterKey, code) }
                    showRecoveryCode(code, masterKey)
                }.onFailure {
                    binding.createButton.isEnabled = true
                    Toast.makeText(
                        this,
                        getString(R.string.setup_error_generic, it.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /**
     * Оборачивает мастер-ключ ключом AndroidKeyStore, требующим аутентификации.
     * Создание протектора само по себе требует биометрии/блокировки экрана.
     */
    private fun createBiometricProtector(masterKey: ByteArray) {
        val cipher = try {
            keyStore.biometricEncryptCipher()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "error", Toast.LENGTH_LONG).show()
            finishSetup()
            return
        }

        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val used = result.cryptoObject?.cipher ?: cipher
                    runCatching { keyStore.createBiometricProtector(masterKey, used) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        finishSetup()
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    runOnUiThread {
                        Toast.makeText(this@SetupActivity, errString, Toast.LENGTH_SHORT).show()
                        finishSetup()
                    }
                }
            }
        )

        val primary = Biometrics.promptInfo(this, R.string.lock_biometric_title, R.string.lock_biometric_subtitle)
        val fallback = Biometrics.fallbackPromptInfo(this, R.string.lock_biometric_title, R.string.lock_biometric_subtitle)

        val started = runCatching {
            prompt.authenticate(primary, BiometricPrompt.CryptoObject(cipher))
        }
        if (started.isFailure) {
            runCatching {
                prompt.authenticate(fallback, BiometricPrompt.CryptoObject(cipher))
            }.onFailure {
                Toast.makeText(this, it.message ?: "error", Toast.LENGTH_LONG).show()
                finishSetup()
            }
        }
    }

    /**
     * Показывает код восстановления один раз: записать и хранить отдельно
     * от телефона. Продолжение настройки — по кнопке «Я записал».
     */
    private fun showRecoveryCode(code: String, masterKey: ByteArray) {
        val shown = android.widget.TextView(this).apply {
            text = code
            textSize = 24f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            setPadding(48, 32, 48, 32)
            setTextIsSelectable(true)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recovery_title)
            .setMessage(R.string.recovery_message)
            .setView(shown)
            .setNeutralButton(R.string.recovery_copied) { _, _ ->
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("recovery", code))
                Toast.makeText(this, R.string.recovery_copied, Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton(R.string.recovery_done) { _, _ ->
                if (binding.biometricSwitch.isChecked) {
                    createBiometricProtector(masterKey)
                } else {
                    finishSetup()
                }
            }
            .setCancelable(false)
            .show()
    }

    private fun generateRecoveryCode(): String {
        val rnd = java.security.SecureRandom()
        return (0 until 3).joinToString("-") { String.format("%04X", rnd.nextInt(0x10000)) }
    }

    private fun finishSetup() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private companion object {
        const val MIN_PIN = 4
    }
}
