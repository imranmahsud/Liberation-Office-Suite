package com.liberation.office.worder

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.liberation.office.core.ContainerKind
import com.liberation.office.core.DocumentIoManager
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.OpenDocumentCodec
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.PdfExportEngine
import com.liberation.office.core.SupportedFormats
import com.liberation.office.core.TextImportCodec
import com.liberation.office.core.RecentDocumentEntry
import com.liberation.office.core.RecentFilesRepository
import com.liberation.office.core.SuiteDocumentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WorderViewModel : ViewModel() {
    var document by mutableStateOf(WordDocumentModel.createBlankA4Portrait())
        private set

    var activeUri by mutableStateOf<Uri?>(null)
        private set

    var activeExtension by mutableStateOf("docx")
        private set

    var caret by mutableStateOf(CaretPosition(0, 0))
    var activeStyle by mutableStateOf(TextRunSpec(""))
    var showFormattingMarks by mutableStateOf(false)
    var statusMessage by mutableStateOf<String?>(null)
    var isDirty by mutableStateOf(false)

    private val undoStack = ArrayDeque<WordDocumentModel>()
    private val redoStack = ArrayDeque<WordDocumentModel>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun newBlankDocument() {
        undoStack.clear()
        redoStack.clear()
        document = WordDocumentModel.createBlankA4Portrait()
        activeUri = null
        activeExtension = "docx"
        caret = CaretPosition(0, 0)
        isDirty = false
    }

    fun loadFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                statusMessage = "Opening document..."
                val name = DocumentIoManager.resolveDisplayName(context, uri)
                val ext = DocumentIoManager.resolveExtension(context, uri).ifBlank { "docx" }
                val loaded = withContext(Dispatchers.IO) {
                    DocumentIoManager.takePersistablePermissionIfPossible(context, uri)
                    val file = DocumentIoManager.copyUriToCacheFile(context, uri)
                    val kind = DocumentIoManager.detectContainerKind(file)
                    when {
                        ext == "odt" -> OpenDocumentCodec.readText(file.readBytes(), name)
                        ext == "html" || ext == "htm" -> TextImportCodec.readHtml(file.readText(Charsets.UTF_8), name)
                        ext == "md" || ext == "markdown" -> TextImportCodec.readMarkdown(file.readText(Charsets.UTF_8), name)
                        kind == ContainerKind.OOXML_ZIP -> DocxCodec.read(OoxmlPackage.openReadOnlyFile(file), name)
                        else -> DocBinaryCodec.readFile(file, name)
                    }
                }
                val native = ext in SupportedFormats.worderNativeWrite
                undoStack.clear()
                redoStack.clear()
                document = loaded
                activeUri = if (native) uri else null
                activeExtension = if (native) ext else "docx"
                caret = CaretPosition(0, 0)
                isDirty = false
                statusMessage = if (native) null else "Imported ${ext.uppercase()} as editable document"
                syncActiveStyle()
                RecentFilesRepository.record(
                    context,
                    RecentDocumentEntry(
                        uriString = uri.toString(),
                        displayName = name,
                        type = SuiteDocumentType.WORDER,
                        extension = ext,
                        pageSummary = "${loaded.pageSetup.preset.name} ${loaded.pageSetup.orientation.name}",
                        lastOpenedEpochMs = System.currentTimeMillis()
                    )
                )
            } catch (t: Throwable) {
                statusMessage = "Open failed: ${t.message}"
            }
        }
    }

    fun saveInPlaceOrInternal(context: Context, targetUri: Uri? = activeUri, formatExt: String = activeExtension) {
        try {
            val bytes = encodeDocument(formatExt)
            val finalUri = if (targetUri != null) {
                DocumentIoManager.writeBytes(context, targetUri, bytes)
                targetUri
            } else {
                val fileName = document.title.substringBeforeLast('.') + ".$formatExt"
                DocumentIoManager.saveInternalFile(context, fileName, bytes)
            }
            activeUri = finalUri
            activeExtension = formatExt
            isDirty = false
            statusMessage = "Saved ${DocumentIoManager.resolveDisplayName(context, finalUri)}"
        } catch (t: Throwable) {
            statusMessage = "Save failed: ${t.message}"
        }
    }

    fun encodeDocument(ext: String): ByteArray = when (ext.lowercase()) {
        "doc", "rtf" -> DocBinaryCodec.writeRtfDoc(document)
        else -> DocxCodec.write(document)
    }

    fun exportPdfBytes(): ByteArray {
        val pages = PaginationEngine.paginate(document)
        return PdfExportEngine.renderPagesToPdfBytes(document.pageSetup, pages.size) { canvas, pageIdx, _, _ ->
            WordPdfRenderer.drawPage(canvas, document, pages[pageIdx], showFormattingMarks = false)
        }
    }

    fun extractPlainText(): String {
        val sb = StringBuilder()
        for (b in document.blocks) {
            when (b) {
                is BlockElement.ParagraphBlock -> {
                    val t = b.fullText().trim()
                    if (t.isNotEmpty()) sb.append(t).append('\n')
                }
                is BlockElement.TableBlock -> {
                    for (r in b.rows) for (c in r.cells) for (p in c.paragraphs) {
                        val t = p.fullText().trim()
                        if (t.isNotEmpty()) sb.append(t).append('\n')
                    }
                }
                else -> {}
            }
        }
        return sb.toString().trim()
    }

    fun currentParagraph(): BlockElement.ParagraphBlock? =
        document.blocks.getOrNull(caret.blockIndex) as? BlockElement.ParagraphBlock

    fun updateActiveParagraphText(newText: String, newCursorOffset: Int) {
        val idx = caret.blockIndex
        val para = document.blocks.getOrNull(idx) as? BlockElement.ParagraphBlock ?: return
        val baseRun = para.runs.firstOrNull() ?: activeStyle
        pushUndo()
        val updatedPara = para.copy(runs = listOf(baseRun.copy(text = newText)))
        document.blocks[idx] = updatedPara
        document = document.copy()
        caret = CaretPosition(idx, newCursorOffset.coerceIn(0, newText.length))
        isDirty = true
    }

    fun insertNewParagraphAtCaret() {
        val idx = caret.blockIndex
        val para = document.blocks.getOrNull(idx) as? BlockElement.ParagraphBlock ?: return
        pushUndo()
        val full = para.fullText()
        val split = caret.charOffset.coerceIn(0, full.length)
        val before = full.substring(0, split)
        val after = full.substring(split)
        val baseRun = para.runs.firstOrNull() ?: activeStyle
        document.blocks[idx] = para.copy(runs = listOf(baseRun.copy(text = before)))
        val nextPara = BlockElement.ParagraphBlock(
            runs = listOf(baseRun.copy(text = after)),
            alignment = para.alignment,
            listKind = para.listKind,
            listLevel = para.listLevel
        )
        document.blocks.add(idx + 1, nextPara)
        document = document.copy()
        caret = CaretPosition(idx + 1, 0)
        isDirty = true
    }

    fun applyRunStyle(
        selStart: Int = 0,
        selEnd: Int = 0,
        transform: (TextRunSpec) -> TextRunSpec
    ) {
        val idx = caret.blockIndex
        val para = document.blocks.getOrNull(idx) as? BlockElement.ParagraphBlock ?: return
        pushUndo()
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        val newRuns = if (start >= end) {
            para.runs.map(transform)
        } else {
            val out = mutableListOf<TextRunSpec>()
            var pos = 0
            for (r in para.runs) {
                val rStart = pos
                val rEnd = pos + r.text.length
                pos = rEnd
                if (rEnd <= start || rStart >= end) {
                    out.add(r)
                } else {
                    val localS = (start - rStart).coerceIn(0, r.text.length)
                    val localE = (end - rStart).coerceIn(0, r.text.length)
                    if (localS > 0) out.add(r.copy(text = r.text.substring(0, localS)))
                    if (localE > localS) out.add(transform(r.copy(text = r.text.substring(localS, localE))))
                    if (localE < r.text.length) out.add(r.copy(text = r.text.substring(localE)))
                }
            }
            out
        }
        document.blocks[idx] = para.copy(runs = newRuns)
        document = document.copy()
        syncActiveStyle()
        isDirty = true
    }

    fun insertImage(bytes: ByteArray, mimeType: String, widthPt: Double, heightPt: Double) {
        pushUndo()
        val insertIdx = (caret.blockIndex + 1).coerceAtMost(document.blocks.size)
        document.blocks.add(
            insertIdx,
            BlockElement.InlineImageBlock(
                imageBytes = bytes,
                mimeType = mimeType,
                widthPt = widthPt,
                heightPt = heightPt
            )
        )
        document.blocks.add(insertIdx + 1, BlockElement.ParagraphBlock())
        document = document.copy()
        caret = CaretPosition(insertIdx + 1, 0)
        isDirty = true
    }

    fun applyParagraphStyle(transform: (BlockElement.ParagraphBlock) -> BlockElement.ParagraphBlock) {
        val idx = caret.blockIndex
        val para = document.blocks.getOrNull(idx) as? BlockElement.ParagraphBlock ?: return
        pushUndo()
        document.blocks[idx] = transform(para)
        document = document.copy()
        isDirty = true
    }

    fun applyHeadingPreset(styleId: ParagraphStyleId) {
        applyParagraphStyle { p ->
            p.copy(
                styleId = styleId,
                runs = p.runs.map {
                    it.copy(
                        fontSizePt = styleId.defaultFontSizePt,
                        bold = styleId.defaultBold
                    )
                }
            )
        }
    }

    fun insertTable(rows: Int, cols: Int) {
        pushUndo()
        val contentW = document.pageSetup.contentWidthPt
        val colW = contentW / cols.coerceAtLeast(1)
        val tableRows = List(rows.coerceAtLeast(1)) { r ->
            BlockElement.TableRowSpec(
                cells = List(cols.coerceAtLeast(1)) { c ->
                    BlockElement.TableCellSpec(
                        paragraphs = listOf(
                            BlockElement.ParagraphBlock(
                                runs = listOf(TextRunSpec(if (r == 0) "Header ${c + 1}" else "", bold = r == 0))
                            )
                        )
                    )
                },
                isHeader = r == 0
            )
        }
        val insertIdx = (caret.blockIndex + 1).coerceAtMost(document.blocks.size)
        document.blocks.add(insertIdx, BlockElement.TableBlock(colWidthsPt = List(cols) { colW }, rows = tableRows))
        document.blocks.add(insertIdx + 1, BlockElement.ParagraphBlock())
        document = document.copy()
        caret = CaretPosition(insertIdx + 1, 0)
        isDirty = true
    }

    fun insertPageBreak() {
        pushUndo()
        val insertIdx = (caret.blockIndex + 1).coerceAtMost(document.blocks.size)
        document.blocks.add(insertIdx, BlockElement.PageBreakBlock())
        document.blocks.add(insertIdx + 1, BlockElement.ParagraphBlock())
        document = document.copy()
        caret = CaretPosition(insertIdx + 1, 0)
        isDirty = true
    }

    fun updatePageSetup(newSetup: PageSetupSpec) {
        pushUndo()
        document = document.copy(pageSetup = newSetup)
        isDirty = true
    }

    fun updateHeaderFooter(hf: HeaderFooterSpec) {
        pushUndo()
        document = document.copy(headerFooter = hf)
        isDirty = true
    }

    fun findAndReplace(findText: String, replaceText: String): Int {
        if (findText.isEmpty()) return 0
        pushUndo()
        var count = 0
        for (i in document.blocks.indices) {
            val b = document.blocks[i]
            if (b is BlockElement.ParagraphBlock && b.fullText().contains(findText, ignoreCase = true)) {
                val updatedRuns = b.runs.map { r ->
                    if (r.text.contains(findText, ignoreCase = true)) {
                        count++
                        r.copy(text = r.text.replace(findText, replaceText, ignoreCase = true))
                    } else r
                }
                document.blocks[i] = b.copy(runs = updatedRuns)
            }
        }
        if (count > 0) {
            document = document.copy()
            isDirty = true
        }
        return count
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(document.deepCopy())
        document = prev
        syncActiveStyle()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(document.deepCopy())
        document = next
        syncActiveStyle()
    }

    private fun pushUndo() {
        if (undoStack.size >= 50) undoStack.removeFirst()
        undoStack.addLast(document.deepCopy())
        redoStack.clear()
    }

    private fun syncActiveStyle() {
        val p = currentParagraph()
        activeStyle = p?.runs?.firstOrNull() ?: TextRunSpec("")
    }
}
