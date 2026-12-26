package com.liberation.office.core

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class ViewportFitMode(val label: String) {
    FIT_WIDTH("Fit Width"),
    FIT_PAGE("Fit Page"),
    ACTUAL_100("100%"),
    TWO_PAGE_SPREAD("2-Page")
}

object ViewportScaleMath {
    fun computeFitScalePxPerPt(
        pageWidthPt: Double,
        pageHeightPt: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        fitMode: ViewportFitMode,
        densityDpi: Float,
        paddingPx: Float = 28f
    ): Float {
        if (viewportWidthPx <= 0f || viewportHeightPx <= 0f || pageWidthPt <= 0.0 || pageHeightPt <= 0.0) {
            return 1f
        }
        val availW = (viewportWidthPx - paddingPx).coerceAtLeast(64f)
        val availH = (viewportHeightPx - paddingPx).coerceAtLeast(64f)
        return when (fitMode) {
            ViewportFitMode.FIT_WIDTH -> (availW / pageWidthPt.toFloat()).coerceIn(0.25f, 8f)
            ViewportFitMode.FIT_PAGE -> {
                val sx = availW / pageWidthPt.toFloat()
                val sy = availH / pageHeightPt.toFloat()
                minOf(sx, sy).coerceIn(0.25f, 8f)
            }
            ViewportFitMode.TWO_PAGE_SPREAD -> {
                val twoW = (pageWidthPt * 2.0 + 22.0).toFloat()
                val sx = availW / twoW
                val sy = availH / pageHeightPt.toFloat()
                minOf(sx, sy).coerceIn(0.25f, 8f)
            }
            ViewportFitMode.ACTUAL_100 -> (densityDpi / 72f).coerceIn(0.5f, 8f)
        }
    }

    /**
     * Clamps panOffsetPx strictly to the zoomed page bounds so the page stays centered
     * at 1.0x zoom and never drifts into empty void when zoomed in.
     */
    fun clampPanToPageBounds(
        panPx: Offset,
        viewportSizePx: IntSize,
        effectivePxPerPt: Float,
        pageWidthPt: Double,
        pageHeightPt: Double,
        twoPageSpread: Boolean = false
    ): Offset {
        if (viewportSizePx.width <= 0 || viewportSizePx.height <= 0) return Offset.Zero
        val totalPageW = (if (twoPageSpread) pageWidthPt * 2.0 + 22.0 else pageWidthPt).toFloat() * effectivePxPerPt
        val totalPageH = pageHeightPt.toFloat() * effectivePxPerPt
        val maxPanX = max(0f, (totalPageW - viewportSizePx.width) / 2f)
        val maxPanY = max(0f, (totalPageH - viewportSizePx.height) / 2f)
        return Offset(
            x = panPx.x.coerceIn(-maxPanX, maxPanX),
            y = panPx.y.coerceIn(-maxPanY, maxPanY)
        )
    }

    /**
     * Computes the panOffsetPx that brings the exact tapped screen point (tapPx)
     * to the center of the viewport at targetZoom, clamped strictly to page bounds.
     */
    fun computeZoomToPointPan(
        tapPx: Offset,
        currentPanPx: Offset,
        viewportSizePx: IntSize,
        baseScalePxPerPt: Float,
        currentZoom: Float,
        targetZoom: Float,
        pageWidthPt: Double,
        pageHeightPt: Double,
        twoPageSpread: Boolean = false
    ): Offset {
        if (viewportSizePx.width <= 0 || viewportSizePx.height <= 0 || currentZoom <= 0f) {
            return Offset.Zero
        }
        val cx = viewportSizePx.width / 2f
        val cy = viewportSizePx.height / 2f
        val ratio = targetZoom / currentZoom
        val desired = Offset(
            x = (currentPanPx.x - (tapPx.x - cx)) * ratio,
            y = (currentPanPx.y - (tapPx.y - cy)) * ratio
        )
        val targetEffective = baseScalePxPerPt * targetZoom
        return clampPanToPageBounds(
            panPx = desired,
            viewportSizePx = viewportSizePx,
            effectivePxPerPt = targetEffective,
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            twoPageSpread = twoPageSpread
        )
    }
}

enum class DoubleTapZoomMode(val chipLabel: String) {
    PREVIOUS_ZOOM("2-Tap: Prev"),
    DEFAULT_ZOOM("2-Tap: Default")
}

@Stable
class FixedPageViewportState(
    initialFitMode: ViewportFitMode = ViewportFitMode.FIT_PAGE
) {
    var fitMode by mutableStateOf(initialFitMode)
    var userZoomMultiplier by mutableFloatStateOf(1f)
    var panOffsetPx by mutableStateOf(Offset.Zero)
    var viewportSizePx by mutableStateOf(IntSize.Zero)
    var doubleTapMode by mutableStateOf(DoubleTapZoomMode.PREVIOUS_ZOOM)
    var previousZoomMultiplier by mutableFloatStateOf(2.5f)
    var previousPanOffsetPx by mutableStateOf(Offset.Zero)
    var isGestureActive by mutableStateOf(false)

    fun resetToFit(mode: ViewportFitMode = fitMode) {
        if (userZoomMultiplier > 1.12f) {
            previousZoomMultiplier = userZoomMultiplier.coerceIn(1.15f, 5.0f)
            previousPanOffsetPx = panOffsetPx
        }
        fitMode = mode
        userZoomMultiplier = 1f
        panOffsetPx = Offset.Zero
    }

    fun toggleDoubleTapMode() {
        doubleTapMode = if (doubleTapMode == DoubleTapZoomMode.PREVIOUS_ZOOM) {
            DoubleTapZoomMode.DEFAULT_ZOOM
        } else {
            DoubleTapZoomMode.PREVIOUS_ZOOM
        }
    }

    fun handleDoubleTap(
        tapPx: Offset,
        baseScalePxPerPt: Float,
        pageWidthPt: Double,
        pageHeightPt: Double,
        twoPageSpread: Boolean = false
    ) {
        if (userZoomMultiplier > 1.05f) {
            previousZoomMultiplier = userZoomMultiplier.coerceIn(1.15f, 5.0f)
            previousPanOffsetPx = panOffsetPx
            userZoomMultiplier = 1f
            panOffsetPx = Offset.Zero
        } else {
            val targetZoom = when (doubleTapMode) {
                DoubleTapZoomMode.PREVIOUS_ZOOM -> previousZoomMultiplier.coerceIn(1.15f, 5.0f)
                DoubleTapZoomMode.DEFAULT_ZOOM -> 2.5f
            }
            val newPan = ViewportScaleMath.computeZoomToPointPan(
                tapPx = tapPx,
                currentPanPx = panOffsetPx,
                viewportSizePx = viewportSizePx,
                baseScalePxPerPt = baseScalePxPerPt,
                currentZoom = userZoomMultiplier,
                targetZoom = targetZoom,
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                twoPageSpread = twoPageSpread
            )
            userZoomMultiplier = targetZoom
            panOffsetPx = newPan
        }
    }

    fun zoomBy(factor: Float) {
        userZoomMultiplier = (userZoomMultiplier * factor).coerceIn(1f, 5.0f)
        if (userZoomMultiplier <= 1.01f) {
            userZoomMultiplier = 1f
            panOffsetPx = Offset.Zero
        }
    }
}

@Composable
fun rememberFixedPageViewportState(
    initialFitMode: ViewportFitMode = ViewportFitMode.FIT_PAGE
): FixedPageViewportState = remember { FixedPageViewportState(initialFitMode) }

/**
 * Stationary fixed-page viewport:
 * - Single-finger sliding pans in 2D when zoomed in; when at 1.0x fit, horizontal flicks turn slides/pages.
 * - Double-tap toggles between Default Zoom (1.0x) and Previous Zoom (or 2.5x preset).
 * - Two-finger pinch zooms (1.0x-5.0x) anchored at the pinch centroid, clamped to page bounds.
 */
@Composable
fun FixedPageViewportContainer(
    pageSetup: PageSetupSpec,
    state: FixedPageViewportState,
    modifier: Modifier = Modifier,
    backgroundColor: Color = Color(0xFF111827),
    showRuler: Boolean = false,
    twoPageSpread: Boolean = false,
    disableFlick: Boolean = false,
    nightCanvasMode: Boolean = false,
    paddingDp: androidx.compose.ui.unit.Dp = 8.dp,
    onFlickPrevious: (() -> Unit)? = null,
    onFlickNext: (() -> Unit)? = null,
    content: @Composable BoxScope.(pxPerPt: Float, panOffset: Offset, viewportSize: IntSize) -> Unit
) {
    val density = LocalDensity.current
    val densityDpi = density.density * 160f
    val flickThresholdPx = with(density) { 42.dp.toPx() }
    val paddingPx = with(density) { paddingDp.toPx() }

    val targetBaseScale = remember(
        pageSetup.widthPt,
        pageSetup.heightPt,
        state.viewportSizePx,
        state.fitMode,
        densityDpi,
        paddingPx
    ) {
        ViewportScaleMath.computeFitScalePxPerPt(
            pageWidthPt = pageSetup.widthPt,
            pageHeightPt = pageSetup.heightPt,
            viewportWidthPx = state.viewportSizePx.width.toFloat(),
            viewportHeightPx = state.viewportSizePx.height.toFloat(),
            fitMode = state.fitMode,
            densityDpi = densityDpi,
            paddingPx = paddingPx
        )
    }

    val activeSpecFloat = remember { spring<Float>(stiffness = 10_000f, dampingRatio = Spring.DampingRatioNoBouncy) }
    val smoothSpecFloat = remember { spring<Float>(stiffness = Spring.StiffnessMedium, dampingRatio = Spring.DampingRatioNoBouncy) }
    val activeSpecOffset = remember { spring<Offset>(stiffness = 10_000f, dampingRatio = Spring.DampingRatioNoBouncy) }
    val smoothSpecOffset = remember { spring<Offset>(stiffness = Spring.StiffnessMedium, dampingRatio = Spring.DampingRatioNoBouncy) }

    val animatedBaseScale by animateFloatAsState(
        targetValue = targetBaseScale,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "orientationViewportScale"
    )
    val animatedZoom by animateFloatAsState(
        targetValue = state.userZoomMultiplier,
        animationSpec = if (state.isGestureActive) activeSpecFloat else smoothSpecFloat,
        label = "userZoomAnim"
    )
    val animatedPan by animateOffsetAsState(
        targetValue = state.panOffsetPx,
        animationSpec = if (state.isGestureActive) activeSpecOffset else smoothSpecOffset,
        label = "panAnim"
    )

    val effectivePxPerPt = (animatedBaseScale * animatedZoom).coerceIn(0.25f, 12f)

    // Keep page centered when rotating or returning to 1.0x zoom
    LaunchedEffect(state.viewportSizePx.width, state.viewportSizePx.height, targetBaseScale) {
        if (state.userZoomMultiplier <= 1.02f && state.fitMode != ViewportFitMode.ACTUAL_100) {
            state.panOffsetPx = Offset.Zero
        } else {
            state.panOffsetPx = ViewportScaleMath.clampPanToPageBounds(
                panPx = state.panOffsetPx,
                viewportSizePx = state.viewportSizePx,
                effectivePxPerPt = targetBaseScale * state.userZoomMultiplier,
                pageWidthPt = pageSetup.widthPt,
                pageHeightPt = pageSetup.heightPt,
                twoPageSpread = twoPageSpread
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundColor)
            .onSizeChanged { state.viewportSizePx = it }
            // Double-tap to toggle between Default Zoom (1.0x) and Previous Zoom (or 2.5x preset)
            .pointerInput(pageSetup.widthPt, pageSetup.heightPt, targetBaseScale, twoPageSpread) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        state.handleDoubleTap(
                            tapPx = tap,
                            baseScalePxPerPt = targetBaseScale,
                            pageWidthPt = pageSetup.widthPt,
                            pageHeightPt = pageSetup.heightPt,
                            twoPageSpread = twoPageSpread
                        )
                    }
                )
            }
            // Custom multi-touch pinch-zoom + 2D single-finger zoomed pan + unzoomed horizontal flick pager
            .pointerInput(
                pageSetup.widthPt,
                pageSetup.heightPt,
                targetBaseScale,
                twoPageSpread,
                disableFlick,
                onFlickPrevious,
                onFlickNext
            ) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    var lastSinglePos = startPos
                    var prevSinglePos = startPos
                    var activeSinglePointerId = down.id
                    var maxPointersSeen = 1
                    var isSingleFingerPanning = false
                    val wasZoomedAtDown = state.userZoomMultiplier > 1.02f
                    val touchSlop = viewConfiguration.touchSlop

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                state.isGestureActive = false
                                if (maxPointersSeen >= 2 && state.userZoomMultiplier > 1.12f) {
                                    state.previousZoomMultiplier = state.userZoomMultiplier.coerceIn(1.15f, 5.0f)
                                    state.previousPanOffsetPx = state.panOffsetPx
                                }
                                // Gesture ended: check if it was an unzoomed single-finger horizontal flick
                                if (!wasZoomedAtDown && state.userZoomMultiplier <= 1.02f && maxPointersSeen == 1 && !isSingleFingerPanning && !disableFlick) {
                                    val dx = lastSinglePos.x - startPos.x
                                    val dy = lastSinglePos.y - startPos.y
                                    if (abs(dx) > flickThresholdPx && abs(dx) > abs(dy) * 1.35f) {
                                        if (dx < 0f) onFlickNext?.invoke() else onFlickPrevious?.invoke()
                                    }
                                }
                                break
                            }

                            if (pressed.size > maxPointersSeen) {
                                maxPointersSeen = pressed.size
                            }

                            if (pressed.size >= 2) {
                                state.isGestureActive = true
                                // Two-finger pinch-to-zoom anchored at the pinch centroid
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = false)

                                val prevZoom = state.userZoomMultiplier
                                val newZoom = (prevZoom * zoomChange).coerceIn(1f, 5.0f)
                                val zoomRatio = newZoom / prevZoom

                                val cx = state.viewportSizePx.width / 2f
                                val cy = state.viewportSizePx.height / 2f
                                val rawPan = Offset(
                                    x = (state.panOffsetPx.x - (centroid.x - cx)) * zoomRatio + (centroid.x - cx) + panChange.x,
                                    y = (state.panOffsetPx.y - (centroid.y - cy)) * zoomRatio + (centroid.y - cy) + panChange.y
                                )
                                state.userZoomMultiplier = if (newZoom <= 1.02f) 1f else newZoom
                                state.panOffsetPx = if (state.userZoomMultiplier <= 1.02f && state.fitMode != ViewportFitMode.ACTUAL_100) {
                                    Offset.Zero
                                } else {
                                    ViewportScaleMath.clampPanToPageBounds(
                                        panPx = rawPan,
                                        viewportSizePx = state.viewportSizePx,
                                        effectivePxPerPt = targetBaseScale * state.userZoomMultiplier,
                                        pageWidthPt = pageSetup.widthPt,
                                        pageHeightPt = pageSetup.heightPt,
                                        twoPageSpread = twoPageSpread
                                    )
                                }
                                activeSinglePointerId = pressed.first().id
                                prevSinglePos = pressed.first().position
                                lastSinglePos = pressed.first().position
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressed.size == 1) {
                                val change = pressed.first()
                                if (change.id != activeSinglePointerId) {
                                    activeSinglePointerId = change.id
                                    prevSinglePos = change.position
                                    lastSinglePos = change.position
                                    continue
                                }
                                if (change.isConsumed) {
                                    prevSinglePos = change.position
                                    lastSinglePos = change.position
                                    continue
                                }

                                val curPos = change.position
                                val canPan2D = state.userZoomMultiplier > 1.02f || state.fitMode == ViewportFitMode.ACTUAL_100
                                if (canPan2D) {
                                    if (!isSingleFingerPanning) {
                                        if ((curPos - startPos).getDistance() > touchSlop) {
                                            isSingleFingerPanning = true
                                            state.isGestureActive = true
                                            prevSinglePos = curPos
                                        }
                                    } else {
                                        val delta = curPos - prevSinglePos
                                        state.panOffsetPx = ViewportScaleMath.clampPanToPageBounds(
                                            panPx = state.panOffsetPx + delta,
                                            viewportSizePx = state.viewportSizePx,
                                            effectivePxPerPt = targetBaseScale * state.userZoomMultiplier,
                                            pageWidthPt = pageSetup.widthPt,
                                            pageHeightPt = pageSetup.heightPt,
                                            twoPageSpread = twoPageSpread
                                        )
                                        if (change.positionChanged()) change.consume()
                                    }
                                } else if (state.fitMode == ViewportFitMode.FIT_WIDTH) {
                                    // In FIT_WIDTH when page is taller than viewport, allow vertical-only scroll while keeping X centered
                                    val dy = curPos.y - prevSinglePos.y
                                    val dx = curPos.x - prevSinglePos.x
                                    if (abs(curPos.y - startPos.y) > touchSlop && abs(dy) > abs(dx) * 1.2f) {
                                        state.isGestureActive = true
                                        val clamped = ViewportScaleMath.clampPanToPageBounds(
                                            panPx = Offset(0f, state.panOffsetPx.y + dy),
                                            viewportSizePx = state.viewportSizePx,
                                            effectivePxPerPt = targetBaseScale * state.userZoomMultiplier,
                                            pageWidthPt = pageSetup.widthPt,
                                            pageHeightPt = pageSetup.heightPt,
                                            twoPageSpread = twoPageSpread
                                        )
                                        state.panOffsetPx = Offset(0f, clamped.y)
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                                prevSinglePos = curPos
                                lastSinglePos = curPos
                            }
                        }
                    } finally {
                        state.isGestureActive = false
                    }
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxSize().nightCanvasFilter(nightCanvasMode)) {
            content(effectivePxPerPt, animatedPan, state.viewportSizePx)
        }

        if (showRuler && state.viewportSizePx.width > 0) {
            PhysicalPageRuler(
                pageSetup = pageSetup,
                pxPerPt = effectivePxPerPt,
                panX = animatedPan.x,
                viewportWidthPx = state.viewportSizePx.width.toFloat()
            )
        }
    }
}

@Composable
private fun PhysicalPageRuler(
    pageSetup: PageSetupSpec,
    pxPerPt: Float,
    panX: Float,
    viewportWidthPx: Float
) {
    val pageWidthPx = pageSetup.widthPt.toFloat() * pxPerPt
    val leftEdgePx = (viewportWidthPx - pageWidthPx) / 2f + panX
    val marginLeftPx = pageSetup.margins.left.toFloat() * pxPerPt
    val marginRightPx = pageSetup.margins.right.toFloat() * pxPerPt

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .background(Color(0xE6111827))
    ) {
        val w = size.width
        val h = size.height
        val pageLeft = leftEdgePx.coerceIn(0f, w)
        val pageRight = (leftEdgePx + pageWidthPx).coerceIn(0f, w)
        if (pageRight > pageLeft) {
            drawRect(
                color = Color(0xFF1F2937),
                topLeft = Offset(pageLeft, 0f),
                size = androidx.compose.ui.geometry.Size(pageRight - pageLeft, h)
            )
        }
        val contentLeft = (leftEdgePx + marginLeftPx).coerceIn(0f, w)
        val contentRight = (leftEdgePx + pageWidthPx - marginRightPx).coerceIn(0f, w)
        if (contentLeft > pageLeft) {
            drawRect(
                color = Color(0xFF334155),
                topLeft = Offset(pageLeft, 0f),
                size = androidx.compose.ui.geometry.Size(contentLeft - pageLeft, h)
            )
        }
        if (pageRight > contentRight) {
            drawRect(
                color = Color(0xFF334155),
                topLeft = Offset(contentRight, 0f),
                size = androidx.compose.ui.geometry.Size(pageRight - contentRight, h)
            )
        }

        val totalMm = pageSetup.widthMm.roundToInt()
        val pxPerMm = (UnitConv.mmToPt(1.0).toFloat() * pxPerPt)
        for (mm in 0..totalMm step 5) {
            val x = leftEdgePx + mm * pxPerMm
            if (x in 0f..w) {
                val isMajor = mm % 20 == 0
                val isMid = mm % 10 == 0
                val tickH = when {
                    isMajor -> h * 0.65f
                    isMid -> h * 0.45f
                    else -> h * 0.25f
                }
                drawLine(
                    color = if (isMajor) Color(0xFF93C5FD) else Color(0xFF64748B),
                    start = Offset(x, h - tickH),
                    end = Offset(x, h),
                    strokeWidth = if (isMajor) 1.5f else 1f
                )
            }
        }
    }
}
