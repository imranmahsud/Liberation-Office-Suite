package com.liberation.office.core

import com.liberation.office.presenter.PresentationDeck
import com.liberation.office.presenter.ShapeKind
import com.liberation.office.presenter.SlideBackgroundSpec
import com.liberation.office.presenter.SlideElement
import com.liberation.office.presenter.SlideModel
import com.liberation.office.presenter.SlideTextParagraph
import com.liberation.office.tabulator.CellCoord
import com.liberation.office.tabulator.CellData
import com.liberation.office.tabulator.CellValue
import com.liberation.office.tabulator.PrintPageSetup
import com.liberation.office.tabulator.SheetModel
import com.liberation.office.tabulator.WorkbookModel
import com.liberation.office.worder.BlockElement
import com.liberation.office.worder.ListKind
import com.liberation.office.worder.ParagraphStyleId
import com.liberation.office.worder.TextRunSpec
import com.liberation.office.worder.WordDocumentModel
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.Text
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * Read-only importer for OpenDocument files (.odt, .ods, .odp).
 * The content is loaded into the normal editable model and saved as Office format.
 */
object OpenDocumentCodec {

    fun isOpenDocument(bytes: ByteArray): Boolean {
        // ODF files are ZIP archives; a quick entry scan is cheap enough for sniffing.
        return runCatching { readEntry(bytes, "content.xml") != null }.getOrDefault(false)
    }

    fun readText(bytes: ByteArray, fileName: String): WordDocumentModel {
        val doc = parseContent(bytes)
        val body = XmlDomUtils.findAllByLocalName(doc.documentElement, "text").firstOrNull()
            ?: error("No text body found in this OpenDocument file")
        val blocks = mutableListOf<BlockElement>()
        appendTextBlocks(body, blocks)
        if (blocks.isEmpty()) blocks += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("")))
        return WordDocumentModel(title = fileName, pageSetup = PageSetupSpec.A4_PORTRAIT_WORD, blocks = blocks)
    }

    fun readSpreadsheet(bytes: ByteArray, fileName: String): WorkbookModel {
        val doc = parseContent(bytes)
        val spreadsheet = XmlDomUtils.findAllByLocalName(doc.documentElement, "spreadsheet").firstOrNull()
            ?: error("No spreadsheet found in this OpenDocument file")
        val sheets = mutableListOf<SheetModel>()
        for (tbl in XmlDomUtils.childElements(spreadsheet)) {
            if (!isLocal(tbl, "table")) continue
            val name = XmlDomUtils.attr(tbl, "name") ?: "Sheet${sheets.size + 1}"
            val sheet = SheetModel(
                name = name,
                printSetup = PrintPageSetup(pageSetup = PageSetupSpec.A4_PORTRAIT_EXCEL, printGridlines = true)
            )
            var rowIdx = 0
            for (rowEl in XmlDomUtils.childElements(tbl)) {
                if (!isLocal(rowEl, "table-row")) continue
                if (rowIdx > 100_000) break
                val rowRep = (XmlDomUtils.attr(rowEl, "number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 2000)
                var colIdx = 0
                for (cellEl in XmlDomUtils.childElements(rowEl)) {
                    if (!isLocal(cellEl, "table-cell") && !isLocal(cellEl, "covered-table-cell")) continue
                    if (colIdx > 1000) break
                    val colRep = (XmlDomUtils.attr(cellEl, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1000)
                    val data = cellData(cellEl)
                    if (data != null) {
                        for (r in 0 until rowRep) {
                            val targetRow = rowIdx + r
                            if (targetRow > 100_000) break
                            for (c in 0 until colRep) {
                                val targetCol = colIdx + c
                                if (targetCol > 1000) break
                                sheet.cells[CellCoord(targetRow, targetCol)] = data
                            }
                        }
                    }
                    colIdx += colRep
                }
                rowIdx += rowRep
            }
            sheets += sheet
        }
        if (sheets.isEmpty()) return WorkbookModel.createBlankA4Portrait(fileName)
        return WorkbookModel(title = fileName, sheets = sheets)
    }

    fun readPresentation(bytes: ByteArray, fileName: String): PresentationDeck {
        val doc = parseContent(bytes)
        val presentation = XmlDomUtils.findAllByLocalName(doc.documentElement, "presentation").firstOrNull()
            ?: error("No presentation found in this OpenDocument file")
        val slideW = PageSetupSpec.A4_LONG_PT
        val slideH = PageSetupSpec.A4_SHORT_PT
        val slides = mutableListOf<SlideModel>()
        for (page in XmlDomUtils.childElements(presentation)) {
            if (!isLocal(page, "page")) continue
            val elements = mutableListOf<SlideElement>()
            collectFrames(page, elements, slideW, slideH)
            val notes = mutableListOf<String>()
            for (notesEl in XmlDomUtils.findAllByLocalName(page, "notes")) {
                for (p in XmlDomUtils.findAllByLocalName(notesEl, "p")) {
                    val t = inlineText(p).trim()
                    if (t.isNotEmpty()) notes += t
                }
            }
            slides += SlideModel(
                background = SlideBackgroundSpec.Solid(0xFFFFFFFF.toInt()),
                elements = elements,
                speakerNotes = notes.joinToString("\n")
            )
        }
        if (slides.isEmpty()) return PresentationDeck.createBlankA4Landscape(fileName)
        return PresentationDeck(
            title = fileName,
            slideSetup = PageSetupSpec(
                preset = PaperSizePreset.A4,
                orientation = PageOrientation.LANDSCAPE,
                widthPt = slideW,
                heightPt = slideH,
                margins = MarginsPt.ZERO
            ),
            slides = slides
        )
    }

    private fun parseContent(bytes: ByteArray): org.w3c.dom.Document {
        val xml = readEntry(bytes, "content.xml") ?: error("Not an OpenDocument file: content.xml is missing")
        return XmlDomUtils.parse(xml)
    }

    private fun readEntry(bytes: ByteArray, entryName: String): ByteArray? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (e.name.equals(entryName, ignoreCase = true)) return zis.readBytes()
                e = zis.nextEntry
            }
        }
        return null
    }

    private fun isLocal(el: Element, name: String): Boolean =
        el.localName == name || el.nodeName == name || el.nodeName.endsWith(":$name")

    private fun inlineText(el: Element): String {
        val sb = StringBuilder()
        appendInline(el, sb)
        return sb.toString()
    }

    private fun appendInline(node: Node, sb: StringBuilder) {
        val children = node.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            when (n) {
                is Text -> sb.append(n.data)
                is Element -> when {
                    isLocal(n, "s") -> {
                        val count = XmlDomUtils.attr(n, "c")?.toIntOrNull() ?: 1
                        sb.append(" ".repeat(count.coerceIn(1, 50)))
                    }
                    isLocal(n, "tab") -> sb.append('\t')
                    isLocal(n, "line-break") -> sb.append(' ')
                    isLocal(n, "annotation") || isLocal(n, "note") || isLocal(n, "frame") ||
                        isLocal(n, "image") || isLocal(n, "bookmark") -> {}
                    else -> appendInline(n, sb)
                }
            }
        }
    }

    private fun appendTextBlocks(parent: Element, blocks: MutableList<BlockElement>) {
        for (child in XmlDomUtils.childElements(parent)) {
            when {
                isLocal(child, "p") -> {
                    val t = inlineText(child).trim()
                    if (t.isNotEmpty()) blocks += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(t)))
                }
                isLocal(child, "h") -> {
                    val t = inlineText(child).trim()
                    if (t.isNotEmpty()) {
                        val level = XmlDomUtils.attr(child, "outline-level")?.toIntOrNull() ?: 1
                        val style = when (level) {
                            1 -> ParagraphStyleId.HEADING_1
                            2 -> ParagraphStyleId.HEADING_2
                            else -> ParagraphStyleId.HEADING_3
                        }
                        blocks += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(t)), styleId = style)
                    }
                }
                isLocal(child, "list") -> appendList(child, blocks, 0)
                isLocal(child, "table") -> appendTable(child, blocks)
                isLocal(child, "section") || isLocal(child, "index-body") -> appendTextBlocks(child, blocks)
            }
        }
    }

    private fun appendList(listEl: Element, blocks: MutableList<BlockElement>, level: Int) {
        for (item in XmlDomUtils.childElements(listEl)) {
            if (isLocal(item, "list-item")) {
                for (c in XmlDomUtils.childElements(item)) {
                    when {
                        isLocal(c, "p") || isLocal(c, "h") -> {
                            val t = inlineText(c).trim()
                            if (t.isNotEmpty()) {
                                blocks += BlockElement.ParagraphBlock(
                                    runs = listOf(TextRunSpec(t)),
                                    listKind = ListKind.BULLET,
                                    listLevel = level
                                )
                            }
                        }
                        isLocal(c, "list") -> appendList(c, blocks, level + 1)
                    }
                }
            } else if (isLocal(item, "list")) {
                appendList(item, blocks, level + 1)
            }
        }
    }

    private fun appendTable(tableEl: Element, blocks: MutableList<BlockElement>) {
        val rows = mutableListOf<BlockElement.TableRowSpec>()
        for (r in XmlDomUtils.childElements(tableEl)) {
            if (!isLocal(r, "table-row")) continue
            val cells = mutableListOf<BlockElement.TableCellSpec>()
            for (c in XmlDomUtils.childElements(r)) {
                if (!isLocal(c, "table-cell") && !isLocal(c, "covered-table-cell")) continue
                val paras = mutableListOf<BlockElement.ParagraphBlock>()
                for (p in XmlDomUtils.childElements(c)) {
                    if (isLocal(p, "p") || isLocal(p, "h")) {
                        val t = inlineText(p).trim()
                        if (t.isNotEmpty()) paras += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(t)))
                    }
                }
                if (paras.isEmpty()) paras += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("")))
                val span = (XmlDomUtils.attr(c, "number-columns-spanned")?.toIntOrNull() ?: 1).coerceAtLeast(1)
                cells += BlockElement.TableCellSpec(paragraphs = paras, gridSpan = span)
            }
            if (cells.isNotEmpty()) {
                rows += BlockElement.TableRowSpec(cells)
                if (rows.size >= 500) break
            }
        }
        if (rows.isNotEmpty()) {
            val cols = rows.maxOf { it.cells.size }.coerceIn(1, 12)
            blocks += BlockElement.TableBlock(
                colWidthsPt = List(cols) { 490.0 / cols },
                rows = rows
            )
        }
    }

    private fun cellData(cell: Element): CellData? {
        val type = XmlDomUtils.attr(cell, "value-type")
        when (type) {
            "float", "percentage", "currency" -> {
                val v = XmlDomUtils.attr(cell, "value")?.toDoubleOrNull() ?: return null
                return CellData(rawInput = v.toString(), evaluated = CellValue.NumberVal(v))
            }
            "boolean" -> {
                val b = XmlDomUtils.attr(cell, "boolean-value")?.equals("true", ignoreCase = true) ?: false
                return CellData(rawInput = if (b) "TRUE" else "FALSE", evaluated = CellValue.BoolVal(b))
            }
            "date" -> {
                val d = XmlDomUtils.attr(cell, "date-value") ?: return null
                return CellData(rawInput = d, evaluated = CellValue.TextVal(d))
            }
            "time" -> {
                val d = XmlDomUtils.attr(cell, "time-value") ?: return null
                return CellData(rawInput = d, evaluated = CellValue.TextVal(d))
            }
            "string" -> {
                val s = XmlDomUtils.attr(cell, "string-value")
                if (!s.isNullOrEmpty()) {
                    return CellData(rawInput = s, evaluated = CellValue.TextVal(s))
                }
            }
        }
        val texts = mutableListOf<String>()
        for (p in XmlDomUtils.childElements(cell)) {
            if (isLocal(p, "p")) texts += inlineText(p)
        }
        val joined = texts.joinToString("\n").trim()
        if (joined.isEmpty()) return null
        return CellData(rawInput = joined, evaluated = CellValue.TextVal(joined))
    }

    private fun collectFrames(parent: Element, out: MutableList<SlideElement>, slideW: Double, slideH: Double) {
        for (child in XmlDomUtils.childElements(parent)) {
            when {
                isLocal(child, "frame") -> {
                    val paragraphs = mutableListOf<SlideTextParagraph>()
                    for (tb in XmlDomUtils.childElements(child)) {
                        if (isLocal(tb, "text-box")) collectSlideParagraphs(tb, paragraphs)
                    }
                    if (paragraphs.isNotEmpty()) {
                        val x = lengthToPt(XmlDomUtils.attr(child, "x")) ?: 36.0
                        val y = lengthToPt(XmlDomUtils.attr(child, "y")) ?: 36.0
                        val w = lengthToPt(XmlDomUtils.attr(child, "width")) ?: (slideW - 72.0)
                        val h = lengthToPt(XmlDomUtils.attr(child, "height")) ?: 60.0
                        out += SlideElement.ShapeElement(
                            xPt = x.coerceAtLeast(0.0),
                            yPt = y.coerceAtLeast(0.0),
                            widthPt = w.coerceAtLeast(20.0),
                            heightPt = h.coerceAtLeast(20.0),
                            shapeKind = ShapeKind.TEXT_BOX,
                            isTextBox = true,
                            paragraphs = paragraphs
                        )
                    }
                }
                isLocal(child, "g") || isLocal(child, "page") -> collectFrames(child, out, slideW, slideH)
            }
        }
    }

    private fun collectSlideParagraphs(parent: Element, out: MutableList<SlideTextParagraph>) {
        for (child in XmlDomUtils.childElements(parent)) {
            when {
                isLocal(child, "p") -> {
                    val t = inlineText(child).trim()
                    if (t.isNotEmpty()) {
                        out += SlideTextParagraph(runs = listOf(TextRunSpec(t)))
                    }
                }
                isLocal(child, "list") -> {
                    for (item in XmlDomUtils.childElements(child)) {
                        if (!isLocal(item, "list-item")) continue
                        for (p in XmlDomUtils.childElements(item)) {
                            if (isLocal(p, "p")) {
                                val t = inlineText(p).trim()
                                if (t.isNotEmpty()) {
                                    out += SlideTextParagraph(runs = listOf(TextRunSpec(t)), bulleted = true)
                                }
                            }
                        }
                    }
                }
                isLocal(child, "list-item") -> collectSlideParagraphs(child, out)
            }
        }
    }

    private fun lengthToPt(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim().lowercase()
        val num = Regex("^-?\\d+(\\.\\d+)?").find(s)?.value?.toDoubleOrNull() ?: return null
        return when {
            s.endsWith("cm") -> num * 28.3465
            s.endsWith("mm") -> num * 2.83465
            s.endsWith("in") -> num * 72.0
            s.endsWith("pt") -> num
            s.endsWith("pc") -> num * 12.0
            else -> num
        }
    }
}
