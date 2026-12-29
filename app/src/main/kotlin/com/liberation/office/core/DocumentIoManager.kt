package com.liberation.office.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

enum class ContainerKind {
    OOXML_ZIP,
    OLE2_BINARY,
    RTF,
    TEXT
}

object DocumentIoManager {

    fun getDocumentsDir(context: Context): File {
        val dir = File(context.filesDir, "documents")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getExportsDir(context: Context): File {
        val dir = File(context.cacheDir, "exports")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun copyUriToCacheFile(context: Context, uri: Uri): File {
        if (uri.scheme == "file") {
            val path = uri.path ?: error("Invalid file URI")
            val f = File(path)
            if (f.exists()) return f
        }
        val name = resolveDisplayName(context, uri).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val cacheDir = File(context.cacheDir, "opened").apply { if (!exists()) mkdirs() }
        val outFile = File(cacheDir, "${System.currentTimeMillis()}_$name")
        val buf = ByteArray(65536)
        context.contentResolver.openInputStream(uri)?.use { ins ->
            FileOutputStream(outFile).use { outs ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    outs.write(buf, 0, n)
                }
                outs.flush()
            }
        } ?: error("Unable to open URI for reading: $uri")
        return outFile
    }

    fun detectContainerKind(file: File): ContainerKind {
        val hdr = ByteArray(8)
        val count = FileInputStream(file).use { it.read(hdr) }
        if (count >= 4 && hdr[0] == 0x50.toByte() && hdr[1] == 0x4B.toByte()) {
            return ContainerKind.OOXML_ZIP
        }
        if (count >= 4 &&
            hdr[0] == 0xD0.toByte() && hdr[1] == 0xCF.toByte() &&
            hdr[2] == 0x11.toByte() && hdr[3] == 0xE0.toByte()
        ) {
            return ContainerKind.OLE2_BINARY
        }
        if (count >= 5 && hdr.decodeToString(0, 5) == "{\\rtf") {
            return ContainerKind.RTF
        }
        return ContainerKind.TEXT
    }

    fun readBytes(context: Context, uri: Uri): ByteArray {
        if (uri.scheme == "file") {
            val path = uri.path ?: error("Invalid file URI")
            return File(path).readBytes()
        }
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Unable to open URI for reading: $uri")
    }

    fun writeBytes(context: Context, uri: Uri, bytes: ByteArray) {
        if (uri.scheme == "file") {
            val path = uri.path ?: error("Invalid file URI")
            File(path).apply {
                parentFile?.mkdirs()
                writeBytes(bytes)
            }
            return
        }
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: error("Unable to open URI for writing: $uri")
    }

    fun saveInternalFile(context: Context, fileName: String, bytes: ByteArray): Uri {
        val target = File(getDocumentsDir(context), fileName)
        target.writeBytes(bytes)
        return Uri.fromFile(target)
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") {
            return File(uri.path ?: "Document").name
        }
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Document"
    }

    fun resolveExtension(context: Context, uri: Uri): String {
        val name = resolveDisplayName(context, uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) return ext
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        return when {
            mime.contains("opendocument.text") -> "odt"
            mime.contains("opendocument.spreadsheet") -> "ods"
            mime.contains("opendocument.presentation") -> "odp"
            mime.contains("spreadsheetml.template") -> "xltx"
            mime.contains("spreadsheetml") -> "xlsx"
            mime.contains("ms-excel.sheet.macro") -> "xlsm"
            mime.contains("ms-excel") -> "xls"
            mime.contains("csv") -> "csv"
            mime.contains("tab-separated") -> "tsv"
            mime.contains("wordprocessingml.template") -> "dotx"
            mime.contains("wordprocessingml") -> "docx"
            mime.contains("ms-word.document.macro") -> "docm"
            mime.contains("msword") -> "doc"
            mime.contains("rtf") -> "rtf"
            mime.contains("presentationml.slideshow") -> "ppsx"
            mime.contains("presentationml.template") -> "potx"
            mime.contains("presentationml") -> "pptx"
            mime.contains("ms-powerpoint") -> "ppt"
            mime.contains("text/html") -> "html"
            mime.contains("markdown") -> "md"
            mime == "text/plain" -> "txt"
            mime.contains("pdf") -> "pdf"
            else -> ""
        }
    }

    fun shareFile(context: Context, fileName: String, mimeType: String, bytes: ByteArray) {
        val outFile = File(getExportsDir(context), fileName)
        outFile.writeBytes(bytes)
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share $fileName"))
    }

    fun takePersistablePermissionIfPossible(context: Context, uri: Uri) {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Throwable) {
            }
        }
    }
}
