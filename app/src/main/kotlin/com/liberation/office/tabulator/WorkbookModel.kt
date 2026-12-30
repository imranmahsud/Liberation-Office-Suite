package com.liberation.office.tabulator

import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.PaperSizePreset

data class CellCoord(
    val row: Int,
    val col: Int
) : Comparable<CellCoord> {
    override fun compareTo(other: CellCoord): Int =
        if (row != other.row) row.compareTo(other.row) else col.compareTo(other.col)

    fun toA1(): String = "${colIndexToLetters(col)}${row + 1}"

    companion object {
        fun colIndexToLetters(col: Int): String {
            var n = col
            val sb = StringBuilder()
            while (n >= 0) {
                sb.append(('A' + (n % 26)))
                n = (n / 26) - 1
            }
            return sb.reverse().toString()
        }

        fun lettersToColIndex(letters: String): Int {
            var res = 0
            for (ch in letters.uppercase()) {
                if (ch !in 'A'..'Z') return -1
                res = res * 26 + (ch - 'A' + 1)
            }
            return res - 1
        }

        fun parseA1(ref: String): CellCoord? {
            val clean = ref.trim().replace("$", "")
            val splitIdx = clean.indexOfFirst { it.isDigit() }
            if (splitIdx <= 0) return null
            val colPart = clean.substring(0, splitIdx)
            val rowPart = clean.substring(splitIdx).toIntOrNull() ?: return null
            val col = lettersToColIndex(colPart)
            if (col < 0 || rowPart <= 0) return null
            return CellCoord(rowPart - 1, col)
        }
    }
}

enum class CellHAlign { GENERAL, LEFT, CENTER, RIGHT }
enum class CellVAlign { TOP, MIDDLE, BOTTOM }
enum class BorderWeight { NONE, THIN, MEDIUM, THICK, DOUBLE }

data class CellBordersSpec(
    val top: BorderWeight = BorderWeight.NONE,
    val right: BorderWeight = BorderWeight.NONE,
    val bottom: BorderWeight = BorderWeight.NONE,
    val left: BorderWeight = BorderWeight.NONE,
    val colorArgb: Int = 0xFF000000.toInt()
)

data class CellStyleSpec(
    val fontFamily: String = "Calibri",
    val fontSizePt: Float = 11f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val textColorArgb: Int = 0xFF000000.toInt(),
    val fillColorArgb: Int? = null,
    val hAlign: CellHAlign = CellHAlign.GENERAL,
    val vAlign: CellVAlign = CellVAlign.BOTTOM,
    val wrapText: Boolean = false,
    val textRotationDeg: Int = 0,
    val indentLevel: Int = 0,
    val numberFormat: String = "General",
    val borders: CellBordersSpec = CellBordersSpec()
)

sealed class CellValue {
    data object Empty : CellValue()
    data class NumberVal(val value: Double) : CellValue()
    data class TextVal(val value: String) : CellValue()
    data class BoolVal(val value: Boolean) : CellValue()
    data class ErrorVal(val code: String) : CellValue()

    fun asDisplayString(): String = when (this) {
        Empty -> ""
        is NumberVal -> NumberFormatEngine.formatNumber(value, "General")
        is TextVal -> value
        is BoolVal -> if (value) "TRUE" else "FALSE"
        is ErrorVal -> code
    }
}

data class CellData(
    val rawInput: String = "",
    val formula: String? = null,
    val evaluated: CellValue = CellValue.Empty,
    val style: CellStyleSpec = CellStyleSpec(),
    val comment: String? = null
)

data class MergedRange(
    val startRow: Int,
    val startCol: Int,
    val endRow: Int,
    val endCol: Int
) {
    fun contains(row: Int, col: Int): Boolean =
        row in startRow..endRow && col in startCol..endCol

    fun toRangeRef(): String =
        "${CellCoord(startRow, startCol).toA1()}:${CellCoord(endRow, endCol).toA1()}"
}

enum class CondRuleOperator { GREATER_THAN, LESS_THAN, EQUAL, BETWEEN, CONTAINS, DATA_BAR }

data class ConditionalFormatRule(
    val range: MergedRange,
    val operator: CondRuleOperator,
    val threshold1: String = "0",
    val threshold2: String = "100",
    val fillColorArgb: Int = 0xFFFEE2E2.toInt(),
    val textColorArgb: Int = 0xFF991B1B.toInt()
)

enum class ChartKind { COLUMN, BAR, LINE, PIE, AREA }

data class SheetChart(
    val title: String,
    val kind: ChartKind,
    val labelRange: MergedRange,
    val valueRange: MergedRange,
    val anchorRow: Int,
    val anchorCol: Int,
    val widthPt: Double = 320.0,
    val heightPt: Double = 200.0
)

data class PrintPageSetup(
    val pageSetup: PageSetupSpec = PageSetupSpec.A4_PORTRAIT_EXCEL,
    val printGridlines: Boolean = true,
    val fitToOnePageWide: Boolean = false,
    val headerText: String = "",
    val footerText: String = "Page &P of &N",
    val printArea: MergedRange? = null
)

data class SheetModel(
    val name: String,
    val cells: MutableMap<CellCoord, CellData> = sortedMapOf(),
    val columnWidthsPt: MutableMap<Int, Double> = mutableMapOf(),
    val rowHeightsPt: MutableMap<Int, Double> = mutableMapOf(),
    val defaultColWidthPt: Double = 54.0,
    val defaultRowHeightPt: Double = 18.0,
    val mergedRanges: MutableList<MergedRange> = mutableListOf(),
    val frozenRows: Int = 0,
    val frozenCols: Int = 0,
    val tabColorArgb: Int? = null,
    val printSetup: PrintPageSetup = PrintPageSetup(),
    val conditionalRules: MutableList<ConditionalFormatRule> = mutableListOf(),
    val charts: MutableList<SheetChart> = mutableListOf(),
    val hiddenRows: MutableSet<Int> = mutableSetOf(),
    val hiddenCols: MutableSet<Int> = mutableSetOf(),
    val isHidden: Boolean = false,
    val originalSheetXmlPath: String? = null
) {
    fun colWidthPt(col: Int): Double = columnWidthsPt[col] ?: defaultColWidthPt
    fun rowHeightPt(row: Int): Double = rowHeightsPt[row] ?: defaultRowHeightPt

    private fun hasVisibleCellContent(v: CellData): Boolean =
        v.evaluated != CellValue.Empty || !v.formula.isNullOrBlank() || v.style.fillColorArgb != null ||
            v.style.borders.top != BorderWeight.NONE || v.style.borders.bottom != BorderWeight.NONE ||
            v.style.borders.left != BorderWeight.NONE || v.style.borders.right != BorderWeight.NONE

    fun trimmedMaxUsedRow(): Int {
        val lastCellRow = cells.entries.lastOrNull { (_, v) -> hasVisibleCellContent(v) }?.key?.row ?: 0
        val lastChartRow = charts.maxOfOrNull { it.anchorRow + 12 } ?: 0
        return maxOf(lastCellRow, mergedRanges.maxOfOrNull { it.endRow } ?: 0, lastChartRow, 1)
    }

    fun trimmedMaxUsedCol(): Int {
        val lastCellCol = cells.entries.filter { (_, v) -> hasVisibleCellContent(v) }.maxOfOrNull { it.key.col } ?: 0
        val lastChartCol = charts.maxOfOrNull { it.anchorCol + 6 } ?: 0
        return maxOf(lastCellCol, mergedRanges.maxOfOrNull { it.endCol } ?: 0, lastChartCol, 1)
    }

    fun maxUsedRow(): Int = maxOf(
        cells.keys.maxOfOrNull { it.row } ?: 0,
        mergedRanges.maxOfOrNull { it.endRow } ?: 0,
        39
    )

    fun maxUsedCol(): Int = maxOf(
        cells.keys.maxOfOrNull { it.col } ?: 0,
        mergedRanges.maxOfOrNull { it.endCol } ?: 0,
        15
    )

    fun deepCopy(): SheetModel = copy(
        cells = cells.toMutableMap().toSortedMap(),
        columnWidthsPt = columnWidthsPt.toMutableMap(),
        rowHeightsPt = rowHeightsPt.toMutableMap(),
        mergedRanges = mergedRanges.toMutableList(),
        conditionalRules = conditionalRules.toMutableList(),
        charts = charts.toMutableList(),
        hiddenRows = hiddenRows.toMutableSet(),
        hiddenCols = hiddenCols.toMutableSet()
    )
}

data class WorkbookModel(
    val title: String = "Workbook1.xlsx",
    val sheets: MutableList<SheetModel> = mutableListOf(SheetModel("Sheet1")),
    val activeSheetIndex: Int = 0,
    val originalOoxmlPackage: OoxmlPackage? = null
) {
    val activeSheet: SheetModel
        get() = sheets[activeSheetIndex.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))]

    fun deepCopy(): WorkbookModel = copy(
        sheets = sheets.map { it.deepCopy() }.toMutableList()
    )

    companion object {
        fun createBlankA4Portrait(name: String = "Workbook1.xlsx"): WorkbookModel {
            return WorkbookModel(
                title = name,
                sheets = mutableListOf(
                    SheetModel(
                        name = "Sheet1",
                        printSetup = PrintPageSetup(
                            pageSetup = PageSetupSpec(
                                preset = PaperSizePreset.A4,
                                orientation = PageOrientation.PORTRAIT,
                                widthPt = PageSetupSpec.A4_SHORT_PT,
                                heightPt = PageSetupSpec.A4_LONG_PT,
                                margins = MarginsPt.EXCEL_DEFAULT
                            ),
                            printGridlines = true
                        )
                    )
                )
            )
        }
    }
}
