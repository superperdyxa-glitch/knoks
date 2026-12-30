package com.securevault.app.vault

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.securevault.app.crypto.VaultCrypto
import com.securevault.app.crypto.VaultSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.util.Collections
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Репозиторий шифрованного хранилища.
 *
 * На диске лежат:
 *  - `files/vault/<uuid>.sv`  — контейнеры файлов (см. [VaultCrypto]);
 *  - `files/vault_index.sv`   — индекс, зашифрованный тем же мастер-ключом.
 *
 * Без разблокированного мастер-ключа не читается ни имя файла, ни его содержимое.
 */
class VaultRepository(private val context: Context) {

    private val vaultDir = File(context.filesDir, "vault")
    private val indexFile = File(context.filesDir, "vault_index.sv")
    private val indexTmp = File(context.filesDir, "vault_index.sv.tmp")

    enum class ImportMode { MOVE, COPY }

    data class ImportResult(val item: VaultItem, val sourceDeleted: Boolean)

    // ------------------------------------------------------------------ list

    fun list(): List<VaultItem> = readIndex().sortedByDescending { it.addedAt }

    fun totalBytes(): Long = readIndex().sumOf { it.sizeBytes }

    // ---------------------------------------------------------------- import

    /** Создаёт запись-заметку: текст шифруется как обычный файл. */
    fun importText(text: String, name: String): VaultItem {
        if (!vaultDir.exists()) vaultDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val blob = File(vaultDir, "$id.sv")
        val bytes = text.toByteArray(Charsets.UTF_8)
        FileOutputStream(blob).use { out ->
            VaultCrypto.encryptStream(ByteArrayInputStream(bytes), out, VaultSession.masterSecretKey(), uuidBytes(id))
        }
        val item = VaultItem(
            id = id,
            displayName = name.ifEmpty { "note_${System.currentTimeMillis()}" },
            mimeType = "text/plain",
            sizeBytes = bytes.size.toLong(),
            addedAt = System.currentTimeMillis(),
            blobName = blob.name
        )
        val items = readIndex().toMutableList()
        items.add(item)
        writeIndex(items)
        return item
    }

    fun importFrom(uri: Uri, mode: ImportMode): ImportResult {
        if (!vaultDir.exists()) vaultDir.mkdirs()

        val (displayName, queriedSize) = queryMeta(uri)
        val id = UUID.randomUUID().toString()
        val blob = File(vaultDir, "$id.sv")

        var plainSize = queriedSize
        try {
            context.contentResolver.openInputStream(uri).use { source ->
                if (source == null) throw IOException("Не удалось открыть источник")
                val counter = CountingInputStream(source)
                FileOutputStream(blob).use { out ->
                    VaultCrypto.encryptStream(counter, out, VaultSession.masterSecretKey(), uuidBytes(id))
                }
                if (plainSize < 0) plainSize = counter.count
            }
        } catch (e: Exception) {
            blob.delete()
            throw e
        }

        val item = VaultItem(
            id = id,
            displayName = displayName ?: "file_${System.currentTimeMillis()}",
            mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream",
            sizeBytes = if (plainSize < 0) 0L else plainSize,
            addedAt = System.currentTimeMillis(),
            blobName = blob.name
        )

        val items = readIndex().toMutableList()
        items.add(item)
        writeIndex(items)

        val deleted = if (mode == ImportMode.MOVE) deleteSource(uri) else false
        return ImportResult(item, deleted)
    }

    // ---------------------------------------------------------------- export

    /** Расшифровывает файл в указанный пользователем адрес (SAF). */
    fun exportTo(item: VaultItem, dest: Uri) {
        val source = File(vaultDir, item.blobName)
        if (!source.exists()) throw IOException("Контейнер файла не найден")
        context.contentResolver.openOutputStream(dest, "wt").use { out ->
            if (out == null) throw IOException("Не удалось открыть назначение")
            source.inputStream().use { input ->
                VaultCrypto.decryptStream(input, out, VaultSession.masterSecretKey())
            }
        }
    }

    /** Расшифровывает файл во временный кэш и возвращает URI FileProvider для просмотрщика. */
    fun openToCache(item: VaultItem): Uri {
        val source = File(vaultDir, item.blobName)
        if (!source.exists()) throw IOException("Контейнер файла не найден")

        val shared = File(context.cacheDir, "shared")
        if (!shared.exists()) shared.mkdirs()
        // Прошлые расшифровки удаляются ДО выдачи новой: открытый текст
        // живёт только на время просмотра (см. «Известные ограничения»).
        shared.listFiles()?.forEach { it.delete() }
        val out = File(shared, sanitize(item.displayName).ifEmpty { item.id })

        source.inputStream().use { input ->
            FileOutputStream(out).use { fos ->
                VaultCrypto.decryptStream(input, fos, VaultSession.masterSecretKey())
            }
        }
        out.deleteOnExit()

        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            out
        )
    }

    fun clearCache() {
        File(context.cacheDir, "shared").listFiles()?.forEach { it.delete() }
    }

    // ---------------------------------------------------------------- delete

    fun delete(item: VaultItem) {
        File(vaultDir, item.blobName).let { secureDelete(it) }
        writeIndex(readIndex().filterNot { it.id == item.id })
    }

    /** Уничтожает мастер-ключ и всё содержимое. */
    fun wipeAll() {
        vaultDir.listFiles()?.forEach { secureDelete(it) }
        secureDelete(indexFile)
        secureDelete(indexTmp)
        clearCache()
    }

    // ---------------------------------------------------------------- backup

    /**
     * Шифрованный архив всего сейфа — перенос на другой телефон и защита
     * от потери данных (удаление приложения и т.п.).
     *
     * Формат файла: `"SVBK" | salt(16) | iterations(4) | AEAD-поток VaultCrypto`.
     * Внутри AEAD: `count(4)`, далее для каждого файла:
     * `nameLen(2)|name|MIME|size(8)|addedAt(8)|blobLen(8)|blob`.
     *
     * Ключ архива — PBKDF2-HMAC-SHA256 от PIN, заданного при экспорте;
     * PIN архива независим от PIN сейфа. Подделка/усечение ловятся AEAD.
     */
    fun exportBackup(out: OutputStream, archivePin: String) {
        val items = readIndex()
        val salt = VaultCrypto.randomBytes(BACKUP_SALT_LEN)
        out.write(BACKUP_MAGIC)
        out.write(salt)
        backupWriteInt(out, BACKUP_ITERATIONS)

        val kek = backupKek(archivePin, salt, BACKUP_ITERATIONS)
        VaultCrypto.encryptStream(backupPayload(items), out, kek, BACKUP_FILE_ID)
    }

    /**
     * Импортирует архив, созданный [exportBackup], в текущий сейф.
     * Файлы перешифровываются мастер-ключом этого устройства.
     * Возвращает количество импортированных файлов.
     */
    fun importBackup(input: InputStream, archivePin: String): Int {
        if (!vaultDir.exists()) vaultDir.mkdirs()

        val magic = ByteArray(BACKUP_MAGIC.size)
        backupReadExact(input, magic)
        if (!magic.contentEquals(BACKUP_MAGIC)) throw IOException("Это не архив «Приватного сейфа»")
        val salt = ByteArray(BACKUP_SALT_LEN)
        backupReadExact(input, salt)
        val iterations = backupReadInt(input)
        if (iterations <= 0 || iterations > 5_000_000) throw IOException("Повреждённый архив")

        val kek = backupKek(archivePin, salt, iterations)

        // Расшифровка — во временный файл: содержимое файлов не держим в памяти.
        val tmp = File(context.cacheDir, "backup_import.tmp")
        try {
            input.use { src ->
                FileOutputStream(tmp).use { dst -> VaultCrypto.decryptStream(src, dst, kek) }
            }

            val items = readIndex().toMutableList()
            var count = 0
            DataInputStream(BufferedInputStream(FileInputStream(tmp))).use { data ->
                val total = backupReadInt(data)
                if (total <= 0 || total > 100_000) throw IOException("Повреждённый архив")
                repeat(total) {
                    val name = backupReadString(data)
                    val mime = backupReadString(data)
                    val size = data.readLong()
                    val addedAt = data.readLong()
                    val blobLen = data.readLong()
                    if (blobLen < 0) throw IOException("Повреждённый архив")

                    val id = UUID.randomUUID().toString()
                    val blob = File(vaultDir, "$id.sv")
                    FileOutputStream(blob).use { out ->
                        VaultCrypto.encryptStream(
                            BoundedInputStream(data, blobLen),
                            out,
                            VaultSession.masterSecretKey(),
                            uuidBytes(id)
                        )
                    }
                    items.add(
                        VaultItem(
                            id = id,
                            displayName = name.ifEmpty { "file_${count + 1}" },
                            mimeType = mime.ifEmpty { "application/octet-stream" },
                            sizeBytes = size,
                            addedAt = addedAt,
                            blobName = blob.name
                        )
                    )
                    count++
                }
            }
            writeIndex(items)
            return count
        } finally {
            tmp.delete()
        }
    }

    private fun backupPayload(items: List<VaultItem>): InputStream {
        val streams = ArrayList<InputStream>(items.size * 2 + 1)
        streams.add(ByteArrayInputStream(backupIntBytes(items.size)))
        for (item in items) {
            streams.add(ByteArrayInputStream(backupItemMeta(item)))
            streams.add(FileInputStream(File(vaultDir, item.blobName)))
        }
        return SequenceInputStream(Collections.enumeration(streams))
    }

    private fun backupItemMeta(item: VaultItem): ByteArray {
        val name = item.displayName.toByteArray(Charsets.UTF_8).copyAtMost(0xFFFF)
        val mime = item.mimeType.toByteArray(Charsets.UTF_8).copyAtMost(0xFFFF)
        val meta = ByteArrayOutputStream()
        backupWriteShort(meta, name.size)
        meta.write(name)
        backupWriteShort(meta, mime.size)
        meta.write(mime)
        backupWriteLong(meta, item.sizeBytes)
        backupWriteLong(meta, item.addedAt)
        backupWriteLong(meta, File(vaultDir, item.blobName).length())
        return meta.toByteArray()
    }

    private fun backupKek(pin: String, salt: ByteArray, iterations: Int): SecretKey {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, VaultCrypto.KEY_LEN * 8)
        val encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        spec.clearPassword()
        return VaultCrypto.secretKeyFrom(encoded)
    }

    private fun ByteArray.copyAtMost(max: Int): ByteArray =
        if (size <= max) this else copyOf(max)

    private fun backupWriteInt(out: OutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF); out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun backupWriteShort(out: OutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun backupWriteLong(out: OutputStream, v: Long) {
        for (i in 7 downTo 0) out.write(((v ushr (8 * i)) and 0xFF).toInt())
    }

    private fun backupIntBytes(v: Int): ByteArray {
        val out = ByteArrayOutputStream(4)
        backupWriteInt(out, v)
        return out.toByteArray()
    }

    private fun backupReadInt(input: InputStream): Int {
        val b = ByteArray(4)
        backupReadExact(input, b)
        return ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    }

    private fun backupReadExact(input: InputStream, buffer: ByteArray) {
        var off = 0
        while (off < buffer.size) {
            val n = input.read(buffer, off, buffer.size - off)
            if (n < 0) throw IOException("Архив оборван")
            off += n
        }
    }

    private fun backupReadString(data: DataInputStream): String {
        val hi = data.read(); val lo = data.read()
        if (lo < 0) throw IOException("Архив оборван")
        val len = ((hi and 0xFF) shl 8) or (lo and 0xFF)
        val bytes = ByteArray(len)
        backupReadExact(data, bytes)
        return String(bytes, Charsets.UTF_8)
    }

    /** Читает не более [remaining] байт из потока данных архива. */
    private class BoundedInputStream(
        private val source: InputStream,
        private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = source.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = source.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n > 0) remaining -= n
            return n
        }
    }

    // ----------------------------------------------------------------- index

    private fun readIndex(): List<VaultItem> {
        if (!indexFile.exists()) return emptyList()
        val masterKey = VaultSession.masterSecretKey()
        val plain = ByteArrayOutputStream()
        indexFile.inputStream().use { input ->
            VaultCrypto.decryptStream(input, plain, masterKey)
        }
        val array = JSONArray(plain.toString("UTF-8"))
        val result = ArrayList<VaultItem>(array.length())
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            result.add(
                VaultItem(
                    id = o.getString("id"),
                    displayName = o.getString("name"),
                    mimeType = o.getString("mime"),
                    sizeBytes = o.getLong("size"),
                    addedAt = o.getLong("added"),
                    blobName = o.getString("blob")
                )
            )
        }
        return result
    }

    private fun writeIndex(items: List<VaultItem>) {
        val array = JSONArray()
        items.forEach {
            val o = JSONObject()
            o.put("id", it.id)
            o.put("name", it.displayName)
            o.put("mime", it.mimeType)
            o.put("size", it.sizeBytes)
            o.put("added", it.addedAt)
            o.put("blob", it.blobName)
            array.put(o)
        }

        val masterKey = VaultSession.masterSecretKey()
        val payload = ByteArrayInputStream(array.toString().toByteArray(Charsets.UTF_8))
        indexTmp.outputStream().use { out ->
            VaultCrypto.encryptStream(payload, out, masterKey, VaultCrypto.randomBytes(16))
        }
        if (!indexTmp.renameTo(indexFile)) {
            indexFile.delete()
            if (!indexTmp.renameTo(indexFile)) throw IOException("Не удалось сохранить индекс")
        }
    }

    // ------------------------------------------------------------------ misc

    private fun deleteSource(uri: Uri): Boolean = try {
        when {
            DocumentsContract.isDocumentUri(context, uri) ->
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            "file".equals(uri.scheme, ignoreCase = true) ->
                uri.path?.let { File(it).delete() } ?: false
            else -> context.contentResolver.delete(uri, null, null) > 0
        }
    } catch (e: Exception) {
        false
    }

    private fun secureDelete(file: File) {
        if (!file.exists()) return
        runCatching {
            FileOutputStream(file, true).use { out ->
                val zeros = ByteArray(8192)
                val length = file.length()
                var written = 0L
                while (written < length) {
                    val chunk = minOf(zeros.size.toLong(), length - written).toInt()
                    out.write(zeros, 0, chunk)
                    written += chunk
                }
                out.fd.sync()
            }
        }
        file.delete()
    }

    private fun queryMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        } catch (_: Exception) {
            // Провайдер может не поддерживать метаданные — это не ошибка.
        }
        return name to size
    }

    private fun uuidBytes(id: String): ByteArray {
        val uuid = UUID.fromString(id)
        val bytes = ByteArray(16)
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        for (i in 0..7) {
            bytes[i] = ((msb ushr (8 * (7 - i))) and 0xFF).toByte()
            bytes[8 + i] = ((lsb ushr (8 * (7 - i))) and 0xFF).toByte()
        }
        return bytes
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var count: Long = 0
            private set

        override fun read(): Int {
            val r = delegate.read()
            if (r >= 0) count++
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val r = delegate.read(b, off, len)
            if (r > 0) count += r
            return r
        }

        override fun close() = delegate.close()
    }

    companion object {
        /** Формат архива сейфа (см. exportBackup). */
        private val BACKUP_MAGIC = "SVBK".toByteArray()
        private val BACKUP_FILE_ID = "SVBKBACKUPFILEID".toByteArray()
        private const val BACKUP_SALT_LEN = 16
        private const val BACKUP_ITERATIONS = 200_000

        fun guessExtension(mime: String): String =
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
    }
}
