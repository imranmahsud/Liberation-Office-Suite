package com.liberation.office.core

import java.io.File
import java.util.zip.ZipFile

/**
 * Lazy image reference backed either by an in-memory ByteArray or a read-only
 * entry inside a ZIP/OOXML file on disk, avoiding eager heap allocation for large decks.
 */
sealed class ImageSource {
    abstract val cacheKey: String
    abstract fun readBytes(): ByteArray?

    data class Bytes(
        val data: ByteArray,
        override val cacheKey: String = "mem_${data.size}_${data.contentHashCode()}"
    ) : ImageSource() {
        override fun readBytes(): ByteArray = data
        override fun equals(other: Any?): Boolean =
            this === other || (other is Bytes && cacheKey == other.cacheKey)
        override fun hashCode(): Int = cacheKey.hashCode()
    }

    data class ZipRef(
        val zipFile: File,
        val entryPath: String
    ) : ImageSource() {
        override val cacheKey: String = "zip_${zipFile.absolutePath}_$entryPath"
        override fun readBytes(): ByteArray? = try {
            ZipFile(zipFile, ZipFile.OPEN_READ).use { zf ->
                val entry = zf.getEntry(entryPath) ?: return null
                zf.getInputStream(entry).use { it.readBytes() }
            }
        } catch (_: Throwable) {
            null
        }
    }
}
