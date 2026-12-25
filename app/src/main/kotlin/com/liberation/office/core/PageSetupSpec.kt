package com.liberation.office.core

import kotlin.math.roundToInt

enum class PaperSizePreset(
    val displayName: String,
    val widthMm: Double,
    val heightMm: Double,
    val excelPaperSizeCode: Int
) {
    A4("A4 (210 × 297 mm)", 210.0, 297.0, 9),
    A3("A3 (297 × 420 mm)", 297.0, 420.0, 8),
    A5("A5 (148 × 210 mm)", 148.0, 210.0, 11),
    LETTER("Letter (8.5 × 11 in)", 215.9, 279.4, 1),
    LEGAL("Legal (8.5 × 14 in)", 215.9, 355.6, 5),
    WIDESCREEN_16_9("Widescreen 16:9", 338.67, 190.5, 9),
    STANDARD_4_3("Standard 4:3", 254.0, 190.5, 9),
    CUSTOM("Custom", 210.0, 297.0, 0);

    companion object {
        fun fromExcelCode(code: Int): PaperSizePreset =
            entries.firstOrNull { it.excelPaperSizeCode == code && it != CUSTOM } ?: A4

        fun matchByPt(widthPt: Double, heightPt: Double, tolerancePt: Double = 6.0): PaperSizePreset {
            val minD = minOf(widthPt, heightPt)
            val maxD = maxOf(widthPt, heightPt)
            for (preset in entries) {
                if (preset == CUSTOM) continue
                val pMin = UnitConv.mmToPt(minOf(preset.widthMm, preset.heightMm))
                val pMax = UnitConv.mmToPt(maxOf(preset.widthMm, preset.heightMm))
                if (kotlin.math.abs(minD - pMin) <= tolerancePt &&
                    kotlin.math.abs(maxD - pMax) <= tolerancePt
                ) {
                    return preset
                }
            }
            return CUSTOM
        }
    }
}

enum class PageOrientation {
    PORTRAIT,
    LANDSCAPE
}

data class MarginsPt(
    val top: Double = 72.0,
    val bottom: Double = 72.0,
    val left: Double = 72.0,
    val right: Double = 72.0,
    val header: Double = 36.0,
    val footer: Double = 36.0
) {
    companion object {
        val NORMAL_1_INCH = MarginsPt(72.0, 72.0, 72.0, 72.0, 36.0, 36.0)
        val NARROW_HALF_INCH = MarginsPt(36.0, 36.0, 36.0, 36.0, 24.0, 24.0)
        val EXCEL_DEFAULT = MarginsPt(
            top = UnitConv.inchesToPt(0.75),
            bottom = UnitConv.inchesToPt(0.75),
            left = UnitConv.inchesToPt(0.70),
            right = UnitConv.inchesToPt(0.70),
            header = UnitConv.inchesToPt(0.30),
            footer = UnitConv.inchesToPt(0.30)
        )
        val ZERO = MarginsPt(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    }
}

data class PageSetupSpec(
    val preset: PaperSizePreset,
    val orientation: PageOrientation,
    val widthPt: Double,
    val heightPt: Double,
    val margins: MarginsPt = MarginsPt.NORMAL_1_INCH
) {
    val contentWidthPt: Double
        get() = (widthPt - margins.left - margins.right).coerceAtLeast(36.0)

    val contentHeightPt: Double
        get() = (heightPt - margins.top - margins.bottom).coerceAtLeast(36.0)

    val widthMm: Double get() = UnitConv.ptToMm(widthPt)
    val heightMm: Double get() = UnitConv.ptToMm(heightPt)

    fun withOrientation(newOrientation: PageOrientation): PageSetupSpec {
        if (newOrientation == orientation) return this
        return copy(
            orientation = newOrientation,
            widthPt = heightPt,
            heightPt = widthPt
        )
    }

    fun withPreset(newPreset: PaperSizePreset, newOrientation: PageOrientation = orientation): PageSetupSpec {
        val shortMm = minOf(newPreset.widthMm, newPreset.heightMm)
        val longMm = maxOf(newPreset.widthMm, newPreset.heightMm)
        val wPt = UnitConv.mmToPt(if (newOrientation == PageOrientation.PORTRAIT) shortMm else longMm)
        val hPt = UnitConv.mmToPt(if (newOrientation == PageOrientation.PORTRAIT) longMm else shortMm)
        return copy(
            preset = newPreset,
            orientation = newOrientation,
            widthPt = wPt,
            heightPt = hPt
        )
    }

    companion object {
        const val A4_SHORT_PT = 595.2755905511812
        const val A4_LONG_PT = 841.8897637795276

        val A4_PORTRAIT_WORD = PageSetupSpec(
            preset = PaperSizePreset.A4,
            orientation = PageOrientation.PORTRAIT,
            widthPt = A4_SHORT_PT,
            heightPt = A4_LONG_PT,
            margins = MarginsPt.NORMAL_1_INCH
        )

        val A4_PORTRAIT_EXCEL = PageSetupSpec(
            preset = PaperSizePreset.A4,
            orientation = PageOrientation.PORTRAIT,
            widthPt = A4_SHORT_PT,
            heightPt = A4_LONG_PT,
            margins = MarginsPt.EXCEL_DEFAULT
        )

        val A4_LANDSCAPE_SLIDE = PageSetupSpec(
            preset = PaperSizePreset.A4,
            orientation = PageOrientation.LANDSCAPE,
            widthPt = A4_LONG_PT,
            heightPt = A4_SHORT_PT,
            margins = MarginsPt.ZERO
        )

        fun fromDimensionsPt(
            widthPt: Double,
            heightPt: Double,
            margins: MarginsPt = MarginsPt.NORMAL_1_INCH
        ): PageSetupSpec {
            val orient = if (widthPt > heightPt) PageOrientation.LANDSCAPE else PageOrientation.PORTRAIT
            val preset = PaperSizePreset.matchByPt(widthPt, heightPt)
            return PageSetupSpec(preset, orient, widthPt, heightPt, margins)
        }
    }
}

object UnitConv {
    const val PT_PER_INCH = 72.0
    const val MM_PER_INCH = 25.4
    const val TWIPS_PER_PT = 20.0
    const val EMU_PER_PT = 12700.0
    const val MASTER_UNITS_PER_INCH = 576.0
    const val MASTER_UNITS_PER_PT = 8.0

    fun mmToPt(mm: Double): Double = (mm / MM_PER_INCH) * PT_PER_INCH
    fun ptToMm(pt: Double): Double = (pt / PT_PER_INCH) * MM_PER_INCH

    fun inchesToPt(inches: Double): Double = inches * PT_PER_INCH
    fun ptToInches(pt: Double): Double = pt / PT_PER_INCH

    fun twipsToPt(twips: Long): Double = twips.toDouble() / TWIPS_PER_PT
    fun ptToTwips(pt: Double): Long = (pt * TWIPS_PER_PT).roundToInt().toLong()

    fun emuToPt(emu: Long): Double = emu.toDouble() / EMU_PER_PT
    fun ptToEmu(pt: Double): Long = (pt * EMU_PER_PT).roundToInt().toLong()

    fun masterToPt(masterUnits: Int): Double = masterUnits.toDouble() / MASTER_UNITS_PER_PT
    fun ptToMaster(pt: Double): Int = (pt * MASTER_UNITS_PER_PT).roundToInt()

    // Excel OOXML column width is measured in characters of the Normal style font (~5.25 pt/char + 5px padding)
    fun excelColWidthToPt(excelWidth: Double): Double =
        ((excelWidth * 5.25) + 4.5).coerceAtLeast(12.0)

    fun ptToExcelColWidth(pt: Double): Double =
        ((pt - 4.5) / 5.25).coerceAtLeast(1.0)

    // POI HSSF column width is in 1/256th of a character width
    fun hssfWidthToPt(hssfWidth256: Int): Double =
        excelColWidthToPt(hssfWidth256 / 256.0)

    fun ptToHssfWidth(pt: Double): Int =
        (ptToExcelColWidth(pt) * 256.0).roundToInt().coerceIn(256, 255 * 256)
}
