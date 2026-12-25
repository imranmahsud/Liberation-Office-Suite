package com.liberation.office.presenter

import com.liberation.office.core.ImageSource
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.UnitConv
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import org.apache.poi.ddf.EscherChildAnchorRecord
import org.apache.poi.ddf.EscherClientAnchorRecord
import org.apache.poi.ddf.EscherContainerRecord
import org.apache.poi.ddf.EscherOptRecord
import org.apache.poi.ddf.EscherRecord
import org.apache.poi.ddf.EscherSimpleProperty
import org.apache.poi.hslf.record.Document
import org.apache.poi.hslf.record.EscherTextboxWrapper
import org.apache.poi.hslf.record.Record
import org.apache.poi.hslf.record.Slide
import org.apache.poi.hslf.record.TextBytesAtom
import org.apache.poi.hslf.record.TextCharsAtom
import org.apache.poi.hslf.usermodel.HSLFSlideShowImpl
import org.apache.poi.util.LittleEndian
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

/**
 * Pure-integer binary .ppt (OLE2 / HSLF) codec backed by POI HSLFSlideShowImpl + low-level records.
 * Avoids HSLFSlideShow / HSLFShape wrappers completely so zero java.awt.* classes are ever referenced.
 */
object PptBinaryCodec {

    fun isOle2Binary(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()

    fun readFile(file: File, fileName: String): PresentationDeck {
        val hdr = ByteArray(4)
        FileInputStream(file).use { it.read(hdr) }
        if (!isOle2Binary(hdr)) {
            return PptxCodec.read(com.liberation.office.core.OoxmlPackage.openReadOnlyFile(file), fileName)
        }
        return FileInputStream(file).use { readStream(it, fileName) }
    }

    fun read(bytes: ByteArray, fileName: String): PresentationDeck {
        if (!isOle2Binary(bytes)) {
            return PptxCodec.read(bytes, fileName)
        }
        return readStream(ByteArrayInputStream(bytes), fileName)
    }

    private fun readStream(input: java.io.InputStream, fileName: String): PresentationDeck {
        val hslfImpl = HSLFSlideShowImpl(input)
        val records: Array<Record> = hslfImpl.records
        val pictures = extractPicturesWithoutAwt(hslfImpl)

        var slideSetup = PageSetupSpec.A4_LANDSCAPE_SLIDE
        val docRecord = records.filterIsInstance<Document>().firstOrNull()
        if (docRecord != null) {
            val atom = docRecord.documentAtom
            if (atom != null && atom.slideSizeX > 0 && atom.slideSizeY > 0) {
                slideSetup = PageSetupSpec.fromDimensionsPt(
                    widthPt = UnitConv.masterToPt(atom.slideSizeX.toInt()),
                    heightPt = UnitConv.masterToPt(atom.slideSizeY.toInt()),
                    margins = MarginsPt.ZERO
                )
            }
        }

        val slideRecords = records.filterIsInstance<Slide>()
        val slides = slideRecords.map { sRec ->
            val elements = mutableListOf<SlideElement>()
            val ppd = sRec.ppDrawing
            val tbWrappers = try { ppd?.textboxWrappers?.toList().orEmpty() } catch (_: Throwable) { emptyList() }
            var tbCursor = 0

            if (ppd != null) {
                for (r in ppd.escherRecords) {
                    walkEscherShapes(r, slideSetup, pictures, tbWrappers, { tbWrappers.getOrNull(tbCursor++) }, elements)
                }
            }

            // Fallback if no Escher shapes produced text
            if (elements.isEmpty()) {
                val texts = mutableListOf<String>()
                collectTextsRecursive(sRec, texts)
                texts.forEachIndexed { idx, txt ->
                    val clean = txt.replace('\r', '\n').trim()
                    if (clean.isNotEmpty()) {
                        elements.add(
                            SlideElement.ShapeElement(
                                xPt = 48.0,
                                yPt = 48.0 + idx * 80.0,
                                widthPt = slideSetup.widthPt - 96.0,
                                heightPt = 72.0,
                                shapeKind = ShapeKind.TEXT_BOX,
                                isTextBox = true,
                                paragraphs = clean.lines().map { line ->
                                    SlideTextParagraph(
                                        runs = listOf(TextRunSpec(line, fontSizePt = if (idx == 0) 26f else 16f, bold = idx == 0)),
                                        alignment = TextAlignMode.LEFT
                                    )
                                }
                            )
                        )
                    }
                }
            }

            SlideModel(
                background = SlideBackgroundSpec.Solid(0xFFFFFFFF.toInt()),
                elements = elements
            )
        }.toMutableList()

        hslfImpl.close()
        if (slides.isEmpty()) {
            return PresentationDeck.createBlankA4Landscape(fileName).copy(slideSetup = slideSetup)
        }
        return PresentationDeck(
            title = fileName,
            slideSetup = slideSetup,
            slides = slides
        )
    }

    private fun walkEscherShapes(
        rec: EscherRecord,
        slideSetup: PageSetupSpec,
        pictures: List<ByteArray>,
        tbWrappers: List<EscherTextboxWrapper>,
        nextWrapper: () -> EscherTextboxWrapper?,
        out: MutableList<SlideElement>
    ) {
        if (rec !is EscherContainerRecord) return
        if (rec.recordId == EscherContainerRecord.SP_CONTAINER) {
            val bounds = extractBounds(rec)
            val opt = rec.childRecords.filterIsInstance<EscherOptRecord>().firstOrNull()
            val pibProp = opt?.lookup<EscherSimpleProperty>(260) // BLIP__BLIPTODISPLAY
            val fillProp = opt?.lookup<EscherSimpleProperty>(385) // FILL__FILLCOLOR

            val hasTextbox = rec.childRecords.any { it.recordId == EscherContainerRecord.SP_CONTAINER || it.recordId == (-4083).toShort() }
            if (pibProp != null && bounds != null) {
                val picIdx = pibProp.propertyValue - 1
                val bytes = pictures.getOrNull(picIdx)
                if (bytes != null && bytes.isNotEmpty()) {
                    out.add(
                        SlideElement.ImageElement(
                            xPt = bounds.xPt,
                            yPt = bounds.yPt,
                            widthPt = bounds.wPt,
                            heightPt = bounds.hPt,
                            imageSource = ImageSource.Bytes(bytes, "ppt_pic_${picIdx}_${bytes.size}")
                        )
                    )
                }
            }

            if (hasTextbox) {
                val wrapper = nextWrapper()
                val texts = mutableListOf<String>()
                wrapper?.childRecords?.forEach { collectTextsRecursive(it, texts) }
                val clean = texts.joinToString("\n").replace('\r', '\n').trim()
                if (clean.isNotEmpty()) {
                    val b = bounds ?: RectBounds(48.0, 48.0, slideSetup.widthPt - 96.0, 120.0)
                    val fillColor = fillProp?.propertyValue?.let { bgrToArgb(it) }
                    out.add(
                        SlideElement.ShapeElement(
                            xPt = b.xPt,
                            yPt = b.yPt,
                            widthPt = b.wPt,
                            heightPt = b.hPt,
                            shapeKind = if (fillColor != null) ShapeKind.RECTANGLE else ShapeKind.TEXT_BOX,
                            fillColorArgb = fillColor,
                            isTextBox = fillColor == null,
                            paragraphs = clean.lines().map { line ->
                                SlideTextParagraph(
                                    runs = listOf(TextRunSpec(line, fontSizePt = 16f, colorArgb = 0xFF0F172A.toInt())),
                                    alignment = TextAlignMode.LEFT
                                )
                            }
                        )
                    )
                }
            }
            return
        }

        for (child in rec.childRecords) {
            walkEscherShapes(child, slideSetup, pictures, tbWrappers, nextWrapper, out)
        }
    }

    private fun extractBounds(spContainer: EscherContainerRecord): RectBounds? {
        for (child in spContainer.childRecords) {
            when (child) {
                is EscherClientAnchorRecord -> {
                    val x = UnitConv.masterToPt(child.col1.toInt())
                    val y = UnitConv.masterToPt(child.flag.toInt())
                    val r = UnitConv.masterToPt(child.dx1.toInt())
                    val b = UnitConv.masterToPt(child.dy1.toInt())
                    if (r > x && b > y) return RectBounds(x, y, r - x, b - y)
                }
                is EscherChildAnchorRecord -> {
                    val x = UnitConv.masterToPt(child.dx1)
                    val y = UnitConv.masterToPt(child.dy1)
                    val w = UnitConv.masterToPt(child.dx2 - child.dx1)
                    val h = UnitConv.masterToPt(child.dy2 - child.dy1)
                    if (w > 4 && h > 4) return RectBounds(x, y, w, h)
                }
            }
        }
        return null
    }

    private fun bgrToArgb(bgr: Int): Int {
        val r = bgr and 0xFF
        val g = (bgr shr 8) and 0xFF
        val b = (bgr shr 16) and 0xFF
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun writeOrUpdate(deck: PresentationDeck, originalBytes: ByteArray?): ByteArray {
        if (originalBytes != null && isOle2Binary(originalBytes)) {
            return try {
                val hslfImpl = HSLFSlideShowImpl(ByteArrayInputStream(originalBytes))
                val docRec = hslfImpl.records.filterIsInstance<Document>().firstOrNull()
                docRec?.documentAtom?.let { atom ->
                    atom.slideSizeX = UnitConv.ptToMaster(deck.slideSetup.widthPt).toLong()
                    atom.slideSizeY = UnitConv.ptToMaster(deck.slideSetup.heightPt).toLong()
                }
                val out = ByteArrayOutputStream()
                hslfImpl.write(out)
                hslfImpl.close()
                out.toByteArray()
            } catch (_: Throwable) {
                PptxCodec.write(deck)
            }
        }
        return PptxCodec.write(deck)
    }

    private fun collectTextsRecursive(record: Record, out: MutableList<String>) {
        when (record) {
            is TextCharsAtom -> out.add(record.text)
            is TextBytesAtom -> out.add(record.text)
        }
        val children = record.childRecords ?: return
        for (c in children) {
            collectTextsRecursive(c, out)
        }
    }

    /**
     * Parses raw PNG/JPEG/DIB/WMF/EMF BLIP records directly from HSLF Pictures stream
     * without touching HSLFPictureData or java.awt.* classes.
     */
    private fun extractPicturesWithoutAwt(hslfImpl: HSLFSlideShowImpl): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        try {
            val dir = hslfImpl.directory ?: return out
            if (!dir.hasEntry("Pictures")) return out
            val stream = dir.createDocumentInputStream("Pictures")
            val all = stream.use { it.readBytes() }
            var pos = 0
            while (pos + 8 <= all.size) {
                val verInst = LittleEndian.getUShort(all, pos)
                val recType = LittleEndian.getUShort(all, pos + 2)
                val recLen = LittleEndian.getUInt(all, pos + 4).toInt()
                pos += 8
                if (recLen <= 0 || pos + recLen > all.size) break
                val inst = verInst ushr 4
                // OfficeArtFBSE / BLIP types: PNG=0xF01E, JPEG=0xF01D, JPEG2=0xF02A, DIB=0xF01F, EMF=0xF01A, WMF=0xF01B
                val extraHeader = when (recType) {
                    0xF01D, 0xF01E, 0xF01F, 0xF029, 0xF02A -> {
                        val hasSecondaryUid = (inst and 0x01) == 0x01
                        if (hasSecondaryUid) 33 else 17
                    }
                    0xF01A, 0xF01B, 0xF01C -> 50
                    else -> 0
                }
                if (extraHeader > 0 && extraHeader < recLen) {
                    out.add(all.copyOfRange(pos + extraHeader, pos + recLen))
                } else {
                    out.add(ByteArray(0))
                }
                pos += recLen
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private data class RectBounds(val xPt: Double, val yPt: Double, val wPt: Double, val hPt: Double)
}
