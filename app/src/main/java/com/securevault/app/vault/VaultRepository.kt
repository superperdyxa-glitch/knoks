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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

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
        fun guessExtension(mime: String): String =
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
    }
}
