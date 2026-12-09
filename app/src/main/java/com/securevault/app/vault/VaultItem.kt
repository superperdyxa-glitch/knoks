package com.securevault.app.vault

/**
 * Запись шифрованного индекса хранилища.
 * [sizeBytes] — размер ИСХОДНОГО (открытого) файла, а не контейнера.
 */
data class VaultItem(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val addedAt: Long,
    val blobName: String
)
