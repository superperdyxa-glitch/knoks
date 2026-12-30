package com.securevault.app

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.securevault.app.autolock.LockBus
import com.securevault.app.crypto.MasterKeyStore
import com.securevault.app.crypto.VaultSession
import com.securevault.app.databinding.ActivityMainBinding
import com.securevault.app.folder.FolderActivity
import com.securevault.app.lock.LockActivity
import com.securevault.app.lock.SetupActivity
import com.securevault.app.profile.AppCloner
import com.securevault.app.settings.SettingsActivity
import com.securevault.app.vault.VaultActivity

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val lockedListener = { runOnUiThread { refreshGate() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.vaultCard.setOnClickListener {
            startActivity(Intent(this, VaultActivity::class.java))
        }
        binding.containerCard.setOnClickListener {
            startActivity(Intent(this, FolderActivity::class.java))
        }
        binding.settingsCard.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.lockNowButton.setOnClickListener {
            (application as SecureVaultApp).autoLockManager.lockNow()
            refreshGate()
        }

        // Контейнер, созданный до появления функции клонирования, ещё не имеет
        // межпрофильного фильтра. Регистрируем его при запуске внутри контейнера.
        if (AppCloner.isInsideContainer(this)) {
            AppCloner.registerCrossProfileFilters(this)
        }

        // Анимации: каскад появления карточек и отклик на нажатие.
        com.securevault.app.util.Animations.staggerChildren(binding.contentView)
        com.securevault.app.util.Animations.pressFeedback(
            binding.vaultCard, binding.containerCard, binding.settingsCard, binding.lockNowButton
        )

        LockBus.addListener(lockedListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        LockBus.removeListener(lockedListener)
    }

    override fun onResume() {
        super.onResume()
        refreshGate()
    }

    /** Проверяет, нужен ли экран настройки / блокировки. */
    private fun refreshGate() {
        val keyStore = MasterKeyStore(this)
        if (!keyStore.isInitialized) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        if (!VaultSession.isUnlocked) {
            startActivity(Intent(this, LockActivity::class.java))
        }
        renderStatus()
    }

    private fun renderStatus() {
        val unlocked = VaultSession.isUnlocked
        binding.statusView.setText(
            if (unlocked) R.string.main_status_unlocked else R.string.main_status_locked
        )
        binding.statusHintView.setText(
            if (unlocked) R.string.about_note else R.string.main_locked_warning
        )
        binding.lockNowButton.isEnabled = unlocked
    }
}
