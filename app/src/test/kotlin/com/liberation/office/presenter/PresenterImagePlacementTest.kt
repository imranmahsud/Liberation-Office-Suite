package com.liberation.office.presenter

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.UnitConv
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PresenterImagePlacementTest {

    private val minimalPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53,
        0xDE.toByte(), 0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41,
        0x54, 0x08, 0xD7.toByte(), 0x63, 0xF8.toByte(), 0xCF.toByte(),
        0xC0.toByte(), 0x00, 0x00, 0x03, 0x01, 0x01, 0x00, 0x18,
        0xDD.toByte(), 0x8D.toByte(), 0xB0.toByte(), 0x00, 0x00, 0x00,
        0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
    )

    private fun buildTestPptx(
        slideXml: String,
        layoutXml: String,
        extraParts: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
            put(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
                </Relationships>""".toByteArray()
            )
            put(
                "ppt/presentation.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                    <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
                    <p:sldIdLst><p:sldId id="256" r:id="rId2"/></p:sldIdLst>
                    <p:sldSz cx="12192000" cy="6858000"/>
                </p:presentation>""".toByteArray()
            )
            put(
                "ppt/_rels/presentation.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
                </Relationships>""".toByteArray()
            )
            put(
                "ppt/slideMasters/slideMaster1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                    <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
                    <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6"/>
                    <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
                </p:sldMaster>""".toByteArray()
            )
            put(
                "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
                </Relationships>""".toByteArray()
            )
            put("ppt/slideLayouts/slideLayout1.xml", layoutXml.toByteArray())
            put(
                "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
                </Relationships>""".toByteArray()
            )
            put("ppt/slides/slide1.xml", slideXml.toByteArray())
            if (!extraParts.containsKey("ppt/slides/_rels/slide1.xml.rels")) {
                put(
                    "ppt/slides/_rels/slide1.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
                        <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/image1.png"/>
                    </Relationships>""".toByteArray()
                )
            }
            put("ppt/media/image1.png", minimalPng)
            extraParts.forEach { (k, v) -> put(k, v) }
        }
        return baos.toByteArray()
    }

    @Test
    fun picturePlaceholderWithoutXfrmInheritsLayoutBoundsAndSuppressesPrompt() {
        val layoutXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
            <p:cSld><p:spTree>
                <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                <p:sp>
                    <p:nvSpPr><p:cNvPr id="11" name="Photo Slot"/><p:cNvSpPr/><p:nvPr><p:ph type="pic" idx="109" hasCustomPrompt="1"/></p:nvPr></p:nvSpPr>
                    <p:spPr><a:xfrm><a:off x="6227064" y="2240280"/><a:ext cx="5504688" cy="4206240"/></a:xfrm></p:spPr>
                    <p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>Insert post-completion / current photo</a:t></a:r></a:p></p:txBody>
                </p:sp>
            </p:spTree></p:cSld>
        </p:sldLayout>"""

        val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
            <p:cSld><p:spTree>
                <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                <p:pic>
                    <p:nvPicPr><p:cNvPr id="17" name="PicPh"/><p:cNvPicPr/><p:nvPr><p:ph type="pic" idx="109"/></p:nvPr></p:nvPicPr>
                    <p:blipFill><a:blip r:embed="rId2"/><a:srcRect l="-25000" r="10000"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>
                    <p:spPr><a:prstGeom prst="roundRect"><a:avLst/></a:prstGeom></p:spPr>
                </p:pic>
            </p:spTree></p:cSld>
        </p:sld>"""

        val deck = PptxCodec.read(buildTestPptx(slideXml, layoutXml), "PhPic.pptx")
        val slide = deck.slides.first()
        val images = slide.elements.filterIsInstance<SlideElement.ImageElement>()
        assertEquals(1, images.size)
        val pic = images.first()
        assertEquals(UnitConv.emuToPt(6227064L), pic.xPt, 0.2)
        assertEquals(UnitConv.emuToPt(2240280L), pic.yPt, 0.2)
        assertEquals(UnitConv.emuToPt(5504688L), pic.widthPt, 0.2)
        assertEquals(UnitConv.emuToPt(4206240L), pic.heightPt, 0.2)
        assertEquals(-0.25f, pic.cropLeftPct, 0.001f)
        assertEquals(0.10f, pic.cropRightPct, 0.001f)
        assertEquals(ShapeKind.ROUNDED_RECT, pic.clipShapeKind)

        val promptLeak = slide.elements.filterIsInstance<SlideElement.ShapeElement>()
            .any { it.fullText().contains("Insert post-completion") }
        assertFalse("Layout picture prompt must not leak onto slide", promptLeak)
    }

    @Test
    fun rotatedGroupAndOleFallbackPictureAndEmfDibAreResolvedAccurately() {
        val layoutXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
            <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
        </p:sldLayout>"""

        val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:v="urn:schemas-microsoft-com:vml">
            <p:cSld><p:spTree>
                <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
                <p:grpSp>
                    <p:nvGrpSpPr><p:cNvPr id="2" name="G"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
                    <p:grpSpPr>
                        <a:xfrm rot="5400000" flipH="1">
                            <a:off x="1270000" y="1270000"/><a:ext cx="2540000" cy="1270000"/>
                            <a:chOff x="0" y="0"/><a:chExt cx="2540000" cy="1270000"/>
                        </a:xfrm>
                    </p:grpSpPr>
                    <p:pic>
                        <p:nvPicPr><p:cNvPr id="3" name="ChildPic"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
                        <p:blipFill><a:blip r:embed="rId2"/></p:blipFill>
                        <p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1270000" cy="635000"/></a:xfrm></p:spPr>
                    </p:pic>
                </p:grpSp>
                <p:graphicFrame>
                    <p:nvGraphicFramePr><p:cNvPr id="4" name="OleObj"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
                    <p:xfrm><a:off x="5080000" y="1270000"/><a:ext cx="2540000" cy="2540000"/></p:xfrm>
                    <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/presentationml/2006/ole">
                        <mc:AlternateContent>
                            <mc:Choice Requires="v"><p:oleObj r:id="rId99"><p:embed/></p:oleObj></mc:Choice>
                            <mc:Fallback><p:oleObj r:id="rId99"><p:embed/>
                                <p:pic>
                                    <p:nvPicPr><p:cNvPr id="5" name="Preview"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
                                    <p:blipFill><a:blip r:embed="rId3"/></p:blipFill>
                                    <p:spPr><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
                                </p:pic>
                            </p:oleObj></mc:Fallback>
                        </mc:AlternateContent>
                    </a:graphicData></a:graphic>
                </p:graphicFrame>
            </p:spTree></p:cSld>
        </p:sld>"""

        // Construct a minimal EMF containing EMR_STRETCHDIBITS (recType=81) with a 40-byte BITMAPINFOHEADER + 4-byte pixel
        val emfBuf = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        emfBuf.putInt(81) // EMR_STRETCHDIBITS
        emfBuf.putInt(128) // recSize
        emfBuf.position(48)
        emfBuf.putInt(80) // offBmiSrc
        emfBuf.putInt(40) // cbBmiSrc
        emfBuf.putInt(120) // offBitsSrc
        emfBuf.putInt(4) // cbBitsSrc
        emfBuf.position(80)
        emfBuf.putInt(40) // biSize
        emfBuf.putInt(1) // biWidth
        emfBuf.putInt(1) // biHeight

        val extraRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/image1.png"/>
            <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/image2.emf"/>
        </Relationships>""".toByteArray()

        val deck = PptxCodec.read(
            buildTestPptx(
                slideXml,
                layoutXml,
                mapOf(
                    "ppt/slides/_rels/slide1.xml.rels" to extraRels,
                    "ppt/media/image2.emf" to emfBuf.array()
                )
            ),
            "GroupAndOle.pptx"
        )
        val images = deck.slides.first().elements.filterIsInstance<SlideElement.ImageElement>()
        assertEquals(2, images.size)

        val grpPic = images[0]
        assertTrue(grpPic.flipH)
        assertEquals(90f, grpPic.rotationDeg, 0.5f)
        // Group center = (200, 150), child before post-transform = (100..200, 100..150), center=(150,125)
        // After flipH around 200 -> center=(250,125), after +90 deg rot around (200,150) -> center=(225,200) -> x=175, y=175
        assertEquals(175.0, grpPic.xPt, 0.5)
        assertEquals(175.0, grpPic.yPt, 0.5)

        val olePreview = images[1]
        assertEquals(400.0, olePreview.xPt, 0.2)
        assertEquals(100.0, olePreview.yPt, 0.2)
        assertEquals(200.0, olePreview.widthPt, 0.2)
        assertEquals(200.0, olePreview.heightPt, 0.2)
        val bmpBytes = olePreview.imageSource?.readBytes()
        assertNotNull(bmpBytes)
        assertEquals('B'.code.toByte(), bmpBytes!![0])
        assertEquals('M'.code.toByte(), bmpBytes[1])
    }

    @Test
    fun dfcSchemesSlide22And26PhotosHaveValidLayoutBounds() {
        val dfcFile = File("""D:\WhatsappDataSynced\WhatsApp Documents\DFC Schemes Photo Presentation 2026.pptx""")
        if (!dfcFile.exists()) return
        val deck = PptxCodec.read(OoxmlPackage.openReadOnlyFile(dfcFile), dfcFile.name)
        for (idx in listOf(21, 25)) {
            val slide = deck.slides[idx]
            val imgs = slide.elements.filterIsInstance<SlideElement.ImageElement>()
            assertTrue("Slide ${idx + 1} should have at least 1 image", imgs.isNotEmpty())
            for (img in imgs) {
                assertTrue("Slide ${idx + 1} image width should be > 100pt, got ${img.widthPt}", img.widthPt > 100.0)
                assertTrue("Slide ${idx + 1} image height should be > 100pt, got ${img.heightPt}", img.heightPt > 100.0)
                assertTrue("Slide ${idx + 1} image xPt should be >= 20pt, got ${img.xPt}", img.xPt >= 20.0)
            }
        }
    }
}
