package com.securevault.app.crypto

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Потоковое шифрование хранилища.
 *
 * Схема (chunked AEAD):
 *  1. на каждый файл генерируется случайный data key (AES-256);
 *  2. data key оборачивается мастер-ключом (AES-GCM, nonce 96 бит);
 *  3. данные режутся на блоки по CHUNK_SIZE; каждый блок шифруется AES-256-GCM
 *     с nonce = base(8) || counter(4) и AAD = fileId(16) || counter(4) || isLast(1).
 *
 * В отличие от одного CipherOutputStream на весь файл, блочная схема
 * обнаруживает усечение файла и подмену порядка блоков: последний блок
 * помечен в AAD, а счётчик блоков проверяется при расшифровке.
 */
object VaultCrypto {

    const val CIPHER = "AES/GCM/NoPadding"
    const val TAG_BITS = 128
    const val NONCE_LEN = 12
    const val KEY_LEN = 32

    /** Размер блока открытого текста. */
    const val CHUNK_SIZE = 1024 * 1024

    private val MAGIC = byteArrayOf(0x53, 0x56, 0x4C, 0x54) // "SVLT"
    private const val VERSION = 1
    private const val FILE_ID_LEN = 16
    private const val BASE_LEN = 8

    private val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }

    fun secretKeyFrom(bytes: ByteArray): SecretKey {
        require(bytes.size == KEY_LEN) { "Мастер-ключ должен быть 256 бит" }
        return SecretKeySpec(bytes, "AES")
    }

    /** Оборачивает ключ kek-ом: nonce(12) || ciphertext+tag. */
    fun wrapKey(kek: SecretKey, keyBytes: ByteArray): ByteArray {
        val nonce = randomBytes(NONCE_LEN)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, kek, GCMParameterSpec(TAG_BITS, nonce))
        return nonce + cipher.doFinal(keyBytes)
    }

    /** Разворачивает ключ, зашифрованный через [wrapKey]. */
    fun unwrapKey(kek: SecretKey, blob: ByteArray): ByteArray {
        require(blob.size > NONCE_LEN) { "Повреждённый блок ключа" }
        val nonce = blob.copyOfRange(0, NONCE_LEN)
        val body = blob.copyOfRange(NONCE_LEN, blob.size)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(TAG_BITS, nonce))
        return cipher.doFinal(body)
    }

    /**
     * Шифрует [input] в [output]. [fileId] — 16 байт, уникальные для файла,
     * входят в AAD каждого блока.
     */
    fun encryptStream(input: InputStream, output: OutputStream, masterKey: SecretKey, fileId: ByteArray) {
        require(fileId.size == FILE_ID_LEN) { "fileId должен быть 16 байт" }

        val dataKeyBytes = randomBytes(KEY_LEN)
        val nonceBase = randomBytes(BASE_LEN)
        val wrapped = wrapKey(masterKey, dataKeyBytes)
        val dataKey = secretKeyFrom(dataKeyBytes)

        try {
            output.write(MAGIC)
            output.write(VERSION)
            writeInt(output, CHUNK_SIZE)
            output.write(fileId)
            output.write(nonceBase)
            writeShort(output, wrapped.size)
            output.write(wrapped)

            val buffer = ByteArray(CHUNK_SIZE)
            var counter = 0

            while (true) {
                val read = readFully(input, buffer)
                val isLast = read < CHUNK_SIZE

                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(Cipher.ENCRYPT_MODE, dataKey, GCMParameterSpec(TAG_BITS, chunkNonce(nonceBase, counter)))
                cipher.updateAAD(aad(fileId, counter, isLast))
                val sealed = cipher.doFinal(buffer, 0, read)

                writeInt(output, sealed.size)
                output.write(sealed)
                output.write(if (isLast) 1 else 0)
                counter++

                if (isLast) break
            }
        } finally {
            dataKeyBytes.fill(0)
        }
    }

    /**
     * Расшифровывает поток, созданный [encryptStream].
     * Бросает исключение при усечении, подмене блоков или неверном мастер-ключе.
     */
    fun decryptStream(input: InputStream, output: OutputStream, masterKey: SecretKey) {
        val magic = ByteArray(MAGIC.size)
        if (readFully(input, magic) != magic.size || !magic.contentEquals(MAGIC)) {
            throw SecurityException("Файл не является контейнером хранилища")
        }
        val version = input.read()
        if (version != VERSION) throw SecurityException("Неподдерживаемая версия контейнера: $version")

        val chunkSize = readInt(input)
        if (chunkSize <= 0 || chunkSize > 16 * 1024 * 1024) throw SecurityException("Некорректный размер блока")

        val fileId = ByteArray(FILE_ID_LEN)
        val nonceBase = ByteArray(BASE_LEN)
        if (readFully(input, fileId) != FILE_ID_LEN) throw EOFException("Обрезан заголовок")
        if (readFully(input, nonceBase) != BASE_LEN) throw EOFException("Обрезан заголовок")

        val wrappedLen = readShort(input)
        if (wrappedLen <= NONCE_LEN || wrappedLen > 4096) throw SecurityException("Некорректный блок ключа")
        val wrapped = ByteArray(wrappedLen)
        if (readFully(input, wrapped) != wrappedLen) throw EOFException("Обрезан блок ключа")

        val dataKeyBytes = try {
            unwrapKey(masterKey, wrapped)
        } catch (e: Exception) {
            throw SecurityException("Не удалось расшифровать ключ файла", e)
        }
        val dataKey = secretKeyFrom(dataKeyBytes)

        try {
            var counter = 0
            var finished = false

            while (!finished) {
                val sealedLen = readInt(input)
                if (sealedLen < TAG_BITS / 8 || sealedLen > chunkSize + TAG_BITS / 8 + 32) {
                    throw SecurityException("Повреждённый блок данных")
                }
                val sealed = ByteArray(sealedLen)
                if (readFully(input, sealed) != sealedLen) throw EOFException("Обрезан блок данных")

                val isLastByte = input.read()
                if (isLastByte == -1) throw EOFException("Неожиданный конец файла")
                val isLast = isLastByte == 1

                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(Cipher.DECRYPT_MODE, dataKey, GCMParameterSpec(TAG_BITS, chunkNonce(nonceBase, counter)))
                cipher.updateAAD(aad(fileId, counter, isLast))
                output.write(cipher.doFinal(sealed))

                counter++
                if (isLast) finished = true
            }
        } finally {
            dataKeyBytes.fill(0)
        }
    }

    // ------------------------------------------------------------------ utils

    private fun chunkNonce(base: ByteArray, counter: Int): ByteArray {
        val nonce = ByteArray(NONCE_LEN)
        System.arraycopy(base, 0, nonce, 0, BASE_LEN)
        nonce[8] = ((counter ushr 24) and 0xFF).toByte()
        nonce[9] = ((counter ushr 16) and 0xFF).toByte()
        nonce[10] = ((counter ushr 8) and 0xFF).toByte()
        nonce[11] = (counter and 0xFF).toByte()
        return nonce
    }

    private fun aad(fileId: ByteArray, counter: Int, isLast: Boolean): ByteArray {
        val out = ByteArray(FILE_ID_LEN + 4 + 1)
        System.arraycopy(fileId, 0, out, 0, FILE_ID_LEN)
        out[16] = ((counter ushr 24) and 0xFF).toByte()
        out[17] = ((counter ushr 16) and 0xFF).toByte()
        out[18] = ((counter ushr 8) and 0xFF).toByte()
        out[19] = (counter and 0xFF).toByte()
        out[20] = if (isLast) 1 else 0
        return out
    }

    private fun writeInt(out: OutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeShort(out: OutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun readInt(input: InputStream): Int {
        val b = ByteArray(4)
        if (readFully(input, b) != 4) throw EOFException()
        return ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)
    }

    private fun readShort(input: InputStream): Int {
        val b = ByteArray(2)
        if (readFully(input, b) != 2) throw EOFException()
        return ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }
}
