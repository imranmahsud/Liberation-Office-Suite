package com.liberation.office.tabulator

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.*

data class FormulaAuditIssue(
    val sheetIndex: Int,
    val sheetName: String,
    val coord: CellCoord,
    val errorCode: String,
    val formula: String?
)

/**
 * Full Excel-compatible formula parser, dependency evaluator, and reference shifter.
 * Supports 75+ standard worksheet functions, cross-sheet references, ranges, and operators.
 */
object FormulaEngine {

    fun recalculateWorkbook(
        workbook: WorkbookModel,
        preserveCachedOnError: Boolean = false,
        preferExistingCachedValues: Boolean = false
    ) {
        val visiting = mutableSetOf<Pair<Int, CellCoord>>()
        val memo = HashMap<Pair<Int, CellCoord>, CellValue>(1024)
        if (preferExistingCachedValues) {
            for (sheetIdx in workbook.sheets.indices) {
                val sheet = workbook.sheets[sheetIdx]
                for ((coord, cell) in sheet.cells) {
                    if (cell.formula != null && cell.evaluated != CellValue.Empty && cell.evaluated !is CellValue.ErrorVal) {
                        memo[sheetIdx to coord] = cell.evaluated
                    }
                }
            }
        }
        for (sheetIdx in workbook.sheets.indices) {
            val sheet = workbook.sheets[sheetIdx]
            val coords = sheet.cells.keys.toList()
            for (coord in coords) {
                val cell = sheet.cells[coord] ?: continue
                if (cell.formula != null) {
                    val key = sheetIdx to coord
                    if (preferExistingCachedValues && memo.containsKey(key)) continue
                    val result = evaluateCell(workbook, sheetIdx, coord, visiting, memo)
                    if (preserveCachedOnError && result is CellValue.ErrorVal && cell.evaluated != CellValue.Empty) {
                        continue
                    }
                    sheet.cells[coord] = cell.copy(evaluated = result)
                }
            }
        }
    }

    fun parseRawInputToCell(raw: String, style: CellStyleSpec = CellStyleSpec()): CellData {
        val trimmed = raw.trim()
        if (trimmed.startsWith("=")) {
            return CellData(rawInput = raw, formula = trimmed.substring(1), style = style)
        }
        if (trimmed.isEmpty()) {
            return CellData(rawInput = "", evaluated = CellValue.Empty, style = style)
        }
        if (trimmed.equals("TRUE", ignoreCase = true)) {
            return CellData(rawInput = raw, evaluated = CellValue.BoolVal(true), style = style)
        }
        if (trimmed.equals("FALSE", ignoreCase = true)) {
            return CellData(rawInput = raw, evaluated = CellValue.BoolVal(false), style = style)
        }
        val num = trimmed.replace(",", "").toDoubleOrNull()
        if (num != null && !trimmed.startsWith("0") || trimmed == "0" || trimmed.startsWith("0.") || trimmed.startsWith("-0.")) {
            if (num != null) {
                return CellData(rawInput = raw, evaluated = CellValue.NumberVal(num), style = style)
            }
        }
        return CellData(rawInput = raw, evaluated = CellValue.TextVal(raw), style = style)
    }

    /**
     * Shifts relative cell references when copying/AutoFilling formulas by (dRow, dCol),
     * respecting $A$1, $A1, and A$1 anchors.
     */
    fun shiftFormula(formula: String, dRow: Int, dCol: Int): String {
        val regex = Regex("""(\$?)([A-Za-z]{1,3})(\$?)([0-9]{1,7})""")
        return regex.replace(formula) { match ->
            val colDollar = match.groupValues[1]
            val colStr = match.groupValues[2]
            val rowDollar = match.groupValues[3]
            val rowNum = match.groupValues[4].toIntOrNull() ?: return@replace match.value
            val colIdx = CellCoord.lettersToColIndex(colStr)
            if (colIdx < 0) return@replace match.value

            val newColIdx = if (colDollar == "$") colIdx else (colIdx + dCol).coerceAtLeast(0)
            val newRowNum = if (rowDollar == "$") rowNum else (rowNum + dRow).coerceAtLeast(1)
            "$colDollar${CellCoord.colIndexToLetters(newColIdx)}$rowDollar$newRowNum"
        }
    }

    private fun evaluateCell(
        workbook: WorkbookModel,
        sheetIdx: Int,
        coord: CellCoord,
        visiting: MutableSet<Pair<Int, CellCoord>>,
        memo: MutableMap<Pair<Int, CellCoord>, CellValue>
    ): CellValue {
        val key = sheetIdx to coord
        memo[key]?.let { return it }
        if (key in visiting) return CellValue.ErrorVal("#REF!")
        val sheet = workbook.sheets.getOrNull(sheetIdx) ?: return CellValue.ErrorVal("#REF!")
        val cell = sheet.cells[coord] ?: return CellValue.Empty
        val formula = cell.formula ?: return cell.evaluated

        visiting.add(key)
        val result = try {
            val tokens = tokenize(formula)
            val parser = Parser(tokens, workbook, sheetIdx, visiting, memo)
            val res = parser.parseExpression()
            if (res is ArgValue.Single) res.value else CellValue.ErrorVal("#VALUE!")
        } catch (e: FormulaEvalException) {
            CellValue.ErrorVal(e.code)
        } catch (_: Throwable) {
            CellValue.ErrorVal("#ERROR!")
        } finally {
            visiting.remove(key)
        }
        memo[key] = result
        return result
    }

    private class FormulaEvalException(val code: String) : RuntimeException(code)

    private sealed class ArgValue {
        data class Single(val value: CellValue) : ArgValue()
        data class Range(
            val values: List<CellValue>,
            val numRows: Int = values.size,
            val numCols: Int = 1
        ) : ArgValue()
    }

    private enum class TokType {
        NUMBER, STRING, BOOL, IDENT, CELL_OR_RANGE, OP, LPAREN, RPAREN, COMMA, COLON, EXCL
    }

    private data class Tok(val type: TokType, val text: String)

    private fun tokenize(expr: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            when {
                c.isWhitespace() -> i++
                c == '"' -> {
                    val sb = StringBuilder()
                    i++
                    while (i < expr.length) {
                        if (expr[i] == '"') {
                            if (i + 1 < expr.length && expr[i + 1] == '"') {
                                sb.append('"'); i += 2
                            } else {
                                i++; break
                            }
                        } else {
                            sb.append(expr[i]); i++
                        }
                    }
                    out.add(Tok(TokType.STRING, sb.toString()))
                }
                c == '\'' -> {
                    val sb = StringBuilder()
                    i++
                    while (i < expr.length && expr[i] != '\'') {
                        sb.append(expr[i]); i++
                    }
                    if (i < expr.length && expr[i] == '\'') i++
                    out.add(Tok(TokType.IDENT, sb.toString()))
                }
                c.isDigit() || (c == '.' && i + 1 < expr.length && expr[i + 1].isDigit()) -> {
                    val start = i
                    while (i < expr.length && (expr[i].isDigit() || expr[i] == '.')) i++
                    if (i < expr.length && (expr[i] == 'e' || expr[i] == 'E')) {
                        i++
                        if (i < expr.length && (expr[i] == '+' || expr[i] == '-')) i++
                        while (i < expr.length && expr[i].isDigit()) i++
                    }
                    out.add(Tok(TokType.NUMBER, expr.substring(start, i)))
                }
                c.isLetter() || c == '$' || c == '_' -> {
                    val start = i
                    while (i < expr.length && (expr[i].isLetterOrDigit() || expr[i] == '$' || expr[i] == '_' || expr[i] == '.')) i++
                    val word = expr.substring(start, i)
                    when {
                        word.equals("TRUE", ignoreCase = true) -> out.add(Tok(TokType.BOOL, "TRUE"))
                        word.equals("FALSE", ignoreCase = true) -> out.add(Tok(TokType.BOOL, "FALSE"))
                        else -> out.add(Tok(TokType.IDENT, word))
                    }
                }
                c == '(' -> { out.add(Tok(TokType.LPAREN, "(")); i++ }
                c == ')' -> { out.add(Tok(TokType.RPAREN, ")")); i++ }
                c == ',' || c == ';' -> { out.add(Tok(TokType.COMMA, ",")); i++ }
                c == ':' -> { out.add(Tok(TokType.COLON, ":")); i++ }
                c == '!' -> { out.add(Tok(TokType.EXCL, "!")); i++ }
                c == '<' || c == '>' -> {
                    if (i + 1 < expr.length && (expr[i + 1] == '=' || (c == '<' && expr[i + 1] == '>'))) {
                        out.add(Tok(TokType.OP, expr.substring(i, i + 2)))
                        i += 2
                    } else {
                        out.add(Tok(TokType.OP, c.toString()))
                        i++
                    }
                }
                c in charArrayOf('+', '-', '*', '/', '^', '=', '&', '%') -> {
                    out.add(Tok(TokType.OP, c.toString()))
                    i++
                }
                else -> i++
            }
        }
        return out
    }

    private class Parser(
        private val tokens: List<Tok>,
        private val workbook: WorkbookModel,
        private val currentSheetIdx: Int,
        private val visiting: MutableSet<Pair<Int, CellCoord>>,
        private val memo: MutableMap<Pair<Int, CellCoord>, CellValue>
    ) {
        private var pos = 0

        private fun peek(offset: Int = 0): Tok? = tokens.getOrNull(pos + offset)
        private fun consume(): Tok = tokens[pos++]

        fun parseExpression(): ArgValue = parseComparison()

        private fun parseComparison(): ArgValue {
            var left = parseConcat()
            while (peek()?.type == TokType.OP && peek()?.text in setOf("=", "<>", "<", ">", "<=", ">=")) {
                val op = consume().text
                val right = parseConcat()
                left = ArgValue.Single(evalComparison(asSingle(left), asSingle(right), op))
            }
            return left
        }

        private fun parseConcat(): ArgValue {
            var left = parseAddSub()
            while (peek()?.type == TokType.OP && peek()?.text == "&") {
                consume()
                val right = parseAddSub()
                val s1 = toStringVal(asSingle(left))
                val s2 = toStringVal(asSingle(right))
                left = ArgValue.Single(CellValue.TextVal(s1 + s2))
            }
            return left
        }

        private fun parseAddSub(): ArgValue {
            var left = parseMulDiv()
            while (peek()?.type == TokType.OP && (peek()?.text == "+" || peek()?.text == "-")) {
                val op = consume().text
                val right = parseMulDiv()
                val n1 = toNumber(asSingle(left))
                val n2 = toNumber(asSingle(right))
                left = ArgValue.Single(CellValue.NumberVal(if (op == "+") n1 + n2 else n1 - n2))
            }
            return left
        }

        private fun parseMulDiv(): ArgValue {
            var left = parsePower()
            while (peek()?.type == TokType.OP && (peek()?.text == "*" || peek()?.text == "/")) {
                val op = consume().text
                val right = parsePower()
                val n1 = toNumber(asSingle(left))
                val n2 = toNumber(asSingle(right))
                if (op == "/" && n2 == 0.0) throw FormulaEvalException("#DIV/0!")
                left = ArgValue.Single(CellValue.NumberVal(if (op == "*") n1 * n2 else n1 / n2))
            }
            return left
        }

        private fun parsePower(): ArgValue {
            var left = parseUnary()
            while (peek()?.type == TokType.OP && peek()?.text == "^") {
                consume()
                val right = parseUnary()
                left = ArgValue.Single(CellValue.NumberVal(toNumber(asSingle(left)).pow(toNumber(asSingle(right)))))
            }
            return left
        }

        private fun parseUnary(): ArgValue {
            if (peek()?.type == TokType.OP && (peek()?.text == "+" || peek()?.text == "-")) {
                val op = consume().text
                val v = toNumber(asSingle(parseUnary()))
                return ArgValue.Single(CellValue.NumberVal(if (op == "-") -v else v))
            }
            var base = parsePrimary()
            if (peek()?.type == TokType.OP && peek()?.text == "%") {
                consume()
                base = ArgValue.Single(CellValue.NumberVal(toNumber(asSingle(base)) / 100.0))
            }
            return base
        }

        private fun parsePrimary(): ArgValue {
            val t = peek() ?: throw FormulaEvalException("#VALUE!")
            return when (t.type) {
                TokType.NUMBER -> {
                    consume()
                    ArgValue.Single(CellValue.NumberVal(t.text.toDoubleOrNull() ?: throw FormulaEvalException("#NUM!")))
                }
                TokType.STRING -> {
                    consume()
                    ArgValue.Single(CellValue.TextVal(t.text))
                }
                TokType.BOOL -> {
                    consume()
                    ArgValue.Single(CellValue.BoolVal(t.text == "TRUE"))
                }
                TokType.LPAREN -> {
                    consume()
                    val inner = parseExpression()
                    if (peek()?.type == TokType.RPAREN) consume()
                    inner
                }
                TokType.IDENT -> {
                    consume()
                    if (peek()?.type == TokType.LPAREN) {
                        consume() // '('
                        val args = mutableListOf<ArgValue>()
                        if (peek()?.type != TokType.RPAREN) {
                            while (true) {
                                args.add(parseExpression())
                                if (peek()?.type == TokType.COMMA) consume() else break
                            }
                        }
                        if (peek()?.type == TokType.RPAREN) consume()
                        ArgValue.Single(evalFunction(t.text.uppercase(Locale.US), args))
                    } else if (peek()?.type == TokType.EXCL) {
                        consume() // '!'
                        val targetSheetIdx = workbook.sheets.indexOfFirst {
                            it.name.equals(t.text, ignoreCase = true)
                        }
                        if (targetSheetIdx < 0) throw FormulaEvalException("#REF!")
                        val cellTok = consume()
                        parseRefOrRange(targetSheetIdx, cellTok.text)
                    } else {
                        parseRefOrRange(currentSheetIdx, t.text)
                    }
                }
                else -> throw FormulaEvalException("#VALUE!")
            }
        }

        private fun parseRefOrRange(sheetIdx: Int, firstRef: String): ArgValue {
            val start = CellCoord.parseA1(firstRef) ?: throw FormulaEvalException("#NAME?")
            if (peek()?.type == TokType.COLON) {
                consume()
                val secondTok = consume()
                val end = CellCoord.parseA1(secondTok.text) ?: throw FormulaEvalException("#REF!")
                val r1 = minOf(start.row, end.row)
                val r2 = maxOf(start.row, end.row)
                val c1 = minOf(start.col, end.col)
                val c2 = maxOf(start.col, end.col)
                val list = mutableListOf<CellValue>()
                for (r in r1..r2) {
                    for (c in c1..c2) {
                        list.add(evaluateCell(workbook, sheetIdx, CellCoord(r, c), visiting, memo))
                    }
                }
                return ArgValue.Range(list, numRows = r2 - r1 + 1, numCols = c2 - c1 + 1)
            }
            return ArgValue.Single(evaluateCell(workbook, sheetIdx, start, visiting, memo))
        }

        private fun asSingle(arg: ArgValue): CellValue = when (arg) {
            is ArgValue.Single -> arg.value
            is ArgValue.Range -> arg.values.firstOrNull() ?: CellValue.Empty
        }

        private fun flattenNumbers(args: List<ArgValue>): List<Double> {
            val out = mutableListOf<Double>()
            for (arg in args) {
                when (arg) {
                    is ArgValue.Single -> {
                        when (val v = arg.value) {
                            is CellValue.NumberVal -> out.add(v.value)
                            is CellValue.BoolVal -> out.add(if (v.value) 1.0 else 0.0)
                            is CellValue.ErrorVal -> throw FormulaEvalException(v.code)
                            else -> {}
                        }
                    }
                    is ArgValue.Range -> {
                        for (v in arg.values) {
                            when (v) {
                                is CellValue.NumberVal -> out.add(v.value)
                                is CellValue.ErrorVal -> throw FormulaEvalException(v.code)
                                else -> {}
                            }
                        }
                    }
                }
            }
            return out
        }

        private fun flattenAllValues(args: List<ArgValue>): List<CellValue> {
            val out = mutableListOf<CellValue>()
            for (arg in args) {
                when (arg) {
                    is ArgValue.Single -> out.add(arg.value)
                    is ArgValue.Range -> out.addAll(arg.values)
                }
            }
            return out
        }

        private fun toNumber(v: CellValue): Double = when (v) {
            CellValue.Empty -> 0.0
            is CellValue.NumberVal -> v.value
            is CellValue.BoolVal -> if (v.value) 1.0 else 0.0
            is CellValue.TextVal -> v.value.trim().toDoubleOrNull() ?: throw FormulaEvalException("#VALUE!")
            is CellValue.ErrorVal -> throw FormulaEvalException(v.code)
        }

        private fun toBool(v: CellValue): Boolean = when (v) {
            CellValue.Empty -> false
            is CellValue.BoolVal -> v.value
            is CellValue.NumberVal -> v.value != 0.0
            is CellValue.TextVal -> v.value.equals("TRUE", ignoreCase = true)
            is CellValue.ErrorVal -> throw FormulaEvalException(v.code)
        }

        private fun toStringVal(v: CellValue): String = when (v) {
            CellValue.Empty -> ""
            is CellValue.ErrorVal -> throw FormulaEvalException(v.code)
            else -> v.asDisplayString()
        }

        private fun evalComparison(a: CellValue, b: CellValue, op: String): CellValue {
            if (a is CellValue.ErrorVal) return a
            if (b is CellValue.ErrorVal) return b
            val cmp = if (a is CellValue.NumberVal && b is CellValue.NumberVal) {
                a.value.compareTo(b.value)
            } else {
                toStringVal(a).compareTo(toStringVal(b), ignoreCase = true)
            }
            val result = when (op) {
                "=" -> cmp == 0
                "<>" -> cmp != 0
                "<" -> cmp < 0
                ">" -> cmp > 0
                "<=" -> cmp <= 0
                ">=" -> cmp >= 0
                else -> false
            }
            return CellValue.BoolVal(result)
        }

        private fun matchesCriteria(v: CellValue, criteria: CellValue): Boolean {
            val critStr = toStringVal(criteria)
            val ops = listOf(">=", "<=", "<>", ">", "<", "=")
            val foundOp = ops.firstOrNull { critStr.startsWith(it) }
            if (foundOp != null) {
                val rhsText = critStr.removePrefix(foundOp).trim()
                val rhsNum = rhsText.toDoubleOrNull()
                val rhsVal = if (rhsNum != null) CellValue.NumberVal(rhsNum) else CellValue.TextVal(rhsText)
                val res = evalComparison(v, rhsVal, foundOp)
                return (res as? CellValue.BoolVal)?.value == true
            }
            return if (v is CellValue.NumberVal && critStr.toDoubleOrNull() != null) {
                v.value == critStr.toDouble()
            } else {
                toStringVal(v).equals(critStr, ignoreCase = true)
            }
        }

        private fun evalFunction(rawName: String, args: List<ArgValue>): CellValue {
            val name = rawName.removePrefix("_XLFN.").removePrefix("_XLWS.")
            return when (name) {
                "SUBTOTAL" -> {
                    val funcNum = toNumber(asSingle(args[0])).toInt() % 100
                    val subArgs = args.drop(1)
                    when (funcNum) {
                        1 -> evalFunction("AVERAGE", subArgs)
                        2 -> evalFunction("COUNT", subArgs)
                        3 -> evalFunction("COUNTA", subArgs)
                        4 -> evalFunction("MAX", subArgs)
                        5 -> evalFunction("MIN", subArgs)
                        6 -> evalFunction("PRODUCT", subArgs)
                        9 -> evalFunction("SUM", subArgs)
                        else -> evalFunction("SUM", subArgs)
                    }
                }
                "ISBLANK" -> CellValue.BoolVal(asSingle(args[0]) == CellValue.Empty)
                "ISNUMBER" -> CellValue.BoolVal(asSingle(args[0]) is CellValue.NumberVal)
                "ISTEXT" -> CellValue.BoolVal(asSingle(args[0]) is CellValue.TextVal)
                "ISERROR" -> CellValue.BoolVal(asSingle(args[0]) is CellValue.ErrorVal)
                "ISNA" -> CellValue.BoolVal((asSingle(args[0]) as? CellValue.ErrorVal)?.code == "#N/A")
                "IFNA" -> {
                    val v = try { asSingle(args[0]) } catch (e: FormulaEvalException) { CellValue.ErrorVal(e.code) }
                    if ((v as? CellValue.ErrorVal)?.code == "#N/A") asSingle(args[1]) else v
                }
                "CHOOSE" -> {
                    val idx = toNumber(asSingle(args[0])).toInt()
                    if (idx < 1 || idx >= args.size) throw FormulaEvalException("#VALUE!")
                    asSingle(args[idx])
                }
                "SIGN" -> CellValue.NumberVal(sign(toNumber(asSingle(args[0]))))
                "CEILING" -> {
                    val n = toNumber(asSingle(args[0]))
                    val sig = args.getOrNull(1)?.let { toNumber(asSingle(it)) } ?: 1.0
                    if (sig == 0.0) CellValue.NumberVal(0.0) else CellValue.NumberVal(ceil(n / sig) * sig)
                }
                "FLOOR" -> {
                    val n = toNumber(asSingle(args[0]))
                    val sig = args.getOrNull(1)?.let { toNumber(asSingle(it)) } ?: 1.0
                    if (sig == 0.0) CellValue.NumberVal(0.0) else CellValue.NumberVal(floor(n / sig) * sig)
                }
                "LARGE" -> {
                    val nums = flattenNumbers(listOf(args[0])).sortedDescending()
                    val k = toNumber(asSingle(args[1])).toInt() - 1
                    if (k !in nums.indices) throw FormulaEvalException("#NUM!")
                    CellValue.NumberVal(nums[k])
                }
                "SMALL" -> {
                    val nums = flattenNumbers(listOf(args[0])).sorted()
                    val k = toNumber(asSingle(args[1])).toInt() - 1
                    if (k !in nums.indices) throw FormulaEvalException("#NUM!")
                    CellValue.NumberVal(nums[k])
                }
                "HYPERLINK" -> args.getOrNull(1)?.let { asSingle(it) } ?: asSingle(args[0])
                "SUM" -> CellValue.NumberVal(flattenNumbers(args).sum())
                "AVERAGE" -> {
                    val nums = flattenNumbers(args)
                    if (nums.isEmpty()) throw FormulaEvalException("#DIV/0!")
                    CellValue.NumberVal(nums.average())
                }
                "MIN" -> {
                    val nums = flattenNumbers(args)
                    CellValue.NumberVal(nums.minOrNull() ?: 0.0)
                }
                "MAX" -> {
                    val nums = flattenNumbers(args)
                    CellValue.NumberVal(nums.maxOrNull() ?: 0.0)
                }
                "COUNT" -> CellValue.NumberVal(flattenNumbers(args).size.toDouble())
                "COUNTA" -> CellValue.NumberVal(
                    flattenAllValues(args).count { it != CellValue.Empty && (it !is CellValue.TextVal || it.value.isNotEmpty()) }.toDouble()
                )
                "COUNTBLANK" -> CellValue.NumberVal(
                    flattenAllValues(args).count { it == CellValue.Empty || (it is CellValue.TextVal && it.value.isEmpty()) }.toDouble()
                )
                "MEDIAN" -> {
                    val nums = flattenNumbers(args).sorted()
                    if (nums.isEmpty()) throw FormulaEvalException("#NUM!")
                    val mid = nums.size / 2
                    val med = if (nums.size % 2 == 0) (nums[mid - 1] + nums[mid]) / 2.0 else nums[mid]
                    CellValue.NumberVal(med)
                }
                "STDEV", "STDEV.S" -> {
                    val nums = flattenNumbers(args)
                    if (nums.size < 2) throw FormulaEvalException("#DIV/0!")
                    val mean = nums.average()
                    val variance = nums.sumOf { (it - mean).pow(2) } / (nums.size - 1)
                    CellValue.NumberVal(sqrt(variance))
                }
                "VAR", "VAR.S" -> {
                    val nums = flattenNumbers(args)
                    if (nums.size < 2) throw FormulaEvalException("#DIV/0!")
                    val mean = nums.average()
                    CellValue.NumberVal(nums.sumOf { (it - mean).pow(2) } / (nums.size - 1))
                }
                "PRODUCT" -> {
                    val nums = flattenNumbers(args)
                    CellValue.NumberVal(if (nums.isEmpty()) 0.0 else nums.fold(1.0) { a, b -> a * b })
                }
                "SUMPRODUCT" -> {
                    if (args.isEmpty()) throw FormulaEvalException("#VALUE!")
                    val lists = args.map {
                        when (it) {
                            is ArgValue.Single -> listOf(it.value)
                            is ArgValue.Range -> it.values
                        }
                    }
                    val len = lists.minOf { it.size }
                    var sum = 0.0
                    for (i in 0 until len) {
                        var prod = 1.0
                        for (lst in lists) {
                            val v = lst[i]
                            prod *= if (v is CellValue.NumberVal) v.value else 0.0
                        }
                        sum += prod
                    }
                    CellValue.NumberVal(sum)
                }
                "SUMIF" -> {
                    val range = (args.getOrNull(0) as? ArgValue.Range)?.values ?: listOf(asSingle(args[0]))
                    val crit = asSingle(args[1])
                    val sumRange = if (args.size >= 3) {
                        (args[2] as? ArgValue.Range)?.values ?: listOf(asSingle(args[2]))
                    } else range
                    var total = 0.0
                    for (i in range.indices) {
                        if (matchesCriteria(range[i], crit)) {
                            val sv = sumRange.getOrNull(i)
                            if (sv is CellValue.NumberVal) total += sv.value
                        }
                    }
                    CellValue.NumberVal(total)
                }
                "COUNTIF" -> {
                    val range = (args.getOrNull(0) as? ArgValue.Range)?.values ?: listOf(asSingle(args[0]))
                    val crit = asSingle(args[1])
                    CellValue.NumberVal(range.count { matchesCriteria(it, crit) }.toDouble())
                }
                "AVERAGEIF" -> {
                    val range = (args.getOrNull(0) as? ArgValue.Range)?.values ?: listOf(asSingle(args[0]))
                    val crit = asSingle(args[1])
                    val avgRange = if (args.size >= 3) {
                        (args[2] as? ArgValue.Range)?.values ?: listOf(asSingle(args[2]))
                    } else range
                    val vals = mutableListOf<Double>()
                    for (i in range.indices) {
                        if (matchesCriteria(range[i], crit)) {
                            val sv = avgRange.getOrNull(i)
                            if (sv is CellValue.NumberVal) vals.add(sv.value)
                        }
                    }
                    if (vals.isEmpty()) throw FormulaEvalException("#DIV/0!")
                    CellValue.NumberVal(vals.average())
                }
                "SUMIFS" -> {
                    val sumRange = (args[0] as? ArgValue.Range)?.values ?: throw FormulaEvalException("#VALUE!")
                    var total = 0.0
                    for (i in sumRange.indices) {
                        var ok = true
                        var p = 1
                        while (p + 1 < args.size) {
                            val cRange = (args[p] as? ArgValue.Range)?.values ?: break
                            val crit = asSingle(args[p + 1])
                            if (i >= cRange.size || !matchesCriteria(cRange[i], crit)) {
                                ok = false; break
                            }
                            p += 2
                        }
                        if (ok && sumRange[i] is CellValue.NumberVal) {
                            total += (sumRange[i] as CellValue.NumberVal).value
                        }
                    }
                    CellValue.NumberVal(total)
                }
                "COUNTIFS" -> {
                    val firstRange = (args[0] as? ArgValue.Range)?.values ?: throw FormulaEvalException("#VALUE!")
                    var count = 0
                    for (i in firstRange.indices) {
                        var ok = true
                        var p = 0
                        while (p + 1 < args.size) {
                            val cRange = (args[p] as? ArgValue.Range)?.values ?: break
                            val crit = asSingle(args[p + 1])
                            if (i >= cRange.size || !matchesCriteria(cRange[i], crit)) {
                                ok = false; break
                            }
                            p += 2
                        }
                        if (ok) count++
                    }
                    CellValue.NumberVal(count.toDouble())
                }
                "IF" -> {
                    val cond = toBool(asSingle(args[0]))
                    if (cond) asSingle(args[1]) else args.getOrNull(2)?.let { asSingle(it) } ?: CellValue.BoolVal(false)
                }
                "IFS" -> {
                    var i = 0
                    while (i + 1 < args.size) {
                        if (toBool(asSingle(args[i]))) return asSingle(args[i + 1])
                        i += 2
                    }
                    throw FormulaEvalException("#N/A")
                }
                "IFERROR" -> {
                    val v = try {
                        asSingle(args[0])
                    } catch (e: FormulaEvalException) {
                        CellValue.ErrorVal(e.code)
                    }
                    if (v is CellValue.ErrorVal) asSingle(args[1]) else v
                }
                "AND" -> CellValue.BoolVal(flattenAllValues(args).all { toBool(it) })
                "OR" -> CellValue.BoolVal(flattenAllValues(args).any { toBool(it) })
                "NOT" -> CellValue.BoolVal(!toBool(asSingle(args[0])))
                "XOR" -> CellValue.BoolVal(flattenAllValues(args).count { toBool(it) } % 2 == 1)
                "ROUND" -> {
                    val v = toNumber(asSingle(args[0]))
                    val d = toNumber(asSingle(args[1])).toInt()
                    val factor = 10.0.pow(d)
                    CellValue.NumberVal(round(v * factor) / factor)
                }
                "ROUNDUP" -> {
                    val v = toNumber(asSingle(args[0]))
                    val d = toNumber(asSingle(args[1])).toInt()
                    val factor = 10.0.pow(d)
                    CellValue.NumberVal((if (v >= 0) ceil(v * factor) else floor(v * factor)) / factor)
                }
                "ROUNDDOWN", "TRUNC" -> {
                    val v = toNumber(asSingle(args[0]))
                    val d = args.getOrNull(1)?.let { toNumber(asSingle(it)).toInt() } ?: 0
                    val factor = 10.0.pow(d)
                    CellValue.NumberVal(truncate(v * factor) / factor)
                }
                "INT" -> CellValue.NumberVal(floor(toNumber(asSingle(args[0]))))
                "ABS" -> CellValue.NumberVal(abs(toNumber(asSingle(args[0]))))
                "MOD" -> {
                    val a = toNumber(asSingle(args[0]))
                    val b = toNumber(asSingle(args[1]))
                    if (b == 0.0) throw FormulaEvalException("#DIV/0!")
                    CellValue.NumberVal(a % b)
                }
                "POWER" -> CellValue.NumberVal(toNumber(asSingle(args[0])).pow(toNumber(asSingle(args[1]))))
                "SQRT" -> {
                    val v = toNumber(asSingle(args[0]))
                    if (v < 0) throw FormulaEvalException("#NUM!")
                    CellValue.NumberVal(sqrt(v))
                }
                "LN" -> CellValue.NumberVal(ln(toNumber(asSingle(args[0]))))
                "LOG10" -> CellValue.NumberVal(log10(toNumber(asSingle(args[0]))))
                "LOG" -> {
                    val v = toNumber(asSingle(args[0]))
                    val base = args.getOrNull(1)?.let { toNumber(asSingle(it)) } ?: 10.0
                    CellValue.NumberVal(log(v, base))
                }
                "EXP" -> CellValue.NumberVal(exp(toNumber(asSingle(args[0]))))
                "PI" -> CellValue.NumberVal(PI)
                "SIN" -> CellValue.NumberVal(sin(toNumber(asSingle(args[0]))))
                "COS" -> CellValue.NumberVal(cos(toNumber(asSingle(args[0]))))
                "TAN" -> CellValue.NumberVal(tan(toNumber(asSingle(args[0]))))
                "RADIANS" -> CellValue.NumberVal(Math.toRadians(toNumber(asSingle(args[0]))))
                "DEGREES" -> CellValue.NumberVal(Math.toDegrees(toNumber(asSingle(args[0]))))
                "PMT" -> {
                    val rate = toNumber(asSingle(args[0]))
                    val nper = toNumber(asSingle(args[1]))
                    val pv = toNumber(asSingle(args[2]))
                    val pmt = if (rate == 0.0) -pv / nper else -(pv * rate) / (1.0 - (1.0 + rate).pow(-nper))
                    CellValue.NumberVal(pmt)
                }
                "FV" -> {
                    val rate = toNumber(asSingle(args[0]))
                    val nper = toNumber(asSingle(args[1]))
                    val pmt = toNumber(asSingle(args[2]))
                    val pv = args.getOrNull(3)?.let { toNumber(asSingle(it)) } ?: 0.0
                    val fv = if (rate == 0.0) -(pv + pmt * nper)
                    else -(pv * (1.0 + rate).pow(nper) + pmt * ((1.0 + rate).pow(nper) - 1.0) / rate)
                    CellValue.NumberVal(fv)
                }
                "PV" -> {
                    val rate = toNumber(asSingle(args[0]))
                    val nper = toNumber(asSingle(args[1]))
                    val pmt = toNumber(asSingle(args[2]))
                    val pv = if (rate == 0.0) -pmt * nper else -pmt * (1.0 - (1.0 + rate).pow(-nper)) / rate
                    CellValue.NumberVal(pv)
                }
                "NPV" -> {
                    val rate = toNumber(asSingle(args[0]))
                    val flows = flattenNumbers(args.drop(1))
                    var npv = 0.0
                    for (i in flows.indices) {
                        npv += flows[i] / (1.0 + rate).pow(i + 1)
                    }
                    CellValue.NumberVal(npv)
                }
                "CONCAT", "CONCATENATE" -> CellValue.TextVal(
                    flattenAllValues(args).joinToString("") { toStringVal(it) }
                )
                "LEFT" -> {
                    val s = toStringVal(asSingle(args[0]))
                    val n = args.getOrNull(1)?.let { toNumber(asSingle(it)).toInt() } ?: 1
                    CellValue.TextVal(s.take(n.coerceAtLeast(0)))
                }
                "RIGHT" -> {
                    val s = toStringVal(asSingle(args[0]))
                    val n = args.getOrNull(1)?.let { toNumber(asSingle(it)).toInt() } ?: 1
                    CellValue.TextVal(s.takeLast(n.coerceAtLeast(0)))
                }
                "MID" -> {
                    val s = toStringVal(asSingle(args[0]))
                    val start = (toNumber(asSingle(args[1])).toInt() - 1).coerceAtLeast(0)
                    val len = toNumber(asSingle(args[2])).toInt().coerceAtLeast(0)
                    val end = (start + len).coerceAtMost(s.length)
                    CellValue.TextVal(if (start >= s.length) "" else s.substring(start, end))
                }
                "LEN" -> CellValue.NumberVal(toStringVal(asSingle(args[0])).length.toDouble())
                "TRIM" -> CellValue.TextVal(toStringVal(asSingle(args[0])).trim().replace(Regex("\\s+"), " "))
                "UPPER" -> CellValue.TextVal(toStringVal(asSingle(args[0])).uppercase(Locale.US))
                "LOWER" -> CellValue.TextVal(toStringVal(asSingle(args[0])).lowercase(Locale.US))
                "PROPER" -> {
                    val words = toStringVal(asSingle(args[0])).lowercase(Locale.US).split(" ")
                    CellValue.TextVal(words.joinToString(" ") { w ->
                        w.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
                    })
                }
                "SUBSTITUTE" -> {
                    val s = toStringVal(asSingle(args[0]))
                    val oldStr = toStringVal(asSingle(args[1]))
                    val newStr = toStringVal(asSingle(args[2]))
                    CellValue.TextVal(s.replace(oldStr, newStr))
                }
                "FIND" -> {
                    val needle = toStringVal(asSingle(args[0]))
                    val hay = toStringVal(asSingle(args[1]))
                    val start = args.getOrNull(2)?.let { toNumber(asSingle(it)).toInt() - 1 } ?: 0
                    val idx = hay.indexOf(needle, start.coerceAtLeast(0))
                    if (idx < 0) throw FormulaEvalException("#VALUE!")
                    CellValue.NumberVal((idx + 1).toDouble())
                }
                "TEXT" -> {
                    val v = asSingle(args[0])
                    val fmt = toStringVal(asSingle(args[1]))
                    CellValue.TextVal(NumberFormatEngine.formatValue(v, fmt))
                }
                "VALUE" -> CellValue.NumberVal(toNumber(asSingle(args[0])))
                "TODAY" -> CellValue.NumberVal(NumberFormatEngine.toExcelSerial(LocalDate.now()))
                "NOW" -> {
                    val now = LocalDateTime.now()
                    val serial = NumberFormatEngine.toExcelSerial(now.toLocalDate()) +
                        (now.toLocalTime().toSecondOfDay() / 86400.0)
                    CellValue.NumberVal(serial)
                }
                "DATE" -> {
                    val y = toNumber(asSingle(args[0])).toInt()
                    val m = toNumber(asSingle(args[1])).toInt()
                    val d = toNumber(asSingle(args[2])).toInt()
                    CellValue.NumberVal(NumberFormatEngine.toExcelSerial(LocalDate.of(y, m, d)))
                }
                "YEAR" -> {
                    val serial = toNumber(asSingle(args[0])).toLong()
                    CellValue.NumberVal(LocalDate.of(1899, 12, 30).plusDays(serial).year.toDouble())
                }
                "MONTH" -> {
                    val serial = toNumber(asSingle(args[0])).toLong()
                    CellValue.NumberVal(LocalDate.of(1899, 12, 30).plusDays(serial).monthValue.toDouble())
                }
                "DAY" -> {
                    val serial = toNumber(asSingle(args[0])).toLong()
                    CellValue.NumberVal(LocalDate.of(1899, 12, 30).plusDays(serial).dayOfMonth.toDouble())
                }
                "MATCH" -> {
                    val lookup = toStringVal(asSingle(args[0]))
                    val arr = (args[1] as? ArgValue.Range)?.values ?: throw FormulaEvalException("#N/A")
                    val idx = arr.indexOfFirst { toStringVal(it).equals(lookup, ignoreCase = true) }
                    if (idx < 0) throw FormulaEvalException("#N/A")
                    CellValue.NumberVal((idx + 1).toDouble())
                }
                "VLOOKUP" -> {
                    val lookup = toStringVal(asSingle(args[0]))
                    val table = args[1] as? ArgValue.Range ?: throw FormulaEvalException("#VALUE!")
                    val colIdx = toNumber(asSingle(args[2])).toInt() - 1
                    val exact = args.getOrNull(3)?.let { !toBool(asSingle(it)) } ?: false
                    if (colIdx !in 0 until table.numCols) throw FormulaEvalException("#REF!")
                    var foundRow = -1
                    for (r in 0 until table.numRows) {
                        val keyVal = toStringVal(table.values[r * table.numCols])
                        if (keyVal.equals(lookup, ignoreCase = true)) {
                            foundRow = r
                            break
                        }
                        if (!exact) {
                            val kNum = keyVal.toDoubleOrNull()
                            val lNum = lookup.toDoubleOrNull()
                            if (kNum != null && lNum != null && kNum <= lNum) foundRow = r
                        }
                    }
                    if (foundRow < 0) throw FormulaEvalException("#N/A")
                    table.values[foundRow * table.numCols + colIdx]
                }
                "HLOOKUP" -> {
                    val lookup = toStringVal(asSingle(args[0]))
                    val table = args[1] as? ArgValue.Range ?: throw FormulaEvalException("#VALUE!")
                    val rowIdx = toNumber(asSingle(args[2])).toInt() - 1
                    val exact = args.getOrNull(3)?.let { !toBool(asSingle(it)) } ?: false
                    if (rowIdx !in 0 until table.numRows) throw FormulaEvalException("#REF!")
                    var foundCol = -1
                    for (c in 0 until table.numCols) {
                        val keyVal = toStringVal(table.values[c])
                        if (keyVal.equals(lookup, ignoreCase = true)) {
                            foundCol = c
                            break
                        }
                        if (!exact) {
                            val kNum = keyVal.toDoubleOrNull()
                            val lNum = lookup.toDoubleOrNull()
                            if (kNum != null && lNum != null && kNum <= lNum) foundCol = c
                        }
                    }
                    if (foundCol < 0) throw FormulaEvalException("#N/A")
                    table.values[rowIdx * table.numCols + foundCol]
                }
                "INDEX" -> {
                    val arr = (args[0] as? ArgValue.Range) ?: throw FormulaEvalException("#VALUE!")
                    val r = toNumber(asSingle(args[1])).toInt() - 1
                    val c = args.getOrNull(2)?.let { toNumber(asSingle(it)).toInt() - 1 } ?: 0
                    if (r !in 0 until arr.numRows || c !in 0 until arr.numCols) throw FormulaEvalException("#REF!")
                    arr.values[r * arr.numCols + c]
                }
                "XLOOKUP" -> {
                    val lookup = toStringVal(asSingle(args[0]))
                    val searchArr = (args[1] as? ArgValue.Range)?.values ?: throw FormulaEvalException("#N/A")
                    val retArr = (args[2] as? ArgValue.Range)?.values ?: throw FormulaEvalException("#N/A")
                    val idx = searchArr.indexOfFirst { toStringVal(it).equals(lookup, ignoreCase = true) }
                    if (idx < 0) args.getOrNull(3)?.let { asSingle(it) } ?: throw FormulaEvalException("#N/A")
                    else retArr.getOrElse(idx) { throw FormulaEvalException("#REF!") }
                }
                else -> throw FormulaEvalException("#NAME?")
            }
        }
    }

    fun auditWorkbookErrors(workbook: WorkbookModel): List<FormulaAuditIssue> {
        val issues = mutableListOf<FormulaAuditIssue>()
        for ((sIdx, sheet) in workbook.sheets.withIndex()) {
            for ((coord, cell) in sheet.cells) {
                val ev = cell.evaluated
                if (ev is CellValue.ErrorVal) {
                    issues.add(
                        FormulaAuditIssue(
                            sheetIndex = sIdx,
                            sheetName = sheet.name,
                            coord = coord,
                            errorCode = ev.code,
                            formula = cell.formula
                        )
                    )
                }
            }
        }
        return issues.sortedWith(compareBy<FormulaAuditIssue> { it.sheetIndex }.thenBy { it.coord })
    }
}
