package com.liberation.office.tabulator

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

object NumberFormatEngine {
    private val symbols = DecimalFormatSymbols(Locale.US)
    private val excelEpoch = LocalDate.of(1899, 12, 30)

    fun formatValue(value: CellValue, formatCode: String): String {
        return when (value) {
            CellValue.Empty -> ""
            is CellValue.ErrorVal -> value.code
            is CellValue.BoolVal -> if (value.value) "TRUE" else "FALSE"
            is CellValue.TextVal -> value.value
            is CellValue.NumberVal -> formatNumber(value.value, formatCode)
        }
    }

    fun formatNumber(num: Double, formatCode: String): String {
        if (num.isNaN() || num.isInfinite()) return "#NUM!"
        val rawFmt = formatCode.trim()
        if (rawFmt.isEmpty() || rawFmt.equals("General", ignoreCase = true) || rawFmt == "@") {
            return if (num == num.toLong().toDouble() && abs(num) < 1e15) {
                num.toLong().toString()
            } else {
                DecimalFormat("0.##########", symbols).format(num)
            }
        }

        // Split Excel 4-section format: positive;negative;zero;text
        val sections = rawFmt.split(';')
        val activeSection = when {
            num > 0.0 -> sections[0]
            num < 0.0 -> sections.getOrElse(1) { "-${sections[0]}" }
            else -> sections.getOrElse(2) { sections[0] }
        }

        // Clean Excel locale/color brackets [Red], [$-409], accounting repeat *x, escaped chars \x, and padding _x
        val fmt = activeSection
            .replace(Regex("""\[[^\]]*\]"""), "")
            .replace(Regex("""\*."""), "")
            .replace(Regex("""\\."""), "")
            .replace(Regex("""_."""), "")
            .replace("\"", "")
            .trim()

        if (num == 0.0 && (fmt == "-" || fmt == "-??" || fmt.startsWith("-?"))) {
            return "-"
        }

        val lower = fmt.lowercase()
        if (lower.contains("yyyy") || lower.contains("yy") || lower.contains("mm/dd") || lower.contains("dd/mm") || lower.contains("mmm")) {
            return formatExcelDate(num, fmt)
        }
        if (fmt.contains("%")) {
            val pct = num * 100.0
            val decimals = countDecimals(fmt.substringBefore("%"))
            val pattern = if (decimals > 0) "0.${"0".repeat(decimals)}%" else "0%"
            return DecimalFormat(pattern, symbols).format(pct / 100.0)
        }
        val isAccountingParen = num < 0.0 && fmt.contains("(") && fmt.contains(")")
        val absNum = if (isAccountingParen || (num < 0.0 && sections.size >= 2)) abs(num) else num

        if (fmt.contains("$") || fmt.contains("€") || fmt.contains("£") || fmt.contains("Rs")) {
            val currencySymbol = when {
                fmt.contains("€") -> "€"
                fmt.contains("£") -> "£"
                fmt.contains("Rs") -> "Rs "
                else -> "$"
            }
            val decimals = countDecimals(fmt)
            val pattern = if (decimals > 0) "#,##0.${"0".repeat(decimals)}" else "#,##0"
            val formatted = DecimalFormat(pattern, symbols).format(abs(absNum))
            return when {
                isAccountingParen -> "($currencySymbol$formatted)"
                num < 0.0 -> "-$currencySymbol$formatted"
                else -> "$currencySymbol$formatted"
            }
        }
        if (fmt.contains("E+", ignoreCase = true)) {
            return DecimalFormat("0.00E00", symbols).format(num)
        }
        val decimals = countDecimals(fmt)
        val hasComma = fmt.contains(",")
        val pattern = buildString {
            append(if (hasComma) "#,##0" else "0")
            if (decimals > 0) {
                append('.')
                append("0".repeat(decimals))
            }
        }
        val formatted = DecimalFormat(pattern, symbols).format(if (isAccountingParen) abs(num) else num)
        return if (isAccountingParen) "($formatted)" else formatted
    }

    private fun countDecimals(fmt: String): Int {
        val dot = fmt.indexOf('.')
        if (dot < 0) return 0
        var count = 0
        for (i in dot + 1 until fmt.length) {
            val ch = fmt[i]
            if (ch == '0' || ch == '#') count++ else break
        }
        return count.coerceAtMost(8)
    }

    private fun formatExcelDate(serial: Double, fmt: String): String {
        val days = serial.toLong()
        val frac = serial - days
        val date = excelEpoch.plusDays(days)
        val seconds = (frac * 86400.0).roundToLong().coerceIn(0, 86399)
        val dt = LocalDateTime.of(date, java.time.LocalTime.ofSecondOfDay(seconds))
        val pattern = when {
            fmt.contains("hh:mm", ignoreCase = true) -> "yyyy-MM-dd HH:mm"
            fmt.contains("mmm", ignoreCase = true) -> "dd-MMM-yyyy"
            fmt.contains("dd/mm", ignoreCase = true) -> "dd/MM/yyyy"
            else -> "yyyy-MM-dd"
        }
        return dt.format(DateTimeFormatter.ofPattern(pattern, Locale.US))
    }

    fun toExcelSerial(date: LocalDate): Double {
        return java.time.temporal.ChronoUnit.DAYS.between(excelEpoch, date).toDouble()
    }
}
