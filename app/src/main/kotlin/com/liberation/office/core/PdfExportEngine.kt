package com.liberation.office.core

import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Exports multi-page vector PDFs whose exact page geometry matches each document's PageSetupSpec
 * (e.g., 595 x 842 pt for A4 Portrait, 842 x 595 pt for A4 Landscape).
 */
object PdfExportEngine {
    fun renderPagesToPdfBytes(
        pageSetup: PageSetupSpec,
        pageCount: Int,
        drawPage: (canvas: Canvas, pageIndex: Int, widthPt: Float, heightPt: Float) -> Unit
    ): ByteArray {
        val pdf = PdfDocument()
        val widthPtInt = pageSetup.widthPt.roundToInt().coerceAtLeast(72)
        val heightPtInt = pageSetup.heightPt.roundToInt().coerceAtLeast(72)

        for (i in 0 until pageCount.coerceAtLeast(1)) {
            val pageInfo = PdfDocument.PageInfo.Builder(widthPtInt, heightPtInt, i + 1).create()
            val page = pdf.startPage(pageInfo)
            drawPage(page.canvas, i, widthPtInt.toFloat(), heightPtInt.toFloat())
            pdf.finishPage(page)
        }

        val baos = ByteArrayOutputStream()
        pdf.writeTo(baos)
        pdf.close()
        return baos.toByteArray()
    }
}
