package com.securevault.app.lock

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.os.CountDownTimer
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import com.securevault.app.R
import com.securevault.app.crypto.MasterKeyStore
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivityLockBinding
import com.securevault.app.util.AppSettings
import com.securevault.app.util.Biometrics
import com.securevault.app.vault.VaultRepository
import java.util.concurrent.Executors

/**
 * Экран блокировки. Два независимых способа раскрыть мастер-ключ:
 * PIN (PBKDF2-протектор) и биометрия/блокировка экрана (Keystore-протектор).
 */
class LockActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLockBinding
    private lateinit var keyStore: MasterKeyStore
    private lateinit var settings: AppSettings
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        keyStore = MasterKeyStore(this)
        settings = AppSettings(this)

        if (!keyStore.isInitialized) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }

        binding = ActivityLockBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Защита от скриншотов и съёмки экрана (FLAG_SECURE).
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        binding.biometricButton.visibility =
            if (keyStore.hasBiometricProtector && settings.useBiometric) View.VISIBLE else View.GONE

        binding.unlockButton.setOnClickListener { unlockWithPin() }
        binding.biometricButton.setOnClickListener { unlockWithBiometric() }
        binding.forgotButton.setOnClickListener { promptRecovery() }
        com.securevault.app.util.Animations.pressFeedback(binding.unlockButton, binding.biometricButton)

        binding.pinInput.setOnEditorActionListener { _, _, _ ->
            unlockWithPin()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        if (VaultSession.isUnlocked) {
            finish()
            return
        }
        enforceLockout()
    }

    // ------------------------------------------------------------------ PIN

    private fun unlockWithPin() {
        if (!checkLockout()) return
        val pin = binding.pinInput.text?.toString().orEmpty()
        if (pin.isEmpty()) return

        binding.unlockButton.isEnabled = false
        executor.execute {
            val result = runCatching { keyStore.unlockWithPin(pin) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.unlockButton.isEnabled = true
                result.onSuccess { onUnlocked(it) }
                    .onFailure {
                        settings.failedAttempts = settings.failedAttempts + 1
                        applyLockoutIfNeeded()
                        if (wipeIfThresholdReached()) return@runOnUiThread
                        binding.pinInput.text = null
                        com.securevault.app.util.Animations.shake(binding.pinInput)
                        Toast.makeText(this, R.string.lock_error_pin, Toast.LENGTH_SHORT).show()
                        enforceLockout()
                    }
            }
        }
    }

    // ----------------------------------------------------------- biometric

    private fun unlockWithBiometric() {
        if (!checkLockout()) return

        val cipher = try {
            keyStore.biometricDecryptCipher()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "error", Toast.LENGTH_LONG).show()
            return
        }

        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val used = result.cryptoObject?.cipher ?: cipher
                    val unlock = runCatching { keyStore.unlockWithCipher(used) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        unlock.onSuccess { onUnlocked(it) }
                            .onFailure {
                                settings.failedAttempts = settings.failedAttempts + 1
                                applyLockoutIfNeeded()
                                if (wipeIfThresholdReached()) return@runOnUiThread
                                Toast.makeText(this@LockActivity, R.string.lock_error_pin, Toast.LENGTH_SHORT).show()
                            }
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    runOnUiThread {
                        Toast.makeText(this@LockActivity, errString, Toast.LENGTH_SHORT).show()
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
            }
        }
    }

    // ---------------------------------------------------------------- misc

    private fun onUnlocked(masterKey: ByteArray) {
        VaultSession.unlock(masterKey)
        settings.failedAttempts = 0
        settings.lockoutUntil = 0L
        // Золотой импульс на кнопке — короткий «щелчок успеха» перед закрытием.
        com.securevault.app.util.Animations.successPulse(binding.unlockButton) { finish() }
    }

    /**
     * Восстановление доступа кодом: единственный способ попасть в сейф
     * без PIN (код выдаётся при настройке).
     */
    private fun promptRecovery() {
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.recovery_prompt)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recovery_title)
            .setView(input)
            .setPositiveButton(R.string.action_apply) { _, _ ->
                val code = input.text?.toString().orEmpty().trim()
                if (code.isEmpty()) return@setPositiveButton
                binding.unlockButton.isEnabled = false
                executor.execute {
                    val result = runCatching { keyStore.unlockWithRecovery(code) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        binding.unlockButton.isEnabled = true
                        result.onSuccess {
                            Toast.makeText(this, R.string.recovery_ok, Toast.LENGTH_LONG).show()
                            onUnlocked(it)
                        }.onFailure {
                            com.securevault.app.util.Animations.shake(input)
                            Toast.makeText(this, it.message ?: "error", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /**
     * Последний рубеж против брутфорса: при включённой опции после
     * [AppSettings.WIPE_ON_FAILS_THRESHOLD] неудач хранилище и ключи
     * уничтожаются. Возвращает true, если срабатывание произошло.
     */
    private fun wipeIfThresholdReached(): Boolean {
        if (!settings.wipeOnFailures) return false
        if (settings.failedAttempts < AppSettings.WIPE_ON_FAILS_THRESHOLD) return false
        runCatching { VaultRepository(this).wipeAll() }
        keyStore.wipe()
        Toast.makeText(this, R.string.lock_wipe_triggered, Toast.LENGTH_LONG).show()
        finish()
        return true
    }

    private fun applyLockoutIfNeeded() {
        val fails = settings.failedAttempts
        if (fails >= AppSettings.MAX_FREE_ATTEMPTS) {
            val extra = fails - AppSettings.MAX_FREE_ATTEMPTS
            val multiplier = 1L shl extra.coerceAtMost(6)
            settings.lockoutUntil = System.currentTimeMillis() + AppSettings.BASE_LOCKOUT_MS * multiplier
        }
    }

    private fun checkLockout(): Boolean {
        val remaining = settings.lockoutUntil - System.currentTimeMillis()
        if (remaining > 0) {
            Toast.makeText(
                this,
                getString(R.string.lock_error_throttled, (remaining / 1000).toInt() + 1),
                Toast.LENGTH_SHORT
            ).show()
            return false
        }
        return true
    }

    private fun enforceLockout() {
        val remaining = settings.lockoutUntil - System.currentTimeMillis()
        if (remaining <= 0) {
            binding.unlockButton.isEnabled = true
            binding.biometricButton.isEnabled = true
            return
        }
        binding.unlockButton.isEnabled = false
        binding.biometricButton.isEnabled = false
        object : CountDownTimer(remaining, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                binding.subtitleView.text =
                    getString(R.string.lock_error_throttled, (millisUntilFinished / 1000).toInt() + 1)
            }

            override fun onFinish() {
                binding.unlockButton.isEnabled = true
                binding.biometricButton.isEnabled = true
                binding.subtitleView.text = getString(R.string.lock_biometric_subtitle)
            }
        }.start()
    }
}
