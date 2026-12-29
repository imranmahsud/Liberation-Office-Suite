package com.liberation.office.presenter

import com.liberation.office.core.OoxmlPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PresenterChartAndMineralsAuditTest {

    private val mineralsFile = File("""D:\WhatsappDataSynced\WhatsApp Documents\Minerals_Sector_Updated (5).pptx""")
    private val renderOutDir = File("build/reports/minerals_renders")

    @Test
    fun syntheticChartsAndSlideOrderingRoundTripAccurately() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, xml: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
                </Relationships>"""
            )
            // Deliberately order slide2 BEFORE slide10 BEFORE slide1 to verify <p:sldIdLst> r:id precedence over id="256" and alphabetical names!
            put(
                "ppt/presentation.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                    <p:sldIdLst>
                        <p:sldId id="256" r:id="rId10"/>
                        <p:sldId id="257" r:id="rId2"/>
                    </p:sldIdLst>
                    <p:sldSz cx="12192000" cy="6858000"/>
                </p:presentation>"""
            )
            put(
                "ppt/_rels/presentation.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide2.xml"/>
                    <Relationship Id="rId10" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide10.xml"/>
                </Relationships>"""
            )
            put(
                "ppt/slides/slide10.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                    <p:cSld><p:spTree>
                        <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                        <p:graphicFrame>
                            <p:nvGraphicFramePr><p:cNvPr id="2" name="Chart 1"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
                            <p:xfrm><a:off x="635000" y="1270000"/><a:ext cx="5080000" cy="3810000"/></p:xfrm>
                            <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/chart">
                                <c:chart xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" r:id="rId2"/>
                            </a:graphicData></a:graphic>
                        </p:graphicFrame>
                    </p:spTree></p:cSld>
                </p:sld>"""
            )
            put(
                "ppt/slides/_rels/slide10.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart" Target="../charts/chart1.xml"/>
                </Relationships>"""
            )
            put(
                "ppt/slides/slide2.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                    <p:cSld><p:spTree>
                        <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                        <p:graphicFrame>
                            <p:nvGraphicFramePr><p:cNvPr id="3" name="Doughnut"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
                            <p:xfrm><a:off x="635000" y="1270000"/><a:ext cx="3810000" cy="3810000"/></p:xfrm>
                            <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/chart">
                                <c:chart xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" r:id="rId2"/>
                            </a:graphicData></a:graphic>
                        </p:graphicFrame>
                    </p:spTree></p:cSld>
                </p:sld>"""
            )
            put(
                "ppt/slides/_rels/slide2.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart" Target="../charts/chart2.xml"/>
                </Relationships>"""
            )
            put(
                "ppt/charts/chart1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                    <c:chart>
                        <c:title><c:tx><c:rich><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Regional Output</a:t></a:r></a:p></c:rich></c:tx></c:title>
                        <c:autoTitleDeleted val="0"/>
                        <c:plotArea>
                            <c:barChart>
                                <c:barDir val="bar"/>
                                <c:grouping val="stacked"/>
                                <c:ser>
                                    <c:idx val="0"/>
                                    <c:tx><c:v>Active</c:v></c:tx>
                                    <c:spPr><a:solidFill><a:srgbClr val="0F4D2A"/></a:solidFill></c:spPr>
                                    <c:dLbls><c:numFmt formatCode="#,##0;;;"/><c:showVal val="1"/></c:dLbls>
                                    <c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>North</c:v></c:pt><c:pt idx="1"><c:v>South</c:v></c:pt></c:strLit></c:cat>
                                    <c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>45</c:v></c:pt><c:pt idx="1"><c:v>0</c:v></c:pt></c:numLit></c:val>
                                </c:ser>
                            </c:barChart>
                            <c:catAx><c:scaling><c:orientation val="maxMin"/></c:scaling><c:delete val="0"/></c:catAx>
                            <c:valAx><c:delete val="1"/></c:valAx>
                        </c:plotArea>
                        <c:legend><c:legendPos val="t"/></c:legend>
                    </c:chart>
                </c:chartSpace>"""
            )
            put(
                "ppt/charts/chart2.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                    <c:chart>
                        <c:autoTitleDeleted val="1"/>
                        <c:plotArea>
                            <c:doughnutChart>
                                <c:varyColors val="1"/>
                                <c:ser>
                                    <c:idx val="0"/>
                                    <c:cat><c:strLit><c:ptCount val="2"/><c:pt idx="0"><c:v>Used</c:v></c:pt><c:pt idx="1"><c:v>Free</c:v></c:pt></c:strLit></c:cat>
                                    <c:val><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>72</c:v></c:pt><c:pt idx="1"><c:v>28</c:v></c:pt></c:numLit></c:val>
                                </c:ser>
                                <c:holeSize val="74"/>
                            </c:doughnutChart>
                        </c:plotArea>
                    </c:chart>
                </c:chartSpace>"""
            )
        }

        val deck = PptxCodec.read(baos.toByteArray(), "SyntheticCharts.pptx")
        assertEquals(2, deck.slides.size)
        assertEquals("ppt/slides/slide10.xml", deck.slides[0].originalSlideXmlPath)
        assertEquals("ppt/slides/slide2.xml", deck.slides[1].originalSlideXmlPath)

        val c1 = deck.slides[0].elements.filterIsInstance<SlideElement.ChartElement>().single()
        assertEquals("Regional Output", c1.chart.title)
        assertEquals(ChartLegendPos.TOP, c1.chart.legendPos)
        assertTrue(c1.chart.catAxis.reversed)
        assertFalse(c1.chart.valAxis.visible)
        assertEquals(ChartPlotKind.BAR_HORIZONTAL, c1.chart.plotGroups.single().kind)
        assertEquals(ChartGrouping.STACKED, c1.chart.plotGroups.single().grouping)
        assertEquals("", OoxmlChartParser.formatChartNumber(0.0, "#,##0;;;"))
        assertEquals("45", OoxmlChartParser.formatChartNumber(45.0, "#,##0;;;"))

        val c2 = deck.slides[1].elements.filterIsInstance<SlideElement.ChartElement>().single()
        assertEquals(ChartPlotKind.DOUGHNUT, c2.chart.plotGroups.single().kind)
        assertEquals(74f, c2.chart.plotGroups.single().holeSizePct, 0.01f)

        // Verify lossless write + re-read round-trip preserves both ChartElements!
        val roundTrippedBytes = PptxCodec.write(deck)
        val reloaded = PptxCodec.read(roundTrippedBytes, "SyntheticCharts.pptx")
        assertEquals(2, reloaded.slides.size)
        assertEquals(1, reloaded.slides[0].elements.filterIsInstance<SlideElement.ChartElement>().size)
        assertEquals(1, reloaded.slides[1].elements.filterIsInstance<SlideElement.ChartElement>().size)
    }

    @Test
    fun mineralsSectorUpdated5PresentationAuditsAndRendersAllSlidesReadOnly() {
        Assume.assumeTrue("Minerals_Sector_Updated (5).pptx not present", mineralsFile.exists())
        val origLen = mineralsFile.length()
        val origMtime = mineralsFile.lastModified()

        try {
            val deck = PptxCodec.read(OoxmlPackage.openReadOnlyFile(mineralsFile), mineralsFile.name)
            assertEquals(17, deck.slides.size)

            // 1. Verify exact <p:sldIdLst> presentation order (slide1..slide17, NOT alphabetical slide1, slide10, slide11...)
            for (i in 0 until 17) {
                assertEquals("ppt/slides/slide${i + 1}.xml", deck.slides[i].originalSlideXmlPath)
            }

            // 2. Verify zero "[Chart]" placeholder shapes remain anywhere in the deck
            for ((idx, slide) in deck.slides.withIndex()) {
                val leakedChartPlaceholder = slide.elements
                    .filterIsInstance<SlideElement.ShapeElement>()
                    .any { it.fullText().contains("[Chart]") }
                assertFalse("Slide ${idx + 1} must not contain [Chart] placeholder text", leakedChartPlaceholder)
            }

            // 3. Verify all 5 native ChartElements on Slides 7, 10, 15, 16, 17
            val chartSlides = listOf(6, 9, 14, 15, 16)
            for (sIdx in chartSlides) {
                val charts = deck.slides[sIdx].elements.filterIsInstance<SlideElement.ChartElement>()
                assertEquals("Slide ${sIdx + 1} must contain 1 ChartElement", 1, charts.size)
            }

            // Slide 7 (index 6): Horizontal Stacked Bar with 3 series + top legend + selective point data labels
            val s7Chart = deck.slides[6].elements.filterIsInstance<SlideElement.ChartElement>().single().chart
            assertEquals(ChartLegendPos.TOP, s7Chart.legendPos)
            assertTrue(s7Chart.catAxis.reversed)
            assertFalse(s7Chart.valAxis.visible)
            val s7Grp = s7Chart.plotGroups.single()
            assertEquals(ChartPlotKind.BAR_HORIZONTAL, s7Grp.kind)
            assertEquals(ChartGrouping.STACKED, s7Grp.grouping)
            assertEquals(3, s7Grp.series.size)
            assertEquals("Prospecting licence", s7Grp.series[0].name)
            assertEquals("Small-scale mining lease", s7Grp.series[1].name)
            assertEquals("Other types", s7Grp.series[2].name)
            assertEquals(0xFF0B3D20.toInt(), s7Grp.series[0].fillColorArgb)
            assertEquals(0xFFC9A227.toInt(), s7Grp.series[1].fillColorArgb)
            assertEquals(0xFF9CA3AF.toInt(), s7Grp.series[2].fillColorArgb)
            assertEquals("Mohmand (241)", s7Grp.series[0].categories.first())
            assertEquals(156.0, s7Grp.series[0].values.first(), 0.01)
            assertTrue("Point 0 data label should be visible", s7Grp.series[0].pointDataLabels[0]?.showVal == true)
            assertEquals(0xFFFFFFFF.toInt(), s7Grp.series[0].pointDataLabels[0]?.colorArgb)
            assertFalse("Default series data label should be off for unlabelled tiny bars", s7Grp.series[0].defaultDataLabels?.showVal == true)

            // Slide 10 (index 9): Geological Mapping progress horizontal bar (accent4 = #A23B3B, max=110)
            val s10Chart = deck.slides[9].elements.filterIsInstance<SlideElement.ChartElement>().single().chart
            assertEquals(ChartLegendPos.NONE, s10Chart.legendPos)
            assertEquals(110.0, s10Chart.valAxis.maxVal ?: 0.0, 0.01)
            val s10Ser = s10Chart.plotGroups.single().series.single()
            assertEquals(0xFFA23B3B.toInt(), s10Ser.fillColorArgb)
            assertEquals("Bajaur", s10Ser.categories.first())
            assertEquals(100.0, s10Ser.values.first(), 0.01)
            assertEquals("Kurram", s10Ser.categories.last())
            assertEquals(0.0, s10Ser.values.last(), 0.01)

            // Slide 10 hanging bullets & rounded card corner radius
            val s10BulletShape = deck.slides[9].elements.filterIsInstance<SlideElement.ShapeElement>()
                .firstOrNull { it.fullText().contains("Revised PC-I of Rs 330.80m") }
            assertNotNull(s10BulletShape)
            val firstBulletP = s10BulletShape!!.paragraphs.first()
            assertTrue(firstBulletP.bulleted)
            assertEquals(27f, firstBulletP.marginLeftPt, 0.5f)
            assertEquals(-27f, firstBulletP.firstLineIndentPt, 0.5f)
            assertEquals(6f, firstBulletP.spaceAfterPt, 0.5f)

            // Slide 4 (index 3) dashed border on "Supporting Staff" box
            val s4DashedBox = deck.slides[3].elements.filterIsInstance<SlideElement.ShapeElement>()
                .firstOrNull { it.strokeDashKind == "dash" }
            assertNotNull("Slide 4 organogram Supporting Staff box must have dash stroke", s4DashedBox)

            // Slide 9 (index 8) multi-paragraph per-run bold inside table cell
            val s9Table = deck.slides[8].elements.filterIsInstance<SlideElement.TableElement>().single()
            val s9CellParas = s9Table.cellParagraphs[1][4]
            assertEquals(2, s9CellParas.size)
            assertFalse(s9CellParas[0].runs.first().bold)
            assertTrue("Second paragraph 'Managed By Mineral Development Department' must be bold", s9CellParas[1].runs.first().bold)

            // Slide 16 (index 15): Inspectorate of Mines table row 9 ("Mines Rescue Centre (Orakzai)") + bold Total + chart
            val s16Table = deck.slides[15].elements.filterIsInstance<SlideElement.TableElement>().single()
            assertEquals("Mines Rescue Centre (Orakzai)", s16Table.rows[9][0])
            assertEquals(TextVerticalAnchor.MIDDLE, s16Table.cellVerticalAnchors[9][0])
            assertEquals(0xFFD9D3B8.toInt(), s16Table.cellBorders[9][0].top.colorArgb)
            assertTrue("Total row must be bold", s16Table.cellTextBold[10].all { it })
            val s16Ser = deck.slides[15].elements.filterIsInstance<SlideElement.ChartElement>().single().chart.plotGroups.single().series.single()
            assertEquals(0xFF0F4D2A.toInt(), s16Ser.fillColorArgb)
            assertEquals(listOf(7.0, 6.0, 5.0, 2.0, 1.0, 1.0, 0.0, 0.0, 0.0), s16Ser.values)

            // Slide 14 (index 13): End slide KP Government emblem image from slideLayout3
            val s14Images = deck.slides[13].elements.filterIsInstance<SlideElement.ImageElement>()
            assertEquals("Slide 14 End layout must show KP emblem image", 1, s14Images.size)

            // Render all 17 slides via JvmSlideRenderer to build/reports/minerals_renders for visual verification
            renderOutDir.mkdirs()
            for (i in deck.slides.indices) {
                val res = PresenterTitlePageVisualAuditTest.JvmSlideRenderer.render(deck.slides[i], deck.slideSetup, widthPx = 1280)
                assertTrue("Slide ${i + 1} render must not be uniform blank", PresenterTitlePageVisualAuditTest.JvmAwt.hasMultipleDistinctColors(res.image))
                val outPng = File(renderOutDir, "Minerals_S${"%02d".format(i + 1)}.png")
                PresenterTitlePageVisualAuditTest.JvmAwt.writePng(res.image, outPng)
            }
        } finally {
            assertEquals("Corpus file length must remain unchanged", origLen, mineralsFile.length())
            assertEquals("Corpus file mtime must remain unchanged", origMtime, mineralsFile.lastModified())
        }
    }
}
