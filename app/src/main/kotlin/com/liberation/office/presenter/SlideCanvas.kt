package com.liberation.office.presenter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.roundToInt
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
            drawElement(canvas, el, slideSetup)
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

    private fun drawElement(canvas: Canvas, el: SlideElement, slideSetup: PageSetupSpec) {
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
                    }
                }
                if (el.customGeometry != null) {
                    drawCustomGeometry(canvas, el.customGeometry, x, y, w, h, fillPaint, strokePaint, el.flipH, el.flipV)
                } else {
                    drawShapeGeometry(canvas, el.shapeKind, x, y, w, h, fillPaint, strokePaint, el.flipH, el.flipV)
                }
                drawShapeText(canvas, el, x, y, w, h, slideSetup)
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
                            canvas.drawRect(cx, cy, cx + mergedW, cy + mergedH, borderPaint)

                            val isDarkBg = (Color.red(cellPaint.color) * 299 + Color.green(cellPaint.color) * 587 + Color.blue(cellPaint.color) * 114) / 1000 < 128
                            val explicitTxtColor = el.cellTextColors.getOrNull(r)?.getOrNull(c)
                            textPaint.color = explicitTxtColor ?: if (isDarkBg) Color.WHITE else Color.rgb(15, 23, 42)
                            val explicitBold = el.cellTextBold.getOrNull(r)?.getOrNull(c) ?: (r == 0)
                            textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, if (explicitBold) Typeface.BOLD else Typeface.NORMAL)
                            textPaint.textSize = (el.cellFontSizesPt.getOrNull(r)?.getOrNull(c) ?: 10.5f).coerceIn(6f, 24f)

                            val txt = el.rows.getOrNull(r)?.getOrNull(c).orEmpty()
                            val align = el.cellAlignments.getOrNull(r)?.getOrNull(c) ?: TextAlignMode.LEFT
                            canvas.save()
                            canvas.clipRect(cx + 3f, cy + 2f, cx + mergedW - 3f, cy + mergedH - 2f)
                            val wrapped = wrapPlainText(txt, textPaint, (mergedW - 8f).coerceAtLeast(16f))
                            val lineStep = (textPaint.textSize * 1.2f).coerceAtLeast(10f)
                            var ty = cy + textPaint.textSize + 2f
                            for (line in wrapped) {
                                if (ty > cy + mergedH - 2f) break
                                val drawX = when (align) {
                                    TextAlignMode.CENTER -> {
                                        textPaint.textAlign = Paint.Align.CENTER
                                        cx + mergedW / 2f
                                    }
                                    TextAlignMode.RIGHT -> {
                                        textPaint.textAlign = Paint.Align.RIGHT
                                        cx + mergedW - 4f
                                    }
                                    else -> {
                                        textPaint.textAlign = Paint.Align.LEFT
                                        cx + 4f
                                    }
                                }
                                canvas.drawText(line, drawX, ty, textPaint)
                                ty += lineStep
                            }
                            textPaint.textAlign = Paint.Align.LEFT
                            canvas.restore()
                        }
                        cx += cwBase
                        c++
                    }
                }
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
        flipV: Boolean = false
    ): Path {
        val path = Path()
        when (kind) {
            ShapeKind.RECTANGLE, ShapeKind.TEXT_BOX, ShapeKind.CALLOUT_RECT, ShapeKind.FLOW_PROCESS -> {
                path.addRect(x, y, x + w, y + h, Path.Direction.CW)
            }
            ShapeKind.ROUNDED_RECT, ShapeKind.ROUND_2_RECT -> {
                path.addRoundRect(RectF(x, y, x + w, y + h), 14f, 14f, Path.Direction.CW)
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
        flipV: Boolean = false
    ) {
        if (fill == null && stroke == null) return
        val path = buildShapeGeometryPath(kind, x, y, w, h, flipH, flipV)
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

    private data class WrappedSpan(val text: String, val run: TextRunSpec, val width: Float)
    private data class WrappedLine(
        val spans: List<WrappedSpan>,
        val totalWidth: Float,
        val heightPt: Float,
        val ascentPt: Float,
        val alignment: TextAlignMode
    )

    private fun drawShapeText(
        canvas: Canvas,
        el: SlideElement.ShapeElement,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        slideSetup: PageSetupSpec
    ) {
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
                if (p.isSpacerOnly) {
                    val spSz = (p.runs.firstOrNull()?.fontSizePt ?: 14f) * scale
                    lines.add(WrappedLine(emptyList(), 0f, spSz * 0.9f, spSz * 0.7f, p.alignment))
                    continue
                }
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
                        if (el.noTextWrap) {
                            val pw = paint.measureText(sub)
                            currentLine.add(WrappedSpan(sub, run, pw))
                            curW += pw
                        } else {
                            val parts = sub.split(Regex("(?<= )"))
                            for (part in parts) {
                                if (part.isEmpty()) continue
                                val pw = paint.measureText(part)
                                if (currentLine.isNotEmpty() && curW + pw > availW && part.trim().isNotEmpty()) {
                                    flushLine()
                                }
                                if (pw > availW && part.trim().length > 1) {
                                    var offset = 0
                                    while (offset < part.length) {
                                        var end = offset + 1
                                        while (end <= part.length && paint.measureText(part.substring(offset, end)) <= availW) {
                                            end++
                                        }
                                        val fitEnd = (end - 1).coerceAtLeast(offset + 1)
                                        val slice = part.substring(offset, fitEnd)
                                        val sw = paint.measureText(slice)
                                        if (currentLine.isNotEmpty() && curW + sw > availW) flushLine()
                                        currentLine.add(WrappedSpan(slice, run, sw))
                                        curW += sw
                                        offset = fitEnd
                                    }
                                } else {
                                    currentLine.add(WrappedSpan(part, run, pw))
                                    curW += pw
                                }
                            }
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
        val allowShrink = !el.expandShapeToFitText && !el.isTextBox && (el.autoFitFont || totalTextH > availH * 1.15f)
        if (allowShrink && totalTextH > availH) {
            var attempts = 0
            while (totalTextH > availH && scale > 0.5f && attempts < 5) {
                scale = (scale * (availH / totalTextH).coerceIn(0.7f, 0.95f)).coerceAtLeast(0.5f)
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
        if (el.expandShapeToFitText || el.isTextBox) {
            canvas.clipRect(-8f, -8f, slideSetup.widthPt.toFloat() + 8f, slideSetup.heightPt.toFloat() + 8f)
        } else {
            canvas.clipRect(x - 2f, y - 2f, x + w + 2f, y + h + 2f)
        }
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
