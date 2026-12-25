package com.liberation.office.worder

import com.liberation.office.core.ImageSource
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.PaperSizePreset
import java.util.UUID

enum class TextAlignMode { LEFT, CENTER, RIGHT, JUSTIFY }

enum class ListKind { NONE, BULLET, DECIMAL, LOWER_ALPHA, LOWER_ROMAN }

enum class ParagraphStyleId(val label: String, val defaultFontSizePt: Float, val defaultBold: Boolean) {
    NORMAL("Normal", 11f, false),
    HEADING_1("Heading 1", 20f, true),
    HEADING_2("Heading 2", 15f, true),
    HEADING_3("Heading 3", 13f, true),
    TITLE("Title", 26f, true),
    SUBTITLE("Subtitle", 14f, false),
    QUOTE("Quote", 11f, false)
}

data class TextRunSpec(
    val text: String,
    val fontFamily: String = "Calibri",
    val fontSizePt: Float = 11f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val superscript: Boolean = false,
    val subscript: Boolean = false,
    val colorArgb: Int = 0xFF000000.toInt(),
    val highlightColorArgb: Int? = null
)

sealed class BlockElement {
    abstract val id: String

    data class ParagraphBlock(
        override val id: String = UUID.randomUUID().toString(),
        val runs: List<TextRunSpec> = listOf(TextRunSpec("")),
        val styleId: ParagraphStyleId = ParagraphStyleId.NORMAL,
        val alignment: TextAlignMode = TextAlignMode.LEFT,
        val lineSpacingMultiplier: Float = 1.15f,
        val spaceBeforePt: Float = 0f,
        val spaceAfterPt: Float = 6f,
        val leftIndentPt: Float = 0f,
        val rightIndentPt: Float = 0f,
        val firstLineIndentPt: Float = 0f,
        val listKind: ListKind = ListKind.NONE,
        val listLevel: Int = 0,
        val shadingColorArgb: Int? = null,
        val hasBottomBorder: Boolean = false
    ) : BlockElement() {
        fun fullText(): String = runs.joinToString("") { it.text }
    }

    data class TableCellSpec(
        val paragraphs: List<ParagraphBlock> = listOf(ParagraphBlock()),
        val shadingColorArgb: Int? = null,
        val borderColorArgb: Int = 0xFF94A3B8.toInt(),
        val borderWidthPt: Float = 0.75f,
        val gridSpan: Int = 1,
        val isVMergeContinue: Boolean = false
    )

    data class TableRowSpec(
        val cells: List<TableCellSpec>,
        val isHeader: Boolean = false
    )

    data class TableBlock(
        override val id: String = UUID.randomUUID().toString(),
        val colWidthsPt: List<Double>,
        val rows: List<TableRowSpec>
    ) : BlockElement()

    data class InlineImageBlock(
        override val id: String = UUID.randomUUID().toString(),
        val imageBytes: ByteArray = ByteArray(0),
        val mimeType: String = "image/png",
        val widthPt: Double,
        val heightPt: Double,
        val alignment: TextAlignMode = TextAlignMode.CENTER,
        val mediaPath: String? = null,
        val imageSource: ImageSource? = null
    ) : BlockElement() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is InlineImageBlock) return false
            return id == other.id && widthPt == other.widthPt && heightPt == other.heightPt
        }

        override fun hashCode(): Int = id.hashCode()
    }

    data class PageBreakBlock(
        override val id: String = UUID.randomUUID().toString()
    ) : BlockElement()

    data class HorizontalRuleBlock(
        override val id: String = UUID.randomUUID().toString()
    ) : BlockElement()
}

data class HeaderFooterSpec(
    val headerText: String = "",
    val footerText: String = "",
    val showPageNumbers: Boolean = true
)

data class WordDocumentModel(
    val title: String = "Document1.docx",
    val pageSetup: PageSetupSpec = PageSetupSpec.A4_PORTRAIT_WORD,
    val headerFooter: HeaderFooterSpec = HeaderFooterSpec(),
    val blocks: MutableList<BlockElement> = mutableListOf(
        BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("")))
    ),
    val originalOoxmlPackage: OoxmlPackage? = null
) {
    fun wordCount(): Int {
        var words = 0
        for (b in blocks) {
            if (b is BlockElement.ParagraphBlock) {
                val txt = b.fullText().trim()
                if (txt.isNotEmpty()) words += txt.split(Regex("\\s+")).size
            } else if (b is BlockElement.TableBlock) {
                for (r in b.rows) for (c in r.cells) for (p in c.paragraphs) {
                    val txt = p.fullText().trim()
                    if (txt.isNotEmpty()) words += txt.split(Regex("\\s+")).size
                }
            }
        }
        return words
    }

    fun charCount(): Int = blocks.sumOf { b ->
        when (b) {
            is BlockElement.ParagraphBlock -> b.fullText().length
            is BlockElement.TableBlock -> b.rows.sumOf { r -> r.cells.sumOf { c -> c.paragraphs.sumOf { it.fullText().length } } }
            else -> 0
        }
    }

    fun paragraphCount(): Int = blocks.count { it is BlockElement.ParagraphBlock }.coerceAtLeast(1)

    fun deepCopy(): WordDocumentModel = copy(blocks = blocks.toMutableList())

    companion object {
        fun createBlankA4Portrait(name: String = "Document1.docx"): WordDocumentModel =
            WordDocumentModel(
                title = name,
                pageSetup = PageSetupSpec(
                    preset = PaperSizePreset.A4,
                    orientation = PageOrientation.PORTRAIT,
                    widthPt = PageSetupSpec.A4_SHORT_PT,
                    heightPt = PageSetupSpec.A4_LONG_PT,
                    margins = MarginsPt.NORMAL_1_INCH
                ),
                blocks = mutableListOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(""))))
            )
    }
}
