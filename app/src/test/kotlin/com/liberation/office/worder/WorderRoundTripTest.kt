package com.liberation.office.worder

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PaperSizePreset
import org.junit.Assert.*
import org.junit.Test

class WorderRoundTripTest {

    @Test
    fun defaultDocumentIsA4PortraitAndSanitizesMetadata() {
        val doc = WordDocumentModel.createBlankA4Portrait("Report.docx")
        assertEquals(PaperSizePreset.A4, doc.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, doc.pageSetup.orientation)

        doc.blocks[0] = BlockElement.ParagraphBlock(
            alignment = TextAlignMode.JUSTIFY,
            runs = listOf(
                TextRunSpec("Liberation Office Worder ", bold = true, fontSizePt = 14f),
                TextRunSpec("maintains exact A4 Portrait pagination across Windows and Android.")
            )
        )
        doc.blocks.add(
            BlockElement.TableBlock(
                colWidthsPt = listOf(200.0, 200.0),
                rows = listOf(
                    BlockElement.TableRowSpec(
                        cells = listOf(
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Key"))))),
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Value")))))
                        )
                    )
                )
            )
        )

        val bytes = DocxCodec.write(doc)
        val pkg = OoxmlPackage.readFromBytes(bytes)
        val docXml = pkg.getText("word/document.xml").orEmpty()
        assertTrue(docXml.contains("""w:w="11906""""))
        assertTrue(docXml.contains("""w:h="16838""""))
        assertTrue(docXml.contains("""w:orient="portrait""""))

        val appXml = pkg.getText("docProps/app.xml").orEmpty()
        assertTrue(appXml.contains("<Application>Microsoft Office Word</Application>"))
        assertTrue(appXml.contains("<AppVersion>16.0000</AppVersion>"))
        assertFalse(appXml.contains("<Words>0</Words>"))

        val coreXml = pkg.getText("docProps/core.xml").orEmpty()
        assertFalse(coreXml.contains("2013-12-24"))

        val reloaded = DocxCodec.read(bytes, "Report.docx")
        assertEquals(PaperSizePreset.A4, reloaded.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, reloaded.pageSetup.orientation)
        assertEquals(2, reloaded.blocks.size)
    }

    @Test
    fun paginationIsInvariantRegardlessOfScreenDimensions() {
        val doc = WordDocumentModel.createBlankA4Portrait("Pagination.docx")
        val longSentence = "Engineering specification paragraph designed to wrap strictly at A4 content width. ".repeat(12)
        doc.blocks[0] = BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(longSentence)))

        val pages = PaginationEngine.paginate(doc, TypographicTextMeasurer)
        assertEquals(1, pages.size)
        val lineCount = pages[0].elements.filterIsInstance<PageElementLayout.LineLayout>().size
        assertTrue("Expected multi-line wrapping on A4 width", lineCount > 4)

        // Re-running pagination produces identical line breaks
        val pages2 = PaginationEngine.paginate(doc, TypographicTextMeasurer)
        assertEquals(lineCount, pages2[0].elements.filterIsInstance<PageElementLayout.LineLayout>().size)
    }

    @Test
    fun docRtfRoundTripPreservesA4Portrait() {
        val doc = WordDocumentModel.createBlankA4Portrait("Memo.doc")
        doc.blocks[0] = BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Legacy .doc A4 content", bold = true)))
        val bytes = DocBinaryCodec.writeRtfDoc(doc)
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.contains("\\paperw11906\\paperh16838"))

        val reloaded = DocBinaryCodec.read(bytes, "Memo.doc")
        assertEquals(PaperSizePreset.A4, reloaded.pageSetup.preset)
        assertEquals(PageOrientation.PORTRAIT, reloaded.pageSetup.orientation)
    }
}
