package com.liberation.office

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.presenter.PptBinaryCodec
import com.liberation.office.presenter.PptxCodec
import com.liberation.office.presenter.SlideElement
import com.liberation.office.tabulator.CsvCodec
import com.liberation.office.tabulator.SheetPaginator
import com.liberation.office.tabulator.XlsBinaryCodec
import com.liberation.office.tabulator.XlsxCodec
import com.liberation.office.worder.BlockElement
import com.liberation.office.worder.DocBinaryCodec
import com.liberation.office.worder.DocxCodec
import com.liberation.office.worder.PaginationEngine
import com.liberation.office.worder.TypographicTextMeasurer
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Extensive strictly read-only verification against real MS Office files in D:\WhatsappDataSynced.
 * Never opens any corpus file for writing; verifies length and lastModified remain identical.
 */
class WhatsappCorpusReadOnlyVerificationTest {

    companion object {
        private val corpusRoot = File("""D:\WhatsappDataSynced""")
        private val cachedFiles: List<File> by lazy {
            if (!corpusRoot.exists()) emptyList()
            else corpusRoot.walkTopDown().filter { it.isFile }.toList()
        }
    }

    private fun collectFiles(ext: String, maxSizeBytes: Long, limit: Int): List<File> {
        return cachedFiles
            .filter { it.extension.equals(ext, ignoreCase = true) && it.length() in 1024..maxSizeBytes }
            .sortedBy { it.length() }
            .take(limit)
    }

    private inline fun verifyReadOnly(file: File, block: (File) -> Unit) {
        val origLen = file.length()
        val origMtime = file.lastModified()
        try {
            block(file)
        } finally {
            assertEquals("File length changed for ${file.name}", origLen, file.length())
            assertEquals("File mtime changed for ${file.name}", origMtime, file.lastModified())
        }
    }

    @Test
    fun verifyRealXlsxCorpusReadOnly() {
        Assume.assumeTrue("D:\\WhatsappDataSynced not present", corpusRoot.exists())
        val files = collectFiles("xlsx", 15_000_000L, 18)
        assertTrue("Expected real .xlsx files", files.isNotEmpty())
        println("=== Testing ${files.size} real .xlsx files ===")
        var roundTripped = 0
        for (f in files) {
            verifyReadOnly(f) { file ->
                val wb = XlsxCodec.read(OoxmlPackage.openReadOnlyFile(file), file.name)
                assertTrue("${file.name}: empty sheets", wb.sheets.isNotEmpty())
                val pages = SheetPaginator.paginateSheet(wb.activeSheet)
                assertTrue("${file.name}: pagination empty", pages.isNotEmpty())
                if (roundTripped < 3) {
                    val saved = XlsxCodec.write(wb)
                    val reloaded = XlsxCodec.read(saved, file.name)
                    assertEquals(wb.sheets.size, reloaded.sheets.size)
                    roundTripped++
                }
                println("  [OK .xlsx] ${file.name}: ${wb.sheets.size} sheets, ${wb.activeSheet.cells.size} cells, ${pages.size} pages")
            }
        }
    }

    @Test
    fun verifyRealXlsCorpusReadOnly() {
        Assume.assumeTrue("D:\\WhatsappDataSynced not present", corpusRoot.exists())
        val files = collectFiles("xls", 5_000_000L, 12)
        assertTrue("Expected real .xls files", files.isNotEmpty())
        println("=== Testing ${files.size} real .xls files ===")
        for (f in files) {
            verifyReadOnly(f) { file ->
                val bytes = file.readBytes()
                val wb = XlsBinaryCodec.read(bytes, file.name)
                assertTrue("${file.name}: empty sheets", wb.sheets.isNotEmpty())
                val pages = SheetPaginator.paginateSheet(wb.activeSheet)
                assertTrue("${file.name}: pagination empty", pages.isNotEmpty())
                println("  [OK .xls] ${file.name}: ${wb.sheets.size} sheets, ${wb.activeSheet.cells.size} cells, ${pages.size} pages")
            }
        }
    }

    @Test
    fun verifyRealDocxCorpusReadOnly() {
        Assume.assumeTrue("D:\\WhatsappDataSynced not present", corpusRoot.exists())
        val files = collectFiles("docx", 15_000_000L, 16)
        assertTrue("Expected real .docx files", files.isNotEmpty())
        println("=== Testing ${files.size} real .docx files ===")
        var roundTripped = 0
        for (f in files) {
            verifyReadOnly(f) { file ->
                val doc = DocxCodec.read(OoxmlPackage.openReadOnlyFile(file), file.name)
                assertTrue("${file.name}: empty blocks", doc.blocks.isNotEmpty())
                val pages = PaginationEngine.paginate(doc, TypographicTextMeasurer)
                assertTrue("${file.name}: pagination empty", pages.isNotEmpty())
                if (roundTripped < 3) {
                    val saved = DocxCodec.write(doc)
                    val reloaded = DocxCodec.read(saved, file.name)
                    assertTrue(reloaded.blocks.isNotEmpty())
                    roundTripped++
                }
                val tblCount = doc.blocks.count { it is BlockElement.TableBlock }
                println("  [OK .docx] ${file.name}: ${doc.blocks.size} blocks ($tblCount tables), ${pages.size} pages, ${doc.pageSetup.orientation}")
            }
        }
    }

    @Test
    fun verifyRealDocCorpusReadOnly() {
        Assume.assumeTrue("D:\\WhatsappDataSynced not present", corpusRoot.exists())
        val files = collectFiles("doc", 15_000_000L, 12)
        assertTrue("Expected real .doc files", files.isNotEmpty())
        println("=== Testing ${files.size} real .doc files ===")
        for (f in files) {
            verifyReadOnly(f) { file ->
                val doc = DocBinaryCodec.readFile(file, file.name)
                assertTrue("${file.name}: empty blocks", doc.blocks.isNotEmpty())
                val pages = PaginationEngine.paginate(doc, TypographicTextMeasurer)
                assertTrue("${file.name}: pagination empty", pages.isNotEmpty())
                val tblCount = doc.blocks.count { it is BlockElement.TableBlock }
                println("  [OK .doc] ${file.name}: ${doc.blocks.size} blocks ($tblCount tables), ${pages.size} pages")
            }
        }
    }

    @Test
    fun verifyRealPptxCorpusReadOnly() {
        Assume.assumeTrue("D:\\WhatsappDataSynced not present", corpusRoot.exists())
        val files = collectFiles("pptx", 40_000_000L, 12)
        assertTrue("Expected real .pptx files", files.isNotEmpty())
        println("=== Testing ${files.size} real .pptx files ===")
        var roundTripped = 0
        for (f in files) {
            verifyReadOnly(f) { file ->
                val deck = PptxCodec.read(OoxmlPackage.openReadOnlyFile(file), file.name)
                assertTrue("${file.name}: empty slides", deck.slides.isNotEmpty())
                val totalElements = deck.slides.sumOf { it.elements.size }
                assertTrue("${file.name}: no elements parsed", totalElements > 0)
                val totalImages = deck.slides.sumOf { s -> s.elements.count { it is SlideElement.ImageElement } }
                if (roundTripped < 2 && file.length() < 3_000_000L) {
                    val saved = PptxCodec.write(deck)
                    val reloaded = PptxCodec.read(saved, file.name)
                    assertEquals(deck.slides.size, reloaded.slides.size)
                    roundTripped++
                }
                println("  [OK .pptx] ${file.name}: ${deck.slides.size} slides, $totalElements elements ($totalImages images), ${deck.slideSetup.widthPt.toInt()}x${deck.slideSetup.heightPt.toInt()}pt")
            }
        }
    }

    @Test
    fun verifyRealPptAndCsvCorpusReadOnly() {
        Assume.assumeTrue("D:\\WhatsappDataSynced not present", corpusRoot.exists())
        val pptFiles = collectFiles("ppt", 60_000_000L, 6)
        assertTrue("Expected real .ppt files", pptFiles.isNotEmpty())
        println("=== Testing ${pptFiles.size} real .ppt files ===")
        for (f in pptFiles) {
            verifyReadOnly(f) { file ->
                val deck = PptBinaryCodec.readFile(file, file.name)
                assertTrue("${file.name}: empty slides", deck.slides.isNotEmpty())
                println("  [OK .ppt] ${file.name}: ${deck.slides.size} slides, ${deck.slideSetup.widthPt.toInt()}x${deck.slideSetup.heightPt.toInt()}pt")
            }
        }

        val csvFiles = collectFiles("csv", 5_000_000L, 3)
        for (f in csvFiles) {
            verifyReadOnly(f) { file ->
                val wb = CsvCodec.read(file.readBytes(), file.name)
                assertTrue("${file.name}: empty cells", wb.activeSheet.cells.isNotEmpty())
                println("  [OK .csv] ${file.name}: ${wb.activeSheet.cells.size} cells")
            }
        }
    }
}
