package com.liberation.office.worder

import com.liberation.office.core.DocumentBitmapCache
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

object WordPdfRenderer {

    fun drawPage(
        canvas: Canvas,
        doc: WordDocumentModel,
        page: PaginatedPage,
        originXPt: Float = 0f,
        originYPt: Float = 0f,
        caret: CaretPosition? = null,
        showFormattingMarks: Boolean = false
    ) {
        val ps = doc.pageSetup
        val bgPaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
        canvas.drawRect(originXPt, originYPt, originXPt + ps.widthPt.toFloat(), originYPt + ps.heightPt.toFloat(), bgPaint)

        // Header & Footer
        val hfPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 100, 116, 139)
            textSize = 9f
            textAlign = Paint.Align.CENTER
        }
        if (doc.headerFooter.headerText.isNotBlank()) {
            canvas.drawText(
                doc.headerFooter.headerText,
                originXPt + (ps.widthPt / 2.0).toFloat(),
                originYPt + ps.margins.header.toFloat() + 10f,
                hfPaint
            )
        }
        val footerStr = buildString {
            append(doc.headerFooter.footerText)
            if (doc.headerFooter.showPageNumbers) {
                if (isNotEmpty()) append("   •   ")
                append("Page ${page.pageIndex + 1}")
            }
        }
        if (footerStr.isNotBlank()) {
            canvas.drawText(
                footerStr,
                originXPt + (ps.widthPt / 2.0).toFloat(),
                originYPt + ps.heightPt.toFloat() - ps.margins.footer.toFloat(),
                hfPaint
            )
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 11f
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = 0.75f
        }
        val caretPaint = Paint().apply {
            color = Color.rgb(37, 99, 235)
            strokeWidth = 1.6f
        }

        for (el in page.elements) {
            when (el) {
                is PageElementLayout.LineLayout -> {
                    val baselineY = originYPt + el.yPt + el.baselineOffsetPt
                    if (el.listMarker != null) {
                        canvas.drawText(el.listMarker, originXPt + el.xStartPt - 14f, baselineY, markerPaint)
                    }
                    for (seg in el.segments) {
                        val r = seg.run
                        val sliceText = r.text
                        if (sliceText.isEmpty()) continue
                        if (r.highlightColorArgb != null) {
                            val hlPaint = Paint().apply { color = r.highlightColorArgb; style = Paint.Style.FILL }
                            canvas.drawRect(
                                originXPt + seg.xPt,
                                originYPt + el.yPt,
                                originXPt + seg.xPt + seg.widthPt,
                                originYPt + el.yPt + el.heightPt * 0.9f,
                                hlPaint
                            )
                        }
                        configurePaint(textPaint, r)
                        val yShift = when {
                            r.superscript -> -r.fontSizePt * 0.35f
                            r.subscript -> r.fontSizePt * 0.18f
                            else -> 0f
                        }
                        canvas.drawText(sliceText, originXPt + seg.xPt, baselineY + yShift, textPaint)
                    }

                    // Caret indicator if on this line
                    if (caret != null && caret.blockIndex == el.blockIndex &&
                        caret.charOffset in el.startCharOffset..el.endCharOffset
                    ) {
                        val caretX = if (el.segments.isEmpty()) {
                            originXPt + el.xStartPt
                        } else {
                            val seg = el.segments.lastOrNull { caret.charOffset >= it.startCharOffset } ?: el.segments.last()
                            val localEnd = (caret.charOffset - seg.startCharOffset).coerceIn(0, seg.run.text.length)
                            configurePaint(textPaint, seg.run)
                            val prefixW = textPaint.measureText(seg.run.text.substring(0, localEnd))
                            originXPt + seg.xPt + prefixW
                        }
                        canvas.drawLine(caretX, originYPt + el.yPt, caretX, originYPt + el.yPt + el.heightPt * 0.9f, caretPaint)
                    }

                    if (showFormattingMarks && el.isLastLineOfParagraph) {
                        val pilcrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(180, 59, 130, 246)
                            textSize = 9f
                        }
                        val endX = el.segments.lastOrNull()?.let { it.xPt + it.widthPt } ?: el.xStartPt
                        canvas.drawText("¶", originXPt + endX + 2f, baselineY, pilcrowPaint)
                    }
                }
                is PageElementLayout.TableRowLayout -> {
                    var cx = originXPt + el.xStartPt
                    val cy = originYPt + el.yPt
                    var gridCol = 0
                    val measurer = AndroidPaintTextMeasurer()
                    for (cIdx in el.row.cells.indices) {
                        val cell = el.row.cells[cIdx]
                        val span = cell.gridSpan.coerceAtLeast(1)
                        val cw = (0 until span).sumOf { off -> el.colWidthsPt.getOrElse(gridCol + off) { 72.0 } }.toFloat()
                        gridCol += span
                        if (cell.shadingColorArgb != null) {
                            val sp = Paint().apply { color = cell.shadingColorArgb; style = Paint.Style.FILL }
                            canvas.drawRect(cx, cy, cx + cw, cy + el.heightPt, sp)
                        }
                        canvas.drawRect(cx, cy, cx + cw, cy + el.heightPt, borderPaint)
                        var py = cy + 4f
                        val innerW = (cw - 8f).coerceAtLeast(16f)
                        canvas.save()
                        canvas.clipRect(cx + 2f, cy + 2f, cx + cw - 2f, cy + el.heightPt - 2f)
                        for (p in cell.paragraphs) {
                            val cellLines = PaginationEngine.layoutParagraphLines(0, p, cx + 4f, innerW, null, measurer)
                            for (cl in cellLines) {
                                val baselineY = py + cl.baselineOffsetPt
                                for (seg in cl.segments) {
                                    configurePaint(textPaint, seg.run)
                                    canvas.drawText(seg.run.text, seg.xPt, baselineY, textPaint)
                                }
                                py += cl.heightPt
                            }
                        }
                        canvas.restore()
                        cx += cw
                    }
                }
                is PageElementLayout.ImageLayout -> {
                    val bmp = el.image.imageSource?.let { DocumentBitmapCache.getOrDecode(it) }
                        ?: if (el.image.imageBytes.isNotEmpty()) DocumentBitmapCache.getOrDecodeBytes(el.image.imageBytes) else null
                    if (bmp != null) {
                        canvas.drawBitmap(
                            bmp,
                            null,
                            RectF(
                                originXPt + el.xPt,
                                originYPt + el.yPt,
                                originXPt + el.xPt + el.widthPt,
                                originYPt + el.yPt + el.heightPt
                            ),
                            null
                        )
                    }
                }
                is PageElementLayout.HrLayout -> {
                    canvas.drawLine(
                        originXPt + el.xStartPt,
                        originYPt + el.yPt + el.heightPt / 2f,
                        originXPt + el.xStartPt + el.widthPt,
                        originYPt + el.yPt + el.heightPt / 2f,
                        borderPaint
                    )
                }
            }
        }
    }

    private fun configurePaint(paint: Paint, run: TextRunSpec) {
        paint.color = run.colorArgb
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
        paint.isUnderlineText = run.underline
        paint.isStrikeThruText = run.strikethrough
    }
}

@Composable
fun WordPageCanvas(
    doc: WordDocumentModel,
    pages: List<PaginatedPage>,
    currentPageIndex: Int,
    caret: CaretPosition,
    showFormattingMarks: Boolean,
    twoPageSpread: Boolean,
    isEditMode: Boolean,
    pxPerPt: Float,
    panOffset: Offset,
    onCaretTap: (CaretPosition) -> Unit,
    modifier: Modifier = Modifier
) {
    val pageGapPt = 22f
    val safeIdx = currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val visiblePages = if (twoPageSpread && pages.size > 1) {
        val leftIdx = if (safeIdx % 2 == 0) safeIdx else safeIdx - 1
        listOfNotNull(pages.getOrNull(leftIdx), pages.getOrNull(leftIdx + 1))
    } else {
        listOfNotNull(pages.getOrNull(safeIdx))
    }

    ComposeCanvas(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isEditMode) {
                    Modifier.pointerInput(doc, visiblePages, pxPerPt, panOffset, twoPageSpread) {
                        detectTapGestures { tap ->
                            val hit = hitTestWordPages(
                                doc = doc,
                                visiblePages = visiblePages,
                                tapX = tap.x,
                                tapY = tap.y,
                                viewportWidthPx = size.width.toFloat(),
                                viewportHeightPx = size.height.toFloat(),
                                pxPerPt = pxPerPt,
                                panOffset = panOffset,
                                pageGapPt = pageGapPt
                            )
                            if (hit != null) onCaretTap(hit)
                        }
                    }
                } else Modifier
            )
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        val ps = doc.pageSetup
        val pageW = ps.widthPt.toFloat()
        val pageH = ps.heightPt.toFloat()
        val totalSpreadW = if (visiblePages.size > 1) pageW * 2f + pageGapPt else pageW
        val leftOffsetPx = (size.width - totalSpreadW * pxPerPt) / 2f + panOffset.x
        val topOffsetPx = (size.height - pageH * pxPerPt) / 2f + panOffset.y

        canvas.save()
        canvas.translate(leftOffsetPx, topOffsetPx)
        canvas.scale(pxPerPt, pxPerPt)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val marginGuidePaint = Paint().apply {
            color = Color.argb(80, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
            pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f)
        }

        visiblePages.forEachIndexed { col, page ->
            val px = col * (pageW + pageGapPt)
            val py = 0f

            canvas.drawRect(px + 4f, py + 4f, px + pageW + 4f, py + pageH + 4f, shadowPaint)
            WordPdfRenderer.drawPage(
                canvas = canvas,
                doc = doc,
                page = page,
                originXPt = px,
                originYPt = py,
                caret = if (isEditMode) caret else null,
                showFormattingMarks = showFormattingMarks
            )
            val m = ps.margins
            canvas.drawRect(
                px + m.left.toFloat(),
                py + m.top.toFloat(),
                px + pageW - m.right.toFloat(),
                py + pageH - m.bottom.toFloat(),
                marginGuidePaint
            )
        }

        canvas.restore()
    }
}

private fun hitTestWordPages(
    doc: WordDocumentModel,
    visiblePages: List<PaginatedPage>,
    tapX: Float,
    tapY: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    pxPerPt: Float,
    panOffset: Offset,
    pageGapPt: Float
): CaretPosition? {
    val ps = doc.pageSetup
    val pageW = ps.widthPt.toFloat()
    val pageH = ps.heightPt.toFloat()
    val totalSpreadW = if (visiblePages.size > 1) pageW * 2f + pageGapPt else pageW
    val leftOffsetPx = (viewportWidthPx - totalSpreadW * pxPerPt) / 2f + panOffset.x
    val topOffsetPx = (viewportHeightPx - pageH * pxPerPt) / 2f + panOffset.y

    val ptX = (tapX - leftOffsetPx) / pxPerPt
    val ptY = (tapY - topOffsetPx) / pxPerPt

    if (ptY < 0f || ptY > pageH) return null
    visiblePages.forEachIndexed { col, page ->
        val px = col * (pageW + pageGapPt)
        if (ptX >= px && ptX <= px + pageW) {
            val localX = ptX - px
            val line = page.elements.filterIsInstance<PageElementLayout.LineLayout>()
                .minByOrNull { kotlin.math.abs((it.yPt + it.heightPt / 2f) - ptY) }
            if (line != null) {
                if (line.segments.isEmpty()) {
                    return CaretPosition(line.blockIndex, line.startCharOffset)
                }
                val seg = line.segments.firstOrNull { localX <= it.xPt + it.widthPt } ?: line.segments.last()
                val ratio = ((localX - seg.xPt) / seg.widthPt.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val charIdx = seg.startCharOffset + (ratio * (seg.endCharOffset - seg.startCharOffset)).toInt()
                return CaretPosition(line.blockIndex, charIdx)
            }
        }
    }
    return null
}
