package com.liberation.office.worder

import android.graphics.Paint
import android.graphics.Typeface
import com.liberation.office.core.PageSetupSpec

data class CaretPosition(
    val blockIndex: Int,
    val charOffset: Int
)

data class PositionedRunSegment(
    val run: TextRunSpec,
    val xPt: Float,
    val widthPt: Float,
    val startCharOffset: Int,
    val endCharOffset: Int
)

sealed class PageElementLayout {
    abstract val blockIndex: Int
    abstract val yPt: Float
    abstract val heightPt: Float

    data class LineLayout(
        override val blockIndex: Int,
        override val yPt: Float,
        override val heightPt: Float,
        val baselineOffsetPt: Float,
        val xStartPt: Float,
        val contentWidthPt: Float,
        val alignment: TextAlignMode,
        val isLastLineOfParagraph: Boolean,
        val listMarker: String?,
        val segments: List<PositionedRunSegment>,
        val startCharOffset: Int,
        val endCharOffset: Int
    ) : PageElementLayout()

    data class TableRowLayout(
        override val blockIndex: Int,
        val rowIndex: Int,
        override val yPt: Float,
        override val heightPt: Float,
        val xStartPt: Float,
        val row: BlockElement.TableRowSpec,
        val colWidthsPt: List<Double>
    ) : PageElementLayout()

    data class ImageLayout(
        override val blockIndex: Int,
        override val yPt: Float,
        override val heightPt: Float,
        val xPt: Float,
        val widthPt: Float,
        val image: BlockElement.InlineImageBlock
    ) : PageElementLayout()

    data class HrLayout(
        override val blockIndex: Int,
        override val yPt: Float,
        override val heightPt: Float,
        val xStartPt: Float,
        val widthPt: Float
    ) : PageElementLayout()
}

data class PaginatedPage(
    val pageIndex: Int,
    val elements: List<PageElementLayout>
)

data class DocumentOutlineItem(
    val blockIndex: Int,
    val pageIndex: Int,
    val title: String,
    val level: Int,
    val styleLabel: String
)

interface TextMetricsMeasurer {
    fun measureTextWidth(text: String, run: TextRunSpec): Float
    fun lineHeightPt(run: TextRunSpec): Float
    fun ascentPt(run: TextRunSpec): Float
}

object TypographicTextMeasurer : TextMetricsMeasurer {
    override fun measureTextWidth(text: String, run: TextRunSpec): Float {
        if (text.isEmpty()) return 0f
        var width = 0f
        val size = if (run.superscript || run.subscript) run.fontSizePt * 0.72f else run.fontSizePt
        val boldFactor = if (run.bold) 1.05f else 1.0f
        for (ch in text) {
            val factor = when {
                ch == ' ' -> 0.27f
                ch in "ilIjtfr.,;:'!|" -> 0.28f
                ch in "mwMW@%" -> 0.78f
                ch.isUpperCase() -> 0.62f
                ch.isDigit() -> 0.52f
                else -> 0.48f
            }
            width += size * factor * boldFactor
        }
        return width
    }

    override fun lineHeightPt(run: TextRunSpec): Float = run.fontSizePt * 1.2f
    override fun ascentPt(run: TextRunSpec): Float = run.fontSizePt * 0.92f
}

class AndroidPaintTextMeasurer : TextMetricsMeasurer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun configure(run: TextRunSpec) {
        try {
            paint.textSize = if (run.superscript || run.subscript) run.fontSizePt * 0.72f else run.fontSizePt
            val style = when {
                run.bold && run.italic -> Typeface.BOLD_ITALIC
                run.bold -> Typeface.BOLD
                run.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            val base = when {
                run.fontFamily.contains("Times", true) || run.fontFamily.contains("Georgia", true) -> Typeface.SERIF
                run.fontFamily.contains("Courier", true) -> Typeface.MONOSPACE
                else -> Typeface.SANS_SERIF
            }
            paint.typeface = Typeface.create(base, style)
        } catch (_: Throwable) {
        }
    }

    override fun measureTextWidth(text: String, run: TextRunSpec): Float {
        configure(run)
        val w = try { paint.measureText(text) } catch (_: Throwable) { 0f }
        return if (w == 0f && text.isNotEmpty()) TypographicTextMeasurer.measureTextWidth(text, run) else w
    }

    override fun lineHeightPt(run: TextRunSpec): Float {
        configure(run)
        val fm = paint.fontMetrics ?: return TypographicTextMeasurer.lineHeightPt(run)
        val h = fm.descent - fm.ascent + fm.leading
        return if (h <= 0f) TypographicTextMeasurer.lineHeightPt(run) else h
    }

    override fun ascentPt(run: TextRunSpec): Float {
        configure(run)
        val fm = paint.fontMetrics ?: return TypographicTextMeasurer.ascentPt(run)
        val asc = -fm.ascent
        return if (asc <= 0f) TypographicTextMeasurer.ascentPt(run) else asc
    }
}

/**
 * Deterministic fixed-page A4/Letter pagination engine.
 * Wraps text strictly against pageSetup.contentWidthPt — NEVER against phone screen width.
 */
object PaginationEngine {

    fun paginate(
        doc: WordDocumentModel,
        measurer: TextMetricsMeasurer = AndroidPaintTextMeasurer()
    ): List<PaginatedPage> {
        val ps: PageSetupSpec = doc.pageSetup
        val leftMargin = ps.margins.left.toFloat()
        val topMargin = ps.margins.top.toFloat()
        val contentWidth = ps.contentWidthPt.toFloat()
        val maxContentBottom = topMargin + ps.contentHeightPt.toFloat()

        val pages = mutableListOf<PaginatedPage>()
        var currentElements = mutableListOf<PageElementLayout>()
        var curY = topMargin

        fun pushNewPage() {
            pages.add(PaginatedPage(pages.size, currentElements))
            currentElements = mutableListOf()
            curY = topMargin
        }

        var decimalCounter = 0
        for (bIdx in doc.blocks.indices) {
            val block = doc.blocks[bIdx]
            when (block) {
                is BlockElement.PageBreakBlock -> {
                    pushNewPage()
                }
                is BlockElement.HorizontalRuleBlock -> {
                    val hrH = 12f
                    if (curY + hrH > maxContentBottom && currentElements.isNotEmpty()) pushNewPage()
                    currentElements.add(
                        PageElementLayout.HrLayout(
                            blockIndex = bIdx,
                            yPt = curY,
                            heightPt = hrH,
                            xStartPt = leftMargin,
                            widthPt = contentWidth
                        )
                    )
                    curY += hrH
                }
                is BlockElement.InlineImageBlock -> {
                    val maxW = contentWidth
                    val scale = if (block.widthPt > maxW) (maxW / block.widthPt).toFloat() else 1f
                    val drawW = block.widthPt.toFloat() * scale
                    val drawH = block.heightPt.toFloat() * scale
                    if (curY + drawH > maxContentBottom && currentElements.isNotEmpty()) pushNewPage()
                    val x = when (block.alignment) {
                        TextAlignMode.LEFT, TextAlignMode.JUSTIFY -> leftMargin
                        TextAlignMode.CENTER -> leftMargin + (contentWidth - drawW) / 2f
                        TextAlignMode.RIGHT -> leftMargin + contentWidth - drawW
                    }
                    currentElements.add(
                        PageElementLayout.ImageLayout(
                            blockIndex = bIdx,
                            yPt = curY,
                            heightPt = drawH,
                            xPt = x,
                            widthPt = drawW,
                            image = block
                        )
                    )
                    curY += drawH + 6f
                }
                is BlockElement.TableBlock -> {
                    val totalTableW = block.colWidthsPt.sum().toFloat().coerceAtLeast(1f)
                    val scale = if (totalTableW > contentWidth) contentWidth / totalTableW else 1f
                    val scaledWidths = block.colWidthsPt.map { it * scale }
                    for (rIdx in block.rows.indices) {
                        val row = block.rows[rIdx]
                        val rowH = estimateTableRowHeight(row, scaledWidths, measurer)
                        if (curY + rowH > maxContentBottom && currentElements.isNotEmpty()) pushNewPage()
                        currentElements.add(
                            PageElementLayout.TableRowLayout(
                                blockIndex = bIdx,
                                rowIndex = rIdx,
                                yPt = curY,
                                heightPt = rowH,
                                xStartPt = leftMargin,
                                row = row,
                                colWidthsPt = scaledWidths
                            )
                        )
                        curY += rowH
                    }
                    curY += 6f
                }
                is BlockElement.ParagraphBlock -> {
                    if (block.listKind == ListKind.DECIMAL) decimalCounter++ else decimalCounter = 0
                    val listIndent = if (block.listKind != ListKind.NONE) 18f * (block.listLevel + 1) else 0f
                    val marker = when (block.listKind) {
                        ListKind.NONE -> null
                        ListKind.BULLET -> "•"
                        ListKind.DECIMAL -> "$decimalCounter."
                        ListKind.LOWER_ALPHA -> "${('a' + ((decimalCounter - 1).coerceAtLeast(0) % 26))}."
                        ListKind.LOWER_ROMAN -> "${toRoman(decimalCounter.coerceAtLeast(1))}."
                    }

                    curY += block.spaceBeforePt
                    val lines = layoutParagraphLines(
                        blockIndex = bIdx,
                        block = block,
                        leftMargin = leftMargin + block.leftIndentPt + listIndent,
                        availWidth = (contentWidth - block.leftIndentPt - block.rightIndentPt - listIndent).coerceAtLeast(36f),
                        marker = marker,
                        measurer = measurer
                    )
                    for (line in lines) {
                        if (curY + line.heightPt > maxContentBottom && currentElements.isNotEmpty()) {
                            pushNewPage()
                        }
                        currentElements.add(line.copy(yPt = curY))
                        curY += line.heightPt
                    }
                    curY += block.spaceAfterPt
                }
            }
        }

        if (currentElements.isNotEmpty() || pages.isEmpty()) {
            pages.add(PaginatedPage(pages.size, currentElements))
        }
        return pages
    }

    private fun estimateTableRowHeight(
        row: BlockElement.TableRowSpec,
        colWidthsPt: List<Double>,
        measurer: TextMetricsMeasurer
    ): Float {
        var maxH = 22f
        var gridCol = 0
        for (cIdx in row.cells.indices) {
            val cell = row.cells[cIdx]
            val span = cell.gridSpan.coerceAtLeast(1)
            val spannedW = (0 until span).sumOf { off -> colWidthsPt.getOrElse(gridCol + off) { 72.0 } }
            gridCol += span
            val cw = (spannedW - 8.0).toFloat().coerceAtLeast(18f)
            var h = 8f
            for (p in cell.paragraphs) {
                val lines = layoutParagraphLines(0, p, 0f, cw, null, measurer)
                h += lines.sumOf { it.heightPt.toDouble() }.toFloat()
            }
            if (h > maxH) maxH = h
        }
        return maxH
    }

    fun layoutParagraphLines(
        blockIndex: Int,
        block: BlockElement.ParagraphBlock,
        leftMargin: Float,
        availWidth: Float,
        marker: String?,
        measurer: TextMetricsMeasurer
    ): List<PageElementLayout.LineLayout> {
        val runs = if (block.runs.isEmpty()) listOf(TextRunSpec("")) else block.runs
        val fullText = block.fullText()
        if (fullText.isEmpty()) {
            val baseRun = runs.first()
            val lh = measurer.lineHeightPt(baseRun) * block.lineSpacingMultiplier
            return listOf(
                PageElementLayout.LineLayout(
                    blockIndex = blockIndex,
                    yPt = 0f,
                    heightPt = lh,
                    baselineOffsetPt = measurer.ascentPt(baseRun),
                    xStartPt = leftMargin + block.firstLineIndentPt,
                    contentWidthPt = availWidth,
                    alignment = block.alignment,
                    isLastLineOfParagraph = true,
                    listMarker = marker,
                    segments = emptyList(),
                    startCharOffset = 0,
                    endCharOffset = 0
                )
            )
        }

        // Flatten into word/space tokens preserving exact run styling and global char offsets
        data class Token(
            val text: String,
            val run: TextRunSpec,
            val startChar: Int,
            val endChar: Int,
            val widthPt: Float,
            val isSpace: Boolean,
            val isNewline: Boolean = false
        )

        val tokens = mutableListOf<Token>()
        var globalOffset = 0
        for (run in runs) {
            var i = 0
            while (i < run.text.length) {
                val ch = run.text[i]
                if (ch == '\n') {
                    tokens.add(Token("", run, globalOffset + i, globalOffset + i + 1, 0f, isSpace = false, isNewline = true))
                    i++
                    continue
                }
                val isSpace = ch == ' '
                val start = i
                if (isSpace) {
                    while (i < run.text.length && run.text[i] == ' ') i++
                } else {
                    while (i < run.text.length && run.text[i] != ' ' && run.text[i] != '\n') i++
                }
                val slice = run.text.substring(start, i)
                val w = measurer.measureTextWidth(slice, run)
                tokens.add(
                    Token(
                        text = slice,
                        run = run,
                        startChar = globalOffset + start,
                        endChar = globalOffset + i,
                        widthPt = w,
                        isSpace = isSpace
                    )
                )
            }
            globalOffset += run.text.length
        }

        val lines = mutableListOf<PageElementLayout.LineLayout>()
        var lineTokens = mutableListOf<Token>()
        var curW = 0f
        var isFirstLine = true

        fun flushLine(isLast: Boolean) {
            val lineIndent = if (isFirstLine) block.firstLineIndentPt else 0f
            val effectiveWidth = (availWidth - lineIndent).coerceAtLeast(24f)
            while (lineTokens.isNotEmpty() && lineTokens.last().isSpace) {
                lineTokens.removeAt(lineTokens.lastIndex)
            }
            val totalTokensW = lineTokens.sumOf { it.widthPt.toDouble() }.toFloat()
            val maxLineH = (lineTokens.maxOfOrNull { measurer.lineHeightPt(it.run) } ?: measurer.lineHeightPt(runs.first())) * block.lineSpacingMultiplier
            val maxAsc = lineTokens.maxOfOrNull { measurer.ascentPt(it.run) } ?: measurer.ascentPt(runs.first())

            val startX = when (block.alignment) {
                TextAlignMode.LEFT, TextAlignMode.JUSTIFY -> leftMargin + lineIndent
                TextAlignMode.CENTER -> leftMargin + lineIndent + (effectiveWidth - totalTokensW).coerceAtLeast(0f) / 2f
                TextAlignMode.RIGHT -> leftMargin + lineIndent + (effectiveWidth - totalTokensW).coerceAtLeast(0f)
            }

            val firstNonSpaceIdx = lineTokens.indexOfFirst { !it.isSpace }.let { if (it < 0) 0 else it }
            val spaceCount = lineTokens.withIndex().count { (idx, t) -> t.isSpace && idx > firstNonSpaceIdx }
            val extraPerSpace = if (block.alignment == TextAlignMode.JUSTIFY && !isLast && spaceCount > 0) {
                ((effectiveWidth - totalTokensW).coerceAtLeast(0f)) / spaceCount
            } else 0f

            val segments = mutableListOf<PositionedRunSegment>()
            var x = startX
            for ((idx, tok) in lineTokens.withIndex()) {
                val segW = tok.widthPt + if (tok.isSpace && idx > firstNonSpaceIdx) extraPerSpace else 0f
                segments.add(
                    PositionedRunSegment(
                        run = tok.run.copy(text = tok.text),
                        xPt = x,
                        widthPt = segW,
                        startCharOffset = tok.startChar,
                        endCharOffset = tok.endChar
                    )
                )
                x += segW
            }

            val lineStartChar = lineTokens.firstOrNull()?.startChar ?: 0
            val lineEndChar = lineTokens.lastOrNull()?.endChar ?: lineStartChar

            lines.add(
                PageElementLayout.LineLayout(
                    blockIndex = blockIndex,
                    yPt = 0f,
                    heightPt = maxLineH,
                    baselineOffsetPt = maxAsc,
                    xStartPt = leftMargin + lineIndent,
                    contentWidthPt = effectiveWidth,
                    alignment = block.alignment,
                    isLastLineOfParagraph = isLast,
                    listMarker = if (isFirstLine) marker else null,
                    segments = segments,
                    startCharOffset = lineStartChar,
                    endCharOffset = lineEndChar
                )
            )
            lineTokens = mutableListOf()
            curW = 0f
            isFirstLine = false
        }

        for (tok in tokens) {
            if (tok.isNewline) {
                flushLine(isLast = true)
                continue
            }
            val lineMaxW = (availWidth - (if (isFirstLine) block.firstLineIndentPt else 0f)).coerceAtLeast(16f)
            if (lineTokens.isNotEmpty() && curW + tok.widthPt > lineMaxW && !tok.isSpace) {
                flushLine(isLast = false)
            }
            val curLineMaxW = (availWidth - (if (isFirstLine) block.firstLineIndentPt else 0f)).coerceAtLeast(16f)
            if (!tok.isSpace && tok.widthPt > curLineMaxW && tok.text.length > 1) {
                var offset = 0
                while (offset < tok.text.length) {
                    var end = offset + 1
                    while (end <= tok.text.length &&
                        measurer.measureTextWidth(tok.text.substring(offset, end), tok.run) <= curLineMaxW
                    ) {
                        end++
                    }
                    val fitEnd = (end - 1).coerceAtLeast(offset + 1)
                    val part = tok.text.substring(offset, fitEnd)
                    val partW = measurer.measureTextWidth(part, tok.run)
                    if (lineTokens.isNotEmpty() && curW + partW > curLineMaxW) {
                        flushLine(isLast = false)
                    }
                    lineTokens.add(
                        Token(
                            text = part,
                            run = tok.run,
                            startChar = tok.startChar + offset,
                            endChar = tok.startChar + fitEnd,
                            widthPt = partW,
                            isSpace = false
                        )
                    )
                    curW += partW
                    offset = fitEnd
                }
            } else {
                if (lineTokens.isEmpty() && tok.isSpace && block.alignment != TextAlignMode.LEFT) {
                    // Do not let wrapped trailing spaces shift centered/right/justified lines
                    continue
                }
                lineTokens.add(tok)
                curW += tok.widthPt
            }
        }
        flushLine(isLast = true)
        return lines
    }

    private fun toRoman(num: Int): String {
        val vals = intArrayOf(100, 90, 50, 40, 10, 9, 5, 4, 1)
        val syms = arrayOf("c", "xc", "l", "xl", "x", "ix", "v", "iv", "i")
        var n = num
        val sb = StringBuilder()
        for (i in vals.indices) {
            while (n >= vals[i]) {
                n -= vals[i]
                sb.append(syms[i])
            }
        }
        return sb.toString()
    }

    fun extractOutline(
        doc: WordDocumentModel,
        pages: List<PaginatedPage>
    ): List<DocumentOutlineItem> {
        val blockToPage = HashMap<Int, Int>(doc.blocks.size)
        for (page in pages) {
            for (el in page.elements) {
                blockToPage.putIfAbsent(el.blockIndex, page.pageIndex)
            }
        }
        val items = mutableListOf<DocumentOutlineItem>()
        for ((idx, block) in doc.blocks.withIndex()) {
            if (block !is BlockElement.ParagraphBlock) continue
            val level = when (block.styleId) {
                ParagraphStyleId.TITLE -> 0
                ParagraphStyleId.HEADING_1 -> 1
                ParagraphStyleId.HEADING_2, ParagraphStyleId.SUBTITLE -> 2
                ParagraphStyleId.HEADING_3 -> 3
                else -> continue
            }
            val title = block.fullText().trim()
            if (title.isEmpty()) continue
            items.add(
                DocumentOutlineItem(
                    blockIndex = idx,
                    pageIndex = blockToPage[idx] ?: 0,
                    title = title,
                    level = level,
                    styleLabel = block.styleId.label
                )
            )
        }
        return items
    }
}
