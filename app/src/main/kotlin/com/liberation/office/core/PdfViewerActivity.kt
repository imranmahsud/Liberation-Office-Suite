package com.liberation.office.core

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.hub.LiberationOfficeActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Read-only PDF viewer. Opens .pdf files with the system PdfRenderer and keeps the
 * suite's fixed-page viewport gestures (pinch zoom, zoomed pan, flick page turn).
 */
class PdfViewerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AutoRotateController.applyToActivity(this)
        val uriString: String? = intent?.data?.toString()
            ?: intent?.getStringExtra("com.liberation.office.EXTRA_DOC_URI")
        setContent {
            LiberationTheme(accentColor = LiberationColors.SuiteCyan) {
                PdfViewerScreen(
                    uriString = uriString,
                    onBackToHub = {
                        startActivity(Intent(this, LiberationOfficeActivity::class.java))
                    }
                )
            }
        }
    }
}

@Composable
fun PdfViewerScreen(
    uriString: String?,
    onBackToHub: () -> Unit
) {
    val context = LocalContext.current
    val nightCanvas by NightCanvasController.nightCanvasEnabled.collectAsState()
    val viewportState = rememberFixedPageViewportState(ViewportFitMode.FIT_PAGE)

    var title by remember { mutableStateOf("PDF") }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageIndex by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var pageSizes by remember { mutableStateOf<List<Pair<Int, Int>>>(emptyList()) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pageTexts by remember { mutableStateOf<List<PdfPageText>>(emptyList()) }
    var pdfSelection by remember { mutableStateOf<PdfTextSelection?>(null) }
    var pdfStatus by remember { mutableStateOf<String?>(null) }
    var renderer by remember { mutableStateOf<PdfRenderer?>(null) }
    var pfd by remember { mutableStateOf<ParcelFileDescriptor?>(null) }
    var isToolsExpanded by remember { mutableStateOf(false) }
    var isChromeHidden by remember { mutableStateOf(false) }

    LaunchedEffect(uriString) {
        if (uriString == null) {
            error = "No PDF file was selected."
            return@LaunchedEffect
        }
        try {
            val uri = Uri.parse(uriString)
            title = DocumentIoManager.resolveDisplayName(context, uri)
            val file = withContext(Dispatchers.IO) {
                DocumentIoManager.copyUriToCacheFile(context, uri)
            }
            val descriptor = withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val opened = withContext(Dispatchers.IO) { PdfRenderer(descriptor) }
            pfd = descriptor
            renderer = opened
            pageCount = opened.pageCount
            pageSizes = withContext(Dispatchers.IO) {
                (0 until opened.pageCount).map { i ->
                    opened.openPage(i).use { page -> page.width to page.height }
                }
            }
            pageTexts = withContext(Dispatchers.IO) {
                runCatching { PdfTextExtractor.extract(file.readBytes()) }.getOrDefault(emptyList())
            }
        } catch (t: Throwable) {
            error = "This PDF could not be opened. It may be password protected or damaged."
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    LaunchedEffect(pageIndex, pageCount) {
        val r = renderer ?: return@LaunchedEffect
        if (pageIndex !in 0 until pageCount) return@LaunchedEffect
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                r.openPage(pageIndex).use { page ->
                    val scale = 1800f / page.width.coerceAtLeast(1)
                    val w = (page.width * scale).toInt().coerceIn(1, 4000)
                    val h = (page.height * scale).toInt().coerceIn(1, 4000)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(AndroidColor.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }.getOrNull()
        }
        if (rendered != null) bitmap = rendered
    }

    LaunchedEffect(pageIndex) { pdfSelection = null }

    val currentPageText = pageTexts.getOrNull(pageIndex)
    val currentSize = pageSizes.getOrNull(pageIndex)
    val pageSetup = remember(currentSize) {
        val w = (currentSize?.first ?: 595).toDouble().coerceAtLeast(36.0)
        val h = (currentSize?.second ?: 842).toDouble().coerceAtLeast(36.0)
        PageSetupSpec.fromDimensionsPt(w, h, MarginsPt.ZERO)
    }
    val pill = if (pageCount > 0) "${pageIndex + 1}/$pageCount ▾" else "PDF"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LiberationColors.SlateBg)
    ) {
        if (!isChromeHidden) {
            CollapsibleTopChrome(
                title = title,
                accentColor = LiberationColors.SuiteCyan,
                pillText = pill,
                isToolsExpanded = isToolsExpanded,
                onBackToHub = onBackToHub,
                onPillClick = { if (pageCount > 1) pageIndex = (pageIndex + 1) % pageCount },
                onToggleTools = { isToolsExpanded = !isToolsExpanded },
                onCollapseToFullscreen = {
                    isChromeHidden = true
                    isToolsExpanded = false
                },
                collapsibleContent = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChromeToolChip(
                            label = viewportState.fitMode.label,
                            selected = viewportState.fitMode == ViewportFitMode.FIT_WIDTH,
                            accentColor = LiberationColors.SuiteCyan
                        ) {
                            val next = if (viewportState.fitMode == ViewportFitMode.FIT_PAGE) {
                                ViewportFitMode.FIT_WIDTH
                            } else ViewportFitMode.FIT_PAGE
                            viewportState.resetToFit(next)
                        }
                        ChromeToolChip(
                            label = viewportState.doubleTapMode.chipLabel,
                            selected = viewportState.doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM,
                            accentColor = LiberationColors.SuiteCyan
                        ) {
                            viewportState.toggleDoubleTapMode()
                        }
                        if (viewportState.userZoomMultiplier > 1.05f) {
                            ChromeToolChip(
                                label = "Reset 100%",
                                selected = false,
                                accentColor = LiberationColors.SuiteCyan
                            ) {
                                viewportState.resetToFit(viewportState.fitMode)
                            }
                        }
                        ChromeToolChip(
                            label = if (nightCanvas) "Night: ON" else "Night",
                            selected = nightCanvas,
                            accentColor = LiberationColors.SuiteCyan
                        ) {
                            NightCanvasController.toggle()
                        }
                        Text(
                            text = "Read-only PDF view",
                            color = LiberationColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val message = error
            if (message != null) {
                Text(
                    text = message,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
            } else if (bitmap == null) {
                Text(
                    text = "Opening PDF...",
                    color = LiberationColors.TextSecondary,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                FixedPageViewportContainer(
                    pageSetup = pageSetup,
                    state = viewportState,
                    disableFlick = pdfSelection != null,
                    nightCanvasMode = nightCanvas,
                    onFlickPrevious = {
                        if (pageIndex > 0) {
                            viewportState.resetToFit(viewportState.fitMode)
                            pageIndex--
                        }
                    },
                    onFlickNext = {
                        if (pageIndex < pageCount - 1) {
                            viewportState.resetToFit(viewportState.fitMode)
                            pageIndex++
                        }
                    }
                ) { pxPerPt, panOffset, _ ->
                    PdfPageCanvas(
                        bitmap = bitmap,
                        pageSetup = pageSetup,
                        pxPerPt = pxPerPt,
                        panOffset = panOffset,
                        pageText = currentPageText,
                        textSelection = pdfSelection,
                        onStartSelection = { sel -> pdfSelection = sel },
                        onDragSelection = { sel ->
                            val next = sel.ordered()
                            pdfSelection = next.takeIf { !it.isEmpty() }
                        },
                        onNoTextFound = { pdfStatus = "No selectable text on this page" }
                    )
                }

                val selNow = pdfSelection
                val pageTextNow = currentPageText
                if (selNow != null && pageTextNow != null) {
                    val copied = pdfSelectionText(pageTextNow, selNow)
                    if (copied.isNotEmpty()) {
                        SelectionActionBar(
                            text = copied,
                            accentColor = LiberationColors.SuiteCyan,
                            onCopied = {
                                pdfSelection = null
                                pdfStatus = "Copied"
                            },
                            onDismiss = { pdfSelection = null },
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }

                pdfStatus?.let { msg ->
                    LaunchedEffect(msg) {
                        delay(2200)
                        pdfStatus = null
                    }
                    Surface(
                        color = Color(0xE61E293B),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
                    ) {
                        Text(
                            text = msg,
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (isChromeHidden) {
                FloatingRestoreChromePill(
                    pillText = pill,
                    accentColor = LiberationColors.SuiteCyan,
                    onRestore = { isChromeHidden = false },
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            }
        }
    }
}

private data class PdfPageGeometry(
    val leftPx: Float,
    val topPx: Float,
    val pageWPt: Float,
    val pageHPt: Float
)

@Composable
private fun PdfPageCanvas(
    bitmap: Bitmap?,
    pageSetup: PageSetupSpec,
    pxPerPt: Float,
    panOffset: Offset,
    pageText: PdfPageText?,
    textSelection: PdfTextSelection?,
    onStartSelection: (PdfTextSelection) -> Unit,
    onDragSelection: (PdfTextSelection) -> Unit,
    onNoTextFound: () -> Unit
) {
    val currentPageText by rememberUpdatedState(pageText)
    val currentPageSetup by rememberUpdatedState(pageSetup)
    val currentPxPerPt by rememberUpdatedState(pxPerPt)
    val currentPanOffset by rememberUpdatedState(panOffset)
    val currentSelection by rememberUpdatedState(textSelection)
    val currentOnStartSelection by rememberUpdatedState(onStartSelection)
    val currentOnDragSelection by rememberUpdatedState(onDragSelection)
    val currentOnNoTextFound by rememberUpdatedState(onNoTextFound)

    fun geometry(vw: Float, vh: Float): PdfPageGeometry {
        val ps = currentPageSetup
        val pageW = ps.widthPt.toFloat()
        val pageH = ps.heightPt.toFloat()
        val left = (vw - pageW * currentPxPerPt) / 2f + currentPanOffset.x
        val top = (vh - pageH * currentPxPerPt) / 2f + currentPanOffset.y
        return PdfPageGeometry(left, top, pageW, pageH)
    }

    fun scaleFor(pt: PdfPageText, geo: PdfPageGeometry): Pair<Float, Float> {
        val sx = if (pt.widthPt > 1f) geo.pageWPt / pt.widthPt else 1f
        val sy = if (pt.heightPt > 1f) geo.pageHPt / pt.heightPt else 1f
        return sx to sy
    }

    fun hitLine(pt: PdfPageText, x: Float, y: Float): Pair<PdfTextLine, Int>? {
        var best: PdfTextLine? = null
        var bestDist = Float.MAX_VALUE
        for (line in pt.lines) {
            val top = line.yTopPt
            val bottom = top + line.heightPt
            val pad = line.heightPt * 0.85f
            if (y < top - pad || y > bottom + pad) continue
            if (x < line.startXPt - line.fontSizePt * 1.5f || x > line.endXPt + line.fontSizePt * 1.5f) continue
            val dy = abs(y - (top + bottom) / 2f)
            if (dy < bestDist) {
                bestDist = dy
                best = line
            }
        }
        val line = best ?: return null
        return line to line.charAtX(x)
    }

    fun startTextSelectionAt(tap: Offset, vw: Float, vh: Float) {
        val pt = currentPageText
        if (pt == null) {
            currentOnNoTextFound()
            return
        }
        val geo = geometry(vw, vh)
        val (sx, sy) = scaleFor(pt, geo)
        val x = ((tap.x - geo.leftPx) / currentPxPerPt) / sx
        val y = ((tap.y - geo.topPx) / currentPxPerPt) / sy
        val hit = hitLine(pt, x, y)
        if (hit == null) {
            currentOnNoTextFound()
            return
        }
        val (s, e) = expandWordBounds(hit.first.text, hit.second)
        if (e <= s) {
            currentOnNoTextFound()
            return
        }
        currentOnStartSelection(PdfTextSelection(hit.first.index, s, hit.first.index, e))
    }

    fun endpointScreen(sel: PdfTextSelection, isStart: Boolean, vw: Float, vh: Float): Offset? {
        val pt = currentPageText ?: return null
        val os = sel.ordered()
        val li = if (isStart) os.anchorLine else os.focusLine
        val ch = if (isStart) os.anchorChar else os.focusChar
        val line = pt.lines.getOrNull(li) ?: return null
        val geo = geometry(vw, vh)
        val (sx, sy) = scaleFor(pt, geo)
        val xPt = line.charX(ch) * sx
        val yPt = (line.yTopPt + line.heightPt) * sy
        return Offset(geo.leftPx + xPt * currentPxPerPt, geo.topPx + yPt * currentPxPerPt)
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectLongPressOnly { tap ->
                    startTextSelectionAt(tap, size.width.toFloat(), size.height.toFloat())
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val sel = currentSelection?.takeIf { !it.isEmpty() } ?: return@awaitEachGesture
                    val vw = size.width.toFloat()
                    val vh = size.height.toFloat()
                    val radiusPx = 9.dp.toPx()
                    val startAnchor = endpointScreen(sel, true, vw, vh)
                    val endAnchor = endpointScreen(sel, false, vw, vh)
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
                        val pt = currentPageText ?: break
                        val geo = geometry(vw, vh)
                        val (sx, sy) = scaleFor(pt, geo)
                        val x = ((change.position.x - geo.leftPx) / currentPxPerPt) / sx
                        val y = ((change.position.y - geo.topPx) / currentPxPerPt) / sy
                        val hit = hitLine(pt, x, y) ?: continue
                        val os = currentSelection?.ordered() ?: continue
                        if (grabbedStart) {
                            currentOnDragSelection(PdfTextSelection(hit.first.index, hit.second, os.focusLine, os.focusChar))
                        } else {
                            currentOnDragSelection(PdfTextSelection(os.anchorLine, os.anchorChar, hit.first.index, hit.second))
                        }
                    }
                }
            }
    ) {
        val pageW = pageSetup.widthPt.toFloat()
        val pageH = pageSetup.heightPt.toFloat()
        val leftPx = (size.width - pageW * pxPerPt) / 2f + panOffset.x
        val topPx = (size.height - pageH * pxPerPt) / 2f + panOffset.y
        val pt = pageText
        val orderedSel = textSelection?.ordered()?.takeIf { !it.isEmpty() }
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.translate(leftPx, topPx)
            native.scale(pxPerPt, pxPerPt)
            val bgPaint = AndroidPaint().apply {
                color = AndroidColor.WHITE
                style = AndroidPaint.Style.FILL
            }
            native.drawRect(0f, 0f, pageW, pageH, bgPaint)
            if (bitmap != null) {
                val bmpPaint = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG)
                native.drawBitmap(bitmap, null, RectF(0f, 0f, pageW, pageH), bmpPaint)
            }
            if (pt != null && orderedSel != null) {
                val sx = if (pt.widthPt > 1f) pageW / pt.widthPt else 1f
                val sy = if (pt.heightPt > 1f) pageH / pt.heightPt else 1f
                val hl = AndroidPaint().apply {
                    color = TextSelectionPainter.HIGHLIGHT_ARGB
                    style = AndroidPaint.Style.FILL
                }
                for (li in orderedSel.anchorLine..orderedSel.focusLine) {
                    val line = pt.lines.getOrNull(li) ?: continue
                    val sChar = if (li == orderedSel.anchorLine) orderedSel.anchorChar else 0
                    val eChar = if (li == orderedSel.focusLine) orderedSel.focusChar else line.text.length
                    if (eChar <= sChar) continue
                    var acc = 0
                    for (g in line.glyphs) {
                        val len = g.text.length
                        val gStart = acc
                        val gEnd = acc + len
                        val a = maxOf(gStart, sChar)
                        val b = minOf(gEnd, eChar)
                        if (b > a && len > 0) {
                            val x1 = g.xPt + g.widthPt * ((a - gStart).toFloat() / len)
                            val x2 = g.xPt + g.widthPt * ((b - gStart).toFloat() / len)
                            native.drawRect(
                                x1 * sx,
                                line.yTopPt * sy,
                                maxOf(x1, x2) * sx,
                                (line.yTopPt + line.heightPt) * sy,
                                hl
                            )
                        }
                        acc = gEnd
                    }
                }
            }
            val borderPaint = AndroidPaint().apply {
                color = AndroidColor.argb(255, 148, 163, 184)
                style = AndroidPaint.Style.STROKE
                strokeWidth = 0.75f
            }
            native.drawRect(0f, 0f, pageW, pageH, borderPaint)
            native.restore()
        }

        if (pt != null && orderedSel != null) {
            val sx = if (pt.widthPt > 1f) pageW / pt.widthPt else 1f
            val sy = if (pt.heightPt > 1f) pageH / pt.heightPt else 1f
            val radiusPx = 9.dp.toPx()
            val startLine = pt.lines.getOrNull(orderedSel.anchorLine)
            val endLine = pt.lines.getOrNull(orderedSel.focusLine)
            if (startLine != null) {
                val anchor = Offset(
                    leftPx + startLine.charX(orderedSel.anchorChar) * sx * pxPerPt,
                    topPx + (startLine.yTopPt + startLine.heightPt) * sy * pxPerPt
                )
                TextSelectionPainter.drawHandle(drawContext.canvas.nativeCanvas, anchor, radiusPx, stemDirection = -1)
            }
            if (endLine != null) {
                val anchor = Offset(
                    leftPx + endLine.charX(orderedSel.focusChar) * sx * pxPerPt,
                    topPx + (endLine.yTopPt + endLine.heightPt) * sy * pxPerPt
                )
                TextSelectionPainter.drawHandle(drawContext.canvas.nativeCanvas, anchor, radiusPx, stemDirection = 1)
            }
        }
    }
}
