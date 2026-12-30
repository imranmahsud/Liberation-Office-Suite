package com.liberation.office.tabulator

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import kotlin.math.ceil

enum class TabulatorViewMode {
    A4_PAGE_LAYOUT,
    CONTINUOUS_GRID
}

class TabulatorViewModel : ViewModel() {
    var workbook by mutableStateOf(WorkbookModel.createBlankA4Portrait())
        private set

    var activeUri by mutableStateOf<Uri?>(null)
        private set

    var activeExtension by mutableStateOf("xlsx")
        private set

    var viewMode by mutableStateOf(TabulatorViewMode.CONTINUOUS_GRID)
    var selStart by mutableStateOf(CellCoord(0, 0))
    var selEnd by mutableStateOf(CellCoord(0, 0))
    var formulaBarText by mutableStateOf("")
    var activeFilterSummary by mutableStateOf<String?>(null)
    var statusMessage by mutableStateOf<String?>(null)
    var errorDialogMessage by mutableStateOf<String?>(null)
    var isDirty by mutableStateOf(false)

    private val undoStack = ArrayDeque<WorkbookModel>()
    private val redoStack = ArrayDeque<WorkbookModel>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    init {
        syncFormulaBar()
    }

    fun extractPlainText(): String {
        val sb = StringBuilder()
        for (s in workbook.sheets) {
            if (s.isHidden) continue
            val rows = s.cells.entries
                .filter { it.value.evaluated.asDisplayString().isNotBlank() }
                .groupBy { it.key.row }
                .toSortedMap()
            if (rows.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            for ((_, cells) in rows) {
                sb.append(cells.sortedBy { it.key.col }.joinToString("\t") { it.value.evaluated.asDisplayString().trim() }).append('\n')
            }
        }
        return sb.toString().trim()
    }

    fun newBlankWorkbook() {
        undoStack.clear()
        redoStack.clear()
        workbook = WorkbookModel.createBlankA4Portrait()
        activeUri = null
        activeExtension = "xlsx"
        selStart = CellCoord(0, 0)
        selEnd = CellCoord(0, 0)
        activeFilterSummary = null
        isDirty = false
        syncFormulaBar()
    }

    fun loadFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                statusMessage = "Opening workbook..."
                val name = DocumentIoManager.resolveDisplayName(context, uri)
                val ext = DocumentIoManager.resolveExtension(context, uri).ifBlank { "xlsx" }
                val loaded = withContext(Dispatchers.IO) {
                    DocumentIoManager.takePersistablePermissionIfPossible(context, uri)
                    val file = DocumentIoManager.copyUriToCacheFile(context, uri)
                    val kind = DocumentIoManager.detectContainerKind(file)
                    when {
                        ext == "ods" -> OpenDocumentCodec.readSpreadsheet(file.readBytes(), name)
                        kind == ContainerKind.OOXML_ZIP -> XlsxCodec.read(OoxmlPackage.openReadOnlyFile(file), name)
                        kind == ContainerKind.OLE2_BINARY || ext == "xls" -> XlsBinaryCodec.read(file.readBytes(), name)
                        else -> CsvCodec.read(file.readBytes(), name)
                    }
                }
                val native = ext in SupportedFormats.tabulatorNativeWrite
                undoStack.clear()
                redoStack.clear()
                workbook = loaded
                activeUri = if (native) uri else null
                activeExtension = if (native) ext else "xlsx"
                selStart = CellCoord(0, 0)
                selEnd = CellCoord(0, 0)
                activeFilterSummary = null
                isDirty = false
                statusMessage = if (native) null else "Imported ${ext.uppercase()} as editable workbook"
                syncFormulaBar()
                RecentFilesRepository.record(
                    context,
                    RecentDocumentEntry(
                        uriString = uri.toString(),
                        displayName = name,
                        type = SuiteDocumentType.TABULATOR,
                        extension = ext,
                        pageSummary = "${loaded.activeSheet.printSetup.pageSetup.preset.name} ${loaded.activeSheet.printSetup.pageSetup.orientation.name}",
                        lastOpenedEpochMs = System.currentTimeMillis()
                    )
                )
            } catch (t: Throwable) {
                statusMessage = null
                errorDialogMessage = "${t::class.java.simpleName}: ${t.message ?: "Unable to read workbook"}"
            }
        }
    }

    fun saveInPlaceOrInternal(context: Context, targetUri: Uri? = activeUri, formatExt: String = activeExtension) {
        try {
            val bytes = encodeWorkbook(formatExt)
            val finalUri = if (targetUri != null) {
                DocumentIoManager.writeBytes(context, targetUri, bytes)
                targetUri
            } else {
                val fileName = workbook.title.substringBeforeLast('.') + ".$formatExt"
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

    fun encodeWorkbook(ext: String): ByteArray = when (ext.lowercase()) {
        "xls" -> XlsBinaryCodec.write(workbook)
        "csv" -> CsvCodec.write(workbook)
        else -> XlsxCodec.write(workbook)
    }

    fun exportPdfBytes(): ByteArray {
        val sheet = workbook.activeSheet
        val pageSetup = sheet.printSetup.pageSetup
        val pages = SheetPaginator.paginateSheet(sheet)
        return PdfExportEngine.renderPagesToPdfBytes(pageSetup, pages.size) { canvas, pageIdx, _, _ ->
            val pInfo = pages[pageIdx]
            SheetPdfRenderer.drawSheetPage(canvas, sheet, pInfo)
        }
    }

    fun selectCell(coord: CellCoord, extendRange: Boolean = false) {
        if (extendRange) {
            selEnd = coord
        } else {
            selStart = coord
            selEnd = coord
        }
        syncFormulaBar()
    }

    fun commitCellInput(raw: String) {
        pushUndo()
        val sheet = workbook.activeSheet
        val existingStyle = sheet.cells[selStart]?.style ?: CellStyleSpec()
        val parsed = FormulaEngine.parseRawInputToCell(raw, existingStyle)
        if (raw.isEmpty() && existingStyle == CellStyleSpec()) {
            sheet.cells.remove(selStart)
        } else {
            sheet.cells[selStart] = parsed
        }
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
        syncFormulaBar()
    }

    fun applyStyleToSelection(transform: (CellStyleSpec) -> CellStyleSpec) {
        pushUndo()
        val sheet = workbook.activeSheet
        val r1 = minOf(selStart.row, selEnd.row)
        val r2 = maxOf(selStart.row, selEnd.row)
        val c1 = minOf(selStart.col, selEnd.col)
        val c2 = maxOf(selStart.col, selEnd.col)
        for (r in r1..r2) {
            for (c in c1..c2) {
                val coord = CellCoord(r, c)
                val existing = sheet.cells[coord] ?: CellData()
                sheet.cells[coord] = existing.copy(style = transform(existing.style))
            }
        }
        workbook = workbook.copy()
        isDirty = true
    }

    fun toggleMergeSelection() {
        val r1 = minOf(selStart.row, selEnd.row)
        val r2 = maxOf(selStart.row, selEnd.row)
        val c1 = minOf(selStart.col, selEnd.col)
        val c2 = maxOf(selStart.col, selEnd.col)
        if (r1 == r2 && c1 == c2) return
        pushUndo()
        val sheet = workbook.activeSheet
        val existing = sheet.mergedRanges.indexOfFirst {
            it.startRow == r1 && it.endRow == r2 && it.startCol == c1 && it.endCol == c2
        }
        if (existing >= 0) {
            sheet.mergedRanges.removeAt(existing)
        } else {
            sheet.mergedRanges.removeAll { it.contains(r1, c1) || it.contains(r2, c2) }
            sheet.mergedRanges.add(MergedRange(r1, c1, r2, c2))
        }
        workbook = workbook.copy()
        isDirty = true
    }

    fun autoFillDown() {
        val r1 = minOf(selStart.row, selEnd.row)
        val r2 = maxOf(selStart.row, selEnd.row)
        val c1 = minOf(selStart.col, selEnd.col)
        val c2 = maxOf(selStart.col, selEnd.col)
        if (r2 <= r1) return
        pushUndo()
        val sheet = workbook.activeSheet
        for (c in c1..c2) {
            val src = sheet.cells[CellCoord(r1, c)] ?: continue
            for (r in (r1 + 1)..r2) {
                val dRow = r - r1
                val newCell = if (!src.formula.isNullOrBlank()) {
                    val shifted = FormulaEngine.shiftFormula(src.formula, dRow, 0)
                    CellData(rawInput = "=$shifted", formula = shifted, style = src.style)
                } else if (src.evaluated is CellValue.NumberVal) {
                    val n = src.evaluated.value + dRow
                    val txt = if (n == n.toLong().toDouble()) n.toLong().toString() else n.toString()
                    CellData(rawInput = txt, evaluated = CellValue.NumberVal(n), style = src.style)
                } else {
                    src.copy()
                }
                sheet.cells[CellCoord(r, c)] = newCell
            }
        }
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
    }

    fun sortSelection(ascending: Boolean) {
        val r1 = minOf(selStart.row, selEnd.row)
        val r2 = maxOf(selStart.row, selEnd.row)
        val c1 = minOf(selStart.col, selEnd.col)
        val c2 = maxOf(selStart.col, selEnd.col)
        if (r2 <= r1) return
        pushUndo()
        val sheet = workbook.activeSheet
        val rows = (r1..r2).map { r ->
            (c1..c2).map { c -> sheet.cells[CellCoord(r, c)] }
        }
        val sorted = rows.sortedWith { a, b ->
            val va = a.firstOrNull()?.evaluated ?: CellValue.Empty
            val vb = b.firstOrNull()?.evaluated ?: CellValue.Empty
            val cmp = when {
                va is CellValue.NumberVal && vb is CellValue.NumberVal -> va.value.compareTo(vb.value)
                else -> va.asDisplayString().compareTo(vb.asDisplayString(), ignoreCase = true)
            }
            if (ascending) cmp else -cmp
        }
        for (idx in sorted.indices) {
            val r = r1 + idx
            for (cIdx in sorted[idx].indices) {
                val c = c1 + cIdx
                val cell = sorted[idx][cIdx]
                if (cell != null) sheet.cells[CellCoord(r, c)] = cell else sheet.cells.remove(CellCoord(r, c))
            }
        }
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
    }

    fun insertRow() {
        pushUndo()
        val sheet = workbook.activeSheet
        val targetRow = selStart.row
        val shifted = sortedMapOf<CellCoord, CellData>()
        for ((coord, cell) in sheet.cells) {
            if (coord.row >= targetRow) {
                shifted[CellCoord(coord.row + 1, coord.col)] = cell
            } else {
                shifted[coord] = cell
            }
        }
        sheet.cells.clear()
        sheet.cells.putAll(shifted)
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
    }

    fun deleteRow() {
        pushUndo()
        val sheet = workbook.activeSheet
        val targetRow = selStart.row
        val shifted = sortedMapOf<CellCoord, CellData>()
        for ((coord, cell) in sheet.cells) {
            when {
                coord.row < targetRow -> shifted[coord] = cell
                coord.row > targetRow -> shifted[CellCoord(coord.row - 1, coord.col)] = cell
            }
        }
        sheet.cells.clear()
        sheet.cells.putAll(shifted)
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
    }

    fun insertCol() {
        pushUndo()
        val sheet = workbook.activeSheet
        val targetCol = selStart.col
        val shifted = sortedMapOf<CellCoord, CellData>()
        for ((coord, cell) in sheet.cells) {
            if (coord.col >= targetCol) {
                shifted[CellCoord(coord.row, coord.col + 1)] = cell
            } else {
                shifted[coord] = cell
            }
        }
        sheet.cells.clear()
        sheet.cells.putAll(shifted)
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
    }

    fun deleteCol() {
        pushUndo()
        val sheet = workbook.activeSheet
        val targetCol = selStart.col
        val shifted = sortedMapOf<CellCoord, CellData>()
        for ((coord, cell) in sheet.cells) {
            when {
                coord.col < targetCol -> shifted[coord] = cell
                coord.col > targetCol -> shifted[CellCoord(coord.row, coord.col - 1)] = cell
            }
        }
        sheet.cells.clear()
        sheet.cells.putAll(shifted)
        FormulaEngine.recalculateWorkbook(workbook)
        workbook = workbook.copy()
        isDirty = true
    }

    fun toggleFreezeAtSelection() {
        pushUndo()
        val sheet = workbook.activeSheet
        val next = if (sheet.frozenRows > 0 || sheet.frozenCols > 0) {
            statusMessage = "Unfroze panes"
            sheet.copy(frozenRows = 0, frozenCols = 0)
        } else {
            val fRows = if (selStart.row == 0 && selStart.col == 0) 1 else selStart.row
            val fCols = selStart.col
            statusMessage = "Froze $fRows row(s), $fCols col(s)"
            sheet.copy(frozenRows = fRows, frozenCols = fCols)
        }
        workbook.sheets[workbook.activeSheetIndex] = next
        workbook = workbook.copy()
        isDirty = true
    }

    fun freezeTopRow() {
        pushUndo()
        val sheet = workbook.activeSheet
        workbook.sheets[workbook.activeSheetIndex] = sheet.copy(frozenRows = 1, frozenCols = 0)
        workbook = workbook.copy()
        isDirty = true
        statusMessage = "Froze top row"
    }

    fun freezeFirstColumn() {
        pushUndo()
        val sheet = workbook.activeSheet
        workbook.sheets[workbook.activeSheetIndex] = sheet.copy(frozenRows = 0, frozenCols = 1)
        workbook = workbook.copy()
        isDirty = true
        statusMessage = "Froze first column"
    }

    fun unfreezePanes() {
        pushUndo()
        val sheet = workbook.activeSheet
        workbook.sheets[workbook.activeSheetIndex] = sheet.copy(frozenRows = 0, frozenCols = 0)
        workbook = workbook.copy()
        isDirty = true
        statusMessage = "Unfroze panes"
    }

    fun applyAlternatingRowBanding(
        headerFillArgb: Int,
        headerTextArgb: Int,
        evenFillArgb: Int,
        oddFillArgb: Int,
        clearOnly: Boolean = false
    ) {
        pushUndo()
        val sheet = workbook.activeSheet
        val hasRange = selStart != selEnd
        val r1 = if (hasRange) minOf(selStart.row, selEnd.row) else selStart.row
        val r2 = if (hasRange) maxOf(selStart.row, selEnd.row) else sheet.trimmedMaxUsedRow().coerceAtLeast(r1)
        val c1 = if (hasRange) minOf(selStart.col, selEnd.col) else 0
        val c2 = if (hasRange) maxOf(selStart.col, selEnd.col) else sheet.trimmedMaxUsedCol().coerceAtLeast(c1)

        for (r in r1..r2) {
            for (c in c1..c2) {
                val coord = CellCoord(r, c)
                val existing = sheet.cells[coord] ?: CellData()
                val newStyle = if (clearOnly) {
                    existing.style.copy(fillColorArgb = null)
                } else if (r == r1) {
                    existing.style.copy(
                        bold = true,
                        fillColorArgb = headerFillArgb,
                        textColorArgb = headerTextArgb
                    )
                } else {
                    val bodyFill = if ((r - r1) % 2 == 1) evenFillArgb else oddFillArgb
                    existing.style.copy(fillColorArgb = bodyFill)
                }
                sheet.cells[coord] = existing.copy(style = newStyle)
            }
        }
        workbook = workbook.copy()
        isDirty = true
        statusMessage = if (clearOnly) "Cleared row banding" else "Applied alternating row banding"
    }

    fun applyColumnFilter(col: Int, headerRow: Int, query: String, nonEmptyOnly: Boolean = false): Int {
        pushUndo()
        val sheet = workbook.activeSheet
        sheet.hiddenRows.clear()
        val maxRow = sheet.trimmedMaxUsedRow()
        var hiddenCount = 0
        val trimmedQuery = query.trim()
        for (r in (headerRow + 1)..maxRow) {
            val cell = sheet.cells[CellCoord(r, col)]
            val display = if (cell != null) {
                NumberFormatEngine.formatValue(cell.evaluated, cell.style.numberFormat)
            } else ""
            val matchesNonEmpty = !nonEmptyOnly || display.isNotBlank()
            val matchesQuery = trimmedQuery.isEmpty() || display.contains(trimmedQuery, ignoreCase = true)
            if (!matchesNonEmpty || !matchesQuery) {
                sheet.hiddenRows.add(r)
                hiddenCount++
            }
        }
        val colLabel = CellCoord.colIndexToLetters(col)
        activeFilterSummary = when {
            trimmedQuery.isNotEmpty() -> "$colLabel contains \"$trimmedQuery\""
            nonEmptyOnly -> "$colLabel non-empty"
            else -> null
        }
        if (activeFilterSummary == null) {
            sheet.hiddenRows.clear()
            hiddenCount = 0
        }
        workbook = workbook.copy()
        isDirty = true
        statusMessage = if (activeFilterSummary == null) "Cleared row filters" else "Filtered $colLabel ($hiddenCount row(s) hidden)"
        return hiddenCount
    }

    fun clearRowFilters() {
        pushUndo()
        workbook.activeSheet.hiddenRows.clear()
        activeFilterSummary = null
        workbook = workbook.copy()
        isDirty = true
        statusMessage = "Cleared row filters"
    }

    fun setColumnWidthPt(col: Int, widthPt: Double) {
        pushUndo()
        workbook.activeSheet.columnWidthsPt[col] = widthPt.coerceIn(18.0, 420.0)
        workbook = workbook.copy()
        isDirty = true
    }

    fun setRowHeightPt(row: Int, heightPt: Double) {
        pushUndo()
        workbook.activeSheet.rowHeightsPt[row] = heightPt.coerceIn(12.0, 300.0)
        workbook = workbook.copy()
        isDirty = true
    }

    fun updatePageSetup(newSetup: PageSetupSpec) {
        pushUndo()
        val s = workbook.activeSheet
        workbook.sheets[workbook.activeSheetIndex] = s.copy(
            printSetup = s.printSetup.copy(pageSetup = newSetup)
        )
        workbook = workbook.copy()
        isDirty = true
    }

    fun addSheet() {
        pushUndo()
        val nextNum = workbook.sheets.size + 1
        workbook.sheets.add(
            SheetModel(
                name = "Sheet$nextNum",
                printSetup = PrintPageSetup(pageSetup = PageSetupSpec.A4_PORTRAIT_EXCEL)
            )
        )
        workbook = workbook.copy(activeSheetIndex = workbook.sheets.lastIndex)
        selStart = CellCoord(0, 0)
        selEnd = CellCoord(0, 0)
        activeFilterSummary = null
        syncFormulaBar()
        isDirty = true
    }

    fun selectSheet(index: Int) {
        if (index in workbook.sheets.indices) {
            workbook = workbook.copy(activeSheetIndex = index)
            selStart = CellCoord(0, 0)
            selEnd = CellCoord(0, 0)
            activeFilterSummary = null
            syncFormulaBar()
        }
    }

    fun addChartForSelection(kind: ChartKind, title: String) {
        val r1 = minOf(selStart.row, selEnd.row)
        val r2 = maxOf(selStart.row, selEnd.row)
        val c1 = minOf(selStart.col, selEnd.col)
        val c2 = maxOf(selStart.col, selEnd.col)
        pushUndo()
        val chart = SheetChart(
            title = title,
            kind = kind,
            labelRange = MergedRange(r1, c1, r2, c1),
            valueRange = MergedRange(r1, c2, r2, c2),
            anchorRow = r2 + 2,
            anchorCol = c1
        )
        workbook.activeSheet.charts.add(chart)
        workbook = workbook.copy()
        isDirty = true
    }

    fun addConditionalRule(op: CondRuleOperator, t1: String, fillArgb: Int) {
        val r1 = minOf(selStart.row, selEnd.row)
        val r2 = maxOf(selStart.row, selEnd.row)
        val c1 = minOf(selStart.col, selEnd.col)
        val c2 = maxOf(selStart.col, selEnd.col)
        pushUndo()
        workbook.activeSheet.conditionalRules.add(
            ConditionalFormatRule(
                range = MergedRange(r1, c1, r2, c2),
                operator = op,
                threshold1 = t1,
                fillColorArgb = fillArgb
            )
        )
        workbook = workbook.copy()
        isDirty = true
    }

    fun findAndReplace(findText: String, replaceText: String): Int {
        if (findText.isEmpty()) return 0
        pushUndo()
        var count = 0
        val sheet = workbook.activeSheet
        for ((coord, cell) in sheet.cells.toList()) {
            if (cell.rawInput.contains(findText, ignoreCase = true)) {
                val updatedRaw = cell.rawInput.replace(findText, replaceText, ignoreCase = true)
                sheet.cells[coord] = FormulaEngine.parseRawInputToCell(updatedRaw, cell.style)
                count++
            }
        }
        if (count > 0) {
            FormulaEngine.recalculateWorkbook(workbook)
            workbook = workbook.copy()
            isDirty = true
        }
        return count
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(workbook.deepCopy())
        workbook = prev
        syncFormulaBar()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(workbook.deepCopy())
        workbook = next
        syncFormulaBar()
    }

    private fun pushUndo() {
        if (undoStack.size >= 50) undoStack.removeFirst()
        undoStack.addLast(workbook.deepCopy())
        redoStack.clear()
    }

    private fun syncFormulaBar() {
        formulaBarText = workbook.activeSheet.cells[selStart]?.rawInput.orEmpty()
    }
}

fun continuousMaxRow(sheet: SheetModel, isEditMode: Boolean = false): Int {
    val hasContent = sheet.cells.isNotEmpty() || sheet.mergedRanges.isNotEmpty() || sheet.charts.isNotEmpty()
    return when {
        !hasContent -> sheet.maxUsedRow()
        isEditMode -> maxOf(sheet.trimmedMaxUsedRow() + 10, sheet.maxUsedRow())
        else -> sheet.trimmedMaxUsedRow()
    }
}

fun continuousMaxCol(sheet: SheetModel, isEditMode: Boolean = false): Int {
    val hasContent = sheet.cells.isNotEmpty() || sheet.mergedRanges.isNotEmpty() || sheet.charts.isNotEmpty()
    return when {
        !hasContent -> sheet.maxUsedCol()
        isEditMode -> maxOf(sheet.trimmedMaxUsedCol() + 4, sheet.maxUsedCol())
        else -> sheet.trimmedMaxUsedCol()
    }
}

/**
 * Virtual frame for continuous (non-A4) viewing: covers every used column and row,
 * so the shared viewport can fit-width scale and scroll the whole sheet.
 */
fun continuousSheetSetup(sheet: SheetModel, isEditMode: Boolean = false): PageSetupSpec {
    val maxRow = continuousMaxRow(sheet, isEditMode)
    val maxCol = continuousMaxCol(sheet, isEditMode)
    val totalW = (0..maxCol).sumOf {
        if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it)
    }.coerceAtLeast(1.0)
    val totalH = (0..maxRow).sumOf {
        if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it)
    }.coerceAtLeast(1.0)
    return sheet.printSetup.pageSetup.copy(
        widthPt = totalW,
        heightPt = totalH
    )
}

data class SheetPageSlice(
    val pageIndex: Int,
    val rowStart: Int,
    val rowEnd: Int,
    val colStart: Int,
    val colEnd: Int
)

object SheetPaginator {
    fun paginateSheet(sheet: SheetModel): List<SheetPageSlice> {
        val ps = sheet.printSetup.pageSetup
        val contentW = ps.contentWidthPt
        val contentH = ps.contentHeightPt

        val maxRow = sheet.printSetup.printArea?.endRow ?: sheet.trimmedMaxUsedRow()
        val maxCol = sheet.printSetup.printArea?.endCol ?: sheet.trimmedMaxUsedCol()
        val minRow = sheet.printSetup.printArea?.startRow ?: 0
        val minCol = sheet.printSetup.printArea?.startCol ?: 0

        val colRanges = mutableListOf<IntRange>()
        if (sheet.printSetup.fitToOnePageWide) {
            colRanges.add(minCol..maxCol)
        } else {
            var cStart = minCol
            var accW = 0.0
            for (c in minCol..maxCol) {
                val w = if (c in sheet.hiddenCols) 0.0 else sheet.colWidthPt(c)
                if (accW + w > contentW && c > cStart) {
                    colRanges.add(cStart until c)
                    cStart = c
                    accW = w
                } else {
                    accW += w
                }
            }
            colRanges.add(cStart..maxCol)
        }

        val totalVisibleW = (colRanges.first().first..colRanges.first().last)
            .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }
        val fitScale = if (sheet.printSetup.fitToOnePageWide && totalVisibleW > contentW) {
            (contentW / totalVisibleW).coerceIn(0.25, 1.0)
        } else 1.0
        val effectiveContentH = contentH / fitScale

        val rowRanges = mutableListOf<IntRange>()
        var rStart = minRow
        var accH = 0.0
        for (r in minRow..maxRow) {
            val h = if (r in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(r)
            if (accH + h > effectiveContentH && r > rStart) {
                rowRanges.add(rStart until r)
                rStart = r
                accH = h
            } else {
                accH += h
            }
        }
        rowRanges.add(rStart..maxRow)

        val pages = mutableListOf<SheetPageSlice>()
        var idx = 0
        for (rr in rowRanges) {
            for (cr in colRanges) {
                pages.add(SheetPageSlice(idx++, rr.first, rr.last, cr.first, cr.last))
            }
        }
        return pages
    }
}
