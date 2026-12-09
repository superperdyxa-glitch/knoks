package com.securevault.app.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.SecretKey

/**
 * Тесты блочного AEAD-контейнера хранилища.
 *
 * Контрольные точки из HANDOFF: round-trip, усечение файла, подмена/перестановка
 * блоков, неверный мастер-ключ. Формат контейнера разбирается в тесте напрямую,
 * чтобы можно было портить отдельные блоки.
 */
class VaultCryptoTest {

    private val masterKey: SecretKey = VaultCrypto.secretKeyFrom(VaultCrypto.randomBytes(VaultCrypto.KEY_LEN))
    private val fileId = VaultCrypto.randomBytes(16)

    // ------------------------------------------------------------- round-trip

    @Test
    fun roundTrip_empty() = roundTrip(0)

    @Test
    fun roundTrip_oneByte() = roundTrip(1)

    @Test
    fun roundTrip_small() = roundTrip(12_345)

    @Test
    fun roundTrip_exactChunk() = roundTrip(VaultCrypto.CHUNK_SIZE)

    @Test
    fun roundTrip_chunkPlusOne() = roundTrip(VaultCrypto.CHUNK_SIZE + 1)

    @Test
    fun roundTrip_twoChunks() = roundTrip(VaultCrypto.CHUNK_SIZE * 2 + 7)

    private fun roundTrip(size: Int) {
        val data = VaultCrypto.randomBytes(size)
        assertArrayEquals("round-trip для $size байт", data, decrypt(encrypt(data)))
    }

    // ------------------------------------------------------ неверный ключ

    @Test(expected = SecurityException::class)
    fun wrongMasterKey_throws() {
        val other = VaultCrypto.secretKeyFrom(VaultCrypto.randomBytes(VaultCrypto.KEY_LEN))
        decrypt(encrypt(VaultCrypto.randomBytes(1000)), other)
    }

    @Test(expected = IllegalArgumentException::class)
    fun wrongFileIdSize_throws() {
        val out = ByteArrayOutputStream()
        VaultCrypto.encryptStream(
            ByteArrayInputStream(VaultCrypto.randomBytes(10)),
            out,
            masterKey,
            VaultCrypto.randomBytes(8) // fileId должен быть 16 байт
        )
    }

    // --------------------------------------------------- усечение и подмена

    @Test
    fun truncatedFile_throws() {
        val blob = encrypt(VaultCrypto.randomBytes(VaultCrypto.CHUNK_SIZE + 10))
        val truncated = blob.copyOfRange(0, blob.size - 10)
        expectSecurityFailure("усечённый файл расшифровался") { decrypt(truncated) }
    }

    @Test
    fun tamperedBlock_throws() {
        val container = parse(encrypt(VaultCrypto.randomBytes(VaultCrypto.CHUNK_SIZE + 10)))
        val block = container.blocks[1].copyOf()
        block[0] = (block[0].toInt() xor 0x01).toByte() // портим шифротекст последнего блока
        val tampered = assemble(container.copy(blocks = listOf(container.blocks[0], block)))
        expectSecurityFailure("подменённый блок прошёл проверку") { decrypt(tampered) }
    }

    @Test
    fun swappedBlocks_throws() {
        // Перестановка порядка блоков должна ломаться: счётчик входит в nonce и AAD.
        val container = parse(encrypt(VaultCrypto.randomBytes(VaultCrypto.CHUNK_SIZE + 10)))
        val tampered = assemble(container.copy(blocks = listOf(container.blocks[1], container.blocks[0])))
        expectSecurityFailure("переставленные блоки прошли проверку") { decrypt(tampered) }
    }

    private fun expectSecurityFailure(message: String, block: () -> Unit) {
        try {
            block()
            fail(message)
        } catch (expected: Exception) {
            // любой отказ криптопроверки — корректное поведение
        }
    }

    // ------------------------------------------------------- wrap / unwrap

    @Test
    fun wrapUnwrap_roundTrip() {
        val keyBytes = VaultCrypto.randomBytes(VaultCrypto.KEY_LEN)
        val blob = VaultCrypto.wrapKey(masterKey, keyBytes)
        assertArrayEquals(keyBytes, VaultCrypto.unwrapKey(masterKey, blob))
    }

    @Test(expected = Exception::class)
    fun unwrap_wrongKek_throws() {
        val other = VaultCrypto.secretKeyFrom(VaultCrypto.randomBytes(VaultCrypto.KEY_LEN))
        VaultCrypto.unwrapKey(other, VaultCrypto.wrapKey(masterKey, VaultCrypto.randomBytes(VaultCrypto.KEY_LEN)))
    }

    // ---------------------------------------------------------------- utils

    private fun encrypt(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        VaultCrypto.encryptStream(ByteArrayInputStream(data), out, masterKey, fileId)
        return out.toByteArray()
    }

    private fun decrypt(blob: ByteArray, key: SecretKey = masterKey): ByteArray {
        val out = ByteArrayOutputStream()
        VaultCrypto.decryptStream(ByteArrayInputStream(blob), out, key)
        return out.toByteArray()
    }

    /** Разбирает контейнер: заголовок + блоки (sealed || флаг isLast). */
    private data class Container(val header: ByteArray, val blocks: List<ByteArray>)

    private fun parse(blob: ByteArray): Container {
        var pos = 0
        pos += 4 + 1 + 4 + 16 + 8 // magic, version, chunkSize, fileId, nonceBase
        val wrappedLen = readShort(blob, pos)
        pos += 2 + wrappedLen
        val header = blob.copyOfRange(0, pos)

        val blocks = ArrayList<ByteArray>()
        while (pos < blob.size) {
            val sealedLen = readInt(blob, pos)
            pos += 4
            val sealed = blob.copyOfRange(pos, pos + sealedLen)
            pos += sealedLen
            val flag = blob[pos]
            pos += 1
            blocks.add(sealed + flag)
        }
        return Container(header, blocks)
    }

    private fun assemble(container: Container): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(container.header)
        for (block in container.blocks) {
            val sealedLen = block.size - 1
            out.write((sealedLen ushr 24) and 0xFF)
            out.write((sealedLen ushr 16) and 0xFF)
            out.write((sealedLen ushr 8) and 0xFF)
            out.write(sealedLen and 0xFF)
            out.write(block)
        }
        return out.toByteArray()
    }

    private fun readInt(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun readShort(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
}
