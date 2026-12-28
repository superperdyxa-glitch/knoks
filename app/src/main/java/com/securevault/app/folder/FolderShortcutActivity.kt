package com.securevault.app.folder

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.securevault.app.crypto.MasterKeyStore
import com.securevault.app.crypto.VaultSession
import com.securevault.app.lock.LockActivity
import com.securevault.app.lock.SetupActivity

/**
 * Ярлык «Защищённая папка» на рабочем столе.
 *
 * Открывает папку напрямую — мимо хаба, но всегда через замок:
 * если хранилище ещё не настроено — на первичную настройку,
 * если заперто — на экран блокировки.
 */
class FolderShortcutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val target = when {
            !MasterKeyStore(this).isInitialized -> Intent(this, SetupActivity::class.java)
            !VaultSession.isUnlocked -> Intent(this, LockActivity::class.java)
            else -> Intent(this, FolderActivity::class.java)
        }
        startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
