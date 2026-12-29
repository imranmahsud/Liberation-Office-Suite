package com.liberation.office

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PaperSizePreset
import com.liberation.office.core.ViewportFitMode
import com.liberation.office.core.ViewportScaleMath
import com.liberation.office.presenter.PptxCodec
import com.liberation.office.presenter.SlideElement
import com.liberation.office.tabulator.CellCoord
import com.liberation.office.tabulator.CellValue
import com.liberation.office.tabulator.MergedRange
import com.liberation.office.tabulator.NumberFormatEngine
import com.liberation.office.tabulator.SheetPaginator
import com.liberation.office.tabulator.XlsBinaryCodec
import com.liberation.office.worder.DocxCodec
import com.liberation.office.worder.PageElementLayout
import com.liberation.office.worder.PaginationEngine
import com.liberation.office.worder.TypographicTextMeasurer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class VisualCorpusRenderAndAuditTest {

    private val xlsFile = File("D:/WhatsappDataSynced/WhatsApp Documents/Estimate Head works.xls")
    private val docxFile = File("D:/WhatsappDataSynced/WhatsApp Documents/Report Civil Channel.docx")
    private val pptxFile = File("D:/WhatsappDataSynced/WhatsApp Documents/DFC Schemes Photo Presentation 2026.pptx")

    @Test
    fun auditCompiledMainClassesHaveZeroAwtReferences() {
        val mainClassesDir = listOf(
            File("build/tmp/kotlin-classes/debug/com/liberation/office"),
            File("app/build/tmp/kotlin-classes/debug/com/liberation/office")
        ).firstOrNull { it.exists() }
        assertTrue("Compiled main classes dir must exist", mainClassesDir != null)
        val offenders = mutableListOf<String>()
        mainClassesDir!!.walkTopDown().filter { it.isFile && it.extension == "class" }.forEach { clsFile ->
            val ascii = clsFile.readBytes().toString(Charsets.ISO_8859_1)
            if (ascii.contains("java/awt/") ||
                ascii.contains("javax/imageio/") ||
                ascii.contains("HSSFPalette") ||
                ascii.contains("HSSFColor")
            ) {
                offenders.add(clsFile.name)
            }
        }
        assertTrue("Main classes must not reference java.awt or HSSFPalette: $offenders", offenders.isEmpty())
    }

    @Test
    fun verifyTargetDocumentsAndS25UltraLayoutMath() {
        assumeTrue(xlsFile.exists() && docxFile.exists() && pptxFile.exists())

        val beforeSnapshots = listOf(xlsFile, docxFile, pptxFile).associate {
            it.absolutePath to (it.length() to it.lastModified())
        }

        // 1. Tabulator: Estimate Head works.xls
        val wb = XlsBinaryCodec.read(xlsFile.readBytes(), xlsFile.name)
        assertEquals(2, wb.sheets.size)
        assertEquals(0, wb.activeSheetIndex)
        val est = wb.activeSheet
        assertEquals("Estimate", est.name.trim())
        assertTrue("Col B must be hidden", 1 in est.hiddenCols)
        assertTrue("Sheet CSR must be hidden", wb.sheets[1].isHidden)
        assertEquals(PaperSizePreset.A4, est.printSetup.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, est.printSetup.pageSetup.orientation)
        assertTrue("fitToOnePageWide must be true", est.printSetup.fitToOnePageWide)
        assertEquals(MergedRange(0, 0, 121, 13), est.printSetup.printArea)
        assertEquals(
            "153750",
            (est.cells[CellCoord(5, 11)]?.evaluated as? CellValue.NumberVal)?.let {
                NumberFormatEngine.formatNumber(it.value, "General")
            }
        )
        assertEquals(
            1354970.573775,
            (est.cells[CellCoord(7, 13)]?.evaluated as? CellValue.NumberVal)?.value ?: 0.0,
            1.0
        )
        assertEquals(
            22330873.0,
            (est.cells[CellCoord(115, 13)]?.evaluated as? CellValue.NumberVal)?.value ?: 0.0,
            1000.0
        )

        val estPages = SheetPaginator.paginateSheet(est)
        assertTrue("Estimate should paginate into 2-6 pages cleanly, got ${estPages.size}", estPages.size in 2..6)

        // 2. Worder: Report Civil Channel.docx
        val doc = DocxCodec.read(OoxmlPackage.openReadOnlyFile(docxFile), docxFile.name)
        val wPages = PaginationEngine.paginate(doc, TypographicTextMeasurer)
        assertTrue("Report Civil Channel should have >= 1 page", wPages.isNotEmpty())
        for (page in wPages) {
            for (el in page.elements) {
                if (el is PageElementLayout.LineLayout) {
                    for (i in 0 until el.segments.size - 1) {
                        val cur = el.segments[i]
                        val next = el.segments[i + 1]
                        assertFalse(
                            "Segment text should be a single token, not whole run: '${cur.run.text}'",
                            cur.run.text.trim().contains(' ')
                        )
                        assertTrue(
                            "Segments must not overlap horizontally: '${cur.run.text}' ends at ${cur.xPt + cur.widthPt}, next starts at ${next.xPt}",
                            cur.xPt + cur.widthPt <= next.xPt + 0.75f
                        )
                    }
                }
            }
        }

        // 3. Presenter: DFC Schemes Photo Presentation 2026.pptx (true <p:sldIdLst> order: Slide 21/32 = slide21.xml, Scheme 210664)
        val deck = PptxCodec.read(OoxmlPackage.openReadOnlyFile(pptxFile), pptxFile.name)
        assertEquals(32, deck.slides.size)

        val slide21 = deck.slides[20] // 21 / 32 (Scheme 210664)
        val footerShape = slide21.elements.filterIsInstance<SlideElement.ShapeElement>()
            .firstOrNull { it.fullText().contains("Government of Khyber Pakhtunkhwa") }
        val titleShape = slide21.elements.filterIsInstance<SlideElement.ShapeElement>()
            .firstOrNull { it.fullText().contains("210664") }
        assertTrue("Footer must exist on Slide 21", footerShape != null)
        assertTrue("Title 210664 must exist on Slide 21", titleShape != null)
        assertTrue(
            "Footer yPt (${footerShape!!.yPt}) must be at bottom (>480pt), not overlapping title (${titleShape!!.yPt}..${titleShape.yPt + titleShape.heightPt})",
            footerShape.yPt > 480.0 && footerShape.yPt > titleShape.yPt + titleShape.heightPt
        )

        // 4. S25 Ultra safe-area utilization check (Portrait 412x915 dp, 26dp status + 42dp slim bar + 40dp nav = 807dp document height = 88.2%)
        val portraitDocH = 915 - 26 - 42 - 40
        assertTrue("Portrait document height must be > 85% of screen", portraitDocH >= 915 * 0.85)
        val fitScale = ViewportScaleMath.computeFitScalePxPerPt(
            est.printSetup.pageSetup.widthPt,
            est.printSetup.pageSetup.heightPt,
            404f,
            portraitDocH.toFloat(),
            ViewportFitMode.FIT_PAGE,
            160f,
            8f
        )
        assertTrue("Fit scale must be positive", fitScale > 0.5f)

        // 5. Verify D:\WhatsappDataSynced read-only invariance
        beforeSnapshots.forEach { (path, snap) ->
            val f = File(path)
            assertEquals("Size must not change for $path", snap.first, f.length())
            assertEquals("Timestamp must not change for $path", snap.second, f.lastModified())
        }
    }
}
