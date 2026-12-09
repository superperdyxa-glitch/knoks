package com.securevault.app.crypto

import javax.crypto.SecretKey

/**
 * Сессия разблокированного хранилища.
 *
 * Мастер-ключ существует только в памяти процесса и обнуляется при блокировке.
 * Это уровень «приложение-обёртка» из плана репликации (Level A):
 * блокировка здесь — прикладная, аппаратного вытеснения ключей
 * из kernel keyring, как у fscrypt work profile, здесь нет.
 */
object VaultSession {

    @Volatile
    private var masterKey: ByteArray? = null

    @Volatile
    private var unlockedAt: Long = 0L

    val isUnlocked: Boolean
        get() = masterKey != null

    fun unlock(key: ByteArray) {
        lock()
        masterKey = key
        unlockedAt = System.currentTimeMillis()
    }

    fun lock() {
        masterKey?.fill(0)
        masterKey = null
        unlockedAt = 0L
    }

    fun requireKey(): ByteArray =
        masterKey ?: throw IllegalStateException("Хранилище заблокировано")

    fun masterSecretKey(): SecretKey = VaultCrypto.secretKeyFrom(requireKey())
}
