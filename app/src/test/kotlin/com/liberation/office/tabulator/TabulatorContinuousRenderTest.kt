package com.liberation.office.tabulator

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TabulatorContinuousRenderTest {

    private val reconstructedFile = File("""D:\WhatsappDataSynced\WhatsApp Documents\Reconstructed_Workbook.xlsx""")

    private class RecordingCanvas : Canvas() {
        data class DrawnRect(val left: Float, val top: Float, val right: Float, val bottom: Float)
        data class DrawnText(val text: String, val x: Float, val y: Float)

        val scaleFactors = mutableListOf<Pair<Float, Float>>()
        val rects = mutableListOf<DrawnRect>()
        val texts = mutableListOf<DrawnText>()

        override fun save(): Int = 1
        override fun restore() {}
        override fun translate(dx: Float, dy: Float) {}
        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float): Boolean = true

        override fun scale(sx: Float, sy: Float) {
            scaleFactors.add(sx to sy)
        }

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
            rects.add(DrawnRect(left, top, right, bottom))
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            texts.add(DrawnText(text, x, y))
        }
    }

    private fun rectPt(l: Float, t: Float, r: Float, b: Float): RectF =
        RectF().apply {
            left = l
            top = t
            right = r
            bottom = b
        }

    @Test
    fun continuousRenderDrawsFullInitialViewportWithoutFitScaleShrinkageAndPreservesSpanningMerges() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, xml: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <sheets>
                        <sheet name="Form1" sheetId="1" state="visible" r:id="rId1"/>
                    </sheets>
                </workbook>"""
            )
            put(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>"""
            )
            put(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <fonts count="3">
                        <font><name val="Calibri"/><sz val="11"/></font>
                        <font><name val="Calibri"/><b val="1"/><sz val="11"/></font>
                        <font><name val="Calibri"/><b val="0"/><sz val="11"/></font>
                    </fonts>
                    <fills count="4">
                        <fill><patternFill patternType="none"/></fill>
                        <fill><patternFill patternType="gray125"/></fill>
                        <fill><patternFill patternType="solid"><fgColor rgb="00FFA500"/></patternFill></fill>
                        <fill><patternFill patternType="solid"><fgColor rgb="00D9D9D9"/></patternFill></fill>
                    </fills>
                    <borders count="2">
                        <border><left/><right/><top/><bottom/><diagonal/></border>
                        <border><left style="thin"/><right style="thin"/><top style="thin"/><bottom style="thin"/><diagonal/></border>
                    </borders>
                    <cellXfs count="4">
                        <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
                        <xf numFmtId="0" fontId="1" fillId="3" borderId="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>
                        <xf numFmtId="0" fontId="1" fillId="2" borderId="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
                        <xf numFmtId="0" fontId="2" fillId="0" borderId="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
                    </cellXfs>
                </styleSheet>"""
            )

            val rowsXml = StringBuilder()
            for (r in 1..90) {
                val styleIdx = when (r) {
                    1 -> 1
                    2 -> 2
                    else -> 3
                }
                rowsXml.append("""<row r="$r" ht="20" customHeight="1">""")
                for (c in 0 until 12) {
                    val colRef = "${CellCoord.colIndexToLetters(c)}$r"
                    val label = if (r == 2 && c == 0) "WIDE_BANNER_HEADER" else "R${r}C${c + 1}"
                    rowsXml.append("""<c r="$colRef" s="$styleIdx" t="inlineStr"><is><t>$label</t></is></c>""")
                }
                rowsXml.append("</row>")
            }

            put(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <sheetPr><pageSetUpPr fitToPage="1"/></sheetPr>
                    <sheetFormatPr baseColWidth="8" defaultRowHeight="15"/>
                    <cols><col min="1" max="12" width="22" customWidth="1"/></cols>
                    <sheetData>$rowsXml</sheetData>
                    <mergeCells count="1"><mergeCell ref="A2:L2"/></mergeCells>
                    <pageSetup orientation="landscape" fitToWidth="1"/>
                </worksheet>"""
            )
        }

        val wb = XlsxCodec.read(baos.toByteArray(), "SyntheticFitWide.xlsx")
        val sheet = wb.activeSheet
        assertTrue(sheet.printSetup.fitToOnePageWide)
        assertEquals(PageOrientation.LANDSCAPE, sheet.printSetup.pageSetup.orientation)
        assertEquals(15.0, sheet.defaultRowHeightPt, 0.001)

        // 00RRGGBB colors must parse with opaque 0xFF alpha, and <b val="0"/> must not be bold
        assertEquals(0xFFD9D9D9.toInt(), sheet.cells[CellCoord(0, 0)]?.style?.fillColorArgb)
        assertTrue(sheet.cells[CellCoord(0, 0)]?.style?.bold == true)
        assertEquals(0xFFFFA500.toInt(), sheet.cells[CellCoord(1, 0)]?.style?.fillColorArgb)
        assertFalse(sheet.cells[CellCoord(2, 0)]?.style?.bold == true)

        // View-mode continuous setup trims cleanly to actual 12 columns (0..11) and 90 rows (0..89)
        assertEquals(11, continuousMaxCol(sheet, isEditMode = false))
        assertEquals(89, continuousMaxRow(sheet, isEditMode = false))
        assertTrue(continuousMaxCol(sheet, isEditMode = true) >= 15)

        val fullSlice = SheetPageSlice(0, 0, continuousMaxRow(sheet, false), 0, continuousMaxCol(sheet, false))

        // Initial viewport at (0, 0) covering 1200pt height and 1500pt width (all 12 cols, rows 1..60)
        val initialCanvas = RecordingCanvas()
        SheetPdfRenderer.drawSliceContent(
            canvas = initialCanvas,
            sheet = sheet,
            slice = fullSlice,
            originXPt = 0f,
            originYPt = 0f,
            drawHeadersAndFooters = false,
            visibleRectPt = rectPt(0f, 0f, 1500f, 1200f),
            pxPerPtHint = 1.5f,
            applyPrintFitScale = false
        )

        // Continuous mode must never shrink canvas by print fitScale
        assertTrue("Continuous mode must not apply print fitScale", initialCanvas.scaleFactors.isEmpty())
        val drawnLabels = initialCanvas.texts.map { it.text }.toSet()
        // Top, middle, and bottom-of-viewport rows + rightmost column L must all render from the start
        assertTrue("Row 1 Col 12 must render from start", "R1C12" in drawnLabels)
        assertTrue("Row 45 Col 1 must render from start (previously culled by fitScale mismatch)", "R45C1" in drawnLabels)
        assertTrue("Row 60 Col 12 at bottom-right of initial viewport must render from start", "R60C12" in drawnLabels)

        // Panned far right past column A + 250pt: wide merged banner A2:L2 must still render
        val pannedRightCanvas = RecordingCanvas()
        SheetPdfRenderer.drawSliceContent(
            canvas = pannedRightCanvas,
            sheet = sheet,
            slice = fullSlice,
            originXPt = 0f,
            originYPt = 0f,
            drawHeadersAndFooters = false,
            visibleRectPt = rectPt(800f, 0f, 1440f, 600f),
            pxPerPtHint = 1.5f,
            applyPrintFitScale = false
        )
        assertTrue(
            "Wide merged banner A2:L2 must stay visible when panned right",
            pannedRightCanvas.texts.any { it.text == "WIDE_BANNER_HEADER" }
        )

        // Round-trip preserves fitToOnePageWide
        val roundTripped = XlsxCodec.read(OoxmlPackage.readFromBytes(XlsxCodec.write(wb)), "SyntheticFitWide.xlsx")
        assertTrue(roundTripped.activeSheet.printSetup.fitToOnePageWide)
    }

    @Test
    fun verifyReconstructedWorkbookLoadsFullInitialScreenReadOnly() {
        assumeTrue(reconstructedFile.exists())
        val origLen = reconstructedFile.length()
        val origMod = reconstructedFile.lastModified()

        val wb = XlsxCodec.read(reconstructedFile.readBytes(), reconstructedFile.name)
        assertEquals(3, wb.sheets.size)
        val form1 = wb.sheets[0]
        assertEquals("Form1", form1.name)
        assertEquals(5, form1.frozenRows)
        assertTrue(form1.printSetup.fitToOnePageWide)
        assertEquals(11, continuousMaxCol(form1, isEditMode = false))
        assertEquals(324, continuousMaxRow(form1, isEditMode = false))

        // Header fill (#D9D9D9) and Division banner fill (#FFA500) must be opaque
        assertEquals(0xFFD9D9D9.toInt(), form1.cells[CellCoord(4, 0)]?.style?.fillColorArgb)
        assertEquals(0xFFFFA500.toInt(), form1.cells[CellCoord(5, 0)]?.style?.fillColorArgb)

        val fullSlice = SheetPageSlice(0, 0, continuousMaxRow(form1, false), 0, continuousMaxCol(form1, false))

        // Simulate initial open on S25 screen (both 1.0x readable width ~600x1150pt and zoomed-out full-table width ~1300x2400pt)
        val startCanvas1x = RecordingCanvas()
        SheetPdfRenderer.drawSliceContent(
            canvas = startCanvas1x,
            sheet = form1,
            slice = fullSlice,
            originXPt = 0f,
            originYPt = 0f,
            drawHeadersAndFooters = false,
            visibleRectPt = rectPt(0f, 0f, 600f, 1150f),
            pxPerPtHint = 2.35f,
            applyPrintFitScale = false
        )
        assertTrue(startCanvas1x.scaleFactors.isEmpty())
        val maxDrawnY1x = startCanvas1x.rects.maxOfOrNull { it.bottom } ?: 0f
        assertTrue("Initial 1.0x screen must fill past bottom of 1150pt viewport (got $maxDrawnY1x)", maxDrawnY1x >= 1150f)

        val startCanvasZoomOut = RecordingCanvas()
        SheetPdfRenderer.drawSliceContent(
            canvas = startCanvasZoomOut,
            sheet = form1,
            slice = fullSlice,
            originXPt = 0f,
            originYPt = 0f,
            drawHeadersAndFooters = false,
            visibleRectPt = rectPt(0f, 0f, 1300f, 2400f),
            pxPerPtHint = 1.08f,
            applyPrintFitScale = false
        )
        val maxDrawnXZoomOut = startCanvasZoomOut.rects.maxOfOrNull { it.right } ?: 0f
        val maxDrawnYZoomOut = startCanvasZoomOut.rects.maxOfOrNull { it.bottom } ?: 0f
        val zoomOutTexts = startCanvasZoomOut.texts.map { it.text }
        assertTrue("All 12 columns up to Remarks (~1277pt) must draw from start (got $maxDrawnXZoomOut)", maxDrawnXZoomOut >= 1270f)
        assertTrue("Rows must fill full 2400pt zoomed-out screen height from start (got $maxDrawnYZoomOut)", maxDrawnYZoomOut >= 2400f)
        assertTrue("Column L 'Remarks' header must draw from start", zoomOutTexts.any { it.contains("Remarks") })

        assertEquals(origLen, reconstructedFile.length())
        assertEquals(origMod, reconstructedFile.lastModified())
    }
}
