package com.liberation.office.presenter

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PaperSizePreset
import com.liberation.office.worder.TextRunSpec
import org.junit.Assert.*
import org.junit.Test

class PresenterRoundTripTest {

    @Test
    fun defaultDeckIsA4LandscapeAndRoundTripsPptxAndPptxx() {
        val deck = PresentationDeck.createBlankA4Landscape("Deck.pptxx")
        assertEquals(PaperSizePreset.A4, deck.slideSetup.preset)
        assertEquals(PageOrientation.LANDSCAPE, deck.slideSetup.orientation)

        deck.slides[0].elements.add(
            SlideElement.ShapeElement(
                xPt = 100.0,
                yPt = 100.0,
                widthPt = 240.0,
                heightPt = 120.0,
                shapeKind = ShapeKind.STAR_5,
                fillColorArgb = 0xFFF97316.toInt(),
                paragraphs = listOf(SlideTextParagraph(listOf(TextRunSpec("Milestone"))))
            )
        )
        deck.slides[0] = deck.slides[0].copy(
            transition = SlideTransitionSpec(SlideTransitionKind.FADE),
            speakerNotes = "Discuss A4 landscape layout."
        )

        val bytes = PptxCodec.write(deck)
        val pkg = OoxmlPackage.readFromBytes(bytes)
        val presXml = pkg.getText("ppt/presentation.xml").orEmpty()
        assertTrue(presXml.contains("""cx="10692000""""))
        assertTrue(presXml.contains("""cy="7560000""""))
        assertTrue(presXml.contains("""type="A4""""))

        val appXml = pkg.getText("docProps/app.xml").orEmpty()
        assertTrue(appXml.contains("<Application>Microsoft Office PowerPoint</Application>"))

        val reloaded = PptxCodec.read(bytes, "Deck.pptxx")
        assertEquals(PaperSizePreset.A4, reloaded.slideSetup.preset)
        assertEquals(PageOrientation.LANDSCAPE, reloaded.slideSetup.orientation)
        assertEquals(3, reloaded.slides[0].elements.size)
        assertEquals(SlideTransitionKind.FADE, reloaded.slides[0].transition.kind)
        assertEquals("Discuss A4 landscape layout.", reloaded.slides[0].speakerNotes)
    }
}
