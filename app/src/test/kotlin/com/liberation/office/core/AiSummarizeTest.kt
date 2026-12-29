package com.liberation.office.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AiSummarizeTest {
    @Test
    fun blankInputReturnsEmpty() {
        assertEquals("", AiService.summarize(""))
        assertEquals("", AiService.summarize("   \n  "))
    }

    @Test
    fun shortTextIsReturnedAsIs() {
        assertEquals("Hello world.", AiService.summarize("Hello world."))
    }

    @Test
    fun longTextReturnsShorterSummaryWithKeySentences() {
        val text = buildString {
            append("The quarterly budget review shows a strong increase in revenue across all regions. ")
            append("Team members discussed travel planning for the conference next month in detail. ")
            append("Revenue from online sales grew by twenty percent compared with last year. ")
            append("Several employees requested new chairs for the office meeting room. ")
            append("The budget committee approved the revenue plan for the next quarter. ")
            append("Lunch will be served in the cafeteria at noon on Friday afternoon. ")
            append("Additional budget funds were allocated to marketing and customer support. ")
            append("Parking spaces near the building entrance will be repainted this weekend. ")
        }
        val summary = AiService.summarize(text)
        assertTrue(summary.length < text.length)
        assertTrue(summary.contains("budget") || summary.contains("revenue"), "Summary: $summary")
    }

    @Test
    fun formatSummaryMakesBulletPoints() {
        val formatted = AiService.formatSummary("First point. Second point.")
        assertEquals("•  First point.\n\n•  Second point.", formatted)
    }

    @Test
    fun formatSummaryKeepsSingleSentence() {
        assertEquals("One line only.", AiService.formatSummary("One line only."))
    }

    @Test
    fun formatTranslationTidiesSpacingAndParagraphs() {
        val raw = "  Line one  \nline two\n\n\n\nLine three  "
        assertEquals("Line one\nline two\n\nLine three", AiService.formatTranslation(raw))
    }
}
