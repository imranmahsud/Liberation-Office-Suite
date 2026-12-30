package com.liberation.office.tabulator

import com.liberation.office.core.DocumentMetrics
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OfficeAppKind
import com.liberation.office.core.OfficeMetadataSanitizer
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.PaperSizePreset
import com.liberation.office.core.UnitConv
import com.liberation.office.core.XmlDomUtils
import org.w3c.dom.Element

/**
 * ECMA-376 .xlsx / .xlsm reader and lossless writer.
 * Reads xl/workbook.xml, xl/sharedStrings.xml, xl/styles.xml, and xl/worksheets/sheet*.xml,
 * and mutates edited worksheets/styles/sharedStrings in-place inside OoxmlPackage so all
 * untouched parts (themes, charts, drawings, pivot tables, macros) remain intact.
 */
object XlsxCodec {

    private const val NS_MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val NS_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    fun read(bytes: ByteArray, fileName: String): WorkbookModel =
        read(OoxmlPackage.readFromBytes(bytes), fileName)

    fun read(pkg: OoxmlPackage, fileName: String): WorkbookModel {
        val sharedStrings = parseSharedStrings(pkg)
        val themeColors = parseThemeColors(pkg)
        val styles = parseStyles(pkg, themeColors)
        val sheetTargets = parseSheetTargets(pkg)
        val printAreas = parsePrintAreas(pkg)

        val sheets = mutableListOf<SheetModel>()
        for ((name, path, isHidden) in sheetTargets) {
            val xmlBytes = pkg.getBytes(path) ?: continue
            sheets.add(parseWorksheet(name, path, xmlBytes, sharedStrings, styles, isHidden, printAreas[name]))
        }

        if (sheets.isEmpty()) {
            return WorkbookModel.createBlankA4Portrait(fileName).copy(originalOoxmlPackage = pkg)
        }
        val activeIdx = sheets.indexOfFirst { !it.isHidden }.coerceAtLeast(0)
        val wb = WorkbookModel(title = fileName, sheets = sheets, activeSheetIndex = activeIdx, originalOoxmlPackage = pkg)
        FormulaEngine.recalculateWorkbook(wb, preserveCachedOnError = true)
        return wb
    }

    fun write(workbook: WorkbookModel): ByteArray {
        val pkg = workbook.originalOoxmlPackage ?: createSkeletonXlsxPackage()
        val sharedStrings = mutableListOf<String>()
        val sharedIndex = mutableMapOf<String, Int>()

        fun internString(s: String): Int = sharedIndex.getOrPut(s) {
            sharedStrings.add(s)
            sharedStrings.size - 1
        }

        val uniqueStyles = LinkedHashMap<CellStyleSpec, Int>()
        uniqueStyles[CellStyleSpec()] = 0
        for (sheet in workbook.sheets) {
            for (cell in sheet.cells.values) {
                if (!uniqueStyles.containsKey(cell.style)) {
                    uniqueStyles[cell.style] = uniqueStyles.size
                }
            }
        }

        val sheetRelEntries = mutableListOf<Triple<String, Int, String>>() // name, sheetId, path
        for (i in workbook.sheets.indices) {
            val sheet = workbook.sheets[i]
            val path = sheet.originalSheetXmlPath ?: "xl/worksheets/sheet${i + 1}.xml"
            val sheetXml = buildWorksheetXml(sheet, uniqueStyles, ::internString)
            pkg.putText(path, sheetXml)
            sheetRelEntries.add(Triple(sheet.name, i + 1, path))
        }

        pkg.remove("xl/calcChain.xml")
        pkg.putText("xl/sharedStrings.xml", buildSharedStringsXml(sharedStrings))
        pkg.putText("xl/styles.xml", buildStylesXml(uniqueStyles.keys.toList()))
        pkg.putText("xl/workbook.xml", buildWorkbookXml(sheetRelEntries))
        pkg.putText("xl/_rels/workbook.xml.rels", buildWorkbookRelsXml(pkg, sheetRelEntries))
        ensureContentTypes(pkg, sheetRelEntries.map { "/${it.third}" })

        val totalCells = workbook.sheets.sumOf { it.cells.size }
        OfficeMetadataSanitizer.sanitizeOoxml(
            pkg = pkg,
            appKind = OfficeAppKind.TABULATOR,
            metrics = DocumentMetrics(
                pages = workbook.sheets.size,
                words = totalCells.coerceAtLeast(1),
                characters = (totalCells * 6).coerceAtLeast(6)
            )
        )
        return pkg.toByteArray()
    }

    private fun parseSharedStrings(pkg: OoxmlPackage): List<String> {
        val bytes = pkg.getBytes("xl/sharedStrings.xml") ?: return emptyList()
        val doc = XmlDomUtils.parse(bytes)
        val sis = XmlDomUtils.childElementsByLocalName(doc.documentElement, "si")
        return sis.map { si ->
            val ts = XmlDomUtils.findAllByLocalName(si, "t")
            ts.joinToString("") { it.textContent.orEmpty() }
        }
    }

    private data class ParsedStyles(
        val cellXfs: List<CellStyleSpec>
    )

    private fun parseStyles(pkg: OoxmlPackage, themeColors: List<Int>): ParsedStyles {
        val bytes = pkg.getBytes("xl/styles.xml") ?: return ParsedStyles(listOf(CellStyleSpec()))
        val doc = XmlDomUtils.parse(bytes)
        val root = doc.documentElement

        val numFmtsMap = mutableMapOf(
            0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00",
            9 to "0%", 10 to "0.00%", 11 to "0.00E+00", 14 to "yyyy-mm-dd",
            22 to "yyyy-mm-dd hh:mm", 44 to "$#,##0.00", 49 to "@"
        )
        XmlDomUtils.firstChildByLocalName(root, "numFmts")?.let { nfContainer ->
            for (nf in XmlDomUtils.childElementsByLocalName(nfContainer, "numFmt")) {
                val id = XmlDomUtils.attr(nf, "numFmtId")?.toIntOrNull() ?: continue
                val code = XmlDomUtils.attr(nf, "formatCode") ?: continue
                numFmtsMap[id] = code
            }
        }

        data class FontDef(
            val family: String = "Calibri",
            val sizePt: Float = 11f,
            val bold: Boolean = false,
            val italic: Boolean = false,
            val underline: Boolean = false,
            val strike: Boolean = false,
            val colorArgb: Int = 0xFF000000.toInt()
        )

        fun isXmlFlagEnabled(el: Element?): Boolean {
            if (el == null) return false
            val v = XmlDomUtils.attr(el, "val")?.trim()?.lowercase()
            return v == null || (v != "0" && v != "false" && v != "none")
        }

        val fonts = XmlDomUtils.firstChildByLocalName(root, "fonts")?.let { fontsEl ->
            XmlDomUtils.childElementsByLocalName(fontsEl, "font").map { f ->
                val name = XmlDomUtils.firstChildByLocalName(f, "name")?.let { XmlDomUtils.attr(it, "val") } ?: "Calibri"
                val sz = XmlDomUtils.firstChildByLocalName(f, "sz")?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() } ?: 11f
                val b = isXmlFlagEnabled(XmlDomUtils.firstChildByLocalName(f, "b"))
                val i = isXmlFlagEnabled(XmlDomUtils.firstChildByLocalName(f, "i"))
                val u = isXmlFlagEnabled(XmlDomUtils.firstChildByLocalName(f, "u"))
                val s = isXmlFlagEnabled(XmlDomUtils.firstChildByLocalName(f, "strike"))
                val color = XmlDomUtils.firstChildByLocalName(f, "color")?.let { parseRgbAttr(it, themeColors) } ?: 0xFF000000.toInt()
                FontDef(name, sz, b, i, u, s, color)
            }
        } ?: listOf(FontDef())

        val fills = XmlDomUtils.firstChildByLocalName(root, "fills")?.let { fillsEl ->
            XmlDomUtils.childElementsByLocalName(fillsEl, "fill").map { fill ->
                val pf = XmlDomUtils.firstChildByLocalName(fill, "patternFill")
                val pt = pf?.let { XmlDomUtils.attr(it, "patternType") }
                if (pt == "solid") {
                    pf.let { XmlDomUtils.firstChildByLocalName(it, "fgColor")?.let { c -> parseRgbAttr(c, themeColors) } }
                } else null
            }
        } ?: listOf(null)

        val borders = XmlDomUtils.firstChildByLocalName(root, "borders")?.let { bEl ->
            XmlDomUtils.childElementsByLocalName(bEl, "border").map { b ->
                CellBordersSpec(
                    top = parseBorderSide(XmlDomUtils.firstChildByLocalName(b, "top")),
                    right = parseBorderSide(XmlDomUtils.firstChildByLocalName(b, "right")),
                    bottom = parseBorderSide(XmlDomUtils.firstChildByLocalName(b, "bottom")),
                    left = parseBorderSide(XmlDomUtils.firstChildByLocalName(b, "left"))
                )
            }
        } ?: listOf(CellBordersSpec())

        val xfs = XmlDomUtils.firstChildByLocalName(root, "cellXfs")?.let { xfsEl ->
            XmlDomUtils.childElementsByLocalName(xfsEl, "xf").map { xf ->
                val fontId = XmlDomUtils.attr(xf, "fontId")?.toIntOrNull() ?: 0
                val fillId = XmlDomUtils.attr(xf, "fillId")?.toIntOrNull() ?: 0
                val borderId = XmlDomUtils.attr(xf, "borderId")?.toIntOrNull() ?: 0
                val numFmtId = XmlDomUtils.attr(xf, "numFmtId")?.toIntOrNull() ?: 0

                val f = fonts.getOrElse(fontId) { FontDef() }
                val fill = fills.getOrNull(fillId)
                val border = borders.getOrElse(borderId) { CellBordersSpec() }

                val alignEl = XmlDomUtils.firstChildByLocalName(xf, "alignment")
                val hAlign = when (alignEl?.let { XmlDomUtils.attr(it, "horizontal") }) {
                    "left" -> CellHAlign.LEFT
                    "center" -> CellHAlign.CENTER
                    "right" -> CellHAlign.RIGHT
                    else -> CellHAlign.GENERAL
                }
                val vAlign = when (alignEl?.let { XmlDomUtils.attr(it, "vertical") }) {
                    "top" -> CellVAlign.TOP
                    "center" -> CellVAlign.MIDDLE
                    else -> CellVAlign.BOTTOM
                }
                val wrap = alignEl?.let { XmlDomUtils.attr(it, "wrapText") == "1" || XmlDomUtils.attr(it, "wrapText") == "true" } ?: false
                val rot = alignEl?.let { XmlDomUtils.attr(it, "textRotation")?.toIntOrNull() } ?: 0

                CellStyleSpec(
                    fontFamily = f.family,
                    fontSizePt = f.sizePt,
                    bold = f.bold,
                    italic = f.italic,
                    underline = f.underline,
                    strikethrough = f.strike,
                    textColorArgb = f.colorArgb,
                    fillColorArgb = fill,
                    hAlign = hAlign,
                    vAlign = vAlign,
                    wrapText = wrap,
                    textRotationDeg = rot,
                    numberFormat = numFmtsMap[numFmtId] ?: "General",
                    borders = border
                )
            }
        } ?: listOf(CellStyleSpec())

        return ParsedStyles(xfs)
    }

    private fun parseThemeColors(pkg: OoxmlPackage): List<Int> {
        val defaults = listOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFE7E6E6.toInt(), 0xFF44546A.toInt(),
            0xFF4472C4.toInt(), 0xFFED7D31.toInt(), 0xFFA5A5A5.toInt(), 0xFFFFC000.toInt(),
            0xFF5B9BD5.toInt(), 0xFF70AD47.toInt(), 0xFF0563C1.toInt(), 0xFF954F72.toInt()
        )
        val bytes = pkg.getBytes("xl/theme/theme1.xml") ?: return defaults
        return try {
            val doc = XmlDomUtils.parse(bytes)
            val clrScheme = XmlDomUtils.findAllByLocalName(doc.documentElement, "clrScheme").firstOrNull() ?: return defaults
            val tags = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
            tags.mapIndexed { idx, tag ->
                val el = XmlDomUtils.firstChildByLocalName(clrScheme, tag)
                val srgb = el?.let { XmlDomUtils.firstChildByLocalName(it, "srgbClr") }?.let { XmlDomUtils.attr(it, "val") }
                val sys = el?.let { XmlDomUtils.firstChildByLocalName(it, "sysClr") }?.let { XmlDomUtils.attr(it, "lastClr") }
                val hex = srgb ?: sys
                if (hex != null) (0xFF000000L or (hex.toLongOrNull(16) ?: return@mapIndexed defaults[idx])).toInt() else defaults[idx]
            }
        } catch (_: Throwable) {
            defaults
        }
    }

    private val biffIndexedColors = intArrayOf(
        0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
        0xFF0000FF.toInt(), 0xFFFFFF00.toInt(), 0xFFFF00FF.toInt(), 0xFF00FFFF.toInt(),
        0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
        0xFF0000FF.toInt(), 0xFFFFFF00.toInt(), 0xFFFF00FF.toInt(), 0xFF00FFFF.toInt(),
        0xFF800000.toInt(), 0xFF008000.toInt(), 0xFF000080.toInt(), 0xFF808000.toInt(),
        0xFF800080.toInt(), 0xFF008080.toInt(), 0xFFC0C0C0.toInt(), 0xFF808080.toInt(),
        0xFF9999FF.toInt(), 0xFF993366.toInt(), 0xFFFFFFCC.toInt(), 0xFFCCFFFF.toInt(),
        0xFF660066.toInt(), 0xFFFF8080.toInt(), 0xFF0066CC.toInt(), 0xFFCCCCFF.toInt(),
        0xFF000080.toInt(), 0xFFFF00FF.toInt(), 0xFFFFFF00.toInt(), 0xFF00FFFF.toInt(),
        0xFF800080.toInt(), 0xFF800000.toInt(), 0xFF008080.toInt(), 0xFF0000FF.toInt(),
        0xFF00CCFF.toInt(), 0xFFCCFFFF.toInt(), 0xFFCCFFCC.toInt(), 0xFFFFFF99.toInt(),
        0xFF99CCFF.toInt(), 0xFFFF99CC.toInt(), 0xFFCC99FF.toInt(), 0xFFFFCC99.toInt(),
        0xFF3366FF.toInt(), 0xFF33CCCC.toInt(), 0xFF99CC00.toInt(), 0xFFFFCC00.toInt(),
        0xFFFF9900.toInt(), 0xFFFF6600.toInt(), 0xFF666699.toInt(), 0xFF969696.toInt(),
        0xFF003366.toInt(), 0xFF339966.toInt(), 0xFF003300.toInt(), 0xFF333300.toInt(),
        0xFF993300.toInt(), 0xFF993366.toInt(), 0xFF333399.toInt(), 0xFF333333.toInt()
    )

    private fun parseRgbAttr(el: Element, themeColors: List<Int> = emptyList()): Int? {
        val rgb = XmlDomUtils.attr(el, "rgb")
        if (rgb != null) {
            val hex = rgb.trim()
            return try {
                when (hex.length) {
                    8 -> {
                        val raw = hex.toLong(16)
                        val alpha = (raw ushr 24) and 0xFFL
                        // OOXML writers such as openpyxl emit "00RRGGBB" for opaque RGB fills/fonts
                        (if (alpha == 0L) (0xFF000000L or (raw and 0x00FFFFFFL)) else raw).toInt()
                    }
                    6 -> (0xFF000000L or hex.toLong(16)).toInt()
                    else -> null
                }
            } catch (_: Throwable) {
                null
            }
        }
        val themeIdx = XmlDomUtils.attr(el, "theme")?.toIntOrNull()
        if (themeIdx != null && themeIdx in themeColors.indices) {
            val base = themeColors[themeIdx]
            val tint = XmlDomUtils.attr(el, "tint")?.toDoubleOrNull() ?: 0.0
            return if (tint == 0.0) base else applyExcelTint(base, tint)
        }
        val indexed = XmlDomUtils.attr(el, "indexed")?.toIntOrNull()
        if (indexed != null && indexed in biffIndexedColors.indices) {
            return biffIndexedColors[indexed]
        }
        return null
    }

    private fun applyExcelTint(argb: Int, tint: Double): Int {
        var r = ((argb shr 16) and 0xFF).toDouble()
        var g = ((argb shr 8) and 0xFF).toDouble()
        var b = (argb and 0xFF).toDouble()
        if (tint < 0) {
            val f = 1.0 + tint
            r *= f; g *= f; b *= f
        } else {
            r = r * (1.0 - tint) + 255.0 * tint
            g = g * (1.0 - tint) + 255.0 * tint
            b = b * (1.0 - tint) + 255.0 * tint
        }
        return (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
    }

    private fun parseBorderSide(el: Element?): BorderWeight {
        if (el == null) return BorderWeight.NONE
        return when (XmlDomUtils.attr(el, "style")) {
            null, "none" -> BorderWeight.NONE
            "medium" -> BorderWeight.MEDIUM
            "thick" -> BorderWeight.THICK
            "double" -> BorderWeight.DOUBLE
            else -> BorderWeight.THIN
        }
    }

    private data class SheetTargetInfo(val name: String, val path: String, val isHidden: Boolean)

    private fun parseSheetTargets(pkg: OoxmlPackage): List<SheetTargetInfo> {
        val wbBytes = pkg.getBytes("xl/workbook.xml") ?: return emptyList()
        val wbDoc = XmlDomUtils.parse(wbBytes)
        val relMap = mutableMapOf<String, String>()
        pkg.getBytes("xl/_rels/workbook.xml.rels")?.let { relBytes ->
            val relDoc = XmlDomUtils.parse(relBytes)
            for (rel in XmlDomUtils.childElementsByLocalName(relDoc.documentElement, "Relationship")) {
                val id = XmlDomUtils.attr(rel, "Id") ?: continue
                val target = XmlDomUtils.attr(rel, "Target") ?: continue
                val normalized = if (target.startsWith("/")) target.trimStart('/') else "xl/$target"
                relMap[id] = OoxmlPackage.normalizePath(normalized)
            }
        }

        val out = mutableListOf<SheetTargetInfo>()
        val sheetsEl = XmlDomUtils.firstChildByLocalName(wbDoc.documentElement, "sheets") ?: return out
        var idx = 1
        for (sh in XmlDomUtils.childElementsByLocalName(sheetsEl, "sheet")) {
            val name = XmlDomUtils.attr(sh, "name") ?: "Sheet$idx"
            val rId = XmlDomUtils.relAttr(sh, "id") ?: XmlDomUtils.attr(sh, "id")
            val state = XmlDomUtils.attr(sh, "state").orEmpty()
            val isHidden = state.equals("hidden", true) || state.equals("veryHidden", true)
            val target = (rId?.let { relMap[it] }) ?: "xl/worksheets/sheet$idx.xml"
            out.add(SheetTargetInfo(name, target, isHidden))
            idx++
        }
        return out
    }

    private fun parsePrintAreas(pkg: OoxmlPackage): Map<String, MergedRange> {
        val wbBytes = pkg.getBytes("xl/workbook.xml") ?: return emptyMap()
        val wbDoc = XmlDomUtils.parse(wbBytes)
        val definedNames = XmlDomUtils.firstChildByLocalName(wbDoc.documentElement, "definedNames") ?: return emptyMap()
        val out = mutableMapOf<String, MergedRange>()
        for (dn in XmlDomUtils.childElementsByLocalName(definedNames, "definedName")) {
            if (XmlDomUtils.attr(dn, "name") != "_xlnm.Print_Area") continue
            val raw = dn.textContent?.split(',')?.firstOrNull()?.trim().orEmpty()
            if ('!' !in raw) continue
            val sheetName = raw.substringBefore('!').trim('\'', ' ')
            val refPart = raw.substringAfter('!').replace("$", "").trim()
            val parts = refPart.split(':')
            if (parts.size == 2) {
                val s = CellCoord.parseA1(parts[0])
                val e = CellCoord.parseA1(parts[1])
                if (s != null && e != null) {
                    out[sheetName] = MergedRange(minOf(s.row, e.row), minOf(s.col, e.col), maxOf(s.row, e.row), maxOf(s.col, e.col))
                }
            }
        }
        return out
    }

    private fun parseWorksheet(
        name: String,
        path: String,
        xmlBytes: ByteArray,
        sharedStrings: List<String>,
        styles: ParsedStyles,
        isHidden: Boolean = false,
        printArea: MergedRange? = null
    ): SheetModel {
        val doc = XmlDomUtils.parse(xmlBytes)
        val root = doc.documentElement

        var defaultRowHeightPt = 18.0
        var defaultColWidthPt = 54.0
        XmlDomUtils.firstChildByLocalName(root, "sheetFormatPr")?.let { sfp ->
            XmlDomUtils.attr(sfp, "defaultRowHeight")?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let {
                defaultRowHeightPt = it
            }
            val defCol = XmlDomUtils.attr(sfp, "defaultColWidth")?.toDoubleOrNull()
                ?: XmlDomUtils.attr(sfp, "baseColWidth")?.toDoubleOrNull()?.plus(0.84)
            if (defCol != null && defCol > 0.0) {
                defaultColWidthPt = UnitConv.excelColWidthToPt(defCol)
            }
        }

        val colWidths = mutableMapOf<Int, Double>()
        val hiddenCols = mutableSetOf<Int>()
        XmlDomUtils.firstChildByLocalName(root, "cols")?.let { colsEl ->
            for (col in XmlDomUtils.childElementsByLocalName(colsEl, "col")) {
                val min = (XmlDomUtils.attr(col, "min")?.toIntOrNull() ?: continue) - 1
                val max = (XmlDomUtils.attr(col, "max")?.toIntOrNull() ?: min + 1) - 1
                val w = XmlDomUtils.attr(col, "width")?.toDoubleOrNull()
                val isHidden = XmlDomUtils.attr(col, "hidden") == "1" || XmlDomUtils.attr(col, "hidden") == "true"
                val pt = w?.let { UnitConv.excelColWidthToPt(it) }
                for (c in min..max) {
                    if (pt != null) colWidths[c] = pt
                    if (isHidden) hiddenCols.add(c)
                }
            }
        }

        val cells = sortedMapOf<CellCoord, CellData>()
        val rowHeights = mutableMapOf<Int, Double>()
        val hiddenRows = mutableSetOf<Int>()

        XmlDomUtils.firstChildByLocalName(root, "sheetData")?.let { dataEl ->
            for (rowEl in XmlDomUtils.childElementsByLocalName(dataEl, "row")) {
                val rNum = XmlDomUtils.attr(rowEl, "r")?.toIntOrNull() ?: continue
                val rIdx = rNum - 1
                XmlDomUtils.attr(rowEl, "ht")?.toDoubleOrNull()?.let { rowHeights[rIdx] = it }
                if (XmlDomUtils.attr(rowEl, "hidden") == "1" || XmlDomUtils.attr(rowEl, "hidden") == "true") {
                    hiddenRows.add(rIdx)
                }

                for (cEl in XmlDomUtils.childElementsByLocalName(rowEl, "c")) {
                    val ref = XmlDomUtils.attr(cEl, "r") ?: continue
                    val coord = CellCoord.parseA1(ref) ?: continue
                    val sIdx = XmlDomUtils.attr(cEl, "s")?.toIntOrNull() ?: 0
                    val style = styles.cellXfs.getOrElse(sIdx) { CellStyleSpec() }
                    val tAttr = XmlDomUtils.attr(cEl, "t") ?: "n"

                    val fText = XmlDomUtils.firstChildByLocalName(cEl, "f")?.textContent?.trim()
                    val vText = XmlDomUtils.firstChildByLocalName(cEl, "v")?.textContent
                    val isText = XmlDomUtils.firstChildByLocalName(cEl, "is")?.let {
                        XmlDomUtils.findAllByLocalName(it, "t").joinToString("") { t -> t.textContent.orEmpty() }
                    }

                    val evaluated: CellValue = when (tAttr) {
                        "s" -> {
                            val idx = vText?.toIntOrNull()
                            val str = if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                            CellValue.TextVal(str)
                        }
                        "inlineStr" -> CellValue.TextVal(isText.orEmpty())
                        "str" -> CellValue.TextVal(vText.orEmpty())
                        "b" -> CellValue.BoolVal(vText == "1" || vText.equals("true", true))
                        "e" -> CellValue.ErrorVal(vText ?: "#VALUE!")
                        else -> {
                            val num = vText?.toDoubleOrNull()
                            if (num != null) CellValue.NumberVal(num) else CellValue.Empty
                        }
                    }

                    val rawInput = if (!fText.isNullOrBlank()) "=$fText" else evaluated.asDisplayString()
                    cells[coord] = CellData(
                        rawInput = rawInput,
                        formula = fText,
                        evaluated = evaluated,
                        style = style
                    )
                }
            }
        }

        val merges = mutableListOf<MergedRange>()
        XmlDomUtils.firstChildByLocalName(root, "mergeCells")?.let { mcEl ->
            for (mc in XmlDomUtils.childElementsByLocalName(mcEl, "mergeCell")) {
                val ref = XmlDomUtils.attr(mc, "ref") ?: continue
                val parts = ref.split(":")
                if (parts.size == 2) {
                    val s = CellCoord.parseA1(parts[0])
                    val e = CellCoord.parseA1(parts[1])
                    if (s != null && e != null) {
                        merges.add(MergedRange(s.row, s.col, e.row, e.col))
                    }
                }
            }
        }

        var frozenRows = 0
        var frozenCols = 0
        XmlDomUtils.firstChildByLocalName(root, "sheetViews")?.let { svs ->
            XmlDomUtils.firstChildByLocalName(svs, "sheetView")?.let { sv ->
                XmlDomUtils.firstChildByLocalName(sv, "pane")?.let { pane ->
                    if (XmlDomUtils.attr(pane, "state") == "frozen") {
                        frozenCols = XmlDomUtils.attr(pane, "xSplit")?.toDoubleOrNull()?.toInt() ?: 0
                        frozenRows = XmlDomUtils.attr(pane, "ySplit")?.toDoubleOrNull()?.toInt() ?: 0
                    }
                }
            }
        }

        var fitToPage = false
        XmlDomUtils.firstChildByLocalName(root, "sheetPr")?.let { spEl ->
            XmlDomUtils.firstChildByLocalName(spEl, "pageSetUpPr")?.let { psp ->
                fitToPage = XmlDomUtils.attr(psp, "fitToPage") == "1" || XmlDomUtils.attr(psp, "fitToPage") == "true"
            }
        }

        var pageSetup = PageSetupSpec.A4_PORTRAIT_EXCEL
        var fitToWidth = false
        XmlDomUtils.firstChildByLocalName(root, "pageSetup")?.let { psEl ->
            val paperCode = XmlDomUtils.attr(psEl, "paperSize")?.toIntOrNull() ?: 9
            val orientAttr = XmlDomUtils.attr(psEl, "orientation") ?: "portrait"
            val orient = if (orientAttr.equals("landscape", true)) PageOrientation.LANDSCAPE else PageOrientation.PORTRAIT
            pageSetup = pageSetup.withPreset(PaperSizePreset.fromExcelCode(paperCode), orient)
            val ftw = XmlDomUtils.attr(psEl, "fitToWidth")?.toIntOrNull() ?: 0
            if (fitToPage && ftw == 1) fitToWidth = true
        }
        XmlDomUtils.firstChildByLocalName(root, "pageMargins")?.let { pmEl ->
            val margins = MarginsPt(
                top = UnitConv.inchesToPt(XmlDomUtils.attr(pmEl, "top")?.toDoubleOrNull() ?: 0.75),
                bottom = UnitConv.inchesToPt(XmlDomUtils.attr(pmEl, "bottom")?.toDoubleOrNull() ?: 0.75),
                left = UnitConv.inchesToPt(XmlDomUtils.attr(pmEl, "left")?.toDoubleOrNull() ?: 0.70),
                right = UnitConv.inchesToPt(XmlDomUtils.attr(pmEl, "right")?.toDoubleOrNull() ?: 0.70),
                header = UnitConv.inchesToPt(XmlDomUtils.attr(pmEl, "header")?.toDoubleOrNull() ?: 0.30),
                footer = UnitConv.inchesToPt(XmlDomUtils.attr(pmEl, "footer")?.toDoubleOrNull() ?: 0.30)
            )
            pageSetup = pageSetup.copy(margins = margins)
        }

        return SheetModel(
            name = name,
            cells = cells,
            columnWidthsPt = colWidths,
            rowHeightsPt = rowHeights,
            defaultColWidthPt = defaultColWidthPt,
            defaultRowHeightPt = defaultRowHeightPt,
            mergedRanges = merges,
            frozenRows = frozenRows,
            frozenCols = frozenCols,
            printSetup = PrintPageSetup(
                pageSetup = pageSetup,
                printGridlines = true,
                fitToOnePageWide = fitToWidth,
                printArea = printArea
            ),
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            isHidden = isHidden,
            originalSheetXmlPath = path
        )
    }

    private fun buildWorksheetXml(
        sheet: SheetModel,
        styleMap: Map<CellStyleSpec, Int>,
        internString: (String) -> Int
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<worksheet xmlns="$NS_MAIN" xmlns:r="$NS_REL">""")
        if (sheet.printSetup.fitToOnePageWide) {
            sb.append("""<sheetPr><pageSetUpPr fitToPage="1"/></sheetPr>""")
        }

        sb.append("""<sheetViews><sheetView tabSelected="1" workbookViewId="0">""")
        if (sheet.frozenRows > 0 || sheet.frozenCols > 0) {
            val topLeft = CellCoord(sheet.frozenRows, sheet.frozenCols).toA1()
            sb.append("""<pane xSplit="${sheet.frozenCols}" ySplit="${sheet.frozenRows}" topLeftCell="$topLeft" activePane="bottomRight" state="frozen"/>""")
        }
        sb.append("""</sheetView></sheetViews>""")

        sb.append("""<sheetFormatPr defaultRowHeight="${sheet.defaultRowHeightPt}"/>""")

        if (sheet.columnWidthsPt.isNotEmpty()) {
            sb.append("<cols>")
            for ((col, widthPt) in sheet.columnWidthsPt.toSortedMap()) {
                val excelW = UnitConv.ptToExcelColWidth(widthPt)
                val col1 = col + 1
                sb.append("""<col min="$col1" max="$col1" width="$excelW" customWidth="1"/>""")
            }
            sb.append("</cols>")
        }

        sb.append("<sheetData>")
        val byRow = sheet.cells.entries.groupBy { it.key.row }
        val allRows = (byRow.keys + sheet.rowHeightsPt.keys).toSortedSet()
        for (r in allRows) {
            val r1 = r + 1
            val ht = sheet.rowHeightsPt[r]
            if (ht != null) {
                sb.append("""<row r="$r1" ht="$ht" customHeight="1">""")
            } else {
                sb.append("""<row r="$r1">""")
            }
            for ((coord, cell) in byRow[r].orEmpty()) {
                val ref = coord.toA1()
                val sId = styleMap[cell.style] ?: 0
                if (!cell.formula.isNullOrBlank()) {
                    sb.append("""<c r="$ref" s="$sId"><f>${XmlDomUtils.escapeXml(cell.formula)}</f>""")
                    when (val v = cell.evaluated) {
                        is CellValue.NumberVal -> sb.append("""<v>${v.value}</v>""")
                        is CellValue.BoolVal -> sb.append("""<v>${if (v.value) 1 else 0}</v>""")
                        is CellValue.TextVal -> sb.append("""<v>${XmlDomUtils.escapeXml(v.value)}</v>""")
                        else -> {}
                    }
                    sb.append("</c>")
                } else {
                    when (val v = cell.evaluated) {
                        is CellValue.NumberVal -> sb.append("""<c r="$ref" s="$sId"><v>${v.value}</v></c>""")
                        is CellValue.BoolVal -> sb.append("""<c r="$ref" s="$sId" t="b"><v>${if (v.value) 1 else 0}</v></c>""")
                        is CellValue.TextVal -> {
                            val idx = internString(v.value)
                            sb.append("""<c r="$ref" s="$sId" t="s"><v>$idx</v></c>""")
                        }
                        is CellValue.ErrorVal -> sb.append("""<c r="$ref" s="$sId" t="e"><v>${XmlDomUtils.escapeXml(v.code)}</v></c>""")
                        CellValue.Empty -> if (sId != 0) sb.append("""<c r="$ref" s="$sId"/>""")
                    }
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData>")

        if (sheet.mergedRanges.isNotEmpty()) {
            sb.append("""<mergeCells count="${sheet.mergedRanges.size}">""")
            for (mr in sheet.mergedRanges) {
                sb.append("""<mergeCell ref="${mr.toRangeRef()}"/>""")
            }
            sb.append("</mergeCells>")
        }

        val ps = sheet.printSetup.pageSetup
        val m = ps.margins
        sb.append(
            """<pageMargins left="${UnitConv.ptToInches(m.left)}" right="${UnitConv.ptToInches(m.right)}" """ +
                """top="${UnitConv.ptToInches(m.top)}" bottom="${UnitConv.ptToInches(m.bottom)}" """ +
                """header="${UnitConv.ptToInches(m.header)}" footer="${UnitConv.ptToInches(m.footer)}"/>"""
        )
        val paperCode = ps.preset.excelPaperSizeCode.takeIf { it > 0 } ?: 9
        val orientStr = if (ps.orientation == PageOrientation.LANDSCAPE) "landscape" else "portrait"
        val fitAttr = if (sheet.printSetup.fitToOnePageWide) """ fitToWidth="1" fitToHeight="0"""" else ""
        sb.append("""<pageSetup paperSize="$paperCode" orientation="$orientStr"$fitAttr/>""")
        sb.append("</worksheet>")
        return sb.toString()
    }

    private fun buildSharedStringsXml(strings: List<String>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<sst xmlns="$NS_MAIN" count="${strings.size}" uniqueCount="${strings.size}">""")
        for (s in strings) {
            sb.append("""<si><t xml:space="preserve">${XmlDomUtils.escapeXml(s)}</t></si>""")
        }
        sb.append("</sst>")
        return sb.toString()
    }

    private fun buildStylesXml(styles: List<CellStyleSpec>): String {
        val customFmts = mutableMapOf<String, Int>()
        var nextFmtId = 164
        for (st in styles) {
            if (st.numberFormat != "General" && !customFmts.containsKey(st.numberFormat)) {
                customFmts[st.numberFormat] = nextFmtId++
            }
        }
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<styleSheet xmlns="$NS_MAIN">""")

        if (customFmts.isNotEmpty()) {
            sb.append("""<numFmts count="${customFmts.size}">""")
            for ((code, id) in customFmts) {
                sb.append("""<numFmt numFmtId="$id" formatCode="${XmlDomUtils.escapeXml(code)}"/>""")
            }
            sb.append("</numFmts>")
        }

        sb.append("""<fonts count="${styles.size}">""")
        for (st in styles) {
            val argbHex = "%08X".format(st.textColorArgb)
            sb.append("<font>")
            if (st.bold) sb.append("<b/>")
            if (st.italic) sb.append("<i/>")
            if (st.underline) sb.append("<u/>")
            if (st.strikethrough) sb.append("<strike/>")
            sb.append("""<sz val="${st.fontSizePt}"/>""")
            sb.append("""<color rgb="$argbHex"/>""")
            sb.append("""<name val="${XmlDomUtils.escapeXml(st.fontFamily)}"/>""")
            sb.append("</font>")
        }
        sb.append("</fonts>")

        val fills = mutableListOf<Int?>(null, -1) // none, gray125
        val fillIdxMap = mutableMapOf<Int?, Int>(null to 0)
        for (st in styles) {
            if (st.fillColorArgb != null && !fillIdxMap.containsKey(st.fillColorArgb)) {
                fillIdxMap[st.fillColorArgb] = fills.size
                fills.add(st.fillColorArgb)
            }
        }
        sb.append("""<fills count="${fills.size}">""")
        sb.append("""<fill><patternFill patternType="none"/></fill>""")
        sb.append("""<fill><patternFill patternType="gray125"/></fill>""")
        for (i in 2 until fills.size) {
            val hex = "%08X".format(fills[i]!!)
            sb.append("""<fill><patternFill patternType="solid"><fgColor rgb="$hex"/></patternFill></fill>""")
        }
        sb.append("</fills>")

        sb.append("""<borders count="${styles.size}">""")
        for (st in styles) {
            val b = st.borders
            sb.append("<border>")
            sb.append(borderXml("left", b.left, b.colorArgb))
            sb.append(borderXml("right", b.right, b.colorArgb))
            sb.append(borderXml("top", b.top, b.colorArgb))
            sb.append(borderXml("bottom", b.bottom, b.colorArgb))
            sb.append("<diagonal/>")
            sb.append("</border>")
        }
        sb.append("</borders>")

        sb.append("""<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""")
        sb.append("""<cellXfs count="${styles.size}">""")
        for (i in styles.indices) {
            val st = styles[i]
            val fmtId = if (st.numberFormat == "General") 0 else (customFmts[st.numberFormat] ?: 0)
            val fId = fillIdxMap[st.fillColorArgb] ?: 0
            val hStr = when (st.hAlign) {
                CellHAlign.LEFT -> "left"
                CellHAlign.CENTER -> "center"
                CellHAlign.RIGHT -> "right"
                CellHAlign.GENERAL -> "general"
            }
            val vStr = when (st.vAlign) {
                CellVAlign.TOP -> "top"
                CellVAlign.MIDDLE -> "center"
                CellVAlign.BOTTOM -> "bottom"
            }
            sb.append("""<xf numFmtId="$fmtId" fontId="$i" fillId="$fId" borderId="$i" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">""")
            sb.append("""<alignment horizontal="$hStr" vertical="$vStr" wrapText="${if (st.wrapText) 1 else 0}" textRotation="${st.textRotationDeg}"/>""")
            sb.append("</xf>")
        }
        sb.append("</cellXfs>")
        sb.append("""<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>""")
        sb.append("</styleSheet>")
        return sb.toString()
    }

    private fun borderXml(tag: String, weight: BorderWeight, colorArgb: Int): String {
        if (weight == BorderWeight.NONE) return "<$tag/>"
        val styleAttr = when (weight) {
            BorderWeight.THIN -> "thin"
            BorderWeight.MEDIUM -> "medium"
            BorderWeight.THICK -> "thick"
            BorderWeight.DOUBLE -> "double"
            BorderWeight.NONE -> "none"
        }
        val hex = "%08X".format(colorArgb)
        return """<$tag style="$styleAttr"><color rgb="$hex"/></$tag>"""
    }

    private fun buildWorkbookXml(sheets: List<Triple<String, Int, String>>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<workbook xmlns="$NS_MAIN" xmlns:r="$NS_REL"><sheets>""")
        for (i in sheets.indices) {
            val (name, sheetId, _) = sheets[i]
            sb.append("""<sheet name="${XmlDomUtils.escapeXml(name)}" sheetId="$sheetId" r:id="rId${i + 1}"/>""")
        }
        sb.append("</sheets></workbook>")
        return sb.toString()
    }

    private fun buildWorkbookRelsXml(pkg: OoxmlPackage, sheets: List<Triple<String, Int, String>>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in sheets.indices) {
            val target = sheets[i].third.removePrefix("xl/")
            sb.append("""<Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="$target"/>""")
        }
        var nextId = sheets.size + 1
        sb.append("""<Relationship Id="rId${nextId++}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        sb.append("""<Relationship Id="rId${nextId++}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>""")
        val preservedTargets = mutableSetOf("styles.xml", "sharedStrings.xml", "calcChain.xml")
        sheets.forEach { preservedTargets.add(it.third.removePrefix("xl/")) }
        val existingRels = pkg.getBytes("xl/_rels/workbook.xml.rels")
        var hasTheme = false
        if (existingRels != null) {
            val doc = XmlDomUtils.parse(existingRels)
            for (rel in XmlDomUtils.childElementsByLocalName(doc.documentElement, "Relationship")) {
                val target = XmlDomUtils.attr(rel, "Target") ?: continue
                val type = XmlDomUtils.attr(rel, "Type") ?: continue
                if (target !in preservedTargets && !type.endsWith("/worksheet") && !type.endsWith("/calcChain")) {
                    if (target.contains("theme")) hasTheme = true
                    sb.append("""<Relationship Id="rId${nextId++}" Type="${XmlDomUtils.escapeXml(type)}" Target="${XmlDomUtils.escapeXml(target)}"/>""")
                }
            }
        }
        if (!hasTheme && pkg.contains("xl/theme/theme1.xml")) {
            sb.append("""<Relationship Id="rId$nextId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""")
        }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun ensureContentTypes(pkg: OoxmlPackage, sheetPartNames: List<String>) {
        val existing = pkg.getBytes("[Content_Types].xml")
        if (existing == null) {
            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            sb.append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
            sb.append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
            sb.append("""<Default Extension="xml" ContentType="application/xml"/>""")
            sb.append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
            for (sp in sheetPartNames) {
                sb.append("""<Override PartName="$sp" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
            }
            sb.append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
            sb.append("""<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>""")
            sb.append("""<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""")
            sb.append("""<Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-package.extended-properties+xml"/>""")
            sb.append("</Types>")
            pkg.putText("[Content_Types].xml", sb.toString())
        } else {
            val doc = XmlDomUtils.parse(existing)
            val root = doc.documentElement
            val overrides = XmlDomUtils.childElementsByLocalName(root, "Override")
            overrides.firstOrNull { XmlDomUtils.attr(it, "PartName") == "/xl/calcChain.xml" }?.let {
                root.removeChild(it)
            }
            val existingParts = overrides.mapNotNull { XmlDomUtils.attr(it, "PartName") }.toSet()
            for (sp in sheetPartNames) {
                if (sp !in existingParts) {
                    val el = doc.createElementNS(root.namespaceURI, "Override")
                    el.setAttribute("PartName", sp)
                    el.setAttribute("ContentType", "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml")
                    root.appendChild(el)
                }
            }
            pkg.putBytes("[Content_Types].xml", XmlDomUtils.serialize(doc))
        }
    }

    private fun createSkeletonXlsxPackage(): OoxmlPackage {
        val pkg = OoxmlPackage()
        pkg.putText(
            "_rels/.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""" +
                """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>""" +
                """<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>""" +
                """</Relationships>"""
        )
        return pkg
    }
}
