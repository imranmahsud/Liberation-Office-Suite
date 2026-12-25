package com.liberation.office.tabulator

import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OfficeMetadataSanitizer
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.PaperSizePreset
import com.liberation.office.core.UnitConv
import org.apache.poi.hssf.record.PaletteRecord
import org.apache.poi.hssf.usermodel.HSSFCell
import org.apache.poi.hssf.usermodel.HSSFCellStyle
import org.apache.poi.hssf.usermodel.HSSFDataFormat
import org.apache.poi.hssf.usermodel.HSSFFont
import org.apache.poi.hssf.usermodel.HSSFSheet
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.PrintSetup
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.VerticalAlignment
import org.apache.poi.ss.util.CellRangeAddress
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Genuine binary BIFF8 .xls codec backed by Apache POI HSSFWorkbook.
 * Never calls Sheet.autoSizeColumn() (which requires java.awt.font).
 */
object XlsBinaryCodec {

    fun read(bytes: ByteArray, fileName: String): WorkbookModel {
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            return XlsxCodec.read(bytes, fileName)
        }
        if (bytes.size < 4 || bytes[0] != 0xD0.toByte() || bytes[1] != 0xCF.toByte() ||
            bytes[2] != 0x11.toByte() || bytes[3] != 0xE0.toByte()
        ) {
            return CsvCodec.read(bytes, fileName)
        }
        val hssf = HSSFWorkbook(ByteArrayInputStream(bytes))
        val paletteRec: PaletteRecord = hssf.internalWorkbook.customPalette
        val dataFormatHelper: HSSFDataFormat = hssf.createDataFormat()
        val styleCache = HashMap<Short, CellStyleSpec>()
        val sheets = mutableListOf<SheetModel>()

        for (sIdx in 0 until hssf.numberOfSheets) {
            val hs = hssf.getSheetAt(sIdx)
            val ps = hs.printSetup
            val paperCode = ps.paperSize.toInt()
            val preset = if (paperCode > 0) PaperSizePreset.fromExcelCode(paperCode) else PaperSizePreset.A4
            val orient = if (ps.landscape) PageOrientation.LANDSCAPE else PageOrientation.PORTRAIT
            val margins = MarginsPt(
                top = UnitConv.inchesToPt(hs.getMargin(Sheet.TopMargin)),
                bottom = UnitConv.inchesToPt(hs.getMargin(Sheet.BottomMargin)),
                left = UnitConv.inchesToPt(hs.getMargin(Sheet.LeftMargin)),
                right = UnitConv.inchesToPt(hs.getMargin(Sheet.RightMargin)),
                header = UnitConv.inchesToPt(hs.getMargin(Sheet.HeaderMargin)),
                footer = UnitConv.inchesToPt(hs.getMargin(Sheet.FooterMargin))
            )
            val pageSetup = PageSetupSpec.A4_PORTRAIT_EXCEL.withPreset(preset, orient).copy(margins = margins)
            val defaultColWidthPt = UnitConv.hssfWidthToPt((hs.defaultColumnWidth.coerceAtLeast(1)) * 256)
            val defaultRowHeightPt = hs.defaultRowHeightInPoints.toDouble().takeIf { it > 4.0 } ?: 18.0

            val colWidths = mutableMapOf<Int, Double>()
            val cells = sortedMapOf<CellCoord, CellData>()
            val rowHeights = mutableMapOf<Int, Double>()
            val hiddenRows = mutableSetOf<Int>()
            val hiddenCols = mutableSetOf<Int>()

            var maxColFound = 15
            for (rIdx in 0..hs.lastRowNum) {
                val row = hs.getRow(rIdx) ?: continue
                if (row.zeroHeight) hiddenRows.add(rIdx)
                if (row.heightInPoints > 0f) {
                    rowHeights[rIdx] = row.heightInPoints.toDouble()
                }
                val lastCell = row.lastCellNum.toInt()
                if (lastCell > maxColFound) maxColFound = lastCell
                for (cIdx in 0 until lastCell) {
                    val cell = row.getCell(cIdx) ?: continue
                    val cs = cell.cellStyle
                    val style = styleCache.getOrPut(cs.index) {
                        extractStyle(hssf, paletteRec, dataFormatHelper, cs)
                    }
                    val data = extractCellData(cell, style)
                    cells[CellCoord(rIdx, cIdx)] = data
                }
            }

            for (c in 0..maxColFound) {
                if (hs.isColumnHidden(c)) hiddenCols.add(c)
                val w256 = hs.getColumnWidth(c)
                if (w256 > 0 && w256 != hs.defaultColumnWidth * 256) {
                    colWidths[c] = UnitConv.hssfWidthToPt(w256)
                }
            }

            val merges = hs.mergedRegions.map {
                MergedRange(it.firstRow, it.firstColumn, it.lastRow, it.lastColumn)
            }.toMutableList()

            val pane = hs.paneInformation
            val frozenRows = if (pane != null && pane.isFreezePane) pane.horizontalSplitTopRow.toInt() else 0
            val frozenCols = if (pane != null && pane.isFreezePane) pane.verticalSplitLeftColumn.toInt() else 0
            val printArea = parsePrintAreaRange(hssf.getPrintArea(sIdx))
            val fitToOnePageWide = (hs.fitToPage && ps.fitWidth == 1.toShort()) || (!hs.autobreaks && ps.scale in 10..95)
            val isHidden = try { hssf.isSheetHidden(sIdx) || hssf.isSheetVeryHidden(sIdx) } catch (_: Throwable) { false }

            sheets.add(
                SheetModel(
                    name = hs.sheetName,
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
                        printGridlines = hs.isPrintGridlines,
                        fitToOnePageWide = fitToOnePageWide,
                        headerText = hs.header.center.orEmpty(),
                        footerText = hs.footer.center.orEmpty(),
                        printArea = printArea
                    ),
                    hiddenRows = hiddenRows,
                    hiddenCols = hiddenCols,
                    isHidden = isHidden
                )
            )
        }
        val activeIdx = hssf.activeSheetIndex.takeIf { it in sheets.indices && !sheets[it].isHidden }
            ?: sheets.indexOfFirst { !it.isHidden }.coerceAtLeast(0)
        hssf.close()

        if (sheets.isEmpty()) {
            return WorkbookModel.createBlankA4Portrait(fileName)
        }
        val wb = WorkbookModel(title = fileName, sheets = sheets, activeSheetIndex = activeIdx)
        FormulaEngine.recalculateWorkbook(wb, preserveCachedOnError = true)
        return wb
    }

    fun write(workbook: WorkbookModel): ByteArray {
        val hssf = HSSFWorkbook()
        val paletteRec = hssf.internalWorkbook.customPalette
        val styleCache = mutableMapOf<CellStyleSpec, HSSFCellStyle>()
        var nextColorIndex: Short = 40

        fun resolveColorIndex(argb: Int): Short {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            var bestIdx: Short = 8
            var bestDist = Int.MAX_VALUE
            for (idx in 8..63) {
                val rgb = paletteRec.getColor(idx) ?: continue
                val dr = (rgb[0].toInt() and 0xFF) - r
                val dg = (rgb[1].toInt() and 0xFF) - g
                val db = (rgb[2].toInt() and 0xFF) - b
                val dist = dr * dr + dg * dg + db * db
                if (dist == 0) return idx.toShort()
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = idx.toShort()
                }
            }
            if (nextColorIndex < 64) {
                val idx = nextColorIndex++
                paletteRec.setColor(idx, r.toByte(), g.toByte(), b.toByte())
                return idx
            }
            return bestIdx
        }

        fun getOrCreateStyle(spec: CellStyleSpec): HSSFCellStyle {
            return styleCache.getOrPut(spec) {
                val st = hssf.createCellStyle()
                val font = hssf.createFont()
                font.fontName = spec.fontFamily
                font.fontHeightInPoints = spec.fontSizePt.toInt().coerceIn(6, 72).toShort()
                font.bold = spec.bold
                font.italic = spec.italic
                font.underline = if (spec.underline) HSSFFont.U_SINGLE else HSSFFont.U_NONE
                font.strikeout = spec.strikethrough
                font.color = resolveColorIndex(spec.textColorArgb)
                st.setFont(font)

                if (spec.fillColorArgb != null) {
                    st.fillPattern = FillPatternType.SOLID_FOREGROUND
                    st.fillForegroundColor = resolveColorIndex(spec.fillColorArgb)
                }
                st.alignment = when (spec.hAlign) {
                    CellHAlign.LEFT -> HorizontalAlignment.LEFT
                    CellHAlign.CENTER -> HorizontalAlignment.CENTER
                    CellHAlign.RIGHT -> HorizontalAlignment.RIGHT
                    CellHAlign.GENERAL -> HorizontalAlignment.GENERAL
                }
                st.verticalAlignment = when (spec.vAlign) {
                    CellVAlign.TOP -> VerticalAlignment.TOP
                    CellVAlign.MIDDLE -> VerticalAlignment.CENTER
                    CellVAlign.BOTTOM -> VerticalAlignment.BOTTOM
                }
                st.wrapText = spec.wrapText
                st.rotation = spec.textRotationDeg.toShort()
                st.indention = spec.indentLevel.toShort()
                if (spec.numberFormat.isNotBlank() && spec.numberFormat != "General") {
                    st.dataFormat = hssf.createDataFormat().getFormat(spec.numberFormat)
                }
                st.borderTop = toPoiBorder(spec.borders.top)
                st.borderRight = toPoiBorder(spec.borders.right)
                st.borderBottom = toPoiBorder(spec.borders.bottom)
                st.borderLeft = toPoiBorder(spec.borders.left)
                st
            }
        }

        for (sheetModel in workbook.sheets) {
            val hs: HSSFSheet = hssf.createSheet(sheetModel.name.take(31).ifBlank { "Sheet1" })
            val ps = hs.printSetup
            ps.paperSize = sheetModel.printSetup.pageSetup.preset.excelPaperSizeCode
                .takeIf { it > 0 }?.toShort() ?: PrintSetup.A4_PAPERSIZE
            ps.landscape = sheetModel.printSetup.pageSetup.orientation == PageOrientation.LANDSCAPE

            val m = sheetModel.printSetup.pageSetup.margins
            hs.setMargin(Sheet.TopMargin, UnitConv.ptToInches(m.top))
            hs.setMargin(Sheet.BottomMargin, UnitConv.ptToInches(m.bottom))
            hs.setMargin(Sheet.LeftMargin, UnitConv.ptToInches(m.left))
            hs.setMargin(Sheet.RightMargin, UnitConv.ptToInches(m.right))
            hs.setMargin(Sheet.HeaderMargin, UnitConv.ptToInches(m.header))
            hs.setMargin(Sheet.FooterMargin, UnitConv.ptToInches(m.footer))
            hs.isPrintGridlines = sheetModel.printSetup.printGridlines

            if (sheetModel.frozenRows > 0 || sheetModel.frozenCols > 0) {
                hs.createFreezePane(sheetModel.frozenCols, sheetModel.frozenRows)
            }

            for ((col, widthPt) in sheetModel.columnWidthsPt) {
                hs.setColumnWidth(col, UnitConv.ptToHssfWidth(widthPt))
            }

            val byRow = sheetModel.cells.entries.groupBy { it.key.row }
            val allRows = (byRow.keys + sheetModel.rowHeightsPt.keys).toSortedSet()
            for (r in allRows) {
                val row = hs.createRow(r)
                sheetModel.rowHeightsPt[r]?.let { row.heightInPoints = it.toFloat() }
                for ((coord, cellData) in byRow[r].orEmpty()) {
                    val c = row.createCell(coord.col)
                    c.cellStyle = getOrCreateStyle(cellData.style)
                    if (!cellData.formula.isNullOrBlank()) {
                        try {
                            c.cellFormula = cellData.formula
                        } catch (_: Throwable) {
                            c.setCellValue(cellData.evaluated.asDisplayString())
                        }
                    } else {
                        when (val v = cellData.evaluated) {
                            is CellValue.NumberVal -> c.setCellValue(v.value)
                            is CellValue.BoolVal -> c.setCellValue(v.value)
                            is CellValue.TextVal -> c.setCellValue(v.value)
                            is CellValue.ErrorVal -> c.setCellValue(v.code)
                            CellValue.Empty -> {}
                        }
                    }
                }
            }

            for (mr in sheetModel.mergedRanges) {
                hs.addMergedRegion(CellRangeAddress(mr.startRow, mr.endRow, mr.startCol, mr.endCol))
            }
        }

        OfficeMetadataSanitizer.sanitizeHssfWorkbook(hssf)
        val out = ByteArrayOutputStream()
        hssf.write(out)
        hssf.close()
        return out.toByteArray()
    }

    private fun extractCellData(cell: HSSFCell, style: CellStyleSpec): CellData {
        return when (cell.cellType) {
            CellType.FORMULA -> {
                val f = cell.cellFormula
                val cached = when (cell.cachedFormulaResultType) {
                    CellType.NUMERIC -> CellValue.NumberVal(cell.numericCellValue)
                    CellType.BOOLEAN -> CellValue.BoolVal(cell.booleanCellValue)
                    CellType.STRING -> CellValue.TextVal(cell.stringCellValue)
                    else -> CellValue.Empty
                }
                CellData(rawInput = "=$f", formula = f, evaluated = cached, style = style)
            }
            CellType.NUMERIC -> {
                val n = cell.numericCellValue
                val txt = if (n == n.toLong().toDouble()) n.toLong().toString() else n.toString()
                CellData(rawInput = txt, evaluated = CellValue.NumberVal(n), style = style)
            }
            CellType.BOOLEAN -> {
                val b = cell.booleanCellValue
                CellData(rawInput = if (b) "TRUE" else "FALSE", evaluated = CellValue.BoolVal(b), style = style)
            }
            CellType.STRING -> {
                val s = cell.stringCellValue
                CellData(rawInput = s, evaluated = CellValue.TextVal(s), style = style)
            }
            else -> CellData(rawInput = "", evaluated = CellValue.Empty, style = style)
        }
    }

    private fun extractStyle(
        wb: HSSFWorkbook,
        paletteRec: PaletteRecord,
        dataFormatHelper: HSSFDataFormat,
        st: HSSFCellStyle
    ): CellStyleSpec {
        val font = st.getFont(wb)
        val textArgb = paletteArgb(paletteRec, font.color, 0xFF000000.toInt())

        val fillArgb = if (st.fillPattern == FillPatternType.SOLID_FOREGROUND) {
            val rgb = paletteRec.getColor(st.fillForegroundColor.toInt())
            if (rgb != null && rgb.size >= 3) {
                (0xFF shl 24) or ((rgb[0].toInt() and 0xFF) shl 16) or
                    ((rgb[1].toInt() and 0xFF) shl 8) or (rgb[2].toInt() and 0xFF)
            } else null
        } else null

        val hAlign = when (st.alignment) {
            HorizontalAlignment.LEFT -> CellHAlign.LEFT
            HorizontalAlignment.CENTER -> CellHAlign.CENTER
            HorizontalAlignment.RIGHT -> CellHAlign.RIGHT
            else -> CellHAlign.GENERAL
        }
        val vAlign = when (st.verticalAlignment) {
            VerticalAlignment.TOP -> CellVAlign.TOP
            VerticalAlignment.CENTER -> CellVAlign.MIDDLE
            else -> CellVAlign.BOTTOM
        }
        val borders = CellBordersSpec(
            top = fromPoiBorder(st.borderTop),
            right = fromPoiBorder(st.borderRight),
            bottom = fromPoiBorder(st.borderBottom),
            left = fromPoiBorder(st.borderLeft)
        )
        val fmtStr = try {
            dataFormatHelper.getFormat(st.dataFormat) ?: "General"
        } catch (_: Throwable) {
            "General"
        }
        return CellStyleSpec(
            fontFamily = font.fontName ?: "Calibri",
            fontSizePt = font.fontHeightInPoints.toFloat().coerceAtLeast(8f),
            bold = font.bold,
            italic = font.italic,
            underline = font.underline != HSSFFont.U_NONE,
            strikethrough = font.strikeout,
            textColorArgb = textArgb,
            fillColorArgb = fillArgb,
            hAlign = hAlign,
            vAlign = vAlign,
            wrapText = st.wrapText,
            textRotationDeg = st.rotation.toInt(),
            indentLevel = st.indention.toInt(),
            numberFormat = fmtStr,
            borders = borders
        )
    }

    private fun paletteArgb(paletteRec: PaletteRecord, colorIdx: Short, fallbackArgb: Int): Int {
        val idx = colorIdx.toInt()
        if (idx == 0x7FFF || idx == 64 || idx < 8) return fallbackArgb
        val rgb = paletteRec.getColor(idx) ?: return fallbackArgb
        if (rgb.size < 3) return fallbackArgb
        return (0xFF shl 24) or ((rgb[0].toInt() and 0xFF) shl 16) or
            ((rgb[1].toInt() and 0xFF) shl 8) or (rgb[2].toInt() and 0xFF)
    }

    private fun parsePrintAreaRange(raw: String?): MergedRange? {
        if (raw.isNullOrBlank()) return null
        val firstArea = raw.split(',').firstOrNull()?.trim().orEmpty()
        val refPart = firstArea.substringAfter('!', firstArea).replace("$", "").trim()
        val parts = refPart.split(':')
        if (parts.size != 2) return null
        val start = CellCoord.parseA1(parts[0]) ?: return null
        val end = CellCoord.parseA1(parts[1]) ?: return null
        return MergedRange(
            minOf(start.row, end.row),
            minOf(start.col, end.col),
            maxOf(start.row, end.row),
            maxOf(start.col, end.col)
        )
    }

    private fun toPoiBorder(w: BorderWeight): BorderStyle = when (w) {
        BorderWeight.NONE -> BorderStyle.NONE
        BorderWeight.THIN -> BorderStyle.THIN
        BorderWeight.MEDIUM -> BorderStyle.MEDIUM
        BorderWeight.THICK -> BorderStyle.THICK
        BorderWeight.DOUBLE -> BorderStyle.DOUBLE
    }

    private fun fromPoiBorder(b: BorderStyle): BorderWeight = when (b) {
        BorderStyle.NONE -> BorderWeight.NONE
        BorderStyle.MEDIUM -> BorderWeight.MEDIUM
        BorderStyle.THICK -> BorderWeight.THICK
        BorderStyle.DOUBLE -> BorderWeight.DOUBLE
        else -> BorderWeight.THIN
    }
}
