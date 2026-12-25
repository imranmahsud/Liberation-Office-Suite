package com.liberation.office.presenter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.liberation.office.core.DocumentBitmapCache
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import kotlin.math.cos
import kotlin.math.sin

object SlidePdfRenderer {

    fun drawSlide(
        canvas: Canvas,
        slide: SlideModel,
        slideSetup: PageSetupSpec,
        selectedElementId: String? = null
    ) {
        val w = slideSetup.widthPt.toFloat()
        val h = slideSetup.heightPt.toFloat()

        // Background
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        when (val bg = slide.background) {
            is SlideBackgroundSpec.Solid -> {
                bgPaint.color = bg.colorArgb
                canvas.drawRect(0f, 0f, w, h, bgPaint)
            }
            is SlideBackgroundSpec.LinearGradient -> {
                bgPaint.shader = LinearGradient(0f, 0f, w, h, bg.startArgb, bg.endArgb, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, bgPaint)
            }
            is SlideBackgroundSpec.Image -> {
                bgPaint.color = Color.WHITE
                canvas.drawRect(0f, 0f, w, h, bgPaint)
                val bmp = DocumentBitmapCache.getOrDecode(bg.imageSource)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, RectF(0f, 0f, w, h), null)
                }
            }
        }

        for (el in slide.elements) {
            drawElement(canvas, el, el.id == selectedElementId)
        }
    }

    private fun drawElement(canvas: Canvas, el: SlideElement, isSelected: Boolean) {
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
                val fillPaint = el.fillColorArgb?.let { c ->
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; style = Paint.Style.FILL }
                }
                val strokePaint = el.strokeColorArgb?.let { c ->
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = c
                        style = Paint.Style.STROKE
                        strokeWidth = el.strokeWidthPt
                    }
                }
                drawShapeGeometry(canvas, el.shapeKind, x, y, w, h, fillPaint, strokePaint)
                drawShapeText(canvas, el, x, y, w, h)
            }
            is SlideElement.ImageElement -> {
                val bmp = el.imageSource?.let { DocumentBitmapCache.getOrDecode(it) }
                    ?: if (el.imageBytes.isNotEmpty()) DocumentBitmapCache.getOrDecodeBytes(el.imageBytes) else null
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, RectF(x, y, x + w, y + h), null)
                }
            }
            is SlideElement.TableElement -> {
                val rows = el.rows.size.coerceAtLeast(1)
                val cols = el.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                val rawColWidths = if (el.colWidthsPt.size == cols) el.colWidthsPt else List(cols) { w.toDouble() / cols }
                val totalColW = rawColWidths.sum().toFloat().coerceAtLeast(1f)
                val colScale = w / totalColW
                val rh = h / rows

                val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(255, 148, 163, 184)
                    style = Paint.Style.STROKE
                    strokeWidth = 0.8f
                }
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 11f
                    textAlign = Paint.Align.LEFT
                }
                for (r in 0 until rows) {
                    var cx = x
                    val cy = y + r * rh
                    for (c in 0 until cols) {
                        val cw = rawColWidths[c].toFloat() * colScale
                        val explicitFill = el.cellFills.getOrNull(r)?.getOrNull(c)
                        cellPaint.color = explicitFill ?: if (r == 0) el.headerFillArgb else el.cellFillArgb
                        canvas.drawRect(cx, cy, cx + cw, cy + rh, cellPaint)
                        canvas.drawRect(cx, cy, cx + cw, cy + rh, borderPaint)
                        val isDarkBg = (Color.red(cellPaint.color) * 299 + Color.green(cellPaint.color) * 587 + Color.blue(cellPaint.color) * 114) / 1000 < 128
                        textPaint.color = if (isDarkBg) Color.WHITE else Color.rgb(15, 23, 42)
                        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, if (r == 0) Typeface.BOLD else Typeface.NORMAL)
                        val txt = el.rows.getOrNull(r)?.getOrNull(c).orEmpty()
                        canvas.save()
                        canvas.clipRect(cx + 3f, cy + 2f, cx + cw - 3f, cy + rh - 2f)
                        val wrapped = wrapPlainText(txt, textPaint, (cw - 8f).coerceAtLeast(16f))
                        var ty = cy + 12f
                        for (line in wrapped) {
                            if (ty > cy + rh - 2f) break
                            canvas.drawText(line, cx + 4f, ty, textPaint)
                            ty += 12.5f
                        }
                        canvas.restore()
                        cx += cw
                    }
                }
            }
        }

        if (isSelected) {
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
        }

        canvas.restore()
    }

    private fun wrapPlainText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        for (rawLine in text.split('\n')) {
            val words = rawLine.split(' ')
            val sb = StringBuilder()
            for (word in words) {
                val cand = if (sb.isEmpty()) word else "$sb $word"
                if (sb.isNotEmpty() && paint.measureText(cand) > maxWidth) {
                    out.add(sb.toString())
                    sb.setLength(0)
                    sb.append(word)
                } else {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(word)
                }
            }
            out.add(sb.toString())
        }
        return out
    }

    private fun drawShapeGeometry(
        canvas: Canvas,
        kind: ShapeKind,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        fill: Paint?,
        stroke: Paint?
    ) {
        if (fill == null && stroke == null) return
        val path = Path()
        when (kind) {
            ShapeKind.RECTANGLE, ShapeKind.TEXT_BOX, ShapeKind.CALLOUT_RECT -> {
                path.addRect(x, y, x + w, y + h, Path.Direction.CW)
            }
            ShapeKind.ROUNDED_RECT -> {
                path.addRoundRect(RectF(x, y, x + w, y + h), 14f, 14f, Path.Direction.CW)
            }
            ShapeKind.ELLIPSE -> {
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
            ShapeKind.LINE -> {
                path.moveTo(x, y + h / 2f)
                path.lineTo(x + w, y + h / 2f)
            }
        }
        if (fill != null && kind != ShapeKind.LINE) canvas.drawPath(path, fill)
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

    private data class WrappedSpan(val text: String, val run: TextRunSpec, val width: Float)
    private data class WrappedLine(
        val spans: List<WrappedSpan>,
        val totalWidth: Float,
        val heightPt: Float,
        val ascentPt: Float,
        val alignment: TextAlignMode
    )

    private fun drawShapeText(canvas: Canvas, el: SlideElement.ShapeElement, x: Float, y: Float, w: Float, h: Float) {
        if (el.paragraphs.isEmpty()) return
        val availW = (w - el.insetLeftPt - el.insetRightPt).coerceAtLeast(16f)
        val availH = (h - el.insetTopPt - el.insetBottomPt).coerceAtLeast(12f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun configureRunPaint(run: TextRunSpec, scale: Float) {
            paint.color = run.colorArgb
            paint.textSize = (run.fontSizePt * scale).coerceAtLeast(6f)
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
        }

        fun layoutWithScale(scale: Float): List<WrappedLine> {
            val lines = mutableListOf<WrappedLine>()
            for (p in el.paragraphs) {
                val bulletPrefix = if (p.bulleted) "• " else ""
                val runs = if (bulletPrefix.isNotEmpty() && p.runs.isNotEmpty()) {
                    listOf(p.runs.first().copy(text = bulletPrefix + p.runs.first().text)) + p.runs.drop(1)
                } else p.runs

                val currentLine = mutableListOf<WrappedSpan>()
                var curW = 0f

                fun flushLine() {
                    val maxH = (currentLine.maxOfOrNull { it.run.fontSizePt * scale * 1.22f } ?: 14f * scale)
                    val maxAsc = (currentLine.maxOfOrNull { it.run.fontSizePt * scale * 0.92f } ?: 11f * scale)
                    lines.add(WrappedLine(currentLine.toList(), curW, maxH, maxAsc, p.alignment))
                    currentLine.clear()
                    curW = 0f
                }

                for (run in runs) {
                    configureRunPaint(run, scale)
                    val subLines = run.text.split('\n')
                    subLines.forEachIndexed { lineIdx, sub ->
                        if (lineIdx > 0) flushLine()
                        val parts = sub.split(Regex("(?<= )"))
                        for (part in parts) {
                            if (part.isEmpty()) continue
                            val pw = paint.measureText(part)
                            if (currentLine.isNotEmpty() && curW + pw > availW && part.trim().isNotEmpty()) {
                                flushLine()
                            }
                            currentLine.add(WrappedSpan(part, run, pw))
                            curW += pw
                        }
                    }
                }
                flushLine()
            }
            return lines
        }

        var scale = el.fontScalePct.coerceIn(0.4f, 1.0f)
        var wrappedLines = layoutWithScale(scale)
        var totalTextH = wrappedLines.sumOf { it.heightPt.toDouble() }.toFloat()
        if (el.autoFitFont && totalTextH > availH) {
            var attempts = 0
            while (totalTextH > availH && scale > 0.45f && attempts < 5) {
                scale = (scale * (availH / totalTextH).coerceIn(0.65f, 0.95f)).coerceAtLeast(0.45f)
                wrappedLines = layoutWithScale(scale)
                totalTextH = wrappedLines.sumOf { it.heightPt.toDouble() }.toFloat()
                attempts++
            }
        }

        var curY = when (el.verticalAnchor) {
            TextVerticalAnchor.TOP -> y + el.insetTopPt
            TextVerticalAnchor.MIDDLE -> y + el.insetTopPt + ((availH - totalTextH).coerceAtLeast(0f)) / 2f
            TextVerticalAnchor.BOTTOM -> y + h - el.insetBottomPt - totalTextH
        }

        canvas.save()
        canvas.clipRect(x - 1f, y - 1f, x + w + 2f, y + h + 1f)
        for (line in wrappedLines) {
            var curX = when (line.alignment) {
                TextAlignMode.LEFT, TextAlignMode.JUSTIFY -> x + el.insetLeftPt
                TextAlignMode.CENTER -> x + el.insetLeftPt + ((availW - line.totalWidth).coerceAtLeast(0f)) / 2f
                TextAlignMode.RIGHT -> x + w - el.insetRightPt - line.totalWidth
            }
            val baselineY = curY + line.ascentPt
            for (span in line.spans) {
                configureRunPaint(span.run, scale)
                paint.textAlign = Paint.Align.LEFT
                canvas.drawText(span.text, curX, baselineY, paint)
                curX += span.width
            }
            curY += line.heightPt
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
    modifier: Modifier = Modifier
) {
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
                            }
                        )
                    }
                } else Modifier
            )
            .then(
                if (isEditMode && selectedElementId != null) {
                    Modifier.pointerInput(selectedElementId, pxPerPt) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onDragSelected((dragAmount.x / pxPerPt).toDouble(), (dragAmount.y / pxPerPt).toDouble())
                        }
                    }
                } else Modifier
            )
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
        SlidePdfRenderer.drawSlide(canvas, slide, slideSetup, selectedElementId)

        canvas.restore()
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
