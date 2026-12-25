package com.liberation.office.presenter

import com.liberation.office.core.ImageSource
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
    ELLIPSE("ellipse", "Oval"),
    TRIANGLE("triangle", "Triangle"),
    RIGHT_TRIANGLE("rtTriangle", "Right Triangle"),
    DIAMOND("diamond", "Diamond"),
    PENTAGON("pentagon", "Pentagon"),
    HEXAGON("hexagon", "Hexagon"),
    STAR_5("star5", "5-Point Star"),
    ARROW_RIGHT("rightArrow", "Right Arrow"),
    ARROW_LEFT("leftArrow", "Left Arrow"),
    CALLOUT_RECT("wedgeRectCallout", "Callout"),
    LINE("line", "Line"),
    TEXT_BOX("rect", "Text Box")
}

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
    data class LinearGradient(val startArgb: Int, val endArgb: Int, val angleDeg: Float = 135f) : SlideBackgroundSpec()
    data class Image(val imageSource: ImageSource) : SlideBackgroundSpec()
}

data class SlideTextParagraph(
    val runs: List<TextRunSpec> = listOf(TextRunSpec("")),
    val alignment: TextAlignMode = TextAlignMode.LEFT,
    val bulleted: Boolean = false
) {
    fun fullText(): String = runs.joinToString("") { it.text }
}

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
        val strokeColorArgb: Int? = null,
        val strokeWidthPt: Float = 1.5f,
        val paragraphs: List<SlideTextParagraph> = emptyList(),
        val isTextBox: Boolean = false,
        val verticalAnchor: TextVerticalAnchor = TextVerticalAnchor.TOP,
        val autoFitFont: Boolean = false,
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
        val isMasterDecorative: Boolean = false
    ) : SlideElement() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImageElement) return false
            return id == other.id && xPt == other.xPt && yPt == other.yPt
        }

        override fun hashCode(): Int = id.hashCode()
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
        val cellFills: List<List<Int?>> = emptyList()
    ) : SlideElement()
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
