package com.liberation.office.tabulator

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PaperSizePreset
import org.junit.Assert.*
import org.junit.Test

class TabulatorRoundTripTest {

    @Test
    fun defaultWorkbookIsA4PortraitAndRoundTripsXlsx() {
        val wb = WorkbookModel.createBlankA4Portrait("Budget.xlsx")
        val sheet = wb.activeSheet
        assertEquals(PaperSizePreset.A4, sheet.printSetup.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, sheet.printSetup.pageSetup.orientation)

        sheet.cells[CellCoord(0, 0)] = FormulaEngine.parseRawInputToCell("Revenue")
        sheet.cells[CellCoord(0, 1)] = FormulaEngine.parseRawInputToCell("1500")
        sheet.cells[CellCoord(1, 1)] = FormulaEngine.parseRawInputToCell("2500")
        sheet.cells[CellCoord(2, 1)] = FormulaEngine.parseRawInputToCell("=SUM(B1:B2)")
        sheet.cells[CellCoord(3, 1)] = FormulaEngine.parseRawInputToCell("=IF(B3>3000, \"High\", \"Low\")")
        sheet.cells[CellCoord(0, 2)] = FormulaEngine.parseRawInputToCell("Q1")
        sheet.cells[CellCoord(1, 2)] = FormulaEngine.parseRawInputToCell("Q2")
        sheet.cells[CellCoord(5, 0)] = FormulaEngine.parseRawInputToCell("=VLOOKUP(\"Revenue\", A1:C2, 3, FALSE)")
        sheet.cells[CellCoord(5, 1)] = FormulaEngine.parseRawInputToCell("=HLOOKUP(1500, A1:C2, 2, FALSE)")
        sheet.columnWidthsPt[0] = 140.0
        sheet.mergedRanges.add(MergedRange(4, 0, 4, 2))
        FormulaEngine.recalculateWorkbook(wb)

        assertEquals(4000.0, (sheet.cells[CellCoord(2, 1)]?.evaluated as CellValue.NumberVal).value, 0.001)
        assertEquals("High", sheet.cells[CellCoord(3, 1)]?.evaluated?.asDisplayString())
        assertEquals("Q1", sheet.cells[CellCoord(5, 0)]?.evaluated?.asDisplayString())
        assertEquals(2500.0, (sheet.cells[CellCoord(5, 1)]?.evaluated as CellValue.NumberVal).value, 0.001)

        val bytes = XlsxCodec.write(wb)
        val pkg = OoxmlPackage.readFromBytes(bytes)
        val sheetXml = pkg.getText("xl/worksheets/sheet1.xml").orEmpty()
        assertTrue(sheetXml.contains("""paperSize="9""""))
        assertTrue(sheetXml.contains("""orientation="portrait""""))
        val appXml = pkg.getText("docProps/app.xml").orEmpty()
        assertTrue(appXml.contains("<Application>Microsoft Excel</Application>"))
        assertFalse(appXml.contains("Apache POI"))

        val reloaded = XlsxCodec.read(bytes, "Budget.xlsx")
        assertEquals(PaperSizePreset.A4, reloaded.activeSheet.printSetup.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, reloaded.activeSheet.printSetup.pageSetup.orientation)
        assertEquals(4000.0, (reloaded.activeSheet.cells[CellCoord(2, 1)]?.evaluated as CellValue.NumberVal).value, 0.001)
        assertEquals(1, reloaded.activeSheet.mergedRanges.size)
    }

    @Test
    fun binaryXlsRoundTripsWithoutAwtOrPoiBranding() {
        val wb = WorkbookModel.createBlankA4Portrait("Legacy.xls")
        wb.activeSheet.cells[CellCoord(0, 0)] = FormulaEngine.parseRawInputToCell("10")
        wb.activeSheet.cells[CellCoord(0, 1)] = FormulaEngine.parseRawInputToCell("20")
        wb.activeSheet.cells[CellCoord(0, 2)] = FormulaEngine.parseRawInputToCell("=AVERAGE(A1:B1)")
        FormulaEngine.recalculateWorkbook(wb)

        val xlsBytes = XlsBinaryCodec.write(wb)
        assertFalse(xlsBytes.toString(Charsets.ISO_8859_1).contains("Apache POI"))

        val reloaded = XlsBinaryCodec.read(xlsBytes, "Legacy.xls")
        assertEquals(PaperSizePreset.A4, reloaded.activeSheet.printSetup.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, reloaded.activeSheet.printSetup.pageSetup.orientation)
        assertEquals(15.0, (reloaded.activeSheet.cells[CellCoord(0, 2)]?.evaluated as CellValue.NumberVal).value, 0.001)
    }

    @Test
    fun preservesUntouchedOoxmlPartsOnResave() {
        val wb = WorkbookModel.createBlankA4Portrait("Custom.xlsx")
        val initialBytes = XlsxCodec.write(wb)
        val pkg = OoxmlPackage.readFromBytes(initialBytes)
        pkg.putText("xl/customXml/item1.xml", "<customData id=\"preserve-me\"/>")
        val seededBytes = pkg.toByteArray()

        val opened = XlsxCodec.read(seededBytes, "Custom.xlsx")
        opened.activeSheet.cells[CellCoord(0, 0)] = FormulaEngine.parseRawInputToCell("Updated")
        val resaved = XlsxCodec.write(opened)
        val resavedPkg = OoxmlPackage.readFromBytes(resaved)
        assertEquals("<customData id=\"preserve-me\"/>", resavedPkg.getText("xl/customXml/item1.xml"))
    }
}
