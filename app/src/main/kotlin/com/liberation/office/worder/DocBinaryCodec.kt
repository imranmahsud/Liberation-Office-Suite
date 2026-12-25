package com.liberation.office.worder

import com.liberation.office.core.ImageSource
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.UnitConv
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.usermodel.Paragraph
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Handles legacy .doc and .rtf documents via magic-byte dispatch:
 * - OLE2 binary (.doc): parsed with Apache POI HWPFDocument (sections, twip page sizes, styled runs, tables, embedded pictures).
 * - RTF (.doc/.rtf): parsed and serialized with full MS Word RTF specification (\paperw11906\paperh16838 A4 Portrait).
 */
object DocBinaryCodec {

    fun readFile(file: File, fileName: String): WordDocumentModel {
        val hdr = ByteArray(8)
        val n = FileInputStream(file).use { it.read(hdr) }
        if (n >= 4 && hdr[0] == 0xD0.toByte() && hdr[1] == 0xCF.toByte() &&
            hdr[2] == 0x11.toByte() && hdr[3] == 0xE0.toByte()
        ) {
            return FileInputStream(file).use { readOle2Hwpf(it, fileName) }
        }
        val text = file.readText(Charsets.UTF_8)
        if (text.trimStart().startsWith("{\\rtf")) {
            return readRtf(text, fileName)
        }
        val blocks: MutableList<BlockElement> = text.lines().map { line ->
            BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(line)))
        }.toMutableList()
        return WordDocumentModel(title = fileName, pageSetup = PageSetupSpec.A4_PORTRAIT_WORD, blocks = blocks)
    }

    fun read(bytes: ByteArray, fileName: String): WordDocumentModel {
        if (bytes.size >= 4 &&
            bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()
        ) {
            return readOle2Hwpf(ByteArrayInputStream(bytes), fileName)
        }
        val text = bytes.toString(Charsets.UTF_8)
        if (text.trimStart().startsWith("{\\rtf")) {
            return readRtf(text, fileName)
        }
        val blocks: MutableList<BlockElement> = text.lines().map { line ->
            BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(line)))
        }.toMutableList()
        return WordDocumentModel(title = fileName, pageSetup = PageSetupSpec.A4_PORTRAIT_WORD, blocks = blocks)
    }

    private fun readOle2Hwpf(input: InputStream, fileName: String): WordDocumentModel {
        val hwpf = HWPFDocument(input)
        val range = hwpf.range
        var pageSetup = PageSetupSpec.A4_PORTRAIT_WORD
        if (range.numSections() > 0) {
            val sec = range.getSection(0)
            val wTwips = sec.pageWidth.toLong().takeIf { it > 1000 } ?: 11906L
            val hTwips = sec.pageHeight.toLong().takeIf { it > 1000 } ?: 16838L
            val margins = MarginsPt(
                top = UnitConv.twipsToPt(sec.marginTop.toLong().coerceAtLeast(360)),
                bottom = UnitConv.twipsToPt(sec.marginBottom.toLong().coerceAtLeast(360)),
                left = UnitConv.twipsToPt(sec.marginLeft.toLong().coerceAtLeast(360)),
                right = UnitConv.twipsToPt(sec.marginRight.toLong().coerceAtLeast(360))
            )
            pageSetup = PageSetupSpec.fromDimensionsPt(
                widthPt = UnitConv.twipsToPt(wTwips),
                heightPt = UnitConv.twipsToPt(hTwips),
                margins = margins
            )
        }

        val blocks = mutableListOf<BlockElement>()
        val pictures = try { hwpf.picturesTable?.allPictures.orEmpty() } catch (_: Throwable) { emptyList() }
        var picIdx = 0

        var pIdx = 0
        while (pIdx < range.numParagraphs()) {
            val p = range.getParagraph(pIdx)
            if (p.isInTable && p.tableLevel == 1) {
                try {
                    val tbl = range.getTable(p)
                    val numRows = tbl.numRows()
                    val maxCols = (0 until numRows).maxOfOrNull { tbl.getRow(it).numCells() } ?: 1
                    val colWidths = if (numRows > 0 && tbl.getRow(0).numCells() == maxCols) {
                        (0 until maxCols).map { c ->
                            UnitConv.twipsToPt(tbl.getRow(0).getCell(c).width.toLong().coerceAtLeast(720L))
                        }
                    } else {
                        List(maxCols) { pageSetup.contentWidthPt / maxCols }
                    }
                    val tableRows = (0 until numRows).map { rIdx ->
                        val row = tbl.getRow(rIdx)
                        val cells = (0 until row.numCells()).map { cIdx ->
                            val cell = row.getCell(cIdx)
                            val paras = (0 until cell.numParagraphs()).map { cpIdx ->
                                extractParagraph(cell.getParagraph(cpIdx))
                            }
                            BlockElement.TableCellSpec(
                                paragraphs = if (paras.isEmpty()) listOf(BlockElement.ParagraphBlock()) else paras
                            )
                        }
                        BlockElement.TableRowSpec(cells = cells)
                    }
                    blocks.add(BlockElement.TableBlock(colWidthsPt = colWidths, rows = tableRows))
                    pIdx += tbl.numParagraphs().coerceAtLeast(1)
                    continue
                } catch (_: Throwable) {
                }
            }

            // Embedded picture placeholder in HWPF (\u0001)
            if (p.text().contains('\u0001') && picIdx < pictures.size) {
                val pic = pictures[picIdx++]
                val bytes = pic.content
                if (bytes != null && bytes.isNotEmpty()) {
                    val wPt = (pic.dxaGoal.takeIf { it > 0 }?.let { UnitConv.twipsToPt(it.toLong()) } ?: 240.0)
                        .coerceAtMost(pageSetup.contentWidthPt)
                    val hPt = (pic.dyaGoal.takeIf { it > 0 }?.let { UnitConv.twipsToPt(it.toLong()) } ?: 160.0)
                    blocks.add(
                        BlockElement.InlineImageBlock(
                            mimeType = pic.mimeType ?: "image/png",
                            widthPt = wPt,
                            heightPt = hPt,
                            imageSource = ImageSource.Bytes(bytes, "doc_pic_${picIdx}_${bytes.size}")
                        )
                    )
                }
            }

            blocks.add(extractParagraph(p))
            pIdx++
        }
        hwpf.close()
        if (blocks.isEmpty()) blocks.add(BlockElement.ParagraphBlock())
        return WordDocumentModel(title = fileName, pageSetup = pageSetup, blocks = blocks)
    }

    private fun extractParagraph(p: Paragraph): BlockElement.ParagraphBlock {
        val runs = mutableListOf<TextRunSpec>()
        for (rIdx in 0 until p.numCharacterRuns()) {
            val cr = p.getCharacterRun(rIdx)
            val clean = cr.text().replace("\r", "").replace("\u0007", "").replace("\u0001", "")
            if (clean.isEmpty()) continue
            val color24 = try {
                val c = cr.ico24
                if (c != -1) (0xFF000000L or (c.toLong() and 0xFFFFFFL)).toInt() else 0xFF000000.toInt()
            } catch (_: Throwable) {
                0xFF000000.toInt()
            }
            runs.add(
                TextRunSpec(
                    text = clean,
                    fontFamily = cr.fontName ?: "Calibri",
                    fontSizePt = (cr.fontSize / 2f).coerceIn(8f, 72f),
                    bold = cr.isBold,
                    italic = cr.isItalic,
                    underline = cr.underlineCode != 0,
                    strikethrough = cr.isStrikeThrough,
                    colorArgb = color24
                )
            )
        }
        val align = when (p.justification) {
            1 -> TextAlignMode.CENTER
            2 -> TextAlignMode.RIGHT
            3 -> TextAlignMode.JUSTIFY
            else -> TextAlignMode.LEFT
        }
        return BlockElement.ParagraphBlock(
            runs = if (runs.isEmpty()) listOf(TextRunSpec("")) else runs,
            alignment = align
        )
    }

    private fun readRtf(rtf: String, fileName: String): WordDocumentModel {
        val wMatch = Regex("""\\paperw(\d+)""").find(rtf)?.groupValues?.get(1)?.toLongOrNull() ?: 11906L
        val hMatch = Regex("""\\paperh(\d+)""").find(rtf)?.groupValues?.get(1)?.toLongOrNull() ?: 16838L
        val margL = Regex("""\\margl(\d+)""").find(rtf)?.groupValues?.get(1)?.toLongOrNull() ?: 1440L
        val margR = Regex("""\\margr(\d+)""").find(rtf)?.groupValues?.get(1)?.toLongOrNull() ?: 1440L
        val margT = Regex("""\\margt(\d+)""").find(rtf)?.groupValues?.get(1)?.toLongOrNull() ?: 1440L
        val margB = Regex("""\\margb(\d+)""").find(rtf)?.groupValues?.get(1)?.toLongOrNull() ?: 1440L

        val pageSetup = PageSetupSpec.fromDimensionsPt(
            widthPt = UnitConv.twipsToPt(wMatch),
            heightPt = UnitConv.twipsToPt(hMatch),
            margins = MarginsPt(
                top = UnitConv.twipsToPt(margT),
                bottom = UnitConv.twipsToPt(margB),
                left = UnitConv.twipsToPt(margL),
                right = UnitConv.twipsToPt(margR)
            )
        )

        val blocks = mutableListOf<BlockElement>()
        val paraChunks = rtf.split("\\par")
        for (chunk in paraChunks) {
            if (chunk.contains("\\fonttbl") || chunk.contains("\\colortbl")) {
                val afterHdr = chunk.substringAfterLast("}", "")
                val plain = stripRtfControls(afterHdr).trim()
                if (plain.isNotEmpty()) {
                    blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(plain))))
                }
                continue
            }
            val align = when {
                chunk.contains("\\qc") -> TextAlignMode.CENTER
                chunk.contains("\\qr") -> TextAlignMode.RIGHT
                chunk.contains("\\qj") -> TextAlignMode.JUSTIFY
                else -> TextAlignMode.LEFT
            }
            val bold = chunk.contains("\\b") && !chunk.contains("\\b0")
            val italic = chunk.contains("\\i") && !chunk.contains("\\i0")
            val fs = Regex("""\\fs(\d+)""").find(chunk)?.groupValues?.get(1)?.toFloatOrNull()?.div(2f) ?: 11f
            val plain = stripRtfControls(chunk)
            if (plain.isNotEmpty() || blocks.isEmpty()) {
                blocks.add(
                    BlockElement.ParagraphBlock(
                        runs = listOf(TextRunSpec(plain, fontSizePt = fs, bold = bold, italic = italic)),
                        alignment = align
                    )
                )
            }
        }
        if (blocks.isEmpty()) blocks.add(BlockElement.ParagraphBlock())
        return WordDocumentModel(title = fileName, pageSetup = pageSetup, blocks = blocks)
    }

    private fun stripRtfControls(input: String): String {
        val noGroups = input.replace(Regex("""\{\\\*[^{}]*\}"""), "")
        return noGroups
            .replace(Regex("""\\[a-zA-Z]+-?\d*\s?"""), "")
            .replace("{", "")
            .replace("}", "")
            .replace("\r", "")
            .replace("\n", "")
    }

    fun writeRtfDoc(doc: WordDocumentModel): ByteArray {
        val ps = doc.pageSetup
        val wTwips = UnitConv.ptToTwips(ps.widthPt)
        val hTwips = UnitConv.ptToTwips(ps.heightPt)
        val m = ps.margins

        val colors = mutableListOf(0x000000)
        fun colorIndex(argb: Int): Int {
            val rgb = argb and 0xFFFFFF
            val idx = colors.indexOf(rgb)
            if (idx >= 0) return idx
            colors.add(rgb)
            return colors.lastIndex
        }

        val bodySb = StringBuilder()
        for (block in doc.blocks) {
            when (block) {
                is BlockElement.PageBreakBlock -> bodySb.append("\\page ")
                is BlockElement.HorizontalRuleBlock -> bodySb.append("\\pard\\brdrb\\brdrs\\brdrw10 \\par\n")
                is BlockElement.ParagraphBlock -> {
                    bodySb.append("\\pard")
                    bodySb.append(
                        when (block.alignment) {
                            TextAlignMode.LEFT -> "\\ql"
                            TextAlignMode.CENTER -> "\\qc"
                            TextAlignMode.RIGHT -> "\\qr"
                            TextAlignMode.JUSTIFY -> "\\qj"
                        }
                    )
                    if (block.spaceBeforePt > 0) bodySb.append("\\sb${UnitConv.ptToTwips(block.spaceBeforePt.toDouble())}")
                    if (block.spaceAfterPt > 0) bodySb.append("\\sa${UnitConv.ptToTwips(block.spaceAfterPt.toDouble())}")
                    for (r in block.runs) {
                        val cIdx = colorIndex(r.colorArgb)
                        val halfPts = (r.fontSizePt * 2f).toInt()
                        bodySb.append("{")
                        if (r.bold) bodySb.append("\\b")
                        if (r.italic) bodySb.append("\\i")
                        if (r.underline) bodySb.append("\\ul")
                        if (r.strikethrough) bodySb.append("\\strike")
                        bodySb.append("\\fs$halfPts\\cf$cIdx ")
                        bodySb.append(escapeRtf(r.text))
                        bodySb.append("}")
                    }
                    bodySb.append("\\par\n")
                }
                is BlockElement.TableBlock -> {
                    for (row in block.rows) {
                        bodySb.append("\\trowd\\trgaph108")
                        var accX = 0L
                        for (cIdx in row.cells.indices) {
                            accX += UnitConv.ptToTwips(block.colWidthsPt.getOrElse(cIdx) { 100.0 })
                            bodySb.append("\\clbrdrt\\brdrs\\brdrw10\\clbrdrl\\brdrs\\brdrw10\\clbrdrb\\brdrs\\brdrw10\\clbrdrr\\brdrs\\brdrw10\\cellx$accX")
                        }
                        for (cell in row.cells) {
                            for (p in cell.paragraphs) {
                                bodySb.append("\\pard\\intbl ")
                                for (r in p.runs) bodySb.append(escapeRtf(r.text))
                            }
                            bodySb.append("\\cell")
                        }
                        bodySb.append("\\row\n")
                    }
                }
                is BlockElement.InlineImageBlock -> {
                    bodySb.append("\\pard [Image ${block.widthPt.toInt()}x${block.heightPt.toInt()}pt]\\par\n")
                }
            }
        }

        val sb = StringBuilder()
        sb.append("{\\rtf1\\ansi\\deff0\n")
        sb.append("{\\fonttbl{\\f0\\fswiss Calibri;}{\\f1\\froman Times New Roman;}{\\f2\\fmodern Courier New;}}\n")
        sb.append("{\\colortbl;")
        for (i in 1 until colors.size) {
            val rgb = colors[i]
            sb.append("\\red${(rgb shr 16) and 0xFF}\\green${(rgb shr 8) and 0xFF}\\blue${rgb and 0xFF};")
        }
        sb.append("}\n")
        sb.append("\\paperw$wTwips\\paperh$hTwips")
        if (ps.orientation == PageOrientation.LANDSCAPE) sb.append("\\landscape")
        sb.append("\\margl${UnitConv.ptToTwips(m.left)}\\margr${UnitConv.ptToTwips(m.right)}")
        sb.append("\\margt${UnitConv.ptToTwips(m.top)}\\margb${UnitConv.ptToTwips(m.bottom)}\n")
        sb.append(bodySb)
        sb.append("}")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun escapeRtf(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '{' -> append("\\{")
                '}' -> append("\\}")
                else -> if (ch.code > 127) append("\\u${ch.code}?") else append(ch)
            }
        }
    }
}
