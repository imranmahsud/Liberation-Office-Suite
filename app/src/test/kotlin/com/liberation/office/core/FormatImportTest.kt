package com.liberation.office.core

import com.liberation.office.worder.BlockElement
import com.liberation.office.worder.ListKind
import com.liberation.office.worder.ParagraphStyleId
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FormatImportTest {

    private fun zipWithContent(contentXml: String): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("mimetype"))
            zos.write("application/vnd.oasis.opendocument.text".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("content.xml"))
            zos.write(contentXml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return bos.toByteArray()
    }

    @Test
    fun readsOdtParagraphsHeadingsAndLists() {
        val xml = """
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body><office:text>
                <text:h text:outline-level="1">Report Title</text:h>
                <text:p>First paragraph of the report.</text:p>
                <text:list><text:list-item><text:p>Item one</text:p></text:list-item></text:list>
                <text:p>Second<text:s text:c="2"/>line.</text:p>
              </office:text></office:body>
            </office:document-content>
        """.trimIndent()
        val doc = OpenDocumentCodec.readText(zipWithContent(xml), "Report.odt")
        assertEquals("Report.odt", doc.title)
        val paras = doc.blocks.filterIsInstance<BlockElement.ParagraphBlock>()
        assertEquals(4, paras.size)
        assertEquals(ParagraphStyleId.HEADING_1, paras[0].styleId)
        assertEquals("First paragraph of the report.", paras[1].fullText())
        assertEquals(ListKind.BULLET, paras[2].listKind)
        assertEquals("Second  line.", paras[3].fullText())
    }

    @Test
    fun readsOdsCells() {
        val xml = """
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body><office:spreadsheet>
                <table:table table:name="Budget">
                  <table:table-row>
                    <table:table-cell office:value-type="string"><text:p>Item</text:p></table:table-cell>
                    <table:table-cell office:value-type="float" office:value="42.5"/>
                  </table:table-row>
                </table:table>
              </office:spreadsheet></office:body>
            </office:document-content>
        """.trimIndent()
        val wb = OpenDocumentCodec.readSpreadsheet(zipWithContent(xml), "Budget.ods")
        assertEquals("Budget", wb.sheets[0].name)
        assertEquals("Item", wb.activeSheet.cells[com.liberation.office.tabulator.CellCoord(0, 0)]?.evaluated?.asDisplayString())
        assertEquals(42.5, (wb.activeSheet.cells[com.liberation.office.tabulator.CellCoord(0, 1)]?.evaluated as com.liberation.office.tabulator.CellValue.NumberVal).value)
    }

    @Test
    fun readsOdpSlides() {
        val xml = """
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body><office:presentation>
                <draw:page draw:name="Slide1">
                  <draw:frame svg:x="2cm" svg:y="3cm" svg:width="10cm" svg:height="4cm">
                    <draw:text-box><text:p>Hello slide</text:p></draw:text-box>
                  </draw:frame>
                </draw:page>
              </office:presentation></office:body>
            </office:document-content>
        """.trimIndent()
        val deck = OpenDocumentCodec.readPresentation(zipWithContent(xml), "Talk.odp")
        assertEquals(1, deck.slides.size)
        val shape = deck.slides[0].elements.first() as com.liberation.office.presenter.SlideElement.ShapeElement
        assertEquals("Hello slide", shape.fullText())
        assertTrue(shape.xPt in 56.0..58.0)
    }

    @Test
    fun readsMarkdownAndHtml() {
        val md = "# Title\n\nHello **world**.\n\n- one\n- two"
        val doc = TextImportCodec.readMarkdown(md, "Notes.md")
        val paras = doc.blocks.filterIsInstance<BlockElement.ParagraphBlock>()
        assertEquals(ParagraphStyleId.HEADING_1, paras[0].styleId)
        assertEquals("Hello world.", paras[1].fullText())
        assertEquals(ListKind.BULLET, paras[2].listKind)
        assertEquals("two", paras[3].fullText())

        val html = "<html><body><h2>Heading</h2><p>Some &amp; text</p><ul><li>Alpha</li></ul></body></html>"
        val htmlDoc = TextImportCodec.readHtml(html, "Page.html")
        val htmlParas = htmlDoc.blocks.filterIsInstance<BlockElement.ParagraphBlock>()
        assertEquals(ParagraphStyleId.HEADING_2, htmlParas[0].styleId)
        assertEquals("Heading", htmlParas[0].fullText())
        assertEquals("Some & text", htmlParas[1].fullText())
        assertEquals(ListKind.BULLET, htmlParas[2].listKind)
    }

    @Test
    fun pickerMimeListsHideUnsupportedFormats() {
        val all = SupportedFormats.allPickerMimes.toSet()
        assertTrue("application/pdf" in all)
        assertTrue("application/vnd.oasis.opendocument.text" in all)
        assertTrue("audio/mpeg" !in all)
        assertTrue("*/*" !in all)
        assertTrue("application/vnd.oasis.opendocument.text" !in SupportedFormats.tabulatorPickerMimes.toSet())
    }
}
