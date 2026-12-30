package com.liberation.office.tabulator

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.TextSelectionPainter
import com.liberation.office.core.detectLongPressOnly
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object SheetPdfRenderer {
    private val typefaceSlots = arrayOfNulls<Typeface>(12)
    private val typefaceSlotResolved = BooleanArray(12)
    private val fakeBoldSlots = BooleanArray(3)
    private val fakeBoldResolved = BooleanArray(3)

    private fun familyBucket(fontFamily: String): Int = when {
        fontFamily.contains("Times", true) || fontFamily.contains("Georgia", true) || fontFamily.contains("Cambria", true) -> 1
        fontFamily.contains("Courier", true) || fontFamily.contains("Consolas", true) || fontFamily.contains("Mono", true) -> 2
        else -> 0
    }

    private fun baseTypeface(bucket: Int): Typeface? = when (bucket) {
        1 -> Typeface.SERIF
        2 -> Typeface.MONOSPACE
        else -> Typeface.SANS_SERIF
    }

    private fun resolveTypeface(bucket: Int, bold: Boolean, italic: Boolean): Typeface? {
        val styleIdx = (if (bold) 1 else 0) or (if (italic) 2 else 0)
        val slot = bucket * 4 + styleIdx
        if (!typefaceSlotResolved[slot]) {
            val base = baseTypeface(bucket)
            typefaceSlots[slot] = try {
                if (Build.VERSION.SDK_INT >= 28) {
                    Typeface.create(base, if (bold) 700 else 400, italic)
                } else {
                    val style = when {
                        bold && italic -> Typeface.BOLD_ITALIC
                        bold -> Typeface.BOLD
                        italic -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                    Typeface.create(base, style)
                }
            } catch (_: Throwable) {
                base
            }
            typefaceSlotResolved[slot] = true
        }
        return typefaceSlots[slot]
    }

    private fun needsFakeBold(bucket: Int): Boolean {
        if (!fakeBoldResolved[bucket]) {
            fakeBoldSlots[bucket] = try {
                val normalTf = resolveTypeface(bucket, bold = false, italic = false)
                val boldTf = resolveTypeface(bucket, bold = true, italic = false)
                if (normalTf != null && normalTf === boldTf) {
                    true
                } else {
                    val pNorm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 20f
                        typeface = normalTf
                        isFakeBoldText = false
                    }
                    val pBold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 20f
                        typeface = boldTf
                        isFakeBoldText = false
                    }
                    val sample = "ABCDEFGHMMMM1234"
                    val wNorm = pNorm.measureText(sample)
                    val wBold = pBold.measureText(sample)
                    wNorm > 1f && abs(wBold - wNorm) < 0.05f
                }
            } catch (_: Throwable) {
                false
            }
            fakeBoldResolved[bucket] = true
        }
        return fakeBoldSlots[bucket]
    }

    private fun configureTextPaint(paint: Paint, style: CellStyleSpec, textArgb: Int) {
        val bucket = familyBucket(style.fontFamily)
        paint.color = textArgb
        paint.textSize = style.fontSizePt
        paint.typeface = resolveTypeface(bucket, style.bold, style.italic)
        paint.isFakeBoldText = style.bold && needsFakeBold(bucket)
        paint.isUnderlineText = style.underline
        paint.isStrikeThruText = style.strikethrough
    }

    private class ActiveMerge(
        val merge: MergedRange,
        val mrStart: Int,
        val mrEnd: Int,
        val mcStart: Int,
        val mcEnd: Int,
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float
    )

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
            drawHeadersAndFooters = true,
            applyPrintFitScale = true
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
        pxPerPtHint: Float = 1f,
        applyPrintFitScale: Boolean = true
    ) {
        val rowCount = slice.rowEnd - slice.rowStart + 1
        val colCount = slice.colEnd - slice.colStart + 1
        if (rowCount <= 0 || colCount <= 0) return

        val ps = sheet.printSetup.pageSetup
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val gridPaint = Paint().apply {
            color = Color.argb(255, 226, 232, 240)
            strokeWidth = 0.5f
            style = Paint.Style.STROKE
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        val colOffsets = FloatArray(colCount)
        val colWidths = FloatArray(colCount)
        var curX = originXPt
        for (i in 0 until colCount) {
            val c = slice.colStart + i
            colOffsets[i] = curX
            val w = if (c in sheet.hiddenCols) 0f else sheet.colWidthPt(c).toFloat()
            colWidths[i] = w
            curX += w
        }
        val totalSliceW = curX - originXPt

        val rowOffsets = FloatArray(rowCount)
        val rowHeights = FloatArray(rowCount)
        var curY = originYPt
        for (i in 0 until rowCount) {
            val r = slice.rowStart + i
            rowOffsets[i] = curY
            val h = if (r in sheet.hiddenRows) 0f else sheet.rowHeightPt(r).toFloat()
            rowHeights[i] = h
            curY += h
        }

        val fitScale = if (applyPrintFitScale && sheet.printSetup.fitToOnePageWide && totalSliceW > ps.contentWidthPt.toFloat()) {
            (ps.contentWidthPt.toFloat() / totalSliceW).coerceIn(0.25f, 1.0f)
        } else 1.0f

        canvas.save()
        if (fitScale < 1.0f) {
            canvas.translate(originXPt, originYPt)
            canvas.scale(fitScale, fitScale)
            canvas.translate(-originXPt, -originYPt)
        }

        // Map outer visibleRectPt into local (pre-fitScale) coordinates so culling matches rowOffsets/colOffsets
        val invFit = 1f / fitScale
        val visLeft = if (visibleRectPt != null) originXPt + (visibleRectPt.left - originXPt) * invFit - 250f else Float.NEGATIVE_INFINITY
        val visRight = if (visibleRectPt != null) originXPt + (visibleRectPt.right - originXPt) * invFit + 250f else Float.POSITIVE_INFINITY
        val visTop = if (visibleRectPt != null) originYPt + (visibleRectPt.top - originYPt) * invFit - 250f else Float.NEGATIVE_INFINITY
        val visBottom = if (visibleRectPt != null) originYPt + (visibleRectPt.bottom - originYPt) * invFit + 250f else Float.POSITIVE_INFINITY
        val effectivePxPerPt = pxPerPtHint * fitScale

        var firstVisRow = slice.rowStart
        while (firstVisRow <= slice.rowEnd) {
            val idx = firstVisRow - slice.rowStart
            if (rowOffsets[idx] + rowHeights[idx] >= visTop) break
            firstVisRow++
        }
        var lastVisRow = slice.rowEnd
        while (lastVisRow >= firstVisRow) {
            val idx = lastVisRow - slice.rowStart
            if (rowOffsets[idx] <= visBottom) break
            lastVisRow--
        }

        var firstVisCol = slice.colStart
        while (firstVisCol <= slice.colEnd) {
            val idx = firstVisCol - slice.colStart
            if (colOffsets[idx] + colWidths[idx] >= visLeft) break
            firstVisCol++
        }
        var lastVisCol = slice.colEnd
        while (lastVisCol >= firstVisCol) {
            val idx = lastVisCol - slice.colStart
            if (colOffsets[idx] <= visRight) break
            lastVisCol--
        }

        val visRowSpan = (lastVisRow - firstVisRow + 1).coerceAtLeast(0)
        val visColSpan = (lastVisCol - firstVisCol + 1).coerceAtLeast(0)
        val coveredByMerge = BooleanArray(visRowSpan * visColSpan)
        val anchorMergeAt = arrayOfNulls<ActiveMerge>(visRowSpan * visColSpan)
        val offscreenSpanningMerges = ArrayList<ActiveMerge>()
        val rowBandMerges = ArrayList<MergedRange>()

        for (merge in sheet.mergedRanges) {
            val mrStart = max(merge.startRow, slice.rowStart)
            val mrEnd = min(merge.endRow, slice.rowEnd)
            val mcStart = max(merge.startCol, slice.colStart)
            val mcEnd = min(merge.endCol, slice.colEnd)
            if (mrStart > mrEnd || mcStart > mcEnd) continue

            val cIdx0 = mcStart - slice.colStart
            val cIdx1 = mcEnd - slice.colStart
            val rIdx0 = mrStart - slice.rowStart
            val rIdx1 = mrEnd - slice.rowStart
            val mx = colOffsets[cIdx0]
            val my = rowOffsets[rIdx0]
            val mw = (colOffsets[cIdx1] + colWidths[cIdx1]) - mx
            val mh = (rowOffsets[rIdx1] + rowHeights[rIdx1]) - my

            if (my + mh >= visTop && my <= visBottom) {
                rowBandMerges.add(merge)
            }

            if (visRowSpan > 0 && visColSpan > 0) {
                val ovR0 = max(mrStart, firstVisRow)
                val ovR1 = min(mrEnd, lastVisRow)
                val ovC0 = max(mcStart, firstVisCol)
                val ovC1 = min(mcEnd, lastVisCol)
                for (rr in ovR0..ovR1) {
                    val base = (rr - firstVisRow) * visColSpan
                    for (cc in ovC0..ovC1) {
                        coveredByMerge[base + (cc - firstVisCol)] = true
                    }
                }
            }

            if (mw <= 0.1f || mh <= 0.1f) continue
            if (mx + mw < visLeft || mx > visRight || my + mh < visTop || my > visBottom) continue

            val active = ActiveMerge(merge, mrStart, mrEnd, mcStart, mcEnd, mx, my, mw, mh)
            if (visRowSpan > 0 && visColSpan > 0 &&
                mrStart in firstVisRow..lastVisRow && mcStart in firstVisCol..lastVisCol
            ) {
                anchorMergeAt[(mrStart - firstVisRow) * visColSpan + (mcStart - firstVisCol)] = active
            } else {
                offscreenSpanningMerges.add(active)
            }
        }

        fun drawCellBox(
            cellRow: Int,
            cellCol: Int,
            x: Float,
            y: Float,
            cellW: Float,
            cellH: Float,
            merge: MergedRange?
        ) {
            if (cellW <= 0.1f || cellH <= 0.1f) return
            val coord = if (merge != null) CellCoord(merge.startRow, merge.startCol) else CellCoord(cellRow, cellCol)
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

            var fillArgb = style.fillColorArgb
            var textArgb = style.textColorArgb
            if (cell != null && sheet.conditionalRules.isNotEmpty()) {
                for (rule in sheet.conditionalRules) {
                    if (rule.range.contains(coord.row, coord.col) && matchesCondRule(cell, rule)) {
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

            drawCellBorders(canvas, x, y, cellW, cellH, effectiveBorders, borderPaint)

            if (cell != null && style.fontSizePt * effectivePxPerPt >= 2.0f) {
                val display = NumberFormatEngine.formatValue(cell.evaluated, style.numberFormat)
                if (display.isNotEmpty()) {
                    configureTextPaint(textPaint, style, textArgb)

                    val align = if (style.hAlign == CellHAlign.GENERAL) {
                        if (cell.evaluated is CellValue.NumberVal) CellHAlign.RIGHT else CellHAlign.LEFT
                    } else style.hAlign

                    val pad = 2.5f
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

                    canvas.save()
                    var clipLeft = x + 0.75f
                    var clipRight = x + cellW - 0.75f
                    if (!style.wrapText && !display.contains('\n') && merge == null) {
                        val textW = textPaint.measureText(display)
                        if (textW > cellW - pad * 2f) {
                            if (align == CellHAlign.LEFT || align == CellHAlign.GENERAL) {
                                var nextC = cellCol + 1
                                var extraW = 0f
                                while (nextC <= slice.colEnd && cellW + extraW < textW + pad * 2f) {
                                    if (nextC in sheet.hiddenCols) {
                                        nextC++; continue
                                    }
                                    val neighbor = sheet.cells[CellCoord(cellRow, nextC)]
                                    val neighborMerged = rowBandMerges.any { it.contains(cellRow, nextC) }
                                    if ((neighbor == null || neighbor.evaluated == CellValue.Empty) && !neighborMerged) {
                                        extraW += colWidths[nextC - slice.colStart]
                                        nextC++
                                    } else break
                                }
                                clipRight += extraW
                            } else if (align == CellHAlign.RIGHT) {
                                var prevC = cellCol - 1
                                var extraW = 0f
                                while (prevC >= slice.colStart && cellW + extraW < textW + pad * 2f) {
                                    if (prevC in sheet.hiddenCols) {
                                        prevC--; continue
                                    }
                                    val neighbor = sheet.cells[CellCoord(cellRow, prevC)]
                                    val neighborMerged = rowBandMerges.any { it.contains(cellRow, prevC) }
                                    if ((neighbor == null || neighbor.evaluated == CellValue.Empty) && !neighborMerged) {
                                        extraW += colWidths[prevC - slice.colStart]
                                        prevC--
                                    } else break
                                }
                                clipLeft -= extraW
                            }
                        }
                    }

                    canvas.clipRect(clipLeft, y + 0.5f, clipRight, y + cellH - 0.5f)
                    if (style.wrapText || display.contains('\n')) {
                        val maxLineW = (cellW - pad * 2f).coerceAtLeast(8f)
                        fun wrapLines(): MutableList<String> {
                            val out = mutableListOf<String>()
                            for (rawLine in display.split('\n')) {
                                val words = rawLine.split(' ')
                                val sb = StringBuilder()
                                for (wWord in words) {
                                    val cand = if (sb.isEmpty()) wWord else "$sb $wWord"
                                    if (sb.isNotEmpty() && textPaint.measureText(cand) > maxLineW) {
                                        out.add(sb.toString())
                                        sb.setLength(0)
                                        sb.append(wWord)
                                    } else {
                                        if (sb.isNotEmpty()) sb.append(' ')
                                        sb.append(wWord)
                                    }
                                }
                                out.add(sb.toString())
                            }
                            return out
                        }

                        var wrapped = wrapLines()
                        var fm: Paint.FontMetrics? = textPaint.fontMetrics
                        var ascent = fm?.ascent ?: (-textPaint.textSize * 0.92f)
                        var descent = fm?.descent ?: (textPaint.textSize * 0.24f)
                        val availH = (cellH - 2f).coerceAtLeast(4f)
                        val initGlyphH = (descent - ascent).coerceAtLeast(style.fontSizePt)
                        val initBlockH = initGlyphH + (wrapped.size - 1) * (initGlyphH * 1.06f)
                        if (wrapped.size >= 2 && initBlockH > availH) {
                            val fitRatio = (availH / initBlockH).coerceIn(0.76f, 1.0f)
                            if (fitRatio < 0.99f) {
                                textPaint.textSize = style.fontSizePt * fitRatio
                                fm = textPaint.fontMetrics
                                ascent = fm?.ascent ?: (-textPaint.textSize * 0.92f)
                                descent = fm?.descent ?: (textPaint.textSize * 0.24f)
                                wrapped = wrapLines()
                            }
                        }

                        val glyphH = (descent - ascent).coerceAtLeast(textPaint.textSize)
                        val lineStep = if (wrapped.size > 1 && availH < wrapped.size * glyphH * 1.06f) {
                            (availH / wrapped.size).coerceAtLeast(glyphH * 0.92f)
                        } else {
                            glyphH * 1.08f
                        }
                        val totalBlockH = glyphH + (wrapped.size - 1) * lineStep
                        val vPad = 2f
                        val blockTop = when (style.vAlign) {
                            CellVAlign.TOP -> y + vPad
                            CellVAlign.MIDDLE -> max(y + 1f, y + (cellH - totalBlockH) / 2f)
                            CellVAlign.BOTTOM -> max(y + 1f, y + cellH - vPad - totalBlockH)
                        }
                        var lineY = blockTop - ascent
                        for (wl in wrapped) {
                            if (lineY + ascent >= y + cellH - 0.5f) break
                            canvas.drawText(wl, tx, lineY, textPaint)
                            lineY += lineStep
                        }
                    } else {
                        val fm: Paint.FontMetrics? = textPaint.fontMetrics
                        val ascent = fm?.ascent ?: (-textPaint.textSize * 0.92f)
                        val descent = fm?.descent ?: (textPaint.textSize * 0.24f)
                        val ty = when (style.vAlign) {
                            CellVAlign.TOP -> y + pad - ascent
                            CellVAlign.MIDDLE -> y + (cellH - (descent - ascent)) / 2f - ascent
                            CellVAlign.BOTTOM -> y + cellH - pad - descent
                        }
                        canvas.drawText(display, tx, ty, textPaint)
                    }
                    canvas.restore()
                }
            }
        }

        // Draw any merged cells whose anchor scrolled above/left of the visible window while their span remains visible
        if (offscreenSpanningMerges.isNotEmpty()) {
            offscreenSpanningMerges.sortWith(compareBy<ActiveMerge> { it.mrStart }.thenBy { it.mcStart })
            for (am in offscreenSpanningMerges) {
                drawCellBox(am.mrStart, am.mcStart, am.x, am.y, am.w, am.h, am.merge)
            }
        }

        // Draw visible window cells and in-window merged cells in exact row-major order
        if (visRowSpan > 0 && visColSpan > 0) {
            for (r in firstVisRow..lastVisRow) {
                if (r in sheet.hiddenRows) continue
                val rIdx = r - slice.rowStart
                val y = rowOffsets[rIdx]
                val h = rowHeights[rIdx]
                val rowBase = (r - firstVisRow) * visColSpan
                for (c in firstVisCol..lastVisCol) {
                    if (c in sheet.hiddenCols) continue
                    val slot = rowBase + (c - firstVisCol)
                    val anchorMerge = anchorMergeAt[slot]
                    if (anchorMerge != null) {
                        drawCellBox(r, c, anchorMerge.x, anchorMerge.y, anchorMerge.w, anchorMerge.h, anchorMerge.merge)
                        continue
                    }
                    if (coveredByMerge[slot]) continue
                    val cIdx = c - slice.colStart
                    drawCellBox(r, c, colOffsets[cIdx], y, colWidths[cIdx], h, null)
                }
            }
        }

        // Embedded charts anchored inside this slice
        for (chart in sheet.charts) {
            if (chart.anchorRow in slice.rowStart..slice.rowEnd &&
                chart.anchorCol in slice.colStart..slice.colEnd
            ) {
                val cx = colOffsets[chart.anchorCol - slice.colStart]
                val cy = rowOffsets[chart.anchorRow - slice.rowStart]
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
    copySelStart: CellCoord? = null,
    copySelEnd: CellCoord? = null,
    onLongPressCell: (CellCoord) -> Unit = {},
    onDragCopyHandle: (isStart: Boolean, CellCoord) -> Unit = { _, _ -> },
    onCellTap: (CellCoord, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val pages = remember(sheet, viewMode) {
        if (viewMode == TabulatorViewMode.A4_PAGE_LAYOUT) SheetPaginator.paginateSheet(sheet) else emptyList()
    }
    val safePageIdx = currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val activeSlice = pages.getOrNull(safePageIdx)

    val currentSheet by rememberUpdatedState(sheet)
    val currentActiveSlice by rememberUpdatedState(activeSlice)
    val currentViewMode by rememberUpdatedState(viewMode)
    val currentIsEditMode by rememberUpdatedState(isEditMode)
    val currentPxPerPt by rememberUpdatedState(pxPerPt)
    val currentPanOffset by rememberUpdatedState(panOffset)
    val currentFramePageSetup by rememberUpdatedState(framePageSetup)
    val currentAnchoredOrigin by rememberUpdatedState(anchoredOrigin)
    val currentCopySelStart by rememberUpdatedState(copySelStart)
    val currentCopySelEnd by rememberUpdatedState(copySelEnd)
    val currentOnLongPressCell by rememberUpdatedState(onLongPressCell)
    val currentOnDragCopyHandle by rememberUpdatedState(onDragCopyHandle)

    ComposeCanvas(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isEditMode) {
                    Modifier.pointerInput(sheet, viewMode, isEditMode, safePageIdx, pxPerPt, panOffset, framePageSetup, anchoredOrigin) {
                        detectTapGestures(
                            onTap = { tap ->
                                val hit = hitTestSheet(
                                    sheet = sheet,
                                    activeSlice = activeSlice,
                                    viewMode = viewMode,
                                    isEditMode = isEditMode,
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
                                    isEditMode = isEditMode,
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
                                    currentOnLongPressCell(hit)
                                }
                            }
                        )
                    }
                } else {
                    Modifier.pointerInput(Unit) {
                        detectLongPressOnly { tap ->
                            val hit = hitTestSheet(
                                sheet = currentSheet,
                                activeSlice = currentActiveSlice,
                                viewMode = currentViewMode,
                                isEditMode = currentIsEditMode,
                                tapX = tap.x,
                                tapY = tap.y,
                                viewportWidthPx = size.width.toFloat(),
                                viewportHeightPx = size.height.toFloat(),
                                pxPerPt = currentPxPerPt,
                                panOffset = currentPanOffset,
                                framePageSetup = currentFramePageSetup,
                                anchoredOrigin = currentAnchoredOrigin
                            )
                            if (hit != null) currentOnLongPressCell(hit)
                        }
                    }
                }
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val cs = currentCopySelStart ?: return@awaitEachGesture
                    val ce = currentCopySelEnd ?: return@awaitEachGesture
                    val vw = size.width.toFloat()
                    val vh = size.height.toFloat()
                    val rect = selectionRectInPagePt(
                        sheet = currentSheet,
                        activeSlice = currentActiveSlice,
                        viewMode = currentViewMode,
                        framePageSetup = currentFramePageSetup,
                        selStart = cs,
                        selEnd = ce
                    ) ?: return@awaitEachGesture
                    val psNow = currentFramePageSetup ?: currentSheet.printSetup.pageSetup
                    val pageW = psNow.widthPt.toFloat()
                    val pageH = psNow.heightPt.toFloat()
                    val leftOffsetPx = if (currentAnchoredOrigin) currentPanOffset.x else (vw - pageW * currentPxPerPt) / 2f + currentPanOffset.x
                    val topOffsetPx = if (currentAnchoredOrigin) currentPanOffset.y else (vh - pageH * currentPxPerPt) / 2f + currentPanOffset.y
                    val startAnchor = Offset(leftOffsetPx + rect.left * currentPxPerPt, topOffsetPx + rect.top * currentPxPerPt)
                    val endAnchor = Offset(leftOffsetPx + rect.right * currentPxPerPt, topOffsetPx + rect.bottom * currentPxPerPt)
                    val radiusPx = 9.dp.toPx()
                    val hitStart = TextSelectionPainter.isHandleHit(down.position, startAnchor, radiusPx, -1)
                    val hitEnd = TextSelectionPainter.isHandleHit(down.position, endAnchor, radiusPx, 1)
                    if (!hitStart && !hitEnd) return@awaitEachGesture
                    val grabbedStart = if (hitStart && hitEnd) {
                        (down.position - startAnchor).getDistance() <= (down.position - endAnchor).getDistance()
                    } else hitStart
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        val hit = hitTestSheet(
                            sheet = currentSheet,
                            activeSlice = currentActiveSlice,
                            viewMode = currentViewMode,
                            isEditMode = currentIsEditMode,
                            tapX = change.position.x,
                            tapY = change.position.y,
                            viewportWidthPx = vw,
                            viewportHeightPx = vh,
                            pxPerPt = currentPxPerPt,
                            panOffset = currentPanOffset,
                            framePageSetup = currentFramePageSetup,
                            anchoredOrigin = currentAnchoredOrigin
                        ) ?: continue
                        currentOnDragCopyHandle(grabbedStart, hit)
                    }
                }
            }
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
            val fullSlice = SheetPageSlice(
                pageIndex = 0,
                rowStart = 0,
                rowEnd = continuousMaxRow(sheet, isEditMode),
                colStart = 0,
                colEnd = continuousMaxCol(sheet, isEditMode)
            )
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
                pxPerPtHint = pxPerPt,
                applyPrintFitScale = false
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
            if (isEditMode) {
                drawSelectionOverlay(
                    canvas = canvas,
                    sheet = sheet,
                    slice = fullSlice,
                    originXPt = 0f,
                    originYPt = 0f,
                    selStart = selStart,
                    selEnd = selEnd,
                    selFillPaint = selFillPaint,
                    selBorderPaint = selBorderPaint,
                    applyPrintFitScale = false
                )
            }
        }

        if (copySelStart != null && copySelEnd != null) {
            val copyRect = selectionRectInPagePt(sheet, activeSlice, viewMode, framePageSetup, copySelStart, copySelEnd)
            if (copyRect != null) {
                val copyFill = Paint().apply { color = TextSelectionPainter.HIGHLIGHT_ARGB; style = Paint.Style.FILL }
                val copyBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(37, 99, 235)
                    style = Paint.Style.STROKE
                    strokeWidth = 1.8f
                }
                canvas.drawRect(copyRect, copyFill)
                canvas.drawRect(copyRect, copyBorder)
            }
        }

        canvas.restore()

        if (copySelStart != null && copySelEnd != null) {
            val copyRect = selectionRectInPagePt(sheet, activeSlice, viewMode, framePageSetup, copySelStart, copySelEnd)
            if (copyRect != null) {
                val psFrame = framePageSetup ?: ps
                val leftOffset2 = if (anchoredOrigin) panOffset.x else (size.width - psFrame.widthPt.toFloat() * pxPerPt) / 2f + panOffset.x
                val topOffset2 = if (anchoredOrigin) panOffset.y else (size.height - psFrame.heightPt.toFloat() * pxPerPt) / 2f + panOffset.y
                val startAnchor = Offset(leftOffset2 + copyRect.left * pxPerPt, topOffset2 + copyRect.top * pxPerPt)
                val endAnchor = Offset(leftOffset2 + copyRect.right * pxPerPt, topOffset2 + copyRect.bottom * pxPerPt)
                val radiusPx = 9.dp.toPx()
                TextSelectionPainter.drawHandle(canvas, startAnchor, radiusPx, stemDirection = -1)
                TextSelectionPainter.drawHandle(canvas, endAnchor, radiusPx, stemDirection = 1)
            }
        }
    }
}

fun tabulatorSelectionText(sheet: SheetModel, selStart: CellCoord, selEnd: CellCoord): String {
    val r1 = minOf(selStart.row, selEnd.row)
    val r2 = maxOf(selStart.row, selEnd.row)
    val c1 = minOf(selStart.col, selEnd.col)
    val c2 = maxOf(selStart.col, selEnd.col)
    val sb = StringBuilder()
    for (r in r1..r2) {
        if (r > r1) sb.append('\n')
        for (c in c1..c2) {
            if (c > c1) sb.append('\t')
            val cell = sheet.cells[CellCoord(r, c)]
            val text = cell?.let {
                val ev = it.evaluated.asDisplayString()
                if (ev.isNotEmpty() || it.rawInput.isEmpty()) ev else it.rawInput
            }.orEmpty()
            sb.append(text)
        }
    }
    return sb.toString()
}

private fun selectionRectInPagePt(
    sheet: SheetModel,
    activeSlice: SheetPageSlice?,
    viewMode: TabulatorViewMode,
    framePageSetup: PageSetupSpec?,
    selStart: CellCoord,
    selEnd: CellCoord
): RectF? {
    val ps = sheet.printSetup.pageSetup
    val rA = minOf(selStart.row, selEnd.row)
    val rB = maxOf(selStart.row, selEnd.row)
    val cA = minOf(selStart.col, selEnd.col)
    val cB = maxOf(selStart.col, selEnd.col)
    if (viewMode == TabulatorViewMode.A4_PAGE_LAYOUT) {
        val slice = activeSlice ?: return null
        val m = ps.margins
        val r1 = rA.coerceIn(slice.rowStart, slice.rowEnd)
        val r2 = rB.coerceIn(slice.rowStart, slice.rowEnd)
        val c1 = cA.coerceIn(slice.colStart, slice.colEnd)
        val c2 = cB.coerceIn(slice.colStart, slice.colEnd)
        if (r1 > r2 || c1 > c2) return null
        val totalSliceW = (slice.colStart..slice.colEnd)
            .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
        val fitScale = if (sheet.printSetup.fitToOnePageWide && totalSliceW > ps.contentWidthPt.toFloat()) {
            (ps.contentWidthPt.toFloat() / totalSliceW).coerceIn(0.25f, 1.0f)
        } else 1.0f
        val x1 = m.left.toFloat() + (slice.colStart until c1).sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat() * fitScale
        val y1 = m.top.toFloat() + (slice.rowStart until r1).sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat() * fitScale
        val w = (c1..c2).sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat() * fitScale
        val h = (r1..r2).sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat() * fitScale
        return RectF(x1, y1, x1 + w, y1 + h)
    } else {
        val r1 = rA.coerceAtLeast(0)
        val r2 = rB.coerceAtLeast(0)
        val c1 = cA.coerceAtLeast(0)
        val c2 = cB.coerceAtLeast(0)
        val x1 = (0 until c1).sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
        val y1 = (0 until r1).sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat()
        val w = (c1..c2).sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
        val h = (r1..r2).sumOf { if (it in sheet.hiddenRows) 0.0 else sheet.rowHeightPt(it) }.toFloat()
        return RectF(x1, y1, x1 + w, y1 + h)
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
    selBorderPaint: Paint,
    applyPrintFitScale: Boolean = true
) {
    val r1 = minOf(selStart.row, selEnd.row).coerceAtLeast(slice.rowStart)
    val r2 = maxOf(selStart.row, selEnd.row).coerceAtMost(slice.rowEnd)
    val c1 = minOf(selStart.col, selEnd.col).coerceAtLeast(slice.colStart)
    val c2 = maxOf(selStart.col, selEnd.col).coerceAtMost(slice.colEnd)
    if (r1 > r2 || c1 > c2) return

    val totalSliceW = (slice.colStart..slice.colEnd)
        .sumOf { if (it in sheet.hiddenCols) 0.0 else sheet.colWidthPt(it) }.toFloat()
    val fitScale = if (applyPrintFitScale && sheet.printSetup.fitToOnePageWide && totalSliceW > sheet.printSetup.pageSetup.contentWidthPt.toFloat()) {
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
    isEditMode: Boolean = true,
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
        val maxCol = continuousMaxCol(sheet, isEditMode)
        val maxRow = continuousMaxRow(sheet, isEditMode)
        var accX = 0f
        var hitCol = -1
        for (c in 0..maxCol) {
            if (c in sheet.hiddenCols) continue
            val cw = sheet.colWidthPt(c).toFloat()
            if (ptX <= accX + cw) { hitCol = c; break }
            accX += cw
        }
        if (hitCol < 0) return null
        var accY = 0f
        var hitRow = -1
        for (r in 0..maxRow) {
            if (r in sheet.hiddenRows) continue
            val rh = sheet.rowHeightPt(r).toFloat()
            if (ptY <= accY + rh) { hitRow = r; break }
            accY += rh
        }
        if (hitRow < 0) return null
        return CellCoord(hitRow, hitCol)
    }
}
