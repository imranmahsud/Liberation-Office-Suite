package com.liberation.office.tabulator

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.liberation.office.core.PageSetupSpec
import kotlin.math.min

object SheetPdfRenderer {
    private val tfNormal = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    private val tfBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val tfItalic = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
    private val tfBoldItalic = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)

    fun drawSheetPage(
        canvas: Canvas,
        sheet: SheetModel,
        slice: SheetPageSlice
    ) {
        val ps = sheet.printSetup.pageSetup
        val margins = ps.margins

        val bgPaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
        canvas.drawRect(0f, 0f, ps.widthPt.toFloat(), ps.heightPt.toFloat(), bgPaint)

        drawSliceContent(
            canvas = canvas,
            sheet = sheet,
            slice = slice,
            originXPt = margins.left.toFloat(),
            originYPt = margins.top.toFloat(),
            drawHeadersAndFooters = true
        )
    }

    fun drawSliceContent(
        canvas: Canvas,
        sheet: SheetModel,
        slice: SheetPageSlice,
        originXPt: Float,
        originYPt: Float,
        drawHeadersAndFooters: Boolean,
        visibleRectPt: RectF? = null,
        pxPerPtHint: Float = 1f
    ) {
        val ps = sheet.printSetup.pageSetup
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val gridPaint = Paint().apply {
            color = Color.argb(255, 226, 232, 240)
            strokeWidth = 0.5f
            style = Paint.Style.STROKE
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        val totalSliceW = (slice.colStart..slice.colEnd)
            .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
        val fitScale = if (sheet.printSetup.fitToOnePageWide && totalSliceW > ps.contentWidthPt.toFloat()) {
            (ps.contentWidthPt.toFloat() / totalSliceW).coerceIn(0.25f, 1.0f)
        } else 1.0f

        canvas.save()
        if (fitScale < 1.0f) {
            canvas.translate(originXPt, originYPt)
            canvas.scale(fitScale, fitScale)
            canvas.translate(-originXPt, -originYPt)
        }

        val colOffsets = mutableMapOf<Int, Float>()
        var curX = originXPt
        for (c in slice.colStart..slice.colEnd) {
            colOffsets[c] = curX
            curX += if (c in sheet.hiddenCols) 0f else sheet.colWidthPt(c).toFloat()
        }

        val rowOffsets = mutableMapOf<Int, Float>()
        var curY = originYPt
        for (r in slice.rowStart..slice.rowEnd) {
            rowOffsets[r] = curY
            curY += if (r in sheet.hiddenRows) 0f else sheet.rowHeightPt(r).toFloat()
        }

        val visLeft = (visibleRectPt?.left ?: Float.NEGATIVE_INFINITY) - 250f
        val visRight = (visibleRectPt?.right ?: Float.POSITIVE_INFINITY) + 250f
        val visTop = (visibleRectPt?.top ?: Float.NEGATIVE_INFINITY) - 250f
        val visBottom = (visibleRectPt?.bottom ?: Float.POSITIVE_INFINITY) + 250f

        // Draw cells
        for (r in slice.rowStart..slice.rowEnd) {
            if (r in sheet.hiddenRows) continue
            val y = rowOffsets[r] ?: continue
            val h = sheet.rowHeightPt(r).toFloat()
            if (visibleRectPt != null && (y + h < visTop || y > visBottom)) continue
            for (c in slice.colStart..slice.colEnd) {
                if (c in sheet.hiddenCols) continue
                val x = colOffsets[c] ?: continue
                val w = sheet.colWidthPt(c).toFloat()
                if (visibleRectPt != null && (x + w < visLeft || x > visRight)) continue

                val merge = sheet.mergedRanges.firstOrNull { it.contains(r, c) }
                if (merge != null && (merge.startRow != r || merge.startCol != c)) {
                    continue
                }
                val cellW = if (merge != null) {
                    (merge.startCol..min(merge.endCol, slice.colEnd))
                        .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
                } else w
                val cellH = if (merge != null) {
                    (merge.startRow..min(merge.endRow, slice.rowEnd))
                        .sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat()
                } else h
                if (cellW <= 0.1f || cellH <= 0.1f) continue

                val coord = CellCoord(r, c)
                val cell = sheet.cells[coord]
                val style = cell?.style ?: CellStyleSpec()
                val effectiveBorders = if (merge != null) {
                    val rightB = if (style.borders.right == BorderWeight.NONE) {
                        sheet.cells[CellCoord(merge.startRow, merge.endCol)]?.style?.borders?.right ?: BorderWeight.NONE
                    } else style.borders.right
                    val bottomB = if (style.borders.bottom == BorderWeight.NONE) {
                        sheet.cells[CellCoord(merge.endRow, merge.startCol)]?.style?.borders?.bottom ?: BorderWeight.NONE
                    } else style.borders.bottom
                    style.borders.copy(right = rightB, bottom = bottomB)
                } else style.borders

                // Conditional formatting override
                var fillArgb = style.fillColorArgb
                var textArgb = style.textColorArgb
                if (cell != null) {
                    for (rule in sheet.conditionalRules) {
                        if (rule.range.contains(r, c) && matchesCondRule(cell, rule)) {
                            fillArgb = rule.fillColorArgb
                            textArgb = rule.textColorArgb
                        }
                    }
                }

                if (fillArgb != null) {
                    fillPaint.color = fillArgb
                    canvas.drawRect(x, y, x + cellW, y + cellH, fillPaint)
                }
                if (sheet.printSetup.printGridlines) {
                    canvas.drawRect(x, y, x + cellW, y + cellH, gridPaint)
                }

                // Borders
                drawCellBorders(canvas, x, y, cellW, cellH, effectiveBorders, borderPaint)

                // Text
                if (cell != null && style.fontSizePt * pxPerPtHint >= 2.0f) {
                    val display = NumberFormatEngine.formatValue(cell.evaluated, style.numberFormat)
                    if (display.isNotEmpty()) {
                        textPaint.color = textArgb
                        textPaint.textSize = style.fontSizePt
                        textPaint.typeface = when {
                            style.bold && style.italic -> tfBoldItalic
                            style.bold -> tfBold
                            style.italic -> tfItalic
                            else -> tfNormal
                        }
                        textPaint.isUnderlineText = style.underline
                        textPaint.isStrikeThruText = style.strikethrough

                        val align = if (style.hAlign == CellHAlign.GENERAL) {
                            if (cell.evaluated is CellValue.NumberVal) CellHAlign.RIGHT else CellHAlign.LEFT
                        } else style.hAlign

                        val pad = 3f
                        val tx = when (align) {
                            CellHAlign.LEFT, CellHAlign.GENERAL -> {
                                textPaint.textAlign = Paint.Align.LEFT
                                x + pad
                            }
                            CellHAlign.CENTER -> {
                                textPaint.textAlign = Paint.Align.CENTER
                                x + cellW / 2f
                            }
                            CellHAlign.RIGHT -> {
                                textPaint.textAlign = Paint.Align.RIGHT
                                x + cellW - pad
                            }
                        }
                        val fm = textPaint.fontMetrics
                        val ty = when (style.vAlign) {
                            CellVAlign.TOP -> y + pad - fm.ascent
                            CellVAlign.MIDDLE -> y + (cellH - (fm.descent - fm.ascent)) / 2f - fm.ascent
                            CellVAlign.BOTTOM -> y + cellH - pad - fm.descent
                        }

                        canvas.save()
                        // Allow non-wrapped unmerged single-line text to spill into consecutive empty adjacent cells (Excel behavior)
                        var clipLeft = x + 1f
                        var clipRight = x + cellW - 1f
                        if (!style.wrapText && !display.contains('\n') && merge == null) {
                            val textW = textPaint.measureText(display)
                            if (textW > cellW - pad * 2f) {
                                if (align == CellHAlign.LEFT || align == CellHAlign.GENERAL) {
                                    var nextC = c + 1
                                    var extraW = 0f
                                    while (nextC <= slice.colEnd && cellW + extraW < textW + pad * 2f) {
                                        if (nextC in sheet.hiddenCols) {
                                            nextC++; continue
                                        }
                                        val neighbor = sheet.cells[CellCoord(r, nextC)]
                                        val neighborMerged = sheet.mergedRanges.any { it.contains(r, nextC) }
                                        if ((neighbor == null || neighbor.evaluated == CellValue.Empty) && !neighborMerged) {
                                            extraW += sheet.colWidthPt(nextC).toFloat()
                                            nextC++
                                        } else break
                                    }
                                    clipRight += extraW
                                } else if (align == CellHAlign.RIGHT) {
                                    var prevC = c - 1
                                    var extraW = 0f
                                    while (prevC >= slice.colStart && cellW + extraW < textW + pad * 2f) {
                                        if (prevC in sheet.hiddenCols) {
                                            prevC--; continue
                                        }
                                        val neighbor = sheet.cells[CellCoord(r, prevC)]
                                        val neighborMerged = sheet.mergedRanges.any { it.contains(r, prevC) }
                                        if ((neighbor == null || neighbor.evaluated == CellValue.Empty) && !neighborMerged) {
                                            extraW += sheet.colWidthPt(prevC).toFloat()
                                            prevC--
                                        } else break
                                    }
                                    clipLeft -= extraW
                                }
                            }
                        }
                        canvas.clipRect(clipLeft, y + 1f, clipRight, y + cellH - 1f)
                        if (style.wrapText || display.contains('\n')) {
                            val maxLineW = (cellW - pad * 2f).coerceAtLeast(10f)
                            val wrapped = mutableListOf<String>()
                            for (rawLine in display.split('\n')) {
                                val words = rawLine.split(' ')
                                val sb = StringBuilder()
                                for (wWord in words) {
                                    val cand = if (sb.isEmpty()) wWord else "$sb $wWord"
                                    if (sb.isNotEmpty() && textPaint.measureText(cand) > maxLineW) {
                                        wrapped.add(sb.toString())
                                        sb.setLength(0); sb.append(wWord)
                                    } else {
                                        if (sb.isNotEmpty()) sb.append(' ')
                                        sb.append(wWord)
                                    }
                                }
                                wrapped.add(sb.toString())
                            }
                            val lineH = (fm.descent - fm.ascent + fm.leading).coerceAtLeast(style.fontSizePt * 1.15f)
                            var lineY = y + pad - fm.ascent
                            for (wl in wrapped) {
                                if (lineY > y + cellH) break
                                canvas.drawText(wl, tx, lineY, textPaint)
                                lineY += lineH
                            }
                        } else {
                            canvas.drawText(display, tx, ty, textPaint)
                        }
                        canvas.restore()
                    }
                }
            }
        }

        // Embedded charts anchored inside this slice
        for (chart in sheet.charts) {
            if (chart.anchorRow in slice.rowStart..slice.rowEnd &&
                chart.anchorCol in slice.colStart..slice.colEnd
            ) {
                val cx = colOffsets[chart.anchorCol] ?: continue
                val cy = rowOffsets[chart.anchorRow] ?: continue
                drawSheetChart(canvas, sheet, chart, cx, cy)
            }
        }

        if (drawHeadersAndFooters) {
            val hfPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(255, 100, 116, 139)
                textSize = 8f
                textAlign = Paint.Align.CENTER
            }
            if (sheet.printSetup.headerText.isNotBlank()) {
                canvas.drawText(
                    sheet.printSetup.headerText,
                    (ps.widthPt / 2.0).toFloat(),
                    (ps.margins.header + 10.0).toFloat(),
                    hfPaint
                )
            }
            val footer = sheet.printSetup.footerText
                .replace("&P", (slice.pageIndex + 1).toString())
                .replace("&N", SheetPaginator.paginateSheet(sheet).size.toString())
            if (footer.isNotBlank()) {
                canvas.drawText(
                    footer,
                    (ps.widthPt / 2.0).toFloat(),
                    (ps.heightPt - ps.margins.footer).toFloat(),
                    hfPaint
                )
            }
        }
        canvas.restore()
    }

    private fun drawCellBorders(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        borders: CellBordersSpec,
        paint: Paint
    ) {
        paint.color = borders.colorArgb
        fun weightWidth(bw: BorderWeight): Float = when (bw) {
            BorderWeight.NONE -> 0f
            BorderWeight.THIN -> 0.75f
            BorderWeight.MEDIUM -> 1.5f
            BorderWeight.THICK -> 2.5f
            BorderWeight.DOUBLE -> 2.0f
        }
        if (borders.top != BorderWeight.NONE) {
            paint.strokeWidth = weightWidth(borders.top)
            canvas.drawLine(x, y, x + w, y, paint)
        }
        if (borders.right != BorderWeight.NONE) {
            paint.strokeWidth = weightWidth(borders.right)
            canvas.drawLine(x + w, y, x + w, y + h, paint)
        }
        if (borders.bottom != BorderWeight.NONE) {
            paint.strokeWidth = weightWidth(borders.bottom)
            canvas.drawLine(x, y + h, x + w, y + h, paint)
        }
        if (borders.left != BorderWeight.NONE) {
            paint.strokeWidth = weightWidth(borders.left)
            canvas.drawLine(x, y, x, y + h, paint)
        }
    }

    private fun drawSheetChart(
        canvas: Canvas,
        sheet: SheetModel,
        chart: SheetChart,
        x: Float,
        y: Float
    ) {
        val w = chart.widthPt.toFloat()
        val h = chart.heightPt.toFloat()
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        canvas.drawRect(x, y, x + w, y + h, cardPaint)
        canvas.drawRect(x, y, x + w, y + h, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 15, 23, 42)
            textSize = 11f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(chart.title, x + w / 2f, y + 18f, titlePaint)

        val values = mutableListOf<Double>()
        val labels = mutableListOf<String>()
        for (r in chart.valueRange.startRow..chart.valueRange.endRow) {
            val vCell = sheet.cells[CellCoord(r, chart.valueRange.startCol)]?.evaluated
            val num = (vCell as? CellValue.NumberVal)?.value ?: 0.0
            values.add(num)
            val lCell = sheet.cells[CellCoord(r, chart.labelRange.startCol)]?.evaluated?.asDisplayString() ?: "${r + 1}"
            labels.add(lCell)
        }
        if (values.isEmpty()) return

        val maxVal = (values.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val plotX = x + 28f
        val plotY = y + 30f
        val plotW = w - 44f
        val plotH = h - 56f
        val palette = intArrayOf(
            Color.rgb(37, 99, 235),
            Color.rgb(22, 163, 74),
            Color.rgb(234, 88, 12),
            Color.rgb(147, 51, 234),
            Color.rgb(13, 148, 136)
        )
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 71, 85, 105)
            textSize = 8f
            textAlign = Paint.Align.CENTER
        }

        if (chart.kind == ChartKind.PIE) {
            val total = values.sum().coerceAtLeast(1.0)
            val r = minOf(plotW, plotH) / 2.2f
            val rect = RectF(x + w / 2f - r, plotY + plotH / 2f - r, x + w / 2f + r, plotY + plotH / 2f + r)
            var startAngle = -90f
            for (i in values.indices) {
                val sweep = ((values[i] / total) * 360.0).toFloat()
                barPaint.color = palette[i % palette.size]
                canvas.drawArc(rect, startAngle, sweep, true, barPaint)
                startAngle += sweep
            }
        } else {
            val slotW = plotW / values.size.coerceAtLeast(1)
            val barW = slotW * 0.62f
            for (i in values.indices) {
                val bh = ((values[i] / maxVal) * plotH).toFloat().coerceAtLeast(2f)
                val bx = plotX + i * slotW + (slotW - barW) / 2f
                val by = plotY + plotH - bh
                barPaint.color = palette[i % palette.size]
                canvas.drawRect(bx, by, bx + barW, plotY + plotH, barPaint)
                canvas.drawText(labels[i].take(8), bx + barW / 2f, plotY + plotH + 11f, lblPaint)
            }
        }
    }

    private fun matchesCondRule(cell: CellData, rule: ConditionalFormatRule): Boolean {
        val v = cell.evaluated
        val t1 = rule.threshold1.toDoubleOrNull()
        val num = (v as? CellValue.NumberVal)?.value
        return when (rule.operator) {
            CondRuleOperator.GREATER_THAN -> num != null && t1 != null && num > t1
            CondRuleOperator.LESS_THAN -> num != null && t1 != null && num < t1
            CondRuleOperator.EQUAL -> v.asDisplayString().equals(rule.threshold1, ignoreCase = true)
            CondRuleOperator.BETWEEN -> {
                val t2 = rule.threshold2.toDoubleOrNull()
                num != null && t1 != null && t2 != null && num in minOf(t1, t2)..maxOf(t1, t2)
            }
            CondRuleOperator.CONTAINS -> v.asDisplayString().contains(rule.threshold1, ignoreCase = true)
            CondRuleOperator.DATA_BAR -> num != null && num > 0.0
        }
    }
}

@Composable
fun SheetPageCanvas(
    sheet: SheetModel,
    viewMode: TabulatorViewMode,
    currentPageIndex: Int,
    isEditMode: Boolean,
    selStart: CellCoord,
    selEnd: CellCoord,
    pxPerPt: Float,
    panOffset: Offset,
    framePageSetup: PageSetupSpec? = null,
    anchoredOrigin: Boolean = false,
    onCellTap: (CellCoord, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val pages = SheetPaginator.paginateSheet(sheet)
    val safePageIdx = currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val activeSlice = pages.getOrNull(safePageIdx)

    ComposeCanvas(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isEditMode) {
                    Modifier.pointerInput(sheet, viewMode, safePageIdx, pxPerPt, panOffset, anchoredOrigin) {
                        detectTapGestures(
                            onTap = { tap ->
                                val hit = hitTestSheet(
                                    sheet = sheet,
                                    activeSlice = activeSlice,
                                    viewMode = viewMode,
                                    tapX = tap.x,
                                    tapY = tap.y,
                                    viewportWidthPx = size.width.toFloat(),
                                    viewportHeightPx = size.height.toFloat(),
                                    pxPerPt = pxPerPt,
                                    panOffset = panOffset,
                                    framePageSetup = framePageSetup,
                                    anchoredOrigin = anchoredOrigin
                                )
                                if (hit != null) {
                                    onCellTap(hit, false)
                                }
                            },
                            onLongPress = { tap ->
                                val hit = hitTestSheet(
                                    sheet = sheet,
                                    activeSlice = activeSlice,
                                    viewMode = viewMode,
                                    tapX = tap.x,
                                    tapY = tap.y,
                                    viewportWidthPx = size.width.toFloat(),
                                    viewportHeightPx = size.height.toFloat(),
                                    pxPerPt = pxPerPt,
                                    panOffset = panOffset,
                                    framePageSetup = framePageSetup,
                                    anchoredOrigin = anchoredOrigin
                                )
                                if (hit != null) {
                                    onCellTap(hit, true)
                                }
                            }
                        )
                    }
                } else Modifier
            )
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        val ps = sheet.printSetup.pageSetup
        val framePs = framePageSetup ?: ps
        val pageW = framePs.widthPt.toFloat()
        val pageH = framePs.heightPt.toFloat()
        val leftOffsetPx = if (anchoredOrigin) panOffset.x else (size.width - pageW * pxPerPt) / 2f + panOffset.x
        val topOffsetPx = if (anchoredOrigin) panOffset.y else (size.height - pageH * pxPerPt) / 2f + panOffset.y

        canvas.save()
        canvas.translate(leftOffsetPx, topOffsetPx)
        canvas.scale(pxPerPt, pxPerPt)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val paperPaint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val marginGuidePaint = Paint().apply {
            color = Color.argb(90, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
            pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f)
        }
        val selBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 197, 94)
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
        }
        val selFillPaint = Paint().apply {
            color = Color.argb(38, 34, 197, 94)
            style = Paint.Style.FILL
        }
        val colHeaderPaint = Paint().apply {
            color = Color.argb(255, 241, 245, 249)
            style = Paint.Style.FILL
        }
        val colHeaderText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 71, 85, 105)
            textSize = 8f
            textAlign = Paint.Align.CENTER
        }

        if (viewMode == TabulatorViewMode.A4_PAGE_LAYOUT && activeSlice != null) {
            val slice = activeSlice
            val py = 0f
            canvas.drawRect(4f, py + 4f, pageW + 4f, py + pageH + 4f, shadowPaint)
            canvas.drawRect(0f, py, pageW, py + pageH, paperPaint)

            val m = ps.margins
            canvas.drawRect(
                m.left.toFloat(),
                py + m.top.toFloat(),
                pageW - m.right.toFloat(),
                py + pageH - m.bottom.toFloat(),
                marginGuidePaint
            )

            val totalSliceW = (slice.colStart..slice.colEnd)
                .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
            val fitScale = if (sheet.printSetup.fitToOnePageWide && totalSliceW > ps.contentWidthPt.toFloat()) {
                (ps.contentWidthPt.toFloat() / totalSliceW).coerceIn(0.25f, 1.0f)
            } else 1.0f

            // Column letter strip above content
            var hx = m.left.toFloat()
            for (c in slice.colStart..slice.colEnd) {
                if (c in sheet.hiddenCols) continue
                val cw = sheet.colWidthPt(c).toFloat() * fitScale
                canvas.drawRect(hx, py + m.top.toFloat() - 13f, hx + cw, py + m.top.toFloat(), colHeaderPaint)
                canvas.drawText(
                    CellCoord.colIndexToLetters(c),
                    hx + cw / 2f,
                    py + m.top.toFloat() - 3.5f,
                    colHeaderText
                )
                hx += cw
            }

            SheetPdfRenderer.drawSliceContent(
                canvas = canvas,
                sheet = sheet,
                slice = slice,
                originXPt = m.left.toFloat(),
                originYPt = py + m.top.toFloat(),
                drawHeadersAndFooters = true
            )
            drawFreezePaneGuides(
                canvas = canvas,
                sheet = sheet,
                slice = slice,
                originXPt = m.left.toFloat(),
                originYPt = py + m.top.toFloat(),
                fitScale = fitScale
            )

            if (isEditMode) {
                drawSelectionOverlay(
                    canvas = canvas,
                    sheet = sheet,
                    slice = slice,
                    originXPt = m.left.toFloat(),
                    originYPt = py + m.top.toFloat(),
                    selStart = selStart,
                    selEnd = selEnd,
                    selFillPaint = selFillPaint,
                    selBorderPaint = selBorderPaint
                )
            }
        } else {
            val fullSlice = SheetPageSlice(0, 0, sheet.maxUsedRow(), 0, sheet.maxUsedCol())
            val totalW = (0..fullSlice.colEnd).sumOf {
                if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it)
            }.toFloat()
            val totalH = (0..fullSlice.rowEnd).sumOf {
                if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it)
            }.toFloat()
            canvas.drawRect(0f, 0f, totalW, totalH, paperPaint)
            val visiblePt = RectF(
                -leftOffsetPx / pxPerPt,
                -topOffsetPx / pxPerPt,
                (size.width - leftOffsetPx) / pxPerPt,
                (size.height - topOffsetPx) / pxPerPt
            )
            SheetPdfRenderer.drawSliceContent(
                canvas = canvas,
                sheet = sheet,
                slice = fullSlice,
                originXPt = 0f,
                originYPt = 0f,
                drawHeadersAndFooters = false,
                visibleRectPt = visiblePt,
                pxPerPtHint = pxPerPt
            )
            drawFreezePaneGuides(
                canvas = canvas,
                sheet = sheet,
                slice = fullSlice,
                originXPt = 0f,
                originYPt = 0f,
                fitScale = 1.0f
            )
            // Dashed blue A4 page-break guides
            val breakPaint = Paint().apply {
                color = Color.argb(180, 56, 189, 248)
                style = Paint.Style.STROKE
                strokeWidth = 1.2f
                pathEffect = DashPathEffect(floatArrayOf(5f, 4f), 0f)
            }
            var accW = 0f
            val contentW = ps.contentWidthPt.toFloat()
            var nextBreakX = contentW
            for (c in 0..fullSlice.colEnd) {
                if (c in sheet.hiddenCols) continue
                accW += sheet.colWidthPt(c).toFloat()
                if (accW >= nextBreakX) {
                    canvas.drawLine(accW, 0f, accW, totalH, breakPaint)
                    nextBreakX = accW + contentW
                }
            }
            var accH = 0f
            val contentH = ps.contentHeightPt.toFloat()
            var nextBreakY = contentH
            for (r in 0..fullSlice.rowEnd) {
                if (r in sheet.hiddenRows) continue
                accH += sheet.rowHeightPt(r).toFloat()
                if (accH >= nextBreakY) {
                    canvas.drawLine(0f, accH, totalW, accH, breakPaint)
                    nextBreakY = accH + contentH
                }
            }
            drawSelectionOverlay(
                canvas = canvas,
                sheet = sheet,
                slice = fullSlice,
                originXPt = 0f,
                originYPt = 0f,
                selStart = selStart,
                selEnd = selEnd,
                selFillPaint = selFillPaint,
                selBorderPaint = selBorderPaint
            )
        }

        canvas.restore()
    }
}

private fun drawSelectionOverlay(
    canvas: Canvas,
    sheet: SheetModel,
    slice: SheetPageSlice,
    originXPt: Float,
    originYPt: Float,
    selStart: CellCoord,
    selEnd: CellCoord,
    selFillPaint: Paint,
    selBorderPaint: Paint
) {
    val r1 = minOf(selStart.row, selEnd.row).coerceAtLeast(slice.rowStart)
    val r2 = maxOf(selStart.row, selEnd.row).coerceAtMost(slice.rowEnd)
    val c1 = minOf(selStart.col, selEnd.col).coerceAtLeast(slice.colStart)
    val c2 = maxOf(selStart.col, selEnd.col).coerceAtMost(slice.colEnd)
    if (r1 > r2 || c1 > c2) return

    val totalSliceW = (slice.colStart..slice.colEnd)
        .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
    val fitScale = if (sheet.printSetup.fitToOnePageWide && totalSliceW > sheet.printSetup.pageSetup.contentWidthPt.toFloat()) {
        (sheet.printSetup.pageSetup.contentWidthPt.toFloat() / totalSliceW).coerceIn(0.25f, 1.0f)
    } else 1.0f

    val x1 = originXPt + (slice.colStart until c1).sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat() * fitScale
    val y1 = originYPt + (slice.rowStart until r1).sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat() * fitScale
    val w = (c1..c2).sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat() * fitScale
    val h = (r1..r2).sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat() * fitScale

    canvas.drawRect(x1, y1, x1 + w, y1 + h, selFillPaint)
    canvas.drawRect(x1, y1, x1 + w, y1 + h, selBorderPaint)
}

private fun drawFreezePaneGuides(
    canvas: Canvas,
    sheet: SheetModel,
    slice: SheetPageSlice,
    originXPt: Float,
    originYPt: Float,
    fitScale: Float
) {
    if (sheet.frozenRows <= 0 && sheet.frozenCols <= 0) return
    val freezePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 14, 165, 233)
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }
    val totalW = (slice.colStart..slice.colEnd)
        .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat() * fitScale
    val totalH = (slice.rowStart..slice.rowEnd)
        .sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat() * fitScale

    if (sheet.frozenRows > 0 && (sheet.frozenRows - 1) in slice.rowStart..slice.rowEnd) {
        val fy = originYPt + (slice.rowStart until sheet.frozenRows)
            .sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat() * fitScale
        canvas.drawLine(originXPt, fy, originXPt + totalW, fy, freezePaint)
    }
    if (sheet.frozenCols > 0 && (sheet.frozenCols - 1) in slice.colStart..slice.colEnd) {
        val fx = originXPt + (slice.colStart until sheet.frozenCols)
            .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat() * fitScale
        canvas.drawLine(fx, originYPt, fx, originYPt + totalH, freezePaint)
    }
}

private fun hitTestSheet(
    sheet: SheetModel,
    activeSlice: SheetPageSlice?,
    viewMode: TabulatorViewMode,
    tapX: Float,
    tapY: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    pxPerPt: Float,
    panOffset: Offset,
    framePageSetup: PageSetupSpec? = null,
    anchoredOrigin: Boolean = false
): CellCoord? {
    val ps = sheet.printSetup.pageSetup
    val framePs = framePageSetup ?: ps
    val pageW = framePs.widthPt.toFloat()
    val pageH = framePs.heightPt.toFloat()
    val leftOffsetPx = if (anchoredOrigin) panOffset.x else (viewportWidthPx - pageW * pxPerPt) / 2f + panOffset.x
    val topOffsetPx = if (anchoredOrigin) panOffset.y else (viewportHeightPx - pageH * pxPerPt) / 2f + panOffset.y

    val ptX = (tapX - leftOffsetPx) / pxPerPt
    val ptY = (tapY - topOffsetPx) / pxPerPt

    if (viewMode == TabulatorViewMode.A4_PAGE_LAYOUT) {
        val slice = activeSlice ?: return null
        val m = ps.margins
        val contentTop = m.top.toFloat()
        val contentLeft = m.left.toFloat()
        if (ptY >= contentTop && ptY <= pageH - m.bottom.toFloat() &&
            ptX >= contentLeft && ptX <= pageW - m.right.toFloat()
        ) {
            val totalSliceW = (slice.colStart..slice.colEnd)
                .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
            val fitScale = if (sheet.printSetup.fitToOnePageWide && totalSliceW > ps.contentWidthPt.toFloat()) {
                (ps.contentWidthPt.toFloat() / totalSliceW).coerceIn(0.25f, 1.0f)
            } else 1.0f
            var accX = contentLeft
            var hitCol = slice.colStart
            for (c in slice.colStart..slice.colEnd) {
                if (c in sheet.hiddenCols) continue
                val cw = sheet.colWidthPt(c).toFloat() * fitScale
                if (ptX <= accX + cw) {
                    hitCol = c; break
                }
                accX += cw
            }
            var accY = contentTop
            var hitRow = slice.rowStart
            for (r in slice.rowStart..slice.rowEnd) {
                if (r in sheet.hiddenRows) continue
                val rh = sheet.rowHeightPt(r).toFloat() * fitScale
                if (ptY <= accY + rh) {
                    hitRow = r; break
                }
                accY += rh
            }
            return CellCoord(hitRow, hitCol)
        }
        return null
    } else {
        if (ptX < 0f || ptY < 0f) return null
        var accX = 0f
        var hitCol = 0
        for (c in 0..sheet.maxUsedCol()) {
            if (c in sheet.hiddenCols) continue
            val cw = sheet.colWidthPt(c).toFloat()
            if (ptX <= accX + cw) { hitCol = c; break }
            accX += cw
        }
        var accY = 0f
        var hitRow = 0
        for (r in 0..sheet.maxUsedRow()) {
            if (r in sheet.hiddenRows) continue
            val rh = sheet.rowHeightPt(r).toFloat()
            if (ptY <= accY + rh) { hitRow = r; break }
            accY += rh
        }
        return CellCoord(hitRow, hitCol)
    }
}
