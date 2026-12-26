package com.liberation.office

import com.liberation.office.core.NightCanvasFilter
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.tabulator.CellCoord
import com.liberation.office.tabulator.CellData
import com.liberation.office.tabulator.CellValue
import com.liberation.office.tabulator.FormulaEngine
import com.liberation.office.tabulator.TabulatorViewModel
import com.liberation.office.tabulator.WorkbookModel
import com.liberation.office.tabulator.XlsxCodec
import com.liberation.office.worder.BlockElement
import com.liberation.office.worder.PaginationEngine
import com.liberation.office.worder.ParagraphStyleId
import com.liberation.office.worder.TextRunSpec
import com.liberation.office.worder.TypographicTextMeasurer
import com.liberation.office.worder.WordDocumentModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhancementFeaturesTest {

    @Test
    fun nightCanvasFilterInvertsPaperWithoutClippingBlackOrWhite() {
        val (wr, wg, wb) = NightCanvasFilter.transformRgb(255, 255, 255)
        assertTrue(wr in 15..35 && wg in 20..40 && wb in 25..45)

        val (br, bg, bb) = NightCanvasFilter.transformRgb(0, 0, 0)
        assertTrue(br >= 225 && bg >= 230 && bb >= 235)
    }

    @Test
    fun worderExtractOutlineTracksHeadingsAcrossPages() {
        val doc = WordDocumentModel.createBlankA4Portrait("OutlineTest.docx")
        doc.blocks.clear()
        doc.blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Project Report")), styleId = ParagraphStyleId.TITLE))
        doc.blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("1. Executive Summary")), styleId = ParagraphStyleId.HEADING_1))
        doc.blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Body text on page 1.")), styleId = ParagraphStyleId.NORMAL))
        doc.blocks.add(BlockElement.PageBreakBlock())
        doc.blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("2. Hydrology")), styleId = ParagraphStyleId.HEADING_1))
        doc.blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("2.1 Peak Flow")), styleId = ParagraphStyleId.HEADING_2))

        val pages = PaginationEngine.paginate(doc, TypographicTextMeasurer)
        val outline = PaginationEngine.extractOutline(doc, pages)

        assertEquals(4, outline.size)
        assertEquals("Project Report", outline[0].title)
        assertEquals(0, outline[0].level)
        assertEquals(0, outline[0].pageIndex)

        assertEquals("2. Hydrology", outline[2].title)
        assertEquals(1, outline[2].level)
        assertEquals(1, outline[2].pageIndex)

        assertEquals("2.1 Peak Flow", outline[3].title)
        assertEquals(2, outline[3].level)
        assertEquals(1, outline[3].pageIndex)
    }

    @Test
    fun tabulatorFormulaAuditFindsErrorsAcrossSheets() {
        val wb = WorkbookModel.createBlankA4Portrait("Audit.xlsx")
        val s1 = wb.sheets[0]
        s1.cells[CellCoord(0, 0)] = CellData(rawInput = "=1/0", formula = "1/0")
        s1.cells[CellCoord(0, 1)] = CellData(rawInput = "=SUM(1,2)", formula = "SUM(1,2)")
        s1.cells[CellCoord(1, 0)] = CellData(rawInput = "=NO_SUCH_FN()", formula = "NO_SUCH_FN()")
        FormulaEngine.recalculateWorkbook(wb)

        val issues = FormulaEngine.auditWorkbookErrors(wb)
        assertEquals(2, issues.size)
        assertEquals(CellCoord(0, 0), issues[0].coord)
        assertEquals("#DIV/0!", issues[0].errorCode)
        assertEquals(CellCoord(1, 0), issues[1].coord)
        assertEquals("#NAME?", issues[1].errorCode)
    }

    @Test
    fun tabulatorFreezeBandingFilterAndXlsxRoundTrip() {
        val vm = TabulatorViewModel()
        vm.selectCell(CellCoord(0, 0))
        vm.commitCellInput("Item")
        vm.selectCell(CellCoord(0, 1))
        vm.commitCellInput("Status")
        vm.selectCell(CellCoord(1, 0))
        vm.commitCellInput("Canal")
        vm.selectCell(CellCoord(1, 1))
        vm.commitCellInput("Active")
        vm.selectCell(CellCoord(2, 0))
        vm.commitCellInput("Spur")
        vm.selectCell(CellCoord(2, 1))
        vm.commitCellInput("Pending")

        vm.freezeTopRow()
        assertEquals(1, vm.workbook.activeSheet.frozenRows)
        assertEquals(0, vm.workbook.activeSheet.frozenCols)

        vm.selectCell(CellCoord(0, 0))
        vm.selectCell(CellCoord(2, 1), extendRange = true)
        vm.applyAlternatingRowBanding(
            headerFillArgb = 0xFF1E3A8A.toInt(),
            headerTextArgb = 0xFFFFFFFF.toInt(),
            evenFillArgb = 0xFFEFF6FF.toInt(),
            oddFillArgb = 0xFFFFFFFF.toInt()
        )
        assertEquals(0xFF1E3A8A.toInt(), vm.workbook.activeSheet.cells[CellCoord(0, 0)]?.style?.fillColorArgb)
        assertEquals(0xFFEFF6FF.toInt(), vm.workbook.activeSheet.cells[CellCoord(1, 0)]?.style?.fillColorArgb)
        assertEquals(0xFFFFFFFF.toInt(), vm.workbook.activeSheet.cells[CellCoord(2, 0)]?.style?.fillColorArgb)

        val hidden = vm.applyColumnFilter(col = 1, headerRow = 0, query = "Active")
        assertEquals(1, hidden)
        assertTrue(2 in vm.workbook.activeSheet.hiddenRows)

        vm.clearRowFilters()
        assertTrue(vm.workbook.activeSheet.hiddenRows.isEmpty())
        assertNull(vm.activeFilterSummary)

        val bytes = XlsxCodec.write(vm.workbook)
        val reloaded = XlsxCodec.read(bytes, "RoundTrip.xlsx")
        assertEquals(1, reloaded.activeSheet.frozenRows)
        assertEquals(0xFF1E3A8A.toInt(), reloaded.activeSheet.cells[CellCoord(0, 0)]?.style?.fillColorArgb)
    }
}
