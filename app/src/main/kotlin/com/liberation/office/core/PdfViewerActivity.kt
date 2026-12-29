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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.hub.LiberationOfficeActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val pageW = pageSetup.widthPt.toFloat()
                        val pageH = pageSetup.heightPt.toFloat()
                        val leftPx = (size.width - pageW * pxPerPt) / 2f + panOffset.x
                        val topPx = (size.height - pageH * pxPerPt) / 2f + panOffset.y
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
                            val bmp = bitmap
                            if (bmp != null) {
                                val bmpPaint = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG)
                                native.drawBitmap(bmp, null, RectF(0f, 0f, pageW, pageH), bmpPaint)
                            }
                            val borderPaint = AndroidPaint().apply {
                                color = AndroidColor.argb(255, 148, 163, 184)
                                style = AndroidPaint.Style.STROKE
                                strokeWidth = 0.75f
                            }
                            native.drawRect(0f, 0f, pageW, pageH, borderPaint)
                            native.restore()
                        }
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
