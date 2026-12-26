package com.liberation.office.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Lossless OOXML ZIP package container supporting both in-memory bytes and
 * disk-backed read-only ZipFile streaming (for multi-hundred-MB .pptx/.xlsx/.docx files).
 * Untouched parts (themes, masters, charts, media) are preserved byte-for-byte on write.
 */
class OoxmlPackage(
    private val entries: LinkedHashMap<String, ByteArray> = linkedMapOf(),
    private val backingZipFile: File? = null,
    private val diskEntryIndex: LinkedHashMap<String, String> = linkedMapOf(),
    private val removedEntries: MutableSet<String> = mutableSetOf()
) {
    fun contains(path: String): Boolean {
        val norm = normalizePath(path)
        if (norm in removedEntries) return false
        return entries.containsKey(norm) || diskEntryIndex.containsKey(norm)
    }

    fun getBytes(path: String): ByteArray? {
        val norm = normalizePath(path)
        if (norm in removedEntries) return null
        entries[norm]?.let { return it }
        val zipPath = diskEntryIndex[norm] ?: return null
        val file = backingZipFile ?: return null
        return try {
            ZipFile(file, ZipFile.OPEN_READ).use { zf ->
                val e = zf.getEntry(zipPath) ?: return null
                zf.getInputStream(e).use { it.readBytes() }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun getImageSource(path: String): ImageSource? {
        val norm = normalizePath(path)
        if (norm in removedEntries) return null
        entries[norm]?.let { return ImageSource.Bytes(it, "mem_${norm}_${it.size}_${it.contentHashCode()}") }
        val zipPath = diskEntryIndex[norm] ?: return null
        val file = backingZipFile ?: return null
        return ImageSource.ZipRef(file, zipPath)
    }

    fun getText(path: String): String? = getBytes(path)?.toString(Charsets.UTF_8)

    fun putBytes(path: String, bytes: ByteArray) {
        val norm = normalizePath(path)
        removedEntries.remove(norm)
        entries[norm] = bytes
    }

    fun putText(path: String, text: String) {
        putBytes(path, text.toByteArray(Charsets.UTF_8))
    }

    fun remove(path: String) {
        val norm = normalizePath(path)
        entries.remove(norm)
        removedEntries.add(norm)
    }

    fun listPaths(prefix: String = ""): List<String> {
        val norm = normalizePath(prefix)
        val all = linkedSetOf<String>()
        for (k in diskEntryIndex.keys) {
            if (k !in removedEntries) all.add(k)
        }
        for (k in entries.keys) {
            if (k !in removedEntries) all.add(k)
        }
        return if (norm.isEmpty()) all.toList() else all.filter { it.startsWith(norm) }
    }

    fun writeTo(output: OutputStream) {
        val zos = ZipOutputStream(output)
        val written = mutableSetOf<String>()

        if (backingZipFile != null && backingZipFile.exists()) {
            ZipFile(backingZipFile, ZipFile.OPEN_READ).use { zf ->
                val buf = ByteArray(16384)
                for ((norm, rawZipName) in diskEntryIndex) {
                    if (norm in removedEntries) continue
                    written.add(norm)
                    zos.putNextEntry(ZipEntry(norm))
                    val edited = entries[norm]
                    if (edited != null) {
                        zos.write(edited)
                    } else {
                        val e = zf.getEntry(rawZipName)
                        if (e != null) {
                            zf.getInputStream(e).use { ins ->
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    zos.write(buf, 0, n)
                                }
                            }
                        }
                    }
                    zos.closeEntry()
                }
            }
        }

        for ((name, data) in entries) {
            if (name in removedEntries || name in written) continue
            zos.putNextEntry(ZipEntry(name))
            zos.write(data)
            zos.closeEntry()
        }
        zos.finish()
        zos.flush()
    }

    fun toByteArray(): ByteArray {
        val baos = ByteArrayOutputStream()
        writeTo(baos)
        return baos.toByteArray()
    }

    companion object {
        fun normalizePath(path: String): String =
            path.replace('\\', '/').trimStart('/')

        fun openReadOnlyFile(file: File): OoxmlPackage {
            val index = linkedMapOf<String, String>()
            ZipFile(file, ZipFile.OPEN_READ).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val entry = en.nextElement()
                    if (!entry.isDirectory) {
                        index[normalizePath(entry.name)] = entry.name
                    }
                }
            }
            return OoxmlPackage(backingZipFile = file, diskEntryIndex = index)
        }

        fun readFrom(input: InputStream): OoxmlPackage {
            val map = linkedMapOf<String, ByteArray>()
            val zis = ZipInputStream(input)
            var entry = zis.nextEntry
            val buffer = ByteArray(8192)
            while (entry != null) {
                if (!entry.isDirectory) {
                    val baos = ByteArrayOutputStream()
                    while (true) {
                        val count = zis.read(buffer)
                        if (count <= 0) break
                        baos.write(buffer, 0, count)
                    }
                    map[normalizePath(entry.name)] = baos.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
            return OoxmlPackage(entries = map)
        }

        fun readFromBytes(bytes: ByteArray): OoxmlPackage =
            readFrom(ByteArrayInputStream(bytes))
    }
}
