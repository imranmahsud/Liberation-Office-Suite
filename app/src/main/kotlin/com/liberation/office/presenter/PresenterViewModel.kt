package com.liberation.office.presenter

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
import com.liberation.office.core.RecentDocumentEntry
import com.liberation.office.core.RecentFilesRepository
import com.liberation.office.core.SuiteDocumentType
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PresenterViewModel : ViewModel() {
    var deck by mutableStateOf(PresentationDeck.createBlankA4Landscape())
        private set

    var activeUri by mutableStateOf<Uri?>(null)
        private set

    var activeExtension by mutableStateOf("pptx")
        private set

    private var originalBinaryBytes: ByteArray? = null

    var selectedElementId by mutableStateOf<String?>(null)
    var isSlideshowActive by mutableStateOf(false)
    var statusMessage by mutableStateOf<String?>(null)
    var isDirty by mutableStateOf(false)

    private val undoStack = ArrayDeque<PresentationDeck>()
    private val redoStack = ArrayDeque<PresentationDeck>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun extractPlainText(): String {
        val sb = StringBuilder()
        for (slide in deck.slides) {
            for (el in slide.elements) {
                when (el) {
                    is SlideElement.ShapeElement -> {
                        val t = el.fullText().trim()
                        if (t.isNotEmpty()) sb.append(t).append('\n')
                    }
                    is SlideElement.TableElement -> {
                        for (row in el.rows) {
                            val t = row.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\t")
                            if (t.isNotEmpty()) sb.append(t).append('\n')
                        }
                    }
                    is SlideElement.ChartElement -> {
                        val t = el.plainTextSummary()
                        if (t.isNotEmpty()) sb.append(t).append('\n')
                    }
                    else -> {}
                }
            }
            val notes = slide.speakerNotes.trim()
            if (notes.isNotEmpty()) sb.append(notes).append('\n')
        }
        return sb.toString().trim()
    }

    fun newBlankDeck() {
        undoStack.clear()
        redoStack.clear()
        deck = PresentationDeck.createBlankA4Landscape()
        activeUri = null
        activeExtension = "pptx"
        originalBinaryBytes = null
        selectedElementId = null
        isDirty = false
    }

    fun loadFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                statusMessage = "Opening presentation..."
                val name = DocumentIoManager.resolveDisplayName(context, uri)
                val ext = DocumentIoManager.resolveExtension(context, uri).ifBlank { "pptx" }
                val (loaded, binBytes) = withContext(Dispatchers.IO) {
                    DocumentIoManager.takePersistablePermissionIfPossible(context, uri)
                    val file = DocumentIoManager.copyUriToCacheFile(context, uri)
                    val kind = DocumentIoManager.detectContainerKind(file)
                    if (ext == "odp") {
                        OpenDocumentCodec.readPresentation(file.readBytes(), name) to null
                    } else if (kind == ContainerKind.OLE2_BINARY) {
                        val b = if (file.length() <= 25_000_000L) file.readBytes() else null
                        PptBinaryCodec.readFile(file, name) to b
                    } else {
                        PptxCodec.read(OoxmlPackage.openReadOnlyFile(file), name) to null
                    }
                }
                val native = ext in SupportedFormats.presenterNativeWrite
                originalBinaryBytes = binBytes
                undoStack.clear()
                redoStack.clear()
                deck = loaded
                activeUri = if (native) uri else null
                activeExtension = if (native) ext else "pptx"
                selectedElementId = null
                isDirty = false
                statusMessage = if (native) null else "Imported ${ext.uppercase()} as editable presentation"
                RecentFilesRepository.record(
                    context,
                    RecentDocumentEntry(
                        uriString = uri.toString(),
                        displayName = name,
                        type = SuiteDocumentType.PRESENTER,
                        extension = ext,
                        pageSummary = "${loaded.slideSetup.preset.name} ${loaded.slideSetup.orientation.name}",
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
            val bytes = encodeDeck(formatExt)
            val finalUri = if (targetUri != null) {
                DocumentIoManager.writeBytes(context, targetUri, bytes)
                targetUri
            } else {
                val fileName = deck.title.substringBeforeLast('.') + ".$formatExt"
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

    fun encodeDeck(ext: String): ByteArray = when (ext.lowercase()) {
        "ppt" -> PptBinaryCodec.writeOrUpdate(deck, originalBinaryBytes)
        else -> PptxCodec.write(deck)
    }

    fun exportPdfBytes(): ByteArray {
        return PdfExportEngine.renderPagesToPdfBytes(deck.slideSetup, deck.slides.size) { canvas, pageIdx, _, _ ->
            SlidePdfRenderer.drawSlide(canvas, deck.slides[pageIdx], deck.slideSetup)
        }
    }

    fun selectSlide(index: Int) {
        if (index in deck.slides.indices) {
            deck = deck.copy(activeSlideIndex = index)
            selectedElementId = null
        }
    }

    fun nextSlide() {
        if (deck.activeSlideIndex < deck.slides.lastIndex) {
            selectSlide(deck.activeSlideIndex + 1)
        }
    }

    fun previousSlide() {
        if (deck.activeSlideIndex > 0) {
            selectSlide(deck.activeSlideIndex - 1)
        }
    }

    fun addSlide(template: String = "Title + Content") {
        pushUndo()
        val w = deck.slideSetup.widthPt
        val h = deck.slideSetup.heightPt
        val elements: MutableList<SlideElement> = when (template) {
            "Blank" -> mutableListOf()
            "Two Column" -> mutableListOf(
                SlideElement.ShapeElement(
                    xPt = 48.0, yPt = 36.0, widthPt = w - 96.0, heightPt = 58.0,
                    shapeKind = ShapeKind.TEXT_BOX, isTextBox = true,
                    paragraphs = listOf(SlideTextParagraph(listOf(TextRunSpec("Slide Title", fontSizePt = 28f, bold = true))))
                ),
                SlideElement.ShapeElement(
                    xPt = 48.0, yPt = 112.0, widthPt = (w - 116.0) / 2.0, heightPt = h - 160.0,
                    shapeKind = ShapeKind.ROUNDED_RECT, fillColorArgb = 0xFFF1F5F9.toInt(), strokeColorArgb = 0xFFCBD5E1.toInt(),
                    paragraphs = listOf(SlideTextParagraph(listOf(TextRunSpec("Left column content", fontSizePt = 16f))))
                ),
                SlideElement.ShapeElement(
                    xPt = 68.0 + (w - 116.0) / 2.0, yPt = 112.0, widthPt = (w - 116.0) / 2.0, heightPt = h - 160.0,
                    shapeKind = ShapeKind.ROUNDED_RECT, fillColorArgb = 0xFFF1F5F9.toInt(), strokeColorArgb = 0xFFCBD5E1.toInt(),
                    paragraphs = listOf(SlideTextParagraph(listOf(TextRunSpec("Right column content", fontSizePt = 16f))))
                )
            )
            else -> mutableListOf(
                SlideElement.ShapeElement(
                    xPt = 48.0, yPt = 40.0, widthPt = w - 96.0, heightPt = 64.0,
                    shapeKind = ShapeKind.TEXT_BOX, isTextBox = true,
                    paragraphs = listOf(SlideTextParagraph(listOf(TextRunSpec("Slide Title", fontSizePt = 28f, bold = true))))
                ),
                SlideElement.ShapeElement(
                    xPt = 48.0, yPt = 120.0, widthPt = w - 96.0, heightPt = h - 170.0,
                    shapeKind = ShapeKind.TEXT_BOX, isTextBox = true,
                    paragraphs = listOf(SlideTextParagraph(listOf(TextRunSpec("• Add bullet points here", fontSizePt = 18f))))
                )
            )
        }
        val insertAt = (deck.activeSlideIndex + 1).coerceAtMost(deck.slides.size)
        deck.slides.add(insertAt, SlideModel(elements = elements))
        deck = deck.copy(activeSlideIndex = insertAt)
        selectedElementId = null
        isDirty = true
    }

    fun duplicateActiveSlide() {
        pushUndo()
        val copy = deck.activeSlide.deepCopy().copy(id = java.util.UUID.randomUUID().toString(), originalSlideXmlPath = null)
        val insertAt = deck.activeSlideIndex + 1
        deck.slides.add(insertAt, copy)
        deck = deck.copy(activeSlideIndex = insertAt)
        isDirty = true
    }

    fun deleteActiveSlide() {
        if (deck.slides.size <= 1) return
        pushUndo()
        val idx = deck.activeSlideIndex
        deck.slides.removeAt(idx)
        deck = deck.copy(activeSlideIndex = idx.coerceAtMost(deck.slides.lastIndex))
        selectedElementId = null
        isDirty = true
    }

    fun addShape(kind: ShapeKind) {
        pushUndo()
        val isBox = kind == ShapeKind.TEXT_BOX
        val shape = SlideElement.ShapeElement(
            xPt = 140.0,
            yPt = 140.0,
            widthPt = 220.0,
            heightPt = if (isBox) 70.0 else 130.0,
            shapeKind = kind,
            fillColorArgb = if (isBox) null else deck.theme.accent1,
            strokeColorArgb = if (isBox) null else deck.theme.dk2,
            isTextBox = isBox,
            paragraphs = listOf(
                SlideTextParagraph(
                    runs = listOf(
                        TextRunSpec(
                            text = if (isBox) "New Text Box" else kind.label,
                            fontSizePt = 18f,
                            bold = !isBox,
                            colorArgb = if (isBox) 0xFF0F172A.toInt() else 0xFFFFFFFF.toInt()
                        )
                    ),
                    alignment = TextAlignMode.CENTER
                )
            )
        )
        deck.activeSlide.elements.add(shape)
        selectedElementId = shape.id
        deck = deck.copy()
        isDirty = true
    }

    fun addTable(rows: Int = 3, cols: Int = 3) {
        pushUndo()
        val data = List(rows) { r -> List(cols) { c -> if (r == 0) "Header ${c + 1}" else "Item" } }
        val tbl = SlideElement.TableElement(
            xPt = 90.0,
            yPt = 150.0,
            widthPt = 520.0,
            heightPt = 200.0,
            rows = data
        )
        deck.activeSlide.elements.add(tbl)
        selectedElementId = tbl.id
        deck = deck.copy()
        isDirty = true
    }

    fun selectedElement(): SlideElement? =
        deck.activeSlide.elements.firstOrNull { it.id == selectedElementId }

    fun moveSelectedElement(dxPt: Double, dyPt: Double) {
        val id = selectedElementId ?: return
        val els = deck.activeSlide.elements
        val idx = els.indexOfFirst { it.id == id }
        if (idx < 0) return
        val el = els[idx]
        els[idx] = when (el) {
            is SlideElement.ShapeElement -> el.copy(xPt = el.xPt + dxPt, yPt = el.yPt + dyPt)
            is SlideElement.ImageElement -> el.copy(xPt = el.xPt + dxPt, yPt = el.yPt + dyPt)
            is SlideElement.TableElement -> el.copy(xPt = el.xPt + dxPt, yPt = el.yPt + dyPt)
            is SlideElement.ChartElement -> el.copy(xPt = el.xPt + dxPt, yPt = el.yPt + dyPt)
        }
        deck = deck.copy()
        isDirty = true
    }

    fun resizeSelectedElement(dwPt: Double, dhPt: Double) {
        val id = selectedElementId ?: return
        pushUndo()
        val els = deck.activeSlide.elements
        val idx = els.indexOfFirst { it.id == id }
        if (idx < 0) return
        val el = els[idx]
        els[idx] = when (el) {
            is SlideElement.ShapeElement -> el.copy(
                widthPt = (el.widthPt + dwPt).coerceAtLeast(24.0),
                heightPt = (el.heightPt + dhPt).coerceAtLeast(20.0)
            )
            is SlideElement.ImageElement -> el.copy(
                widthPt = (el.widthPt + dwPt).coerceAtLeast(24.0),
                heightPt = (el.heightPt + dhPt).coerceAtLeast(20.0)
            )
            is SlideElement.TableElement -> el.copy(
                widthPt = (el.widthPt + dwPt).coerceAtLeast(80.0),
                heightPt = (el.heightPt + dhPt).coerceAtLeast(40.0)
            )
            is SlideElement.ChartElement -> el.copy(
                widthPt = (el.widthPt + dwPt).coerceAtLeast(80.0),
                heightPt = (el.heightPt + dhPt).coerceAtLeast(60.0)
            )
        }
        deck = deck.copy()
        isDirty = true
    }

    fun updateSelectedShapeText(newText: String) {
        val id = selectedElementId ?: return
        val els = deck.activeSlide.elements
        val idx = els.indexOfFirst { it.id == id }
        val shape = els.getOrNull(idx) as? SlideElement.ShapeElement ?: return
        pushUndo()
        val baseRun = shape.paragraphs.firstOrNull()?.runs?.firstOrNull() ?: TextRunSpec("", fontSizePt = 18f)
        val baseAlign = shape.paragraphs.firstOrNull()?.alignment ?: TextAlignMode.LEFT
        els[idx] = shape.copy(
            paragraphs = newText.lines().map { line ->
                SlideTextParagraph(listOf(baseRun.copy(text = line)), alignment = baseAlign)
            }
        )
        deck = deck.copy()
        isDirty = true
    }

    fun updateSelectedShapeFill(argb: Int) {
        val id = selectedElementId ?: return
        val els = deck.activeSlide.elements
        val idx = els.indexOfFirst { it.id == id }
        val shape = els.getOrNull(idx) as? SlideElement.ShapeElement ?: return
        pushUndo()
        els[idx] = shape.copy(fillColorArgb = argb)
        deck = deck.copy()
        isDirty = true
    }

    fun deleteSelectedElement() {
        val id = selectedElementId ?: return
        pushUndo()
        deck.activeSlide.elements.removeAll { it.id == id }
        selectedElementId = null
        deck = deck.copy()
        isDirty = true
    }

    fun addImage(bytes: ByteArray, mimeType: String, widthPt: Double, heightPt: Double) {
        pushUndo()
        val img = SlideElement.ImageElement(
            xPt = 120.0,
            yPt = 100.0,
            widthPt = widthPt,
            heightPt = heightPt,
            imageBytes = bytes,
            mimeType = mimeType
        )
        deck.activeSlide.elements.add(img)
        selectedElementId = img.id
        deck = deck.copy()
        isDirty = true
    }

    fun bringSelectedToFront() {
        val id = selectedElementId ?: return
        val els = deck.activeSlide.elements
        val idx = els.indexOfFirst { it.id == id }
        if (idx in 0 until els.lastIndex) {
            pushUndo()
            val el = els.removeAt(idx)
            els.add(el)
            deck = deck.copy()
            isDirty = true
        }
    }

    fun sendSelectedToBack() {
        val id = selectedElementId ?: return
        val els = deck.activeSlide.elements
        val idx = els.indexOfFirst { it.id == id }
        if (idx > 0) {
            pushUndo()
            val el = els.removeAt(idx)
            els.add(0, el)
            deck = deck.copy()
            isDirty = true
        }
    }

    fun updateSlideBackground(bg: SlideBackgroundSpec) {
        pushUndo()
        deck.slides[deck.activeSlideIndex] = deck.activeSlide.copy(background = bg)
        deck = deck.copy()
        isDirty = true
    }

    fun updateSlideTransition(t: SlideTransitionSpec) {
        pushUndo()
        deck.slides[deck.activeSlideIndex] = deck.activeSlide.copy(transition = t)
        deck = deck.copy()
        isDirty = true
    }

    fun updateSpeakerNotes(notes: String) {
        deck.slides[deck.activeSlideIndex] = deck.activeSlide.copy(speakerNotes = notes)
        deck = deck.copy()
        isDirty = true
    }

    fun updateSlideSetup(newSetup: PageSetupSpec) {
        pushUndo()
        deck = deck.copy(slideSetup = newSetup)
        isDirty = true
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(deck.deepCopy())
        deck = prev
        selectedElementId = null
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(deck.deepCopy())
        deck = next
        selectedElementId = null
    }

    private fun pushUndo() {
        if (undoStack.size >= 50) undoStack.removeFirst()
        undoStack.addLast(deck.deepCopy())
        redoStack.clear()
    }
}
