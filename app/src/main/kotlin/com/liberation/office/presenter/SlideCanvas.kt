package com.liberation.office.presenter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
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
import com.liberation.office.core.DocumentBitmapCache
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.TextSelectionPainter
import com.liberation.office.core.detectLongPressOnly
import com.liberation.office.core.expandWordBounds
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class SlideTextSelection(
    val blockKey: String,
    val anchorPara: Int,
    val anchorChar: Int,
    val focusPara: Int,
    val focusChar: Int
) {
    fun ordered(): SlideTextSelection {
        val anchorFirst = anchorPara < focusPara || (anchorPara == focusPara && anchorChar <= focusChar)
        return if (anchorFirst) this else SlideTextSelection(blockKey, focusPara, focusChar, anchorPara, anchorChar)
    }

    fun isEmpty(): Boolean = anchorPara == focusPara && anchorChar == focusChar
}

data class SlideSelectableBlock(
    val key: String,
    val elementId: String,
    val paragraphs: List<SlideTextParagraph>,
    val rotationDeg: Float = 0f,
    val pivotXPt: Float = 0f,
    val pivotYPt: Float = 0f
)

data class SlideSelectableSpan(
    val blockKey: String,
    val paraIndex: Int,
    val charStart: Int,
    val text: String,
    val xPt: Float,
    val lineTopPt: Float,
    val lineHeightPt: Float,
    val widthPt: Float
)

data class SlideHitChar(val blockKey: String, val paraIndex: Int, val charOffset: Int)

/**
 * Collects the exact line/span geometry produced by the slide renderer during a draw pass.
 * Long-press hit testing, selection arrows, copy text and highlight all use this real layout.
 */
class SlideTextLayoutCache {
    private val blockMap = LinkedHashMap<String, SlideSelectableBlock>()
    private val spanList = mutableListOf<SlideSelectableSpan>()

    fun reset() {
        blockMap.clear()
        spanList.clear()
    }

    fun registerBlock(block: SlideSelectableBlock) {
        blockMap[block.key] = block
    }

    fun addSpan(span: SlideSelectableSpan) {
        if (span.text.isNotEmpty()) spanList.add(span)
    }

    fun textForSelection(selection: SlideTextSelection): String {
        val os = selection.ordered()
        val block = blockMap[os.blockKey] ?: return ""
        val sb = StringBuilder()
        for (p in os.anchorPara..os.focusPara) {
            val txt = block.paragraphs.getOrNull(p)?.fullText() ?: continue
            val s = (if (p == os.anchorPara) os.anchorChar else 0).coerceIn(0, txt.length)
            val e = (if (p == os.focusPara) os.focusChar else txt.length).coerceIn(s, txt.length)
            if (p > os.anchorPara) sb.append('\n')
            if (e > s) sb.append(txt.substring(s, e))
        }
        return sb.toString()
    }

    private fun rotateAround(pt: Offset, pivot: Offset, deg: Float): Offset {
        if (deg == 0f) return pt
        val rad = Math.toRadians(deg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val dx = pt.x - pivot.x
        val dy = pt.y - pivot.y
        return Offset(pivot.x + dx * c - dy * s, pivot.y + dx * s + dy * c)
    }

    private fun toLocal(block: SlideSelectableBlock, slidePt: Offset): Offset {
        if (block.rotationDeg == 0f) return slidePt
        return rotateAround(slidePt, Offset(block.pivotXPt, block.pivotYPt), -block.rotationDeg)
    }

    private fun toSlide(block: SlideSelectableBlock, localPt: Offset): Offset {
        if (block.rotationDeg == 0f) return localPt
        return rotateAround(localPt, Offset(block.pivotXPt, block.pivotYPt), block.rotationDeg)
    }

    fun hitCharAt(slidePt: Offset): SlideHitChar? {
        var best: SlideSelectableSpan? = null
        var bestDist = Float.MAX_VALUE
        var bestChar = 0
        for (span in spanList) {
            val block = blockMap[span.blockKey] ?: continue
            val p = toLocal(block, slidePt)
            if (p.y < span.lineTopPt - 3f || p.y > span.lineTopPt + span.lineHeightPt + 3f) continue
            val x0 = span.xPt
            val x1 = span.xPt + span.widthPt.coerceAtLeast(0f)
            if (p.x < x0 - 4f || p.x > x1 + 4f) continue
            val dy = abs(p.y - (span.lineTopPt + span.lineHeightPt * 0.5f))
            if (dy < bestDist) {
                bestDist = dy
                best = span
                val ratio = if (span.widthPt > 0.1f) ((p.x - x0) / span.widthPt).coerceIn(0f, 1f) else 0f
                bestChar = span.charStart + (ratio * span.text.length).roundToInt().coerceIn(0, span.text.length)
            }
        }
        val s = best ?: return null
        return SlideHitChar(s.blockKey, s.paraIndex, bestChar)
    }

    fun wordSelectionAt(slidePt: Offset): SlideTextSelection? {
        val hit = hitCharAt(slidePt) ?: return null
        val block = blockMap[hit.blockKey] ?: return null
        val txt = block.paragraphs.getOrNull(hit.paraIndex)?.fullText().orEmpty()
        if (txt.isEmpty()) return null
        val (s, e) = expandWordBounds(txt, hit.charOffset)
        if (e <= s) return null
        return SlideTextSelection(hit.blockKey, hit.paraIndex, s, hit.paraIndex, e)
    }

    fun charPositionInBlock(blockKey: String, slidePt: Offset): Pair<Int, Int>? {
        val hit = hitCharAt(slidePt) ?: return null
        if (hit.blockKey != blockKey) return null
        return hit.paraIndex to hit.charOffset
    }

    fun endpointPt(blockKey: String, para: Int, charOffset: Int): Offset? {
        val spans = spanList.filter { it.blockKey == blockKey && it.paraIndex == para }
        if (spans.isEmpty()) return null
        val target = spans.firstOrNull { charOffset <= it.charStart + it.text.length } ?: spans.last()
        val ratio = if (target.widthPt > 0.05f && target.text.isNotEmpty()) {
            ((charOffset - target.charStart).coerceIn(0, target.text.length)).toFloat() / target.text.length
        } else 0f
        val local = Offset(target.xPt + target.widthPt * ratio, target.lineTopPt + target.lineHeightPt)
        val block = blockMap[blockKey] ?: return local
        return toSlide(block, local)
    }
}

object SlidePdfRenderer {

    fun drawSlide(
        canvas: Canvas,
        slide: SlideModel,
        slideSetup: PageSetupSpec,
        selectedElementId: String? = null,
        textSelection: SlideTextSelection? = null,
        textSink: SlideTextLayoutCache? = null
    ) {
        val w = slideSetup.widthPt.toFloat()
        val h = slideSetup.heightPt.toFloat()

        canvas.save()
        canvas.clipRect(0f, 0f, w, h)

        // Background
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        when (val bg = slide.background) {
            is SlideBackgroundSpec.Solid -> {
                bgPaint.color = bg.colorArgb
                canvas.drawRect(0f, 0f, w, h, bgPaint)
            }
            is SlideBackgroundSpec.LinearGradient -> {
                bgPaint.shader = createLinearGradientShader(0f, 0f, w, h, bg.angleDeg, bg.stops, bg.startArgb, bg.endArgb)
                canvas.drawRect(0f, 0f, w, h, bgPaint)
            }
            is SlideBackgroundSpec.Image -> {
                bgPaint.color = Color.WHITE
                canvas.drawRect(0f, 0f, w, h, bgPaint)
                val bmp = DocumentBitmapCache.getOrDecode(bg.imageSource)
                if (bmp != null) {
                    drawCroppedBitmap(
                        canvas, bmp, 0f, 0f, w, h,
                        bg.alphaPct, bg.cropLeftPct, bg.cropTopPct, bg.cropRightPct, bg.cropBottomPct,
                        bg.fillLeftPct, bg.fillTopPct, bg.fillRightPct, bg.fillBottomPct
                    )
                }
            }
        }

        for (el in slide.elements) {
            drawElement(canvas, el, slideSetup, textSelection, textSink)
        }

        canvas.restore()

        if (selectedElementId != null) {
            val selected = slide.elements.firstOrNull { it.id == selectedElementId }
            if (selected != null) {
                drawSelectionHandles(canvas, selected)
            }
        }
    }

    private fun createLinearGradientShader(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        angleDeg: Float,
        stops: List<Pair<Float, Int>>,
        startArgb: Int,
        endArgb: Int
    ): LinearGradient {
        val rad = Math.toRadians(angleDeg.toDouble())
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val cx = x + w / 2f
        val cy = y + h / 2f
        val halfSpan = (kotlin.math.abs(w * dx) + kotlin.math.abs(h * dy)) / 2f
        val x0 = cx - dx * halfSpan
        val y0 = cy - dy * halfSpan
        val x1 = cx + dx * halfSpan
        val y1 = cy + dy * halfSpan
        return if (stops.size >= 2) {
            LinearGradient(
                x0, y0, x1, y1,
                stops.map { it.second }.toIntArray(),
                stops.map { it.first }.toFloatArray(),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(x0, y0, x1, y1, startArgb, endArgb, Shader.TileMode.CLAMP)
        }
    }

    private fun drawCroppedBitmap(
        canvas: Canvas,
        bmp: android.graphics.Bitmap,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        alphaPct: Float,
        cropL: Float,
        cropT: Float,
        cropR: Float,
        cropB: Float,
        fillL: Float = 0f,
        fillT: Float = 0f,
        fillR: Float = 0f,
        fillB: Float = 0f
    ) {
        if (bmp.width <= 0 || bmp.height <= 0 || w <= 0f || h <= 0f) return
        val dstX0 = x + w * fillL
        val dstY0 = y + h * fillT
        val dstX1 = x + w * (1f - fillR)
        val dstY1 = y + h * (1f - fillB)
        val dstW = dstX1 - dstX0
        val dstH = dstY1 - dstY0
        if (dstW <= 0.1f || dstH <= 0.1f) return

        val u0 = cropL
        val u1 = 1f - cropR
        val v0 = cropT
        val v1 = 1f - cropB
        val du = u1 - u0
        val dv = v1 - v0
        if (du <= 0.001f || dv <= 0.001f) return

        val visU0 = u0.coerceIn(0f, 1f)
        val visU1 = u1.coerceIn(0f, 1f)
        val visV0 = v0.coerceIn(0f, 1f)
        val visV1 = v1.coerceIn(0f, 1f)
        if (visU1 <= visU0 || visV1 <= visV0) return

        val srcL = (visU0 * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
        val srcT = (visV0 * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
        val srcR = (visU1 * bmp.width).roundToInt().coerceIn(srcL + 1, bmp.width)
        val srcB = (visV1 * bmp.height).roundToInt().coerceIn(srcT + 1, bmp.height)

        val drawX0 = dstX0 + ((visU0 - u0) / du) * dstW
        val drawX1 = dstX0 + ((visU1 - u0) / du) * dstW
        val drawY0 = dstY0 + ((visV0 - v0) / dv) * dstH
        val drawY1 = dstY0 + ((visV1 - v0) / dv) * dstH
        if (drawX1 <= drawX0 || drawY1 <= drawY0) return

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            if (alphaPct < 0.999f) {
                alpha = (alphaPct * 255f).roundToInt().coerceIn(0, 255)
            }
        }
        canvas.save()
        canvas.clipRect(x, y, x + w, y + h)
        canvas.drawBitmap(bmp, Rect(srcL, srcT, srcR, srcB), RectF(drawX0, drawY0, drawX1, drawY1), paint)
        canvas.restore()
    }

    private fun drawSelectionHandles(canvas: Canvas, el: SlideElement) {
        val x = el.xPt.toFloat()
        val y = el.yPt.toFloat()
        val w = el.widthPt.toFloat()
        val h = el.heightPt.toFloat()
        canvas.save()
        if (el.rotationDeg != 0f) {
            canvas.rotate(el.rotationDeg, x + w / 2f, y + h / 2f)
        }
        val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(249, 115, 22)
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
        }
        val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawRect(x, y, x + w, y + h, selPaint)
        val handles = listOf(
            x to y, x + w / 2f to y, x + w to y,
            x + w to y + h / 2f, x + w to y + h, x + w / 2f to y + h,
            x to y + h, x to y + h / 2f
        )
        for ((hx, hy) in handles) {
            canvas.drawCircle(hx, hy, 4.5f, handlePaint)
            canvas.drawCircle(hx, hy, 4.5f, selPaint)
        }
        canvas.restore()
    }

    private fun createDashEffect(dashKind: String?, strokeW: Float): DashPathEffect? {
        val d = dashKind?.lowercase() ?: return null
        if (d == "solid") return null
        val u = strokeW.coerceAtLeast(1f)
        val intervals = when (d) {
            "dot", "sysdot" -> floatArrayOf(u * 1.4f, u * 2.2f)
            "dash", "sysdash" -> floatArrayOf(u * 4.2f, u * 2.8f)
            "lgdash" -> floatArrayOf(u * 7.5f, u * 3.2f)
            "dashdot", "sysdashdot" -> floatArrayOf(u * 4.2f, u * 2.4f, u * 1.4f, u * 2.4f)
            "lgdashdot" -> floatArrayOf(u * 7.5f, u * 2.8f, u * 1.4f, u * 2.8f)
            "lgdashdotdot", "sysdashdotdot" -> floatArrayOf(u * 7.5f, u * 2.5f, u * 1.4f, u * 2.2f, u * 1.4f, u * 2.5f)
            else -> return null
        }
        return DashPathEffect(intervals, 0f)
    }

    private fun drawElement(
        canvas: Canvas,
        el: SlideElement,
        slideSetup: PageSetupSpec,
        textSelection: SlideTextSelection? = null,
        textSink: SlideTextLayoutCache? = null
    ) {
        val x = el.xPt.toFloat()
        val y = el.yPt.toFloat()
        val w = el.widthPt.toFloat()
        val h = el.heightPt.toFloat()

        canvas.save()
        if (el.rotationDeg != 0f) {
            canvas.rotate(el.rotationDeg, x + w / 2f, y + h / 2f)
        }

        when (el) {
            is SlideElement.ShapeElement -> {
                val fillPaint = when {
                    el.fillColorArgb != null && (el.fillGradientEndArgb != null || el.gradientStops.size >= 2) -> {
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.FILL
                            shader = createLinearGradientShader(
                                x, y, w, h,
                                el.gradientAngleDeg,
                                el.gradientStops,
                                el.fillColorArgb,
                                el.fillGradientEndArgb ?: el.fillColorArgb
                            )
                        }
                    }
                    el.fillColorArgb != null -> {
                        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = el.fillColorArgb; style = Paint.Style.FILL }
                    }
                    else -> null
                }
                val strokePaint = el.strokeColorArgb?.let { c ->
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = c
                        style = Paint.Style.STROKE
                        strokeWidth = el.strokeWidthPt
                        createDashEffect(el.strokeDashKind, el.strokeWidthPt)?.let { pathEffect = it }
                    }
                }
                if (el.customGeometry != null) {
                    drawCustomGeometry(canvas, el.customGeometry, x, y, w, h, fillPaint, strokePaint, el.flipH, el.flipV)
                } else {
                    drawShapeGeometry(canvas, el.shapeKind, x, y, w, h, fillPaint, strokePaint, el.flipH, el.flipV, el.cornerRadiusRatio)
                }
                drawShapeText(canvas, el, x, y, w, h, slideSetup, textSelection, textSink, el.rotationDeg, x + w / 2f, y + h / 2f)
            }
            is SlideElement.ImageElement -> {
                val bmp = el.imageSource?.let { DocumentBitmapCache.getOrDecode(it) }
                    ?: if (el.imageBytes.isNotEmpty()) DocumentBitmapCache.getOrDecodeBytes(el.imageBytes) else null
                if (bmp != null) {
                    canvas.save()
                    if (el.flipH || el.flipV) {
                        canvas.scale(
                            if (el.flipH) -1f else 1f,
                            if (el.flipV) -1f else 1f,
                            x + w / 2f,
                            y + h / 2f
                        )
                    }
                    val clipPath = when {
                        el.clipCustomGeometry != null -> buildCustomGeometryPath(el.clipCustomGeometry, x, y, w, h, false, false)
                        el.clipShapeKind != null && el.clipShapeKind != ShapeKind.RECTANGLE && el.clipShapeKind != ShapeKind.TEXT_BOX ->
                            buildShapeGeometryPath(el.clipShapeKind, x, y, w, h, false, false)
                        else -> null
                    }
                    if (clipPath != null) {
                        canvas.clipPath(clipPath)
                    }
                    drawCroppedBitmap(
                        canvas, bmp, x, y, w, h,
                        el.alphaPct, el.cropLeftPct, el.cropTopPct, el.cropRightPct, el.cropBottomPct,
                        el.fillLeftPct, el.fillTopPct, el.fillRightPct, el.fillBottomPct
                    )
                    canvas.restore()
                }
            }
            is SlideElement.TableElement -> {
                drawTableElement(canvas, el, x, y, w, h, textSelection, textSink, el.rotationDeg, x + w / 2f, y + h / 2f)
            }
            is SlideElement.ChartElement -> {
                SlideChartRenderer.drawChart(canvas, el.chart, x, y, w, h)
            }
        }

        canvas.restore()
    }

    private fun drawTableElement(
        canvas: Canvas,
        el: SlideElement.TableElement,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        textSelection: SlideTextSelection? = null,
        textSink: SlideTextLayoutCache? = null,
        rotationDeg: Float = 0f,
        pivotX: Float = 0f,
        pivotY: Float = 0f
    ) {
        val rows = el.rows.size.coerceAtLeast(1)
        val cols = el.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
        val rawColWidths = if (el.colWidthsPt.size == cols) el.colWidthsPt else List(cols) { w.toDouble() / cols }
        val totalColW = rawColWidths.sum().toFloat().coerceAtLeast(1f)
        val colScale = w / totalColW

        val rawRowHeights = if (el.rowHeightsPt.size == rows) el.rowHeightsPt else List(rows) { h.toDouble() / rows }
        val totalRowH = rawRowHeights.sum().toFloat().coerceAtLeast(1f)
        val rowScale = h / totalRowH
        val rowYs = FloatArray(rows + 1)
        rowYs[0] = y
        for (r in 0 until rows) {
            rowYs[r + 1] = rowYs[r] + rawRowHeights[r].toFloat() * rowScale
        }

        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val defaultEdgeColor = Color.argb(255, 217, 211, 184)

        for (r in 0 until rows) {
            var cx = x
            val cy = rowYs[r]
            val rh = (rowYs[r + 1] - cy).coerceAtLeast(8f)
            var c = 0
            while (c < cols) {
                val cwBase = rawColWidths[c].toFloat() * colScale
                val isVMergeCont = el.cellVMergeContinue.getOrNull(r)?.getOrNull(c) == true
                val gSpan = (el.cellGridSpans.getOrNull(r)?.getOrNull(c) ?: 1).coerceIn(1, cols - c)
                val rSpan = (el.cellRowSpans.getOrNull(r)?.getOrNull(c) ?: 1).coerceIn(1, rows - r)
                var mergedW = 0f
                for (sc in c until (c + gSpan)) {
                    mergedW += rawColWidths[sc].toFloat() * colScale
                }
                val mergedH = (rowYs[(r + rSpan).coerceAtMost(rows)] - cy).coerceAtLeast(rh)

                if (!isVMergeCont) {
                    val explicitFill = el.cellFills.getOrNull(r)?.getOrNull(c)
                    cellPaint.color = explicitFill ?: if (r == 0) el.headerFillArgb else el.cellFillArgb
                    canvas.drawRect(cx, cy, cx + mergedW, cy + mergedH, cellPaint)

                    val borders = el.cellBorders.getOrNull(r)?.getOrNull(c)
                    if (borders != null) {
                        fun drawEdge(edge: TableBorderEdge, x0: Float, y0: Float, x1: Float, y1: Float) {
                            if (edge.isHidden) return
                            borderPaint.color = edge.colorArgb ?: defaultEdgeColor
                            borderPaint.strokeWidth = edge.widthPt.coerceAtLeast(0.45f)
                            canvas.drawLine(x0, y0, x1, y1, borderPaint)
                        }
                        drawEdge(borders.top, cx, cy, cx + mergedW, cy)
                        drawEdge(borders.bottom, cx, cy + mergedH, cx + mergedW, cy + mergedH)
                        drawEdge(borders.left, cx, cy, cx, cy + mergedH)
                        drawEdge(borders.right, cx + mergedW, cy, cx + mergedW, cy + mergedH)
                    } else {
                        borderPaint.color = Color.argb(255, 203, 213, 225)
                        borderPaint.strokeWidth = 0.65f
                        canvas.drawRect(cx, cy, cx + mergedW, cy + mergedH, borderPaint)
                    }

                    val isDarkBg = (Color.red(cellPaint.color) * 299 + Color.green(cellPaint.color) * 587 + Color.blue(cellPaint.color) * 114) / 1000 < 128
                    val fallbackColor = el.cellTextColors.getOrNull(r)?.getOrNull(c)
                        ?: if (isDarkBg) Color.WHITE else Color.rgb(30, 41, 59)
                    val fallbackBold = el.cellTextBold.getOrNull(r)?.getOrNull(c) ?: (r == 0)
                    val fallbackSize = (el.cellFontSizesPt.getOrNull(r)?.getOrNull(c) ?: 10.5f).coerceIn(6f, 24f)
                    val fallbackAlign = el.cellAlignments.getOrNull(r)?.getOrNull(c) ?: TextAlignMode.LEFT

                    val richParas = el.cellParagraphs.getOrNull(r)?.getOrNull(c)?.takeIf { it.isNotEmpty() }
                        ?: listOf(
                            SlideTextParagraph(
                                runs = listOf(
                                    TextRunSpec(
                                        text = el.rows.getOrNull(r)?.getOrNull(c).orEmpty(),
                                        fontSizePt = fallbackSize,
                                        bold = fallbackBold,
                                        colorArgb = fallbackColor
                                    )
                                ),
                                alignment = fallbackAlign
                            )
                        )

                    val margins = el.cellMarginsPt.getOrNull(r)?.getOrNull(c)
                        ?: MarginsPt(left = 5.4, top = 2.0, right = 5.4, bottom = 2.0)
                    val padL = margins.left.toFloat().coerceIn(2f, mergedW * 0.25f)
                    val padR = margins.right.toFloat().coerceIn(2f, mergedW * 0.25f)
                    val padT = margins.top.toFloat().coerceIn(1f, mergedH * 0.25f)
                    val padB = margins.bottom.toFloat().coerceIn(1f, mergedH * 0.25f)

                    val availCellW = (mergedW - padL - padR).coerceAtLeast(10f)
                    val availCellH = (mergedH - padT - padB).coerceAtLeast(6f)
                    val vAnchor = el.cellVerticalAnchors.getOrNull(r)?.getOrNull(c) ?: TextVerticalAnchor.MIDDLE

                    drawRichParagraphBlock(
                        canvas = canvas,
                        paragraphs = richParas,
                        paint = textPaint,
                        boxX = cx,
                        boxY = cy,
                        boxW = mergedW,
                        boxH = mergedH,
                        insetL = padL,
                        insetT = padT,
                        insetR = padR,
                        insetB = padB,
                        availW = availCellW,
                        availH = availCellH,
                        verticalAnchor = vAnchor,
                        initialScale = 1.0f,
                        allowShrinkToFit = true,
                        isTableCell = true,
                        noTextWrap = false,
                        clipToBox = true,
                        slideSetup = null,
                        textSink = textSink,
                        blockKey = "${el.id}#$r:$c",
                        elementId = el.id,
                        textSelection = textSelection,
                        rotationDeg = rotationDeg,
                        pivotX = pivotX,
                        pivotY = pivotY
                    )
                }
                cx += cwBase
                c++
            }
        }
    }

    private fun buildCustomGeometryPath(
        geom: CustomGeometrySpec,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        flipH: Boolean,
        flipV: Boolean
    ): Path {
        val pw = geom.pathWidth.toFloat().coerceAtLeast(1f)
        val ph = geom.pathHeight.toFloat().coerceAtLeast(1f)
        fun mx(px: Double): Float {
            val nx = (px.toFloat() / pw).coerceIn(-0.5f, 1.5f)
            return x + (if (flipH) 1f - nx else nx) * w
        }
        fun my(py: Double): Float {
            val ny = (py.toFloat() / ph).coerceIn(-0.5f, 1.5f)
            return y + (if (flipV) 1f - ny else ny) * h
        }
        val path = Path()
        for (cmd in geom.commands) {
            when (cmd) {
                is CustomPathCmd.MoveTo -> path.moveTo(mx(cmd.x), my(cmd.y))
                is CustomPathCmd.LineTo -> path.lineTo(mx(cmd.x), my(cmd.y))
                is CustomPathCmd.CubicTo -> path.cubicTo(mx(cmd.x1), my(cmd.y1), mx(cmd.x2), my(cmd.y2), mx(cmd.x), my(cmd.y))
                is CustomPathCmd.QuadTo -> path.quadTo(mx(cmd.x1), my(cmd.y1), mx(cmd.x), my(cmd.y))
                CustomPathCmd.Close -> path.close()
            }
        }
        return path
    }

    private fun drawCustomGeometry(
        canvas: Canvas,
        geom: CustomGeometrySpec,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        fill: Paint?,
        stroke: Paint?,
        flipH: Boolean,
        flipV: Boolean
    ) {
        if (fill == null && stroke == null) return
        val path = buildCustomGeometryPath(geom, x, y, w, h, flipH, flipV)
        if (fill != null) canvas.drawPath(path, fill)
        if (stroke != null) canvas.drawPath(path, stroke)
    }

    private fun buildShapeGeometryPath(
        kind: ShapeKind,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        flipH: Boolean = false,
        flipV: Boolean = false,
        cornerRadiusRatio: Float? = null
    ): Path {
        val path = Path()
        when (kind) {
            ShapeKind.RECTANGLE, ShapeKind.TEXT_BOX, ShapeKind.CALLOUT_RECT, ShapeKind.FLOW_PROCESS -> {
                path.addRect(x, y, x + w, y + h, Path.Direction.CW)
            }
            ShapeKind.ROUNDED_RECT, ShapeKind.ROUND_2_RECT -> {
                val r = if (cornerRadiusRatio != null) {
                    minOf(w, h) * cornerRadiusRatio.coerceIn(0f, 0.5f)
                } else {
                    (minOf(w, h) * 0.16667f).coerceAtMost(14f)
                }
                path.addRoundRect(RectF(x, y, x + w, y + h), r, r, Path.Direction.CW)
            }
            ShapeKind.SNIP_RECT, ShapeKind.SNIP_2_RECT -> {
                val c = minOf(w, h) * 0.2f
                path.moveTo(x + c, y)
                path.lineTo(x + w - c, y)
                path.lineTo(x + w, y + c)
                path.lineTo(x + w, y + h)
                path.lineTo(x, y + h)
                path.lineTo(x, y + c)
                path.close()
            }
            ShapeKind.ELLIPSE, ShapeKind.DONUT, ShapeKind.ARC -> {
                path.addOval(RectF(x, y, x + w, y + h), Path.Direction.CW)
            }
            ShapeKind.TEARDROP -> {
                path.addOval(RectF(x, y, x + w, y + h), Path.Direction.CW)
            }
            ShapeKind.TRIANGLE -> {
                path.moveTo(x + w / 2f, y)
                path.lineTo(x + w, y + h)
                path.lineTo(x, y + h)
                path.close()
            }
            ShapeKind.RIGHT_TRIANGLE -> {
                path.moveTo(x, y)
                path.lineTo(x + w, y + h)
                path.lineTo(x, y + h)
                path.close()
            }
            ShapeKind.DIAMOND -> {
                path.moveTo(x + w / 2f, y)
                path.lineTo(x + w, y + h / 2f)
                path.lineTo(x + w / 2f, y + h)
                path.lineTo(x, y + h / 2f)
                path.close()
            }
            ShapeKind.PARALLELOGRAM -> {
                val skew = w * 0.18f
                path.moveTo(x + skew, y)
                path.lineTo(x + w, y)
                path.lineTo(x + w - skew, y + h)
                path.lineTo(x, y + h)
                path.close()
            }
            ShapeKind.TRAPEZOID -> {
                val inset = w * 0.18f
                path.moveTo(x + inset, y)
                path.lineTo(x + w - inset, y)
                path.lineTo(x + w, y + h)
                path.lineTo(x, y + h)
                path.close()
            }
            ShapeKind.CHEVRON -> {
                val tip = w * 0.2f
                path.moveTo(x, y)
                path.lineTo(x + w - tip, y)
                path.lineTo(x + w, y + h / 2f)
                path.lineTo(x + w - tip, y + h)
                path.lineTo(x, y + h)
                path.lineTo(x + tip, y + h / 2f)
                path.close()
            }
            ShapeKind.HOME_PLATE -> {
                val tip = w * 0.2f
                path.moveTo(x, y)
                path.lineTo(x + w - tip, y)
                path.lineTo(x + w, y + h / 2f)
                path.lineTo(x + w - tip, y + h)
                path.lineTo(x, y + h)
                path.close()
            }
            ShapeKind.PENTAGON -> polygonPath(path, x, y, w, h, 5)
            ShapeKind.HEXAGON -> polygonPath(path, x, y, w, h, 6)
            ShapeKind.STAR_5 -> starPath(path, x, y, w, h, 5)
            ShapeKind.ARROW_RIGHT -> {
                path.moveTo(x, y + h * 0.25f)
                path.lineTo(x + w * 0.65f, y + h * 0.25f)
                path.lineTo(x + w * 0.65f, y)
                path.lineTo(x + w, y + h / 2f)
                path.lineTo(x + w * 0.65f, y + h)
                path.lineTo(x + w * 0.65f, y + h * 0.75f)
                path.lineTo(x, y + h * 0.75f)
                path.close()
            }
            ShapeKind.ARROW_LEFT -> {
                path.moveTo(x + w, y + h * 0.25f)
                path.lineTo(x + w * 0.35f, y + h * 0.25f)
                path.lineTo(x + w * 0.35f, y)
                path.lineTo(x, y + h / 2f)
                path.lineTo(x + w * 0.35f, y + h)
                path.lineTo(x + w * 0.35f, y + h * 0.75f)
                path.lineTo(x + w, y + h * 0.75f)
                path.close()
            }
            ShapeKind.UP_ARROW -> {
                path.moveTo(x + w / 2f, y)
                path.lineTo(x + w, y + h * 0.35f)
                path.lineTo(x + w * 0.75f, y + h * 0.35f)
                path.lineTo(x + w * 0.75f, y + h)
                path.lineTo(x + w * 0.25f, y + h)
                path.lineTo(x + w * 0.25f, y + h * 0.35f)
                path.lineTo(x, y + h * 0.35f)
                path.close()
            }
            ShapeKind.DOWN_ARROW -> {
                path.moveTo(x + w * 0.25f, y)
                path.lineTo(x + w * 0.75f, y)
                path.lineTo(x + w * 0.75f, y + h * 0.65f)
                path.lineTo(x + w, y + h * 0.65f)
                path.lineTo(x + w / 2f, y + h)
                path.lineTo(x, y + h * 0.65f)
                path.lineTo(x + w * 0.25f, y + h * 0.65f)
                path.close()
            }
            ShapeKind.LINE, ShapeKind.STRAIGHT_CONNECTOR -> {
                when {
                    h > w * 2.5f -> {
                        val mx = x + w / 2f
                        path.moveTo(mx, y)
                        path.lineTo(mx, y + h)
                    }
                    w > h * 2.5f -> {
                        val my = y + h / 2f
                        path.moveTo(x, my)
                        path.lineTo(x + w, my)
                    }
                    else -> {
                        val x1 = if (flipH) x + w else x
                        val y1 = if (flipV) y + h else y
                        val x2 = if (flipH) x else x + w
                        val y2 = if (flipV) y else y + h
                        path.moveTo(x1, y1)
                        path.lineTo(x2, y2)
                    }
                }
            }
        }
        return path
    }

    private fun drawShapeGeometry(
        canvas: Canvas,
        kind: ShapeKind,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        fill: Paint?,
        stroke: Paint?,
        flipH: Boolean = false,
        flipV: Boolean = false,
        cornerRadiusRatio: Float? = null
    ) {
        if (fill == null && stroke == null) return
        val path = buildShapeGeometryPath(kind, x, y, w, h, flipH, flipV, cornerRadiusRatio)
        if (fill != null && kind != ShapeKind.LINE && kind != ShapeKind.STRAIGHT_CONNECTOR && kind != ShapeKind.ARC) {
            canvas.drawPath(path, fill)
        }
        if (stroke != null) canvas.drawPath(path, stroke)
    }

    private fun polygonPath(path: Path, x: Float, y: Float, w: Float, h: Float, sides: Int) {
        val cx = x + w / 2f
        val cy = y + h / 2f
        val rx = w / 2f
        val ry = h / 2f
        for (i in 0 until sides) {
            val ang = Math.toRadians(-90.0 + (360.0 / sides) * i)
            val px = cx + (rx * cos(ang)).toFloat()
            val py = cy + (ry * sin(ang)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
    }

    private fun starPath(path: Path, x: Float, y: Float, w: Float, h: Float, points: Int) {
        val cx = x + w / 2f
        val cy = y + h / 2f
        val rxOuter = w / 2f
        val ryOuter = h / 2f
        val rxInner = rxOuter * 0.42f
        val ryInner = ryOuter * 0.42f
        for (i in 0 until points * 2) {
            val ang = Math.toRadians(-90.0 + (180.0 / points) * i)
            val rx = if (i % 2 == 0) rxOuter else rxInner
            val ry = if (i % 2 == 0) ryOuter else ryInner
            val px = cx + (rx * cos(ang)).toFloat()
            val py = cy + (ry * sin(ang)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
    }

    private data class WrappedSpan(
        val text: String,
        val run: TextRunSpec,
        val width: Float,
        val paraIndex: Int = 0,
        val charStart: Int = 0
    )
    private data class WrappedLine(
        val spans: List<WrappedSpan>,
        val totalWidth: Float,
        val heightPt: Float,
        val ascentPt: Float,
        val alignment: TextAlignMode,
        val leftIndentPt: Float = 0f,
        val bulletText: String? = null,
        val bulletRun: TextRunSpec? = null,
        val bulletXOffsetPt: Float = 0f,
        val spaceBeforePt: Float = 0f,
        val spaceAfterPt: Float = 0f
    )

    private fun drawShapeText(
        canvas: Canvas,
        el: SlideElement.ShapeElement,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        slideSetup: PageSetupSpec,
        textSelection: SlideTextSelection? = null,
        textSink: SlideTextLayoutCache? = null,
        rotationDeg: Float = 0f,
        pivotX: Float = 0f,
        pivotY: Float = 0f
    ) {
        if (el.paragraphs.isEmpty()) return
        val availW = (w - el.insetLeftPt - el.insetRightPt).coerceAtLeast(16f)
        val availH = (h - el.insetTopPt - el.insetBottomPt).coerceAtLeast(10f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val maxBaseFontPt = el.paragraphs.flatMap { it.runs }.maxOfOrNull { it.fontSizePt } ?: 14f

        drawRichParagraphBlock(
            canvas = canvas,
            paragraphs = el.paragraphs,
            paint = paint,
            boxX = x,
            boxY = y,
            boxW = w,
            boxH = h,
            insetL = el.insetLeftPt,
            insetT = el.insetTopPt,
            insetR = el.insetRightPt,
            insetB = el.insetBottomPt,
            availW = availW,
            availH = availH,
            verticalAnchor = el.verticalAnchor,
            initialScale = el.fontScalePct.coerceIn(0.4f, 1.0f),
            allowShrinkToFit = !el.expandShapeToFitText && !el.isTextBox && el.autoFitFont,
            allowEmergencyShrink = !el.expandShapeToFitText && !el.isTextBox,
            allowWrapOverflowShrink = !el.expandShapeToFitText && availH >= maxBaseFontPt * 1.05f,
            isTableCell = false,
            noTextWrap = el.noTextWrap,
            clipToBox = !(el.expandShapeToFitText || el.isTextBox),
            slideSetup = slideSetup,
            textSink = textSink,
            blockKey = el.id,
            elementId = el.id,
            textSelection = textSelection,
            rotationDeg = rotationDeg,
            pivotX = pivotX,
            pivotY = pivotY
        )
    }

    private fun drawRichParagraphBlock(
        canvas: Canvas,
        paragraphs: List<SlideTextParagraph>,
        paint: Paint,
        boxX: Float,
        boxY: Float,
        boxW: Float,
        boxH: Float,
        insetL: Float,
        insetT: Float,
        insetR: Float,
        insetB: Float,
        availW: Float,
        availH: Float,
        verticalAnchor: TextVerticalAnchor,
        initialScale: Float,
        allowShrinkToFit: Boolean,
        allowEmergencyShrink: Boolean = false,
        allowWrapOverflowShrink: Boolean = false,
        isTableCell: Boolean,
        noTextWrap: Boolean,
        clipToBox: Boolean,
        slideSetup: PageSetupSpec?,
        textSink: SlideTextLayoutCache? = null,
        blockKey: String? = null,
        elementId: String? = null,
        textSelection: SlideTextSelection? = null,
        rotationDeg: Float = 0f,
        pivotX: Float = 0f,
        pivotY: Float = 0f
    ) {
        if (textSink != null && blockKey != null && elementId != null) {
            textSink.registerBlock(SlideSelectableBlock(blockKey, elementId, paragraphs, rotationDeg, pivotX, pivotY))
        }
        val selPaint = if (textSelection != null && blockKey != null && textSelection.blockKey == blockKey) {
            Paint().apply { color = TextSelectionPainter.HIGHLIGHT_ARGB; style = Paint.Style.FILL }
        } else null
        val selOrdered = textSelection?.ordered()
        fun configureRunPaint(run: TextRunSpec, scale: Float) {
            SlideTypography.configurePaint(
                paint = paint,
                fontFamily = run.fontFamily,
                fontSizePt = (run.fontSizePt * scale).coerceAtLeast(5.5f),
                bold = run.bold,
                italic = run.italic,
                underline = run.underline,
                colorArgb = run.colorArgb
            )
        }

        fun layoutWithScale(scale: Float, lineMultScale: Float = 1f): List<WrappedLine> {
            val lines = mutableListOf<WrappedLine>()
            val lastIdx = paragraphs.lastIndex

            paragraphs.forEachIndexed { pIdx, p ->
                val spBefore = if (pIdx > 0) p.spaceBeforePt * scale else 0f
                val spAfter = if (pIdx < lastIdx) p.spaceAfterPt * scale else 0f

                if (p.isSpacerOnly) {
                    val spSz = (p.runs.firstOrNull()?.fontSizePt ?: 14f) * scale
                    lines.add(
                        WrappedLine(
                            spans = emptyList(),
                            totalWidth = 0f,
                            heightPt = spSz * 0.85f,
                            ascentPt = spSz * 0.68f,
                            alignment = p.alignment,
                            spaceBeforePt = spBefore,
                            spaceAfterPt = spAfter
                        )
                    )
                    return@forEachIndexed
                }

                val firstRun = p.runs.firstOrNull() ?: TextRunSpec("")
                val bulletRun = if (p.bulleted) {
                    firstRun.copy(
                        text = p.bulletChar,
                        fontSizePt = firstRun.fontSizePt * p.bulletSizePct.coerceIn(0.5f, 1.5f),
                        colorArgb = p.bulletColorArgb ?: firstRun.colorArgb,
                        underline = false
                    )
                } else null

                val bulletAdvancePt = if (bulletRun != null) {
                    configureRunPaint(bulletRun, scale)
                    paint.measureText("${p.bulletChar} ")
                } else 0f

                val rawMarL = (p.marginLeftPt * scale).coerceIn(0f, availW * 0.45f)
                val rawFirstX = (p.marginLeftPt + p.firstLineIndentPt) * scale
                val bulletXOff: Float
                val firstLineTextLeft: Float
                val contLineTextLeft: Float

                if (p.bulleted) {
                    bulletXOff = rawFirstX.coerceAtLeast(0f)
                    val minAfterBullet = bulletXOff + bulletAdvancePt
                    firstLineTextLeft = max(rawMarL, minAfterBullet).coerceAtMost(availW * 0.55f)
                    contLineTextLeft = if (rawMarL > 1f) {
                        max(rawMarL, minAfterBullet).coerceAtMost(availW * 0.55f)
                    } else {
                        minAfterBullet.coerceAtMost(availW * 0.55f)
                    }
                } else {
                    bulletXOff = 0f
                    firstLineTextLeft = rawFirstX.coerceIn(0f, availW * 0.45f)
                    contLineTextLeft = rawMarL
                }

                val pLines = mutableListOf<WrappedLine>()
                val currentLine = mutableListOf<WrappedSpan>()
                var curW = 0f

                fun currentLineIndent(): Float = if (pLines.isEmpty()) firstLineTextLeft else contLineTextLeft
                fun currentLineAvailW(): Float = (availW - currentLineIndent()).coerceAtLeast(12f)

                val lineMult = ((if (isTableCell) min(p.lineSpacingMult, 1.15f) else p.lineSpacingMult) * lineMultScale)
                    .coerceIn(0.95f, 2.2f)

                fun flushLine() {
                    val maxFont = currentLine.maxOfOrNull { it.run.fontSizePt * scale } ?: (firstRun.fontSizePt * scale)
                    val maxH = maxFont * lineMult
                    val maxAsc = maxFont * 0.88f
                    val isFirstOfP = pLines.isEmpty()
                    pLines.add(
                        WrappedLine(
                            spans = currentLine.toList(),
                            totalWidth = curW,
                            heightPt = maxH,
                            ascentPt = maxAsc,
                            alignment = p.alignment,
                            leftIndentPt = if (isFirstOfP) firstLineTextLeft else contLineTextLeft,
                            bulletText = if (isFirstOfP && p.bulleted) p.bulletChar else null,
                            bulletRun = if (isFirstOfP) bulletRun else null,
                            bulletXOffsetPt = bulletXOff,
                            spaceBeforePt = if (isFirstOfP) spBefore else 0f,
                            spaceAfterPt = 0f
                        )
                    )
                    currentLine.clear()
                    curW = 0f
                }

                var runOffset = 0
                for (run in p.runs) {
                    configureRunPaint(run, scale)
                    val subLines = run.text.split('\n')
                    subLines.forEachIndexed { lineIdx, sub ->
                        if (lineIdx > 0) {
                            flushLine()
                            runOffset += 1
                        }
                        if (noTextWrap) {
                            val pw = paint.measureText(sub)
                            currentLine.add(WrappedSpan(sub, run, pw, pIdx, runOffset))
                            curW += pw
                        } else {
                            val parts = sub.split(Regex("(?<= )"))
                            var partOffset = 0
                            for (part in parts) {
                                if (part.isEmpty()) continue
                                val pw = paint.measureText(part)
                                val lineAvail = currentLineAvailW()
                                if (currentLine.isNotEmpty() && curW + pw > lineAvail && part.trim().isNotEmpty()) {
                                    flushLine()
                                }
                                val activeAvail = currentLineAvailW()
                                if (pw > activeAvail && part.trim().length > 1) {
                                    var offset = 0
                                    while (offset < part.length) {
                                        var end = offset + 1
                                        while (end <= part.length && paint.measureText(part.substring(offset, end)) <= currentLineAvailW()) {
                                            end++
                                        }
                                        val fitEnd = (end - 1).coerceAtLeast(offset + 1)
                                        val slice = part.substring(offset, fitEnd)
                                        val sw = paint.measureText(slice)
                                        if (currentLine.isNotEmpty() && curW + sw > currentLineAvailW()) flushLine()
                                        currentLine.add(WrappedSpan(slice, run, sw, pIdx, runOffset + partOffset + offset))
                                        curW += sw
                                        offset = fitEnd
                                    }
                                } else {
                                    currentLine.add(WrappedSpan(part, run, pw, pIdx, runOffset + partOffset))
                                    curW += pw
                                }
                                partOffset += part.length
                            }
                        }
                        runOffset += sub.length
                    }
                }
                flushLine()
                if (pLines.isNotEmpty() && spAfter > 0f) {
                    val last = pLines.last()
                    pLines[pLines.lastIndex] = last.copy(spaceAfterPt = spAfter)
                }
                lines.addAll(pLines)
            }
            return lines
        }

        fun totalBlockHeight(lines: List<WrappedLine>): Float =
            lines.sumOf { (it.spaceBeforePt + it.heightPt + it.spaceAfterPt).toDouble() }.toFloat()

        var scale = initialScale
        var wrappedLines = layoutWithScale(scale)
        var totalTextH = totalBlockHeight(wrappedLines)

        // Calibri->Android glyph width compensation for non-auto-expanding shapes/textboxes:
        // When wider system sans-serif glyphs wrap N-line Calibri text into N+1 lines that overflow
        // the author's explicit box height, step down gently (94%..80%) to restore the intended line count.
        if (allowWrapOverflowShrink && wrappedLines.size >= 2 && totalTextH > availH * 1.04f) {
            for (cand in floatArrayOf(0.94f, 0.90f, 0.86f, 0.82f, 0.78f)) {
                val trial = layoutWithScale(initialScale * cand)
                val trialH = totalBlockHeight(trial)
                if (trialH <= availH * 1.03f) {
                    scale = initialScale * cand
                    wrappedLines = trial
                    totalTextH = trialH
                    break
                }
            }
        }

        // Calibri->Android glyph width compensation in tight single-row table cells:
        // If a single-paragraph cell without explicit newlines wrapped onto 2 lines only because
        // Android's system sans-serif is ~8-12% wider than Calibri, and 2 lines overflow the row height,
        // try a gentle 0.86..0.95 scale first so the label stays on 1 crisp centered line as in PowerPoint.
        if (isTableCell && paragraphs.size == 1 && !paragraphs[0].fullText().contains('\n') &&
            wrappedLines.size == 2 && totalTextH > availH
        ) {
            for (cand in floatArrayOf(0.93f, 0.88f, 0.84f)) {
                val trial = layoutWithScale(scale * cand)
                if (trial.size == 1) {
                    scale *= cand
                    wrappedLines = trial
                    totalTextH = totalBlockHeight(wrappedLines)
                    break
                }
            }
        }

        val shouldShrink = allowShrinkToFit || (allowEmergencyShrink && totalTextH > availH * 1.15f)
        if (shouldShrink && totalTextH > availH) {
            val minScale = if (isTableCell) 0.64f else 0.50f
            var attempts = 0
            while (totalTextH > availH && scale > minScale && attempts < 6) {
                val ratio = (availH / totalTextH).coerceIn(0.72f, 0.94f)
                scale = (scale * ratio).coerceAtLeast(minScale)
                val lmScale = if (isTableCell && attempts >= 2) 0.92f else 1f
                wrappedLines = layoutWithScale(scale, lmScale)
                totalTextH = totalBlockHeight(wrappedLines)
                attempts++
            }
        }

        var curY = when (verticalAnchor) {
            TextVerticalAnchor.TOP -> boxY + insetT
            TextVerticalAnchor.MIDDLE -> boxY + insetT + ((availH - totalTextH).coerceAtLeast(0f)) / 2f
            TextVerticalAnchor.BOTTOM -> (boxY + boxH - insetB - totalTextH).coerceAtLeast(boxY + 1f)
        }

        canvas.save()
        if (!clipToBox && slideSetup != null) {
            canvas.clipRect(-8f, -8f, slideSetup.widthPt.toFloat() + 8f, slideSetup.heightPt.toFloat() + 8f)
        } else {
            val pad = if (isTableCell) 0.5f else 2f
            canvas.clipRect(boxX - pad, boxY - pad, boxX + boxW + pad, boxY + boxH + pad)
        }

        for (line in wrappedLines) {
            curY += line.spaceBeforePt
            val lineTopY = curY
            val baselineY = curY + line.ascentPt

            if (line.bulletText != null && line.bulletRun != null) {
                configureRunPaint(line.bulletRun, scale)
                paint.textAlign = Paint.Align.LEFT
                canvas.drawText(line.bulletText, boxX + insetL + line.bulletXOffsetPt, baselineY, paint)
            }

            val lineAvail = (availW - line.leftIndentPt).coerceAtLeast(8f)
            var curX = when (line.alignment) {
                TextAlignMode.LEFT, TextAlignMode.JUSTIFY -> boxX + insetL + line.leftIndentPt
                TextAlignMode.CENTER -> boxX + insetL + line.leftIndentPt + ((lineAvail - line.totalWidth).coerceAtLeast(0f)) / 2f
                TextAlignMode.RIGHT -> boxX + boxW - insetR - line.totalWidth
            }
            for (span in line.spans) {
                if (selPaint != null && selOrdered != null && span.text.isNotEmpty() &&
                    span.paraIndex in selOrdered.anchorPara..selOrdered.focusPara
                ) {
                    val selS = if (span.paraIndex == selOrdered.anchorPara) selOrdered.anchorChar else 0
                    val selE = if (span.paraIndex == selOrdered.focusPara) selOrdered.focusChar else Int.MAX_VALUE
                    val spanEnd = span.charStart + span.text.length
                    val a = max(span.charStart, selS)
                    val b = min(spanEnd, selE)
                    if (b > a) {
                        val denom = span.text.length.coerceAtLeast(1).toFloat()
                        val x1 = curX + span.width * ((a - span.charStart).toFloat() / denom).coerceIn(0f, 1f)
                        val x2 = curX + span.width * ((b - span.charStart).toFloat() / denom).coerceIn(0f, 1f)
                        canvas.drawRect(x1, lineTopY, max(x1, x2), lineTopY + line.heightPt, selPaint)
                    }
                }
                configureRunPaint(span.run, scale)
                paint.textAlign = Paint.Align.LEFT
                canvas.drawText(span.text, curX, baselineY, paint)
                if (textSink != null && blockKey != null) {
                    textSink.addSpan(
                        SlideSelectableSpan(
                            blockKey = blockKey,
                            paraIndex = span.paraIndex,
                            charStart = span.charStart,
                            text = span.text,
                            xPt = curX,
                            lineTopPt = lineTopY,
                            lineHeightPt = line.heightPt,
                            widthPt = span.width
                        )
                    )
                }
                curX += span.width
            }
            curY += line.heightPt + line.spaceAfterPt
        }
        canvas.restore()
    }
}

@Composable
fun SlideCanvas(
    slide: SlideModel,
    slideSetup: PageSetupSpec,
    selectedElementId: String?,
    isEditMode: Boolean = false,
    pxPerPt: Float,
    panOffset: Offset,
    onSelectElement: (String?) -> Unit,
    onDoubleTapElement: (String) -> Unit,
    onDragSelected: (Double, Double) -> Unit,
    modifier: Modifier = Modifier,
    textSelection: SlideTextSelection? = null,
    textLayoutCache: SlideTextLayoutCache? = null,
    onStartTextSelection: (SlideTextSelection) -> Unit = { },
    onDragTextSelection: (SlideTextSelection) -> Unit = { }
) {
    val cache = textLayoutCache ?: remember { SlideTextLayoutCache() }
    val currentSlide by rememberUpdatedState(slide)
    val currentSlideSetup by rememberUpdatedState(slideSetup)
    val currentPxPerPt by rememberUpdatedState(pxPerPt)
    val currentPanOffset by rememberUpdatedState(panOffset)
    val currentIsEditMode by rememberUpdatedState(isEditMode)
    val currentSelection by rememberUpdatedState(textSelection)
    val currentCache by rememberUpdatedState(cache)
    val currentOnSelectElement by rememberUpdatedState(onSelectElement)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTapElement)
    val currentOnDragSelected by rememberUpdatedState(onDragSelected)
    val currentOnStartTextSel by rememberUpdatedState(onStartTextSelection)
    val currentOnDragTextSel by rememberUpdatedState(onDragTextSelection)

    fun startTextSelectionAt(tap: Offset, vw: Float, vh: Float) {
        val setup = currentSlideSetup
        val pageW = setup.widthPt.toFloat()
        val pageH = setup.heightPt.toFloat()
        val left = (vw - pageW * currentPxPerPt) / 2f + currentPanOffset.x
        val top = (vh - pageH * currentPxPerPt) / 2f + currentPanOffset.y
        val pt = Offset((tap.x - left) / currentPxPerPt, (tap.y - top) / currentPxPerPt)
        val sel = currentCache.wordSelectionAt(pt) ?: return
        currentOnStartTextSel(sel)
    }

    ComposeCanvas(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isEditMode) {
                    Modifier.pointerInput(slide, slideSetup, pxPerPt, panOffset) {
                        detectTapGestures(
                            onTap = { tap ->
                                val hit = hitTestSlide(slide, slideSetup, tap.x, tap.y, size.width.toFloat(), size.height.toFloat(), pxPerPt, panOffset)
                                onSelectElement(hit?.id)
                            },
                            onDoubleTap = { tap ->
                                val hit = hitTestSlide(slide, slideSetup, tap.x, tap.y, size.width.toFloat(), size.height.toFloat(), pxPerPt, panOffset)
                                if (hit != null) onDoubleTapElement(hit.id)
                            },
                            onLongPress = { tap ->
                                startTextSelectionAt(tap, size.width.toFloat(), size.height.toFloat())
                            }
                        )
                    }
                } else {
                    Modifier.pointerInput(Unit) {
                        detectLongPressOnly { tap ->
                            startTextSelectionAt(tap, size.width.toFloat(), size.height.toFloat())
                        }
                    }
                }
            )
            .then(
                if (isEditMode && selectedElementId != null && textSelection == null) {
                    Modifier.pointerInput(selectedElementId, pxPerPt) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onDragSelected((dragAmount.x / pxPerPt).toDouble(), (dragAmount.y / pxPerPt).toDouble())
                        }
                    }
                } else Modifier
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val sel = currentSelection?.takeIf { !it.isEmpty() } ?: return@awaitEachGesture
                    val setup = currentSlideSetup
                    val pageW = setup.widthPt.toFloat()
                    val pageH = setup.heightPt.toFloat()
                    val vw = size.width.toFloat()
                    val vh = size.height.toFloat()
                    val left = (vw - pageW * currentPxPerPt) / 2f + currentPanOffset.x
                    val top = (vh - pageH * currentPxPerPt) / 2f + currentPanOffset.y
                    val os = sel.ordered()
                    val startLocal = currentCache.endpointPt(os.blockKey, os.anchorPara, os.anchorChar)
                    val endLocal = currentCache.endpointPt(os.blockKey, os.focusPara, os.focusChar)
                    val startAnchor = startLocal?.let { Offset(left + it.x * currentPxPerPt, top + it.y * currentPxPerPt) }
                    val endAnchor = endLocal?.let { Offset(left + it.x * currentPxPerPt, top + it.y * currentPxPerPt) }
                    val radiusPx = 9.dp.toPx()
                    val hitStart = startAnchor != null && TextSelectionPainter.isHandleHit(down.position, startAnchor, radiusPx, -1)
                    val hitEnd = endAnchor != null && TextSelectionPainter.isHandleHit(down.position, endAnchor, radiusPx, 1)
                    if (!hitStart && !hitEnd) return@awaitEachGesture
                    val grabbedStart = if (hitStart && hitEnd) {
                        (down.position - startAnchor!!).getDistance() <= (down.position - endAnchor!!).getDistance()
                    } else hitStart
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        val pt = Offset((change.position.x - left) / currentPxPerPt, (change.position.y - top) / currentPxPerPt)
                        val hitPos = currentCache.charPositionInBlock(os.blockKey, pt) ?: continue
                        if (grabbedStart) {
                            currentOnDragTextSel(SlideTextSelection(os.blockKey, hitPos.first, hitPos.second, os.focusPara, os.focusChar))
                        } else {
                            currentOnDragTextSel(SlideTextSelection(os.blockKey, os.anchorPara, os.anchorChar, hitPos.first, hitPos.second))
                        }
                    }
                }
            }
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        val pageW = slideSetup.widthPt.toFloat()
        val pageH = slideSetup.heightPt.toFloat()
        val leftOffsetPx = (size.width - pageW * pxPerPt) / 2f + panOffset.x
        val topOffsetPx = (size.height - pageH * pxPerPt) / 2f + panOffset.y

        canvas.save()
        canvas.translate(leftOffsetPx, topOffsetPx)
        canvas.scale(pxPerPt, pxPerPt)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawRect(5f, 5f, pageW + 5f, pageH + 5f, shadowPaint)
        cache.reset()
        SlidePdfRenderer.drawSlide(canvas, slide, slideSetup, selectedElementId, textSelection, cache)

        canvas.restore()

        val orderedSel = textSelection?.ordered()?.takeIf { !it.isEmpty() }
        if (orderedSel != null) {
            val radiusPx = 9.dp.toPx()
            val s = cache.endpointPt(orderedSel.blockKey, orderedSel.anchorPara, orderedSel.anchorChar)
            val e = cache.endpointPt(orderedSel.blockKey, orderedSel.focusPara, orderedSel.focusChar)
            if (s != null) {
                val anchor = Offset(leftOffsetPx + s.x * pxPerPt, topOffsetPx + s.y * pxPerPt)
                TextSelectionPainter.drawHandle(canvas, anchor, radiusPx, stemDirection = -1)
            }
            if (e != null) {
                val anchor = Offset(leftOffsetPx + e.x * pxPerPt, topOffsetPx + e.y * pxPerPt)
                TextSelectionPainter.drawHandle(canvas, anchor, radiusPx, stemDirection = 1)
            }
        }
    }
}

private fun hitTestSlide(
    slide: SlideModel,
    slideSetup: PageSetupSpec,
    tapX: Float,
    tapY: Float,
    viewportW: Float,
    viewportH: Float,
    pxPerPt: Float,
    panOffset: Offset
): SlideElement? {
    val pageW = slideSetup.widthPt.toFloat()
    val pageH = slideSetup.heightPt.toFloat()
    val leftOffsetPx = (viewportW - pageW * pxPerPt) / 2f + panOffset.x
    val topOffsetPx = (viewportH - pageH * pxPerPt) / 2f + panOffset.y

    val ptX = (tapX - leftOffsetPx) / pxPerPt
    val ptY = (tapY - topOffsetPx) / pxPerPt

    for (el in slide.elements.asReversed()) {
        if (el is SlideElement.ShapeElement && el.isMasterDecorative) continue
        if (el is SlideElement.ImageElement && el.isMasterDecorative) continue
        if (ptX >= el.xPt && ptX <= el.xPt + el.widthPt &&
            ptY >= el.yPt && ptY <= el.yPt + el.heightPt
        ) {
            return el
        }
    }
    return null
}
