package com.liberation.office.core

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Global toggle for Non-Destructive Night Canvas reading mode.
 * Applies a display-only luminance inversion filter at draw time without mutating
 * any document model, OOXML part, or exported PDF.
 */
object NightCanvasController {
    private val _nightCanvasEnabled = MutableStateFlow(false)
    val nightCanvasEnabled: StateFlow<Boolean> = _nightCanvasEnabled.asStateFlow()

    fun toggle() {
        _nightCanvasEnabled.value = !_nightCanvasEnabled.value
    }

    fun setEnabled(enabled: Boolean) {
        _nightCanvasEnabled.value = enabled
    }
}

object NightCanvasFilter {
    // Maps pure white paper (#FFFFFF) -> dark slate (#171C23) and black ink (#000000) -> crisp (#E6EBF2)
    val DARK_PAPER_MATRIX: FloatArray = floatArrayOf(
        -0.81f, 0f, 0f, 0f, 230f,
        0f, -0.81f, 0f, 0f, 235f,
        0f, 0f, -0.81f, 0f, 242f,
        0f, 0f, 0f, 1f, 0f
    )

    fun transformRgb(r: Int, g: Int, b: Int): Triple<Int, Int, Int> {
        val nr = (r * DARK_PAPER_MATRIX[0] + DARK_PAPER_MATRIX[4]).roundToInt().coerceIn(0, 255)
        val ng = (g * DARK_PAPER_MATRIX[6] + DARK_PAPER_MATRIX[9]).roundToInt().coerceIn(0, 255)
        val nb = (b * DARK_PAPER_MATRIX[12] + DARK_PAPER_MATRIX[14]).roundToInt().coerceIn(0, 255)
        return Triple(nr, ng, nb)
    }
}

fun Modifier.nightCanvasFilter(enabled: Boolean): Modifier {
    if (!enabled) return this
    val filter = ColorFilter.colorMatrix(ColorMatrix(NightCanvasFilter.DARK_PAPER_MATRIX))
    val layerPaint = Paint().apply { colorFilter = filter }
    return this.drawWithContent {
        drawIntoCanvas { canvas ->
            val bounds = androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height)
            canvas.saveLayer(bounds, layerPaint)
            drawContent()
            canvas.restore()
        }
    }
}
