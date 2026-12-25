package com.liberation.office.core

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class AutoRotateViewportTest {

    @Test
    fun viewportAdaptsCameraScaleBetweenS25UltraPortraitAndLandscapeWithoutChangingPageSetup() {
        val a4Portrait = PageSetupSpec.A4_PORTRAIT_WORD
        val portraitScale = ViewportScaleMath.computeFitScalePxPerPt(
            pageWidthPt = a4Portrait.widthPt,
            pageHeightPt = a4Portrait.heightPt,
            viewportWidthPx = 1440f,
            viewportHeightPx = 2800f,
            fitMode = ViewportFitMode.FIT_WIDTH,
            densityDpi = 500f
        )
        val landscapeScale = ViewportScaleMath.computeFitScalePxPerPt(
            pageWidthPt = a4Portrait.widthPt,
            pageHeightPt = a4Portrait.heightPt,
            viewportWidthPx = 2800f,
            viewportHeightPx = 1200f,
            fitMode = ViewportFitMode.FIT_WIDTH,
            densityDpi = 500f
        )

        assertTrue("Landscape fit-width scale should be larger than portrait", landscapeScale > portraitScale)
        assertEquals(PageSetupSpec.A4_SHORT_PT, a4Portrait.widthPt, 0.01)
        assertEquals(PageSetupSpec.A4_LONG_PT, a4Portrait.heightPt, 0.01)
    }

    @Test
    fun zoomToPointCentersTappedSpotAndClampsStrictlyToPageBounds() {
        val page = PageSetupSpec.A4_PORTRAIT_WORD
        val vp = IntSize(1440, 2800)
        val baseScale = ViewportScaleMath.computeFitScalePxPerPt(
            pageWidthPt = page.widthPt,
            pageHeightPt = page.heightPt,
            viewportWidthPx = vp.width.toFloat(),
            viewportHeightPx = vp.height.toFloat(),
            fitMode = ViewportFitMode.FIT_PAGE,
            densityDpi = 500f
        )

        // At 1.0x fit scale, page is smaller or equal to viewport -> pan must clamp to Zero
        val clampedAt1x = ViewportScaleMath.clampPanToPageBounds(
            panPx = Offset(300f, -400f),
            viewportSizePx = vp,
            effectivePxPerPt = baseScale,
            pageWidthPt = page.widthPt,
            pageHeightPt = page.heightPt
        )
        assertEquals(0f, clampedAt1x.x, 0.01f)
        assertEquals(0f, clampedAt1x.y, 0.01f)

        // Double-tapping top-left quadrant (360, 700) at 2.5x must pan positive X & Y (bringing top-left toward center)
        val panTopLeft = ViewportScaleMath.computeZoomToPointPan(
            tapPx = Offset(360f, 700f),
            currentPanPx = Offset.Zero,
            viewportSizePx = vp,
            baseScalePxPerPt = baseScale,
            currentZoom = 1f,
            targetZoom = 2.5f,
            pageWidthPt = page.widthPt,
            pageHeightPt = page.heightPt
        )
        assertTrue("Expected positive X pan when zooming to left half", panTopLeft.x > 0f)
        assertTrue("Expected positive Y pan when zooming to top half", panTopLeft.y > 0f)

        // Double-tapping bottom-right quadrant (1080, 2100) must pan negative X & Y
        val panBottomRight = ViewportScaleMath.computeZoomToPointPan(
            tapPx = Offset(1080f, 2100f),
            currentPanPx = Offset.Zero,
            viewportSizePx = vp,
            baseScalePxPerPt = baseScale,
            currentZoom = 1f,
            targetZoom = 2.5f,
            pageWidthPt = page.widthPt,
            pageHeightPt = page.heightPt
        )
        assertTrue("Expected negative X pan when zooming to right half", panBottomRight.x < 0f)
        assertTrue("Expected negative Y pan when zooming to bottom half", panBottomRight.y < 0f)
    }
}
