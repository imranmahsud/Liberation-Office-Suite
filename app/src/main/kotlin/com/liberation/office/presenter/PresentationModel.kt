package com.liberation.office.presenter

import com.liberation.office.core.ImageSource
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.PaperSizePreset
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import java.util.UUID

enum class TextVerticalAnchor { TOP, MIDDLE, BOTTOM }

enum class ShapeKind(val prstGeom: String, val label: String) {
    RECTANGLE("rect", "Rectangle"),
    ROUNDED_RECT("roundRect", "Rounded Rect"),
    ROUND_2_RECT("round2SameRect", "Round 2 Rect"),
    SNIP_RECT("snip1Rect", "Snip Rect"),
    SNIP_2_RECT("snip2SameRect", "Snip 2 Rect"),
    ELLIPSE("ellipse", "Oval"),
    TRIANGLE("triangle", "Triangle"),
    RIGHT_TRIANGLE("rtTriangle", "Right Triangle"),
    DIAMOND("diamond", "Diamond"),
    PARALLELOGRAM("parallelogram", "Parallelogram"),
    TRAPEZOID("trapezoid", "Trapezoid"),
    PENTAGON("pentagon", "Pentagon"),
    HEXAGON("hexagon", "Hexagon"),
    CHEVRON("chevron", "Chevron"),
    HOME_PLATE("homePlate", "Home Plate"),
    STAR_5("star5", "5-Point Star"),
    ARROW_RIGHT("rightArrow", "Right Arrow"),
    ARROW_LEFT("leftArrow", "Left Arrow"),
    UP_ARROW("upArrow", "Up Arrow"),
    DOWN_ARROW("downArrow", "Down Arrow"),
    CALLOUT_RECT("wedgeRectCallout", "Callout"),
    FLOW_PROCESS("flowChartProcess", "Process"),
    ARC("arc", "Arc"),
    DONUT("donut", "Donut"),
    TEARDROP("teardrop", "Teardrop"),
    LINE("line", "Line"),
    STRAIGHT_CONNECTOR("straightConnector1", "Connector"),
    TEXT_BOX("rect", "Text Box")
}

sealed class CustomPathCmd {
    data class MoveTo(val x: Double, val y: Double) : CustomPathCmd()
    data class LineTo(val x: Double, val y: Double) : CustomPathCmd()
    data class CubicTo(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val x: Double, val y: Double) : CustomPathCmd()
    data class QuadTo(val x1: Double, val y1: Double, val x: Double, val y: Double) : CustomPathCmd()
    data object Close : CustomPathCmd()
}

data class CustomGeometrySpec(
    val pathWidth: Double,
    val pathHeight: Double,
    val commands: List<CustomPathCmd>
)

enum class SlideTransitionKind(val label: String) {
    NONE("None"),
    FADE("Fade"),
    PUSH("Push"),
    WIPE("Wipe"),
    SPLIT("Split"),
    ZOOM("Zoom")
}

data class SlideTransitionSpec(
    val kind: SlideTransitionKind = SlideTransitionKind.NONE,
    val durationMs: Int = 450
)

sealed class SlideBackgroundSpec {
    data class Solid(val colorArgb: Int) : SlideBackgroundSpec()
    data class LinearGradient(
        val startArgb: Int,
        val endArgb: Int,
        val angleDeg: Float = 135f,
        val stops: List<Pair<Float, Int>> = emptyList()
    ) : SlideBackgroundSpec()
    data class Image(
        val imageSource: ImageSource,
        val alphaPct: Float = 1.0f,
        val cropLeftPct: Float = 0f,
        val cropTopPct: Float = 0f,
        val cropRightPct: Float = 0f,
        val cropBottomPct: Float = 0f,
        val fillLeftPct: Float = 0f,
        val fillTopPct: Float = 0f,
        val fillRightPct: Float = 0f,
        val fillBottomPct: Float = 0f
    ) : SlideBackgroundSpec()
}

data class SlideTextParagraph(
    val runs: List<TextRunSpec> = listOf(TextRunSpec("")),
    val alignment: TextAlignMode = TextAlignMode.LEFT,
    val bulleted: Boolean = false,
    val spaceBeforePt: Float = 0f,
    val spaceAfterPt: Float = 0f,
    val lineSpacingMult: Float = 1.2f,
    val marginLeftPt: Float = 0f,
    val firstLineIndentPt: Float = 0f,
    val bulletChar: String = "•",
    val bulletColorArgb: Int? = null,
    val bulletSizePct: Float = 1.0f,
    val isSpacerOnly: Boolean = false,
    val allCaps: Boolean = false
) {
    fun fullText(): String = runs.joinToString("") { it.text }
}

data class TableBorderEdge(
    val colorArgb: Int? = null,
    val widthPt: Float = 0.6f,
    val isHidden: Boolean = false
)

data class TableCellBorders(
    val left: TableBorderEdge = TableBorderEdge(),
    val top: TableBorderEdge = TableBorderEdge(),
    val right: TableBorderEdge = TableBorderEdge(),
    val bottom: TableBorderEdge = TableBorderEdge()
)

enum class ChartPlotKind {
    BAR_HORIZONTAL,
    BAR_VERTICAL,
    LINE,
    AREA,
    PIE,
    DOUGHNUT,
    SCATTER,
    RADAR
}

enum class ChartGrouping {
    STANDARD,
    CLUSTERED,
    STACKED,
    PERCENT_STACKED
}

enum class ChartLegendPos {
    NONE,
    TOP,
    BOTTOM,
    RIGHT,
    LEFT,
    TOP_RIGHT
}

enum class ChartDataLabelPos {
    AUTO,
    CENTER,
    INSIDE_END,
    INSIDE_BASE,
    OUTSIDE_END
}

data class ChartDataLabelSpec(
    val showVal: Boolean = false,
    val showCatName: Boolean = false,
    val showSerName: Boolean = false,
    val showPercent: Boolean = false,
    val numFmt: String? = null,
    val fontSizePt: Float? = null,
    val bold: Boolean? = null,
    val colorArgb: Int? = null,
    val fillColorArgb: Int? = null,
    val strokeColorArgb: Int? = null,
    val pos: ChartDataLabelPos = ChartDataLabelPos.AUTO,
    val customText: String? = null,
    val deleted: Boolean = false
) {
    val hasVisibleContent: Boolean
        get() = !deleted && (customText != null || showVal || showCatName || showSerName || showPercent)
}

data class ChartSeriesSpec(
    val name: String = "",
    val categories: List<String> = emptyList(),
    val values: List<Double> = emptyList(),
    val xValues: List<Double> = emptyList(),
    val fillColorArgb: Int = 0xFF2563EB.toInt(),
    val hasExplicitSeriesFill: Boolean = false,
    val strokeColorArgb: Int? = null,
    val strokeWidthPt: Float = 1.8f,
    val pointFillOverrides: Map<Int, Int> = emptyMap(),
    val pointStrokeOverrides: Map<Int, Int> = emptyMap(),
    val pointExplosionsPct: Map<Int, Float> = emptyMap(),
    val seriesExplosionPct: Float = 0f,
    val defaultDataLabels: ChartDataLabelSpec? = null,
    val pointDataLabels: Map<Int, ChartDataLabelSpec> = emptyMap(),
    val valueNumFmt: String? = null,
    val smoothLine: Boolean = false,
    val showMarkers: Boolean = true
)

data class ChartPlotGroupSpec(
    val kind: ChartPlotKind,
    val grouping: ChartGrouping = ChartGrouping.CLUSTERED,
    val varyColors: Boolean = false,
    val gapWidthPct: Float = 150f,
    val overlapPct: Float = 0f,
    val holeSizePct: Float = 50f,
    val firstSliceAngleDeg: Float = 0f,
    val is3D: Boolean = false,
    val series: List<ChartSeriesSpec> = emptyList(),
    val groupDataLabels: ChartDataLabelSpec? = null,
    val paletteColors: List<Int> = emptyList()
)

data class ChartAxisSpec(
    val visible: Boolean = true,
    val reversed: Boolean = false,
    val minVal: Double? = null,
    val maxVal: Double? = null,
    val majorUnit: Double? = null,
    val position: String = "b",
    val lineColorArgb: Int? = 0xFF888888.toInt(),
    val lineWidthPt: Float = 0.75f,
    val majorTickOut: Boolean = false,
    val showMajorGridlines: Boolean = false,
    val gridlineColorArgb: Int = 0xFFE2E8F0.toInt(),
    val labelFontSizePt: Float = 10.5f,
    val labelBold: Boolean = false,
    val labelColorArgb: Int = 0xFF1E293B.toInt(),
    val numFmt: String = "General",
    val title: String? = null
)

data class ChartSpec(
    val title: String? = null,
    val titleFontSizePt: Float = 13.5f,
    val titleBold: Boolean = true,
    val titleColorArgb: Int = 0xFF0F172A.toInt(),
    val backgroundFillArgb: Int? = null,
    val borderColorArgb: Int? = null,
    val borderWidthPt: Float = 0.75f,
    val roundedCorners: Boolean = false,
    val plotAreaFillArgb: Int? = null,
    val plotAreaBorderArgb: Int? = null,
    val legendPos: ChartLegendPos = ChartLegendPos.NONE,
    val legendFontSizePt: Float = 10.5f,
    val legendColorArgb: Int = 0xFF1E293B.toInt(),
    val catAxis: ChartAxisSpec = ChartAxisSpec(),
    val valAxis: ChartAxisSpec = ChartAxisSpec(),
    val plotGroups: List<ChartPlotGroupSpec> = emptyList()
)

sealed class SlideElement {
    abstract val id: String
    abstract val xPt: Double
    abstract val yPt: Double
    abstract val widthPt: Double
    abstract val heightPt: Double
    abstract val rotationDeg: Float

    data class ShapeElement(
        override val id: String = UUID.randomUUID().toString(),
        override val xPt: Double,
        override val yPt: Double,
        override val widthPt: Double,
        override val heightPt: Double,
        override val rotationDeg: Float = 0f,
        val shapeKind: ShapeKind = ShapeKind.RECTANGLE,
        val fillColorArgb: Int? = null,
        val fillGradientEndArgb: Int? = null,
        val gradientStops: List<Pair<Float, Int>> = emptyList(),
        val gradientAngleDeg: Float = 90f,
        val strokeColorArgb: Int? = null,
        val strokeWidthPt: Float = 1.5f,
        val strokeDashKind: String? = null,
        val cornerRadiusRatio: Float? = null,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
        val customGeometry: CustomGeometrySpec? = null,
        val paragraphs: List<SlideTextParagraph> = emptyList(),
        val isTextBox: Boolean = false,
        val verticalAnchor: TextVerticalAnchor = TextVerticalAnchor.TOP,
        val autoFitFont: Boolean = false,
        val expandShapeToFitText: Boolean = false,
        val noTextWrap: Boolean = false,
        val fontScalePct: Float = 1.0f,
        val isMasterDecorative: Boolean = false,
        val insetLeftPt: Float = 7.2f,
        val insetTopPt: Float = 3.6f,
        val insetRightPt: Float = 7.2f,
        val insetBottomPt: Float = 3.6f
    ) : SlideElement() {
        fun fullText(): String = paragraphs.joinToString("\n") { it.fullText() }
    }

    data class ImageElement(
        override val id: String = UUID.randomUUID().toString(),
        override val xPt: Double,
        override val yPt: Double,
        override val widthPt: Double,
        override val heightPt: Double,
        override val rotationDeg: Float = 0f,
        val imageBytes: ByteArray = ByteArray(0),
        val mimeType: String = "image/png",
        val mediaPath: String? = null,
        val imageSource: ImageSource? = null,
        val isMasterDecorative: Boolean = false,
        val alphaPct: Float = 1.0f,
        val cropLeftPct: Float = 0f,
        val cropTopPct: Float = 0f,
        val cropRightPct: Float = 0f,
        val cropBottomPct: Float = 0f,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
        val fillLeftPct: Float = 0f,
        val fillTopPct: Float = 0f,
        val fillRightPct: Float = 0f,
        val fillBottomPct: Float = 0f,
        val clipShapeKind: ShapeKind? = null,
        val clipCustomGeometry: CustomGeometrySpec? = null
    ) : SlideElement() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImageElement) return false
            return id == other.id &&
                xPt == other.xPt &&
                yPt == other.yPt &&
                widthPt == other.widthPt &&
                heightPt == other.heightPt &&
                rotationDeg == other.rotationDeg &&
                flipH == other.flipH &&
                flipV == other.flipV &&
                alphaPct == other.alphaPct &&
                cropLeftPct == other.cropLeftPct &&
                cropTopPct == other.cropTopPct &&
                cropRightPct == other.cropRightPct &&
                cropBottomPct == other.cropBottomPct &&
                fillLeftPct == other.fillLeftPct &&
                fillTopPct == other.fillTopPct &&
                fillRightPct == other.fillRightPct &&
                fillBottomPct == other.fillBottomPct &&
                clipShapeKind == other.clipShapeKind &&
                clipCustomGeometry == other.clipCustomGeometry &&
                imageSource == other.imageSource &&
                mediaPath == other.mediaPath
        }

        override fun hashCode(): Int {
            var result = id.hashCode()
            result = 31 * result + xPt.hashCode()
            result = 31 * result + yPt.hashCode()
            result = 31 * result + widthPt.hashCode()
            result = 31 * result + heightPt.hashCode()
            result = 31 * result + rotationDeg.hashCode()
            result = 31 * result + flipH.hashCode()
            result = 31 * result + flipV.hashCode()
            result = 31 * result + (imageSource?.hashCode() ?: 0)
            return result
        }
    }

    data class TableElement(
        override val id: String = UUID.randomUUID().toString(),
        override val xPt: Double,
        override val yPt: Double,
        override val widthPt: Double,
        override val heightPt: Double,
        override val rotationDeg: Float = 0f,
        val rows: List<List<String>>,
        val headerFillArgb: Int = 0xFF1E3A8A.toInt(),
        val cellFillArgb: Int = 0xFFF8FAFC.toInt(),
        val colWidthsPt: List<Double> = emptyList(),
        val rowHeightsPt: List<Double> = emptyList(),
        val cellFills: List<List<Int?>> = emptyList(),
        val cellGridSpans: List<List<Int>> = emptyList(),
        val cellRowSpans: List<List<Int>> = emptyList(),
        val cellVMergeContinue: List<List<Boolean>> = emptyList(),
        val cellTextColors: List<List<Int?>> = emptyList(),
        val cellTextBold: List<List<Boolean>> = emptyList(),
        val cellAlignments: List<List<TextAlignMode>> = emptyList(),
        val cellFontSizesPt: List<List<Float?>> = emptyList(),
        val cellParagraphs: List<List<List<SlideTextParagraph>>> = emptyList(),
        val cellVerticalAnchors: List<List<TextVerticalAnchor>> = emptyList(),
        val cellBorders: List<List<TableCellBorders>> = emptyList(),
        val cellMarginsPt: List<List<MarginsPt>> = emptyList()
    ) : SlideElement()

    data class ChartElement(
        override val id: String = UUID.randomUUID().toString(),
        override val xPt: Double,
        override val yPt: Double,
        override val widthPt: Double,
        override val heightPt: Double,
        override val rotationDeg: Float = 0f,
        val chart: ChartSpec,
        val chartPartPath: String? = null,
        val chartRelTarget: String? = null
    ) : SlideElement() {
        fun plainTextSummary(): String = buildString {
            chart.title?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            for (grp in chart.plotGroups) {
                for (ser in grp.series) {
                    if (ser.name.isNotBlank()) append(ser.name).append(": ")
                    val pairs = ser.values.mapIndexed { idx, v ->
                        val cat = ser.categories.getOrNull(idx).orEmpty()
                        val vStr = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.2f".format(v)
                        if (cat.isNotBlank()) "$cat=$vStr" else vStr
                    }
                    if (pairs.isNotEmpty()) append(pairs.joinToString(", ")).append('\n')
                }
            }
        }.trim()
    }
}

data class ThemePalette(
    val dk1: Int = 0xFF0F172A.toInt(),
    val lt1: Int = 0xFFFFFFFF.toInt(),
    val dk2: Int = 0xFF1E293B.toInt(),
    val lt2: Int = 0xFFF1F5F9.toInt(),
    val accent1: Int = 0xFF2563EB.toInt(),
    val accent2: Int = 0xFFF97316.toInt(),
    val accent3: Int = 0xFF16A34A.toInt(),
    val accent4: Int = 0xFF9333EA.toInt(),
    val accent5: Int = 0xFF0D9488.toInt(),
    val accent6: Int = 0xFFDC2626.toInt()
)

data class SlideModel(
    val id: String = UUID.randomUUID().toString(),
    val background: SlideBackgroundSpec = SlideBackgroundSpec.Solid(0xFFFFFFFF.toInt()),
    val elements: MutableList<SlideElement> = mutableListOf(),
    val transition: SlideTransitionSpec = SlideTransitionSpec(),
    val speakerNotes: String = "",
    val originalSlideXmlPath: String? = null
) {
    fun deepCopy(): SlideModel = copy(elements = elements.toMutableList())
}

data class PresentationDeck(
    val title: String = "Presentation1.pptx",
    val slideSetup: PageSetupSpec = PageSetupSpec.A4_LANDSCAPE_SLIDE,
    val theme: ThemePalette = ThemePalette(),
    val slides: MutableList<SlideModel> = mutableListOf(),
    val activeSlideIndex: Int = 0,
    val originalOoxmlPackage: OoxmlPackage? = null
) {
    val activeSlide: SlideModel
        get() = slides[activeSlideIndex.coerceIn(0, (slides.size - 1).coerceAtLeast(0))]

    fun deepCopy(): PresentationDeck = copy(slides = slides.map { it.deepCopy() }.toMutableList())

    companion object {
        const val A4_LANDSCAPE_CX_EMU = 10692000L
        const val A4_LANDSCAPE_CY_EMU = 7560000L

        fun createBlankA4Landscape(name: String = "Presentation1.pptx"): PresentationDeck {
            val firstSlide = SlideModel(
                background = SlideBackgroundSpec.Solid(0xFFFFFFFF.toInt()),
                elements = mutableListOf(
                    SlideElement.ShapeElement(
                        xPt = 72.0,
                        yPt = 160.0,
                        widthPt = 697.0,
                        heightPt = 90.0,
                        shapeKind = ShapeKind.TEXT_BOX,
                        isTextBox = true,
                        paragraphs = listOf(
                            SlideTextParagraph(
                                runs = listOf(TextRunSpec("Click to add title", fontSizePt = 36f, bold = true, colorArgb = 0xFF0F172A.toInt())),
                                alignment = TextAlignMode.CENTER
                            )
                        )
                    ),
                    SlideElement.ShapeElement(
                        xPt = 120.0,
                        yPt = 270.0,
                        widthPt = 600.0,
                        heightPt = 60.0,
                        shapeKind = ShapeKind.TEXT_BOX,
                        isTextBox = true,
                        paragraphs = listOf(
                            SlideTextParagraph(
                                runs = listOf(TextRunSpec("Click to add subtitle", fontSizePt = 18f, colorArgb = 0xFF475569.toInt())),
                                alignment = TextAlignMode.CENTER
                            )
                        )
                    )
                )
            )
            return PresentationDeck(
                title = name,
                slideSetup = PageSetupSpec(
                    preset = PaperSizePreset.A4,
                    orientation = PageOrientation.LANDSCAPE,
                    widthPt = PageSetupSpec.A4_LONG_PT,
                    heightPt = PageSetupSpec.A4_SHORT_PT
                ),
                slides = mutableListOf(firstSlide)
            )
        }
    }
}
