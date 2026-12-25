package com.liberation.office.tabulator

import com.liberation.office.core.PageSetupSpec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

object CsvCodec {

    fun read(bytes: ByteArray, fileName: String): WorkbookModel {
        val text = bytes.toString(Charsets.UTF_8)
        val delimiter = if (fileName.endsWith(".tsv", ignoreCase = true)) '\t' else ','
        val sheet = SheetModel(
            name = "Sheet1",
            printSetup = PrintPageSetup(
                pageSetup = PageSetupSpec.A4_PORTRAIT_EXCEL,
                printGridlines = true
            )
        )
        val rows = parseCsvRows(text, delimiter)
        for (r in rows.indices) {
            val rowVals = rows[r]
            for (c in rowVals.indices) {
                val raw = rowVals[c]
                if (raw.isNotEmpty()) {
                    sheet.cells[CellCoord(r, c)] = FormulaEngine.parseRawInputToCell(raw)
                }
            }
        }
        val wb = WorkbookModel(title = fileName, sheets = mutableListOf(sheet))
        FormulaEngine.recalculateWorkbook(wb)
        return wb
    }

    fun write(workbook: WorkbookModel): ByteArray {
        val sheet = workbook.activeSheet
        val maxR = sheet.cells.keys.maxOfOrNull { it.row } ?: 0
        val maxC = sheet.cells.keys.maxOfOrNull { it.col } ?: 0
        val sb = StringBuilder()
        for (r in 0..maxR) {
            for (c in 0..maxC) {
                if (c > 0) sb.append(',')
                val cell = sheet.cells[CellCoord(r, c)]
                val text = cell?.let {
                    NumberFormatEngine.formatValue(it.evaluated, it.style.numberFormat)
                }.orEmpty()
                if (text.contains(',') || text.contains('"') || text.contains('\n')) {
                    sb.append('"').append(text.replace("\"", "\"\"")).append('"')
                } else {
                    sb.append(text)
                }
            }
            sb.append("\r\n")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun parseCsvRows(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> {
                        if (i + 1 < text.length && text[i + 1] == '\n') i++
                        currentRow.add(field.toString())
                        field.setLength(0)
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            rows.add(currentRow)
        }
        return rows
    }
}
