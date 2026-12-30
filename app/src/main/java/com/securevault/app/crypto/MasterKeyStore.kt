package com.securevault.app.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Защита мастер-ключа хранилища.
 *
 * Мастер-ключ (256 бит) живёт только в оперативной памяти процесса.
 * На диске хранятся два независимых «протектора» — обёртки одного и того же
 * мастер-ключа (это мини-версия модели AOSP synthetic password protectors):
 *
 *   1. PIN-протектор  — KEK вырабатывается из PIN через PBKDF2-HMAC-SHA256;
 *   2. био-протектор  — KEK находится в AndroidKeyStore и требует
 *                      аутентификации пользователя (биометрия или
 *                      блокировка экрана) на каждое использование.
 *
 * Пока существует хотя бы один протектор, данные доступны. Удаление обоих
 * делает расшифровку невозможной.
 */
class MasterKeyStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val isInitialized: Boolean
        get() = prefs.contains(KEY_WRAPPED_PIN)

    val hasBiometricProtector: Boolean
        get() = prefs.contains(KEY_WRAPPED_BIO)

    // ------------------------------------------------------------ PIN-протектор

    /** Создаёт хранилище с PIN-протектором. Возвращает мастер-ключ в открытом виде. */
    fun createVault(pin: String): ByteArray {
        val masterKey = VaultCrypto.randomBytes(VaultCrypto.KEY_LEN)
        val salt = VaultCrypto.randomBytes(SALT_LEN)

        prefs.edit()
            .putString(KEY_PIN_SALT, b64(salt))
            .putString(KEY_PIN_HASH, b64(hashPin(pin, salt)))
            .putString(KEY_WRAPPED_PIN, b64(wrapWithPin(masterKey, pin, salt)))
            .putLong(KEY_CREATED_AT, System.currentTimeMillis())
            .apply()

        return masterKey
    }

    fun verifyPin(pin: String): Boolean {
        val storedHash = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val salt = prefs.getString(KEY_PIN_SALT, null)?.let { unb64(it) } ?: return false
        val candidate = hashPin(pin, salt)
        return java.security.MessageDigest.isEqual(candidate, unb64(storedHash))
    }

    /** Раскрывает мастер-ключ по PIN. Бросает [SecurityException] при неверном PIN. */
    fun unlockWithPin(pin: String): ByteArray {
        val blob = prefs.getString(KEY_WRAPPED_PIN, null) ?: throw SecurityException("PIN-протектор отсутствует")
        val salt = prefs.getString(KEY_PIN_SALT, null)?.let { unb64(it) } ?: throw SecurityException("Повреждённое хранилище")
        val kek = pinKek(pin, salt)
        return try {
            VaultCrypto.unwrapKey(kek, unb64(blob))
        } catch (e: Exception) {
            throw SecurityException("Неверный PIN-код", e)
        }
    }

    /** Смена PIN: требует мастер-ключ в открытом виде (только в разблокированном состоянии). */
    fun changePin(masterKey: ByteArray, newPin: String) {
        val salt = VaultCrypto.randomBytes(SALT_LEN)
        prefs.edit()
            .putString(KEY_PIN_SALT, b64(salt))
            .putString(KEY_PIN_HASH, b64(hashPin(newPin, salt)))
            .putString(KEY_WRAPPED_PIN, b64(wrapWithPin(masterKey, newPin, salt)))
            .apply()
    }

    // ------------------------------------------------- протектор восстановления

    val hasRecoveryProtector: Boolean
        get() = prefs.contains(KEY_WRAPPED_RECOVERY)

    /** Создаёт протектор восстановления: KEK вырабатывается из кода восстановления. */
    fun createRecoveryProtector(masterKey: ByteArray, code: String) {
        val salt = VaultCrypto.randomBytes(SALT_LEN)
        prefs.edit()
            .putString(KEY_RECOVERY_SALT, b64(salt))
            .putString(KEY_WRAPPED_RECOVERY, b64(wrapWithCode(masterKey, code, salt)))
            .apply()
    }

    /** Раскрывает мастер-ключ кодом восстановления. Бросает [SecurityException] при неверном коде. */
    fun unlockWithRecovery(code: String): ByteArray {
        val blob = prefs.getString(KEY_WRAPPED_RECOVERY, null)
            ?: throw SecurityException("Код восстановления не задан")
        val salt = prefs.getString(KEY_RECOVERY_SALT, null)?.let { unb64(it) }
            ?: throw SecurityException("Повреждённое хранилище")
        val kek = SecretKeySpec(pbkdf2(code, salt, LABEL_RECOVERY), "AES")
        return try {
            VaultCrypto.unwrapKey(kek, unb64(blob))
        } catch (e: Exception) {
            throw SecurityException("Неверный код восстановления", e)
        }
    }

    // ------------------------------------------------------- био-протектор

    /**
     * Создаёт био-протектор. Шифр [encryptCipher] должен быть инициализирован
     * ключом [authCipherKey] из AndroidKeyStore и аутентифицирован
     * через BiometricPrompt (CryptoObject).
     */
    fun createBiometricProtector(masterKey: ByteArray, encryptCipher: Cipher) {
        val wrapped = encryptCipher.doFinal(masterKey)
        val iv = encryptCipher.iv
        prefs.edit()
            .putString(KEY_WRAPPED_BIO, b64(iv + wrapped))
            .apply()
    }

    fun removeBiometricProtector() {
        prefs.edit().remove(KEY_WRAPPED_BIO).apply()
    }

    /** Шифр для раскрытия био-протектора; передаётся в BiometricPrompt.CryptoObject. */
    fun biometricDecryptCipher(): Cipher {
        val blob = prefs.getString(KEY_WRAPPED_BIO, null) ?: throw SecurityException("Био-протектор отсутствует")
        val data = unb64(blob)
        require(data.size > VaultCrypto.NONCE_LEN) { "Повреждённый био-протектор" }
        val iv = data.copyOfRange(0, VaultCrypto.NONCE_LEN)
        val cipher = Cipher.getInstance(VaultCrypto.CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, authKey(), GCMParameterSpec(VaultCrypto.TAG_BITS, iv))
        return cipher
    }

    /** Раскрывает мастер-ключ шифром, полученным из успешной биометрии. */
    fun unlockWithCipher(decryptCipher: Cipher): ByteArray {
        val blob = prefs.getString(KEY_WRAPPED_BIO, null) ?: throw SecurityException("Био-протектор отсутствует")
        val data = unb64(blob)
        val body = data.copyOfRange(VaultCrypto.NONCE_LEN, data.size)
        return try {
            decryptCipher.doFinal(body)
        } catch (e: Exception) {
            throw SecurityException("Не удалось расшифровать мастер-ключ", e)
        }
    }

    /** Шифр для СОЗДАНИЯ био-протектора (нужна аутентификация пользователя). */
    fun biometricEncryptCipher(): Cipher {
        val cipher = Cipher.getInstance(VaultCrypto.CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, authKey())
        return cipher
    }

    private fun authKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS_AUTH, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val builder = KeyGenParameterSpec.Builder(
            ALIAS_AUTH,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                AUTH_VALIDITY_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            )

        val generator = javax.crypto.KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE
        )
        generator.init(builder.build())
        return generator.generateKey()
    }

    // ----------------------------------------------------------------- wipe

    fun wipe() {
        prefs.edit().clear().apply()
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            keyStore.deleteEntry(ALIAS_AUTH)
        }
    }

    // ----------------------------------------------------------------- utils

    private fun wrapWithPin(masterKey: ByteArray, pin: String, salt: ByteArray): ByteArray =
        VaultCrypto.wrapKey(pinKek(pin, salt), masterKey)

    private fun wrapWithCode(masterKey: ByteArray, code: String, salt: ByteArray): ByteArray =
        VaultCrypto.wrapKey(SecretKeySpec(pbkdf2(code, salt, LABEL_RECOVERY), "AES"), masterKey)

    private fun pinKek(pin: String, salt: ByteArray): SecretKey =
        SecretKeySpec(pbkdf2(pin, salt, LABEL_WRAP), "AES")

    private fun hashPin(pin: String, salt: ByteArray): ByteArray =
        pbkdf2(pin, salt, LABEL_VERIFY)

    /**
     * PBKDF2 с меткой контекста.
     *
     * Метка обязательна. Без неё хэш для проверки PIN совпал бы с KEK,
     * и чтение SharedPreferences раскрывало бы ключ шифрования мастер-ключа.
     */
    private fun pbkdf2(pin: String, salt: ByteArray, label: String): ByteArray {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(
            (pin + label).toCharArray(),
            salt,
            PBKDF2_ITERATIONS,
            VaultCrypto.KEY_LEN * 8
        )
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    companion object {
        private const val PREFS = "sv_master"
        private const val KEY_WRAPPED_PIN = "wrapped_pin"
        private const val KEY_WRAPPED_BIO = "wrapped_bio"
        private const val KEY_WRAPPED_RECOVERY = "wrapped_recovery"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_RECOVERY_SALT = "recovery_salt"
        private const val KEY_CREATED_AT = "created_at"

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS_AUTH = "sv_auth_wrap_v1"

        const val SALT_LEN = 16
        const val PBKDF2_ITERATIONS = 200_000

        /** Метки контекста PBKDF2: разводят хэш проверки и ключи шифрования. */
        private const val LABEL_VERIFY = "|sv:verify"
        private const val LABEL_WRAP = "|sv:wrap"
        private const val LABEL_RECOVERY = "|sv:recovery"

        /**
         * Окно действия токена аутентификации KeyStore.
         * Мастер-ключ в любом случае извлекается в память сразу после аутентификации,
         * поэтому окно можно держать коротким.
         */
        const val AUTH_VALIDITY_SECONDS = 30

        fun isBiometricHardwareAvailable(): Boolean = Build.VERSION.SDK_INT >= 23
    }
}
