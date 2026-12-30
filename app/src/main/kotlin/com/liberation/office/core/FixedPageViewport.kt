package com.liberation.office.core

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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
            ViewportFitMode.FIT_WIDTH -> (availW / pageWidthPt.toFloat()).coerceAtLeast(0.25f)
            ViewportFitMode.FIT_PAGE -> {
                val sx = availW / pageWidthPt.toFloat()
                val sy = availH / pageHeightPt.toFloat()
                minOf(sx, sy).coerceAtLeast(0.25f)
            }
            ViewportFitMode.TWO_PAGE_SPREAD -> {
                val twoW = (pageWidthPt * 2.0 + 22.0).toFloat()
                val sx = availW / twoW
                val sy = availH / pageHeightPt.toFloat()
                minOf(sx, sy).coerceAtLeast(0.25f)
            }
            ViewportFitMode.ACTUAL_100 -> (densityDpi / 72f).coerceAtLeast(0.5f)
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
     * Free-pan clamp (continuous grid mode): pan is the content offset from the viewport
     * top-left, so (0,0) shows the sheet start and negative values scroll right/down.
     */
    fun clampFreePan(
        panPx: Offset,
        viewportSizePx: IntSize,
        effectivePxPerPt: Float,
        pageWidthPt: Double,
        pageHeightPt: Double
    ): Offset {
        if (viewportSizePx.width <= 0 || viewportSizePx.height <= 0) return Offset.Zero
        val totalPageW = pageWidthPt.toFloat() * effectivePxPerPt
        val totalPageH = pageHeightPt.toFloat() * effectivePxPerPt
        val minX = min(0f, viewportSizePx.width - totalPageW)
        val minY = min(0f, viewportSizePx.height - totalPageH)
        return Offset(
            x = panPx.x.coerceIn(minX, 0f),
            y = panPx.y.coerceIn(minY, 0f)
        )
    }

    /**
     * Computes the panOffsetPx that keeps the exact tapped screen point (tapPx)
     * under the finger while zooming, clamped strictly to page bounds.
     * When originAnchored is true, pan is measured from the viewport top-left.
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
        twoPageSpread: Boolean = false,
        originAnchored: Boolean = false
    ): Offset {
        if (viewportSizePx.width <= 0 || viewportSizePx.height <= 0 || currentZoom <= 0f) {
            return Offset.Zero
        }
        val ratio = targetZoom / currentZoom
        val desired = if (originAnchored) {
            Offset(
                x = tapPx.x - (tapPx.x - currentPanPx.x) * ratio,
                y = tapPx.y - (tapPx.y - currentPanPx.y) * ratio
            )
        } else {
            val cx = viewportSizePx.width / 2f
            val cy = viewportSizePx.height / 2f
            Offset(
                x = (currentPanPx.x - (tapPx.x - cx)) * ratio,
                y = (currentPanPx.y - (tapPx.y - cy)) * ratio
            )
        }
        val targetEffective = baseScalePxPerPt * targetZoom
        return if (originAnchored) {
            clampFreePan(
                panPx = desired,
                viewportSizePx = viewportSizePx,
                effectivePxPerPt = targetEffective,
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt
            )
        } else {
            clampPanToPageBounds(
                panPx = desired,
                viewportSizePx = viewportSizePx,
                effectivePxPerPt = targetEffective,
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                twoPageSpread = twoPageSpread
            )
        }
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
    var returnZoomMultiplier by mutableFloatStateOf(1f)
    var returnPanOffsetPx by mutableStateOf(Offset.Zero)
    var isGestureActive by mutableStateOf(false)

    fun resetToFit(mode: ViewportFitMode = fitMode) {
        if (userZoomMultiplier > 1.12f) {
            previousZoomMultiplier = userZoomMultiplier.coerceAtLeast(1.15f)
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
        twoPageSpread: Boolean = false,
        freePan: Boolean = false,
        minZoomMultiplier: Float = 1f
    ) {
        if (userZoomMultiplier > 1.05f) {
            previousZoomMultiplier = userZoomMultiplier.coerceAtLeast(1.15f)
            userZoomMultiplier = returnZoomMultiplier.coerceAtLeast(minZoomMultiplier)
            panOffsetPx = returnPanOffsetPx
        } else if (minZoomMultiplier < 1f && userZoomMultiplier < 0.95f) {
            returnZoomMultiplier = userZoomMultiplier
            returnPanOffsetPx = panOffsetPx
            val targetZoom = 1f
            val newPan = ViewportScaleMath.computeZoomToPointPan(
                tapPx = tapPx,
                currentPanPx = panOffsetPx,
                viewportSizePx = viewportSizePx,
                baseScalePxPerPt = baseScalePxPerPt,
                currentZoom = userZoomMultiplier,
                targetZoom = targetZoom,
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                twoPageSpread = twoPageSpread,
                originAnchored = freePan
            )
            userZoomMultiplier = targetZoom
            panOffsetPx = newPan
        } else {
            val targetZoom = when (doubleTapMode) {
                DoubleTapZoomMode.PREVIOUS_ZOOM -> previousZoomMultiplier.coerceAtLeast(1.15f)
                DoubleTapZoomMode.DEFAULT_ZOOM -> 2.5f
            }
            returnZoomMultiplier = userZoomMultiplier
            returnPanOffsetPx = panOffsetPx
            previousZoomMultiplier = targetZoom
            val newPan = ViewportScaleMath.computeZoomToPointPan(
                tapPx = tapPx,
                currentPanPx = panOffsetPx,
                viewportSizePx = viewportSizePx,
                baseScalePxPerPt = baseScalePxPerPt,
                currentZoom = userZoomMultiplier,
                targetZoom = targetZoom,
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                twoPageSpread = twoPageSpread,
                originAnchored = freePan
            )
            userZoomMultiplier = targetZoom
            panOffsetPx = newPan
        }
    }

    fun zoomBy(factor: Float, minZoom: Float = 1f, maxZoom: Float = 100f) {
        userZoomMultiplier = (userZoomMultiplier * factor).coerceIn(minZoom, maxZoom)
        if (minZoom >= 1f && userZoomMultiplier <= 1.01f) {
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
    freePan: Boolean = false,
    baseScaleOverridePxPerPt: Float? = null,
    minZoomMultiplier: Float = 1f,
    maxZoomMultiplier: Float = 100f,
    nightCanvasMode: Boolean = false,
    paddingDp: androidx.compose.ui.unit.Dp = 8.dp,
    onFlickPrevious: (() -> Unit)? = null,
    onFlickNext: (() -> Unit)? = null,
    content: @Composable BoxScope.(pxPerPt: Float, panOffset: Offset, viewportSize: IntSize) -> Unit
) {
    val density = LocalDensity.current
    val densityDpi = density.density * 160f
    val flickThresholdPx = with(density) { 42.dp.toPx() }
    val minFlingVelocityPx = with(density) { 50.dp.toPx() }
    val paddingPx = with(density) { paddingDp.toPx() }
    val flingScope = rememberCoroutineScope()
    var flingJob by remember { mutableStateOf<Job?>(null) }
    var isFlinging by remember { mutableStateOf(false) }

    val targetBaseScale = remember(
        pageSetup.widthPt,
        pageSetup.heightPt,
        state.viewportSizePx,
        state.fitMode,
        densityDpi,
        paddingPx,
        baseScaleOverridePxPerPt
    ) {
        baseScaleOverridePxPerPt ?: ViewportScaleMath.computeFitScalePxPerPt(
            pageWidthPt = pageSetup.widthPt,
            pageHeightPt = pageSetup.heightPt,
            viewportWidthPx = state.viewportSizePx.width.toFloat(),
            viewportHeightPx = state.viewportSizePx.height.toFloat(),
            fitMode = state.fitMode,
            densityDpi = densityDpi,
            paddingPx = paddingPx
        )
    }

    val currentPageSetup by rememberUpdatedState(pageSetup)
    val currentBaseScale by rememberUpdatedState(targetBaseScale)
    val currentTwoPageSpread by rememberUpdatedState(twoPageSpread)
    val currentDisableFlick by rememberUpdatedState(disableFlick)
    val currentFreePan by rememberUpdatedState(freePan)
    val currentMinZoom by rememberUpdatedState(minZoomMultiplier)
    val currentMaxZoom by rememberUpdatedState(maxZoomMultiplier)
    val currentOnFlickPrev by rememberUpdatedState(onFlickPrevious)
    val currentOnFlickNext by rememberUpdatedState(onFlickNext)

    val smoothSpecFloat = remember { spring<Float>(stiffness = Spring.StiffnessMedium, dampingRatio = Spring.DampingRatioNoBouncy) }
    val smoothSpecOffset = remember { spring<Offset>(stiffness = Spring.StiffnessMedium, dampingRatio = Spring.DampingRatioNoBouncy) }
    val directTracking = state.isGestureActive || isFlinging || freePan

    val animatedBaseScale by animateFloatAsState(
        targetValue = targetBaseScale,
        animationSpec = if (directTracking) snap() else spring(stiffness = Spring.StiffnessMediumLow),
        label = "orientationViewportScale"
    )
    val animatedZoom by animateFloatAsState(
        targetValue = state.userZoomMultiplier,
        animationSpec = if (directTracking) snap() else smoothSpecFloat,
        label = "userZoomAnim"
    )
    val animatedPan by animateOffsetAsState(
        targetValue = state.panOffsetPx,
        animationSpec = if (directTracking) snap() else smoothSpecOffset,
        label = "panAnim"
    )

    val baseScaleNow = if (directTracking) targetBaseScale else animatedBaseScale
    val zoomNow = if (directTracking) state.userZoomMultiplier else animatedZoom
    val panNow = if (directTracking) state.panOffsetPx else animatedPan
    val effectivePxPerPt = (baseScaleNow * zoomNow).coerceIn(0.01f, 500f)

    // Keep page centered when rotating or returning to 1.0x zoom, and re-clamp when page dimensions change
    LaunchedEffect(
        state.viewportSizePx.width,
        state.viewportSizePx.height,
        pageSetup.widthPt,
        pageSetup.heightPt,
        targetBaseScale,
        freePan,
        minZoomMultiplier
    ) {
        state.panOffsetPx = when {
            freePan -> ViewportScaleMath.clampFreePan(
                panPx = state.panOffsetPx,
                viewportSizePx = state.viewportSizePx,
                effectivePxPerPt = targetBaseScale * state.userZoomMultiplier,
                pageWidthPt = pageSetup.widthPt,
                pageHeightPt = pageSetup.heightPt
            )
            minZoomMultiplier >= 1f && state.userZoomMultiplier <= 1.02f && state.fitMode != ViewportFitMode.ACTUAL_100 -> Offset.Zero
            else -> ViewportScaleMath.clampPanToPageBounds(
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
            .pointerInput(state) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        flingJob?.cancel()
                        flingJob = null
                        isFlinging = false
                        state.handleDoubleTap(
                            tapPx = tap,
                            baseScalePxPerPt = currentBaseScale,
                            pageWidthPt = currentPageSetup.widthPt,
                            pageHeightPt = currentPageSetup.heightPt,
                            twoPageSpread = currentTwoPageSpread,
                            freePan = currentFreePan,
                            minZoomMultiplier = currentMinZoom
                        )
                    }
                )
            }
            // Custom multi-touch pinch-zoom + 2D single-finger zoomed pan + inertial decay + unzoomed horizontal flick pager
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (flingJob?.isActive == true) {
                        flingJob?.cancel()
                        flingJob = null
                    }
                    isFlinging = false

                    var startPos = down.position
                    var lastSinglePos = startPos
                    var prevSinglePos = startPos
                    var activeSinglePointerId = down.id
                    var maxPointersSeen = 1
                    var isSingleFingerPanning = false
                    var isVerticalFitWidthPanning = false
                    val wasZoomedAtDown = state.userZoomMultiplier > 1.02f
                    val touchSlop = viewConfiguration.touchSlop
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val psNow = currentPageSetup
                            val baseScale = currentBaseScale
                            val spread = currentTwoPageSpread
                            val isFreePan = currentFreePan
                            val minZoom = currentMinZoom
                            val maxZoom = currentMaxZoom
                            val pressed = event.changes.filter { it.pressed }

                            if (pressed.isEmpty()) {
                                event.changes.firstOrNull { it.id == activeSinglePointerId }?.let { upChange ->
                                    velocityTracker.addPosition(upChange.uptimeMillis, upChange.position)
                                }

                                if (maxPointersSeen >= 2 && state.userZoomMultiplier > 1.12f) {
                                    state.previousZoomMultiplier = state.userZoomMultiplier.coerceAtLeast(1.15f)
                                    state.previousPanOffsetPx = state.panOffsetPx
                                }

                                if ((isSingleFingerPanning || isVerticalFitWidthPanning) && maxPointersSeen == 1) {
                                    val maxVel = viewConfiguration.maximumFlingVelocity
                                    val vel = velocityTracker.calculateVelocity(Velocity(maxVel, maxVel))
                                    val vx = if (isVerticalFitWidthPanning) 0f else vel.x
                                    val vy = vel.y
                                    if (hypot(vx, vy) > minFlingVelocityPx) {
                                        isFlinging = true
                                        val startPan = state.panOffsetPx
                                        val effScale = baseScale * state.userZoomMultiplier
                                        val vpSize = state.viewportSizePx
                                        val pageW = psNow.widthPt
                                        val pageH = psNow.heightPt
                                        flingJob = flingScope.launch {
                                            try {
                                                val anim = Animatable(startPan, Offset.VectorConverter)
                                                anim.animateDecay(
                                                    initialVelocity = Offset(vx, vy),
                                                    animationSpec = exponentialDecay(frictionMultiplier = 0.85f)
                                                ) {
                                                    val clamped = if (isFreePan) {
                                                        ViewportScaleMath.clampFreePan(
                                                            panPx = value,
                                                            viewportSizePx = vpSize,
                                                            effectivePxPerPt = effScale,
                                                            pageWidthPt = pageW,
                                                            pageHeightPt = pageH
                                                        )
                                                    } else {
                                                        ViewportScaleMath.clampPanToPageBounds(
                                                            panPx = value,
                                                            viewportSizePx = vpSize,
                                                            effectivePxPerPt = effScale,
                                                            pageWidthPt = pageW,
                                                            pageHeightPt = pageH,
                                                            twoPageSpread = spread
                                                        )
                                                    }
                                                    state.panOffsetPx = clamped
                                                    val xStopped = abs(clamped.x - value.x) > 0.5f || abs(velocity.x) < 5f
                                                    val yStopped = abs(clamped.y - value.y) > 0.5f || abs(velocity.y) < 5f
                                                    if (xStopped && yStopped) {
                                                        throw kotlinx.coroutines.CancellationException()
                                                    }
                                                }
                                            } finally {
                                                isFlinging = false
                                            }
                                        }
                                    }
                                } else if (!wasZoomedAtDown && state.userZoomMultiplier <= 1.02f && maxPointersSeen == 1 && !isSingleFingerPanning && !isVerticalFitWidthPanning && !currentDisableFlick && !isFreePan) {
                                    val dx = lastSinglePos.x - startPos.x
                                    val dy = lastSinglePos.y - startPos.y
                                    if (abs(dx) > flickThresholdPx && abs(dx) > abs(dy) * 1.35f) {
                                        if (dx < 0f) currentOnFlickNext?.invoke() else currentOnFlickPrev?.invoke()
                                    }
                                }
                                state.isGestureActive = false
                                break
                            }

                            if (pressed.size > maxPointersSeen) {
                                maxPointersSeen = pressed.size
                            }

                            if (pressed.size >= 2) {
                                state.isGestureActive = true
                                isSingleFingerPanning = false
                                isVerticalFitWidthPanning = false
                                velocityTracker.resetTracking()

                                // Compute centroid/span strictly from pointers pressed in both frames to eliminate 2nd-finger-down jump
                                val settled = event.changes.filter { it.pressed && it.previousPressed }
                                if (settled.size >= 2) {
                                    var prevCx = 0f
                                    var prevCy = 0f
                                    var curCx = 0f
                                    var curCy = 0f
                                    for (c in settled) {
                                        prevCx += c.previousPosition.x
                                        prevCy += c.previousPosition.y
                                        curCx += c.position.x
                                        curCy += c.position.y
                                    }
                                    val count = settled.size.toFloat()
                                    val prevCentroid = Offset(prevCx / count, prevCy / count)
                                    val curCentroid = Offset(curCx / count, curCy / count)
                                    val panChange = curCentroid - prevCentroid

                                    var prevSpan = 0f
                                    var curSpan = 0f
                                    for (c in settled) {
                                        prevSpan += (c.previousPosition - prevCentroid).getDistance()
                                        curSpan += (c.position - curCentroid).getDistance()
                                    }
                                    prevSpan /= count
                                    curSpan /= count

                                    val zoomChange = if (prevSpan > 4f) curSpan / prevSpan else 1f
                                    val prevZoom = state.userZoomMultiplier
                                    val rawNewZoom = (prevZoom * zoomChange).coerceIn(minZoom, maxZoom)
                                    val appliedZoom = if (minZoom >= 1f && rawNewZoom <= 1.02f) 1f else rawNewZoom
                                    val zoomRatio = appliedZoom / prevZoom

                                    if (isFreePan && prevZoom <= 1.02f && appliedZoom > 1.02f) {
                                        state.returnZoomMultiplier = prevZoom
                                        state.returnPanOffsetPx = state.panOffsetPx
                                    }

                                    val rawPan = if (isFreePan) {
                                        Offset(
                                            x = prevCentroid.x - (prevCentroid.x - state.panOffsetPx.x) * zoomRatio + panChange.x,
                                            y = prevCentroid.y - (prevCentroid.y - state.panOffsetPx.y) * zoomRatio + panChange.y
                                        )
                                    } else {
                                        val cx = state.viewportSizePx.width / 2f
                                        val cy = state.viewportSizePx.height / 2f
                                        Offset(
                                            x = (state.panOffsetPx.x - (prevCentroid.x - cx)) * zoomRatio + (prevCentroid.x - cx) + panChange.x,
                                            y = (state.panOffsetPx.y - (prevCentroid.y - cy)) * zoomRatio + (prevCentroid.y - cy) + panChange.y
                                        )
                                    }

                                    state.userZoomMultiplier = appliedZoom
                                    state.panOffsetPx = when {
                                        isFreePan -> ViewportScaleMath.clampFreePan(
                                            panPx = rawPan,
                                            viewportSizePx = state.viewportSizePx,
                                            effectivePxPerPt = baseScale * state.userZoomMultiplier,
                                            pageWidthPt = psNow.widthPt,
                                            pageHeightPt = psNow.heightPt
                                        )
                                        minZoom >= 1f && state.userZoomMultiplier <= 1.02f && state.fitMode != ViewportFitMode.ACTUAL_100 -> Offset.Zero
                                        else -> ViewportScaleMath.clampPanToPageBounds(
                                            panPx = rawPan,
                                            viewportSizePx = state.viewportSizePx,
                                            effectivePxPerPt = baseScale * state.userZoomMultiplier,
                                            pageWidthPt = psNow.widthPt,
                                            pageHeightPt = psNow.heightPt,
                                            twoPageSpread = spread
                                        )
                                    }
                                }
                                activeSinglePointerId = pressed.first().id
                                startPos = pressed.first().position
                                prevSinglePos = pressed.first().position
                                lastSinglePos = pressed.first().position
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressed.size == 1) {
                                val change = pressed.first()
                                if (change.id != activeSinglePointerId) {
                                    activeSinglePointerId = change.id
                                    startPos = change.position
                                    prevSinglePos = change.position
                                    lastSinglePos = change.position
                                    isSingleFingerPanning = false
                                    isVerticalFitWidthPanning = false
                                    velocityTracker.resetTracking()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    continue
                                }
                                if (change.isConsumed) {
                                    prevSinglePos = change.position
                                    lastSinglePos = change.position
                                    continue
                                }

                                val curPos = change.position
                                val effScale = baseScale * state.userZoomMultiplier
                                val contentExceedsViewport =
                                    (psNow.widthPt.toFloat() * effScale > state.viewportSizePx.width + 2f) ||
                                        (psNow.heightPt.toFloat() * effScale > state.viewportSizePx.height + 2f)
                                val canPan2D = isFreePan || state.userZoomMultiplier > 1.02f || state.fitMode == ViewportFitMode.ACTUAL_100 || (minZoom < 1f && contentExceedsViewport)
                                if (canPan2D) {
                                    if (!isSingleFingerPanning) {
                                        if ((curPos - startPos).getDistance() > touchSlop) {
                                            isSingleFingerPanning = true
                                            state.isGestureActive = true
                                            prevSinglePos = curPos
                                        }
                                    } else {
                                        val delta = curPos - prevSinglePos
                                        val newPan = state.panOffsetPx + delta
                                        state.panOffsetPx = if (isFreePan) {
                                            ViewportScaleMath.clampFreePan(
                                                panPx = newPan,
                                                viewportSizePx = state.viewportSizePx,
                                                effectivePxPerPt = effScale,
                                                pageWidthPt = psNow.widthPt,
                                                pageHeightPt = psNow.heightPt
                                            )
                                        } else {
                                            ViewportScaleMath.clampPanToPageBounds(
                                                panPx = newPan,
                                                viewportSizePx = state.viewportSizePx,
                                                effectivePxPerPt = effScale,
                                                pageWidthPt = psNow.widthPt,
                                                pageHeightPt = psNow.heightPt,
                                                twoPageSpread = spread
                                            )
                                        }
                                        if (change.positionChanged()) change.consume()
                                    }
                                } else if (state.fitMode == ViewportFitMode.FIT_WIDTH) {
                                    val dy = curPos.y - prevSinglePos.y
                                    val dx = curPos.x - prevSinglePos.x
                                    if (!isVerticalFitWidthPanning) {
                                        if (abs(curPos.y - startPos.y) > touchSlop && abs(dy) > abs(dx) * 1.2f) {
                                            isVerticalFitWidthPanning = true
                                            state.isGestureActive = true
                                        }
                                    } else {
                                        val clamped = ViewportScaleMath.clampPanToPageBounds(
                                            panPx = Offset(0f, state.panOffsetPx.y + dy),
                                            viewportSizePx = state.viewportSizePx,
                                            effectivePxPerPt = effScale,
                                            pageWidthPt = psNow.widthPt,
                                            pageHeightPt = psNow.heightPt,
                                            twoPageSpread = spread
                                        )
                                        state.panOffsetPx = Offset(0f, clamped.y)
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                                prevSinglePos = curPos
                                lastSinglePos = curPos
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                            }
                        }
                    } finally {
                        state.isGestureActive = false
                    }
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxSize().nightCanvasFilter(nightCanvasMode)) {
            content(effectivePxPerPt, panNow, state.viewportSizePx)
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
