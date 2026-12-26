package com.liberation.office.presenter

import com.liberation.office.core.ImageSource
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.UnitConv
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import org.apache.poi.ddf.EscherBSERecord
import org.apache.poi.ddf.EscherChildAnchorRecord
import org.apache.poi.ddf.EscherClientAnchorRecord
import org.apache.poi.ddf.EscherClientDataRecord
import org.apache.poi.ddf.EscherContainerRecord
import org.apache.poi.ddf.EscherOptRecord
import org.apache.poi.ddf.EscherRecord
import org.apache.poi.ddf.EscherSimpleProperty
import org.apache.poi.ddf.EscherSpRecord
import org.apache.poi.ddf.EscherSpgrRecord
import org.apache.poi.ddf.EscherTextboxRecord
import org.apache.poi.hslf.model.textproperties.TextProp
import org.apache.poi.hslf.record.ColorSchemeAtom
import org.apache.poi.hslf.record.Document
import org.apache.poi.hslf.record.EscherTextboxWrapper
import org.apache.poi.hslf.record.MainMaster
import org.apache.poi.hslf.record.OEPlaceholderAtom
import org.apache.poi.hslf.record.Record
import org.apache.poi.hslf.record.Slide
import org.apache.poi.hslf.record.StyleTextPropAtom
import org.apache.poi.hslf.record.TextBytesAtom
import org.apache.poi.hslf.record.TextCharsAtom
import org.apache.poi.hslf.record.TextHeaderAtom
import org.apache.poi.hslf.record.TxMasterStyleAtom
import org.apache.poi.hslf.usermodel.HSLFSlideShowImpl
import org.apache.poi.util.LittleEndian
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs

/**
 * Pure-integer binary .ppt (OLE2 / HSLF) codec backed by POI HSLFSlideShowImpl + low-level records.
 * Resolves MainMaster backgrounds, decorative logos/banners, ColorSchemeAtom palettes,
 * TxMasterStyleAtom defaults, and per-run StyleTextPropAtom formatting with zero java.awt.* dependencies.
 */
object PptBinaryCodec {

    private val DEFAULT_SCHEME_COLORS = intArrayOf(
        0xFFFFFFFF.toInt(), // 0: bg
        0xFF0F172A.toInt(), // 1: text/lines
        0xFF64748B.toInt(), // 2: shadows
        0xFF1E3A8A.toInt(), // 3: title text
        0xFFDBEAFE.toInt(), // 4: fills
        0xFF2563EB.toInt(), // 5: accent
        0xFF0D9488.toInt(), // 6: accent & hyperlink
        0xFF9333EA.toInt()  // 7: accent & followed hyperlink
    )

    private data class GroupTransform(
        val gx: Double, val gy: Double, val gw: Double, val gh: Double,
        val cx: Double, val cy: Double, val cw: Double, val ch: Double
    ) {
        fun map(rx: Double, ry: Double, rw: Double, rh: Double): RectBounds {
            val sx = if (cw > 0.0 && gw > 0.0) gw / cw else 1.0
            val sy = if (ch > 0.0 && gh > 0.0) gh / ch else 1.0
            return RectBounds(
                xPt = gx + (rx - cx) * sx,
                yPt = gy + (ry - cy) * sy,
                wPt = rw * sx,
                hPt = rh * sy
            )
        }
    }

    private data class MasterTemplate(
        val schemeColors: IntArray,
        val background: SlideBackgroundSpec,
        val decorativeElements: List<SlideElement>,
        val txStylesByType: Map<Int, TxMasterStyleAtom>
    )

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
        val docRecord = records.filterIsInstance<Document>().firstOrNull()
        val pictures = extractPicturesWithoutAwt(hslfImpl, docRecord)

        var slideSetup = PageSetupSpec.A4_LANDSCAPE_SLIDE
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

        // Build MainMaster templates keyed by sheetId
        val mastersById = mutableMapOf<Int, MasterTemplate>()
        var defaultMaster: MasterTemplate? = null
        for (mm in records.filterIsInstance<MainMaster>()) {
            val mScheme = extractColorScheme(mm.colorScheme)
            val mTxStyles = mm.txMasterStyleAtoms?.associateBy { it.textType }.orEmpty()
            val mDecor = mutableListOf<SlideElement>()
            var mBg: SlideBackgroundSpec = SlideBackgroundSpec.Solid(mScheme[0])

            val ppd = mm.ppDrawing
            val mWrappers = try { ppd?.textboxWrappers?.toList().orEmpty() } catch (_: Throwable) { emptyList() }
            val mLookup = IdentityHashMapWrapperLookup(mWrappers)
            if (ppd != null) {
                for (r in ppd.escherRecords) {
                    extractBackgroundSpec(r, pictures, mScheme)?.let { mBg = it }
                    walkEscherShapes(
                        rec = r,
                        slideSetup = slideSetup,
                        pictures = pictures,
                        schemeColors = mScheme,
                        txStyles = mTxStyles,
                        wrapperLookup = mLookup,
                        groupStack = emptyList(),
                        isMaster = true,
                        out = mDecor
                    )
                }
            }
            val tpl = MasterTemplate(mScheme, mBg, mDecor, mTxStyles)
            mastersById[mm.sheetId] = tpl
            if (defaultMaster == null) defaultMaster = tpl
        }

        val slideRecords = records.filterIsInstance<Slide>()
        val slides = slideRecords.map { sRec ->
            val sAtom = sRec.slideAtom
            val master = sAtom?.masterID?.let { mastersById[it] } ?: defaultMaster
            val ownSchemeAtom = sRec.childRecords?.filterIsInstance<ColorSchemeAtom>()?.firstOrNull()
            val schemeColors = if (ownSchemeAtom != null && sAtom?.followMasterScheme != true) {
                extractColorScheme(ownSchemeAtom)
            } else {
                master?.schemeColors ?: ownSchemeAtom?.let { extractColorScheme(it) } ?: DEFAULT_SCHEME_COLORS
            }
            val txStyles = master?.txStylesByType.orEmpty()

            var slideBg: SlideBackgroundSpec = if (sAtom?.followMasterBackground != false && master != null) {
                master.background
            } else {
                SlideBackgroundSpec.Solid(schemeColors[0])
            }

            val elements = mutableListOf<SlideElement>()
            if (sAtom?.followMasterObjects != false && master != null) {
                elements.addAll(master.decorativeElements)
            }

            val ppd = sRec.ppDrawing
            val tbWrappers = try { ppd?.textboxWrappers?.toList().orEmpty() } catch (_: Throwable) { emptyList() }
            val wrapperByEscher = IdentityHashMapWrapperLookup(tbWrappers)

            if (ppd != null) {
                for (r in ppd.escherRecords) {
                    extractBackgroundSpec(r, pictures, schemeColors)?.let { slideBg = it }
                    walkEscherShapes(
                        rec = r,
                        slideSetup = slideSetup,
                        pictures = pictures,
                        schemeColors = schemeColors,
                        txStyles = txStyles,
                        wrapperLookup = wrapperByEscher,
                        groupStack = emptyList(),
                        isMaster = false,
                        out = elements
                    )
                }
            }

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
                background = slideBg,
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

    private class IdentityHashMapWrapperLookup(wrappers: List<EscherTextboxWrapper>) {
        private val byEscher = java.util.IdentityHashMap<EscherTextboxRecord, EscherTextboxWrapper>()
        private val fallbackList = wrappers
        private var fallbackCursor = 0

        init {
            for (w in wrappers) {
                byEscher[w.escherRecord] = w
            }
        }

        fun resolve(rec: EscherTextboxRecord): EscherTextboxWrapper? = byEscher[rec]
    }

    private fun extractColorScheme(atom: ColorSchemeAtom?): IntArray {
        val scheme = DEFAULT_SCHEME_COLORS.copyOf()
        if (atom == null) return scheme
        val getters = listOf(
            atom.backgroundColourRGB,
            atom.textAndLinesColourRGB,
            atom.shadowsColourRGB,
            atom.titleTextColourRGB,
            atom.fillsColourRGB,
            atom.accentColourRGB,
            atom.accentAndHyperlinkColourRGB,
            atom.accentAndFollowingHyperlinkColourRGB
        )
        for (i in getters.indices) {
            val rgb = getters[i]
            val r = rgb and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = (rgb shr 16) and 0xFF
            scheme[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return scheme
    }

    private fun extractBackgroundSpec(
        rec: EscherRecord,
        pictures: List<ByteArray>,
        schemeColors: IntArray
    ): SlideBackgroundSpec? {
        if (rec !is EscherContainerRecord) return null
        if (rec.recordId == EscherContainerRecord.SP_CONTAINER) {
            val spRec = rec.childRecords.filterIsInstance<EscherSpRecord>().firstOrNull()
            if (spRec != null && (spRec.flags and EscherSpRecord.FLAG_BACKGROUND) != 0) {
                val opt = rec.childRecords.filterIsInstance<EscherOptRecord>().firstOrNull() ?: return null
                val fillType = opt.lookup<EscherSimpleProperty>(384)?.propertyValue ?: 0 // FILL__FILLTYPE (0=solid, 3=picture, 4..7=shade)
                val pibProp = opt.lookup<EscherSimpleProperty>(390) ?: opt.lookup<EscherSimpleProperty>(260) // FILL__BLIP or BLIP__BLIPTODISPLAY
                if ((fillType == 3 || fillType == 2) && pibProp != null) {
                    val picIdx = pibProp.propertyValue - 1
                    val bytes = pictures.getOrNull(picIdx)
                    if (bytes != null && bytes.isNotEmpty()) {
                        return SlideBackgroundSpec.Image(
                            ImageSource.Bytes(bytes, "ppt_bg_${picIdx}_${bytes.size}_${bytes.contentHashCode()}")
                        )
                    }
                }
                val opacity = opt.lookup<EscherSimpleProperty>(386)?.propertyValue
                val c1 = opt.lookup<EscherSimpleProperty>(385)?.propertyValue?.let { applyEscherOpacity(bgrToArgb(it, schemeColors), opacity) }
                val c2 = opt.lookup<EscherSimpleProperty>(387)?.propertyValue?.let { applyEscherOpacity(bgrToArgb(it, schemeColors), opacity) }
                if (c1 != null && c2 != null && fillType in 4..7) {
                    return SlideBackgroundSpec.LinearGradient(c1, c2, 135f)
                }
                if (c1 != null) return SlideBackgroundSpec.Solid(c1)
            }
            return null
        }
        for (child in rec.childRecords) {
            extractBackgroundSpec(child, pictures, schemeColors)?.let { return it }
        }
        return null
    }

    private fun walkEscherShapes(
        rec: EscherRecord,
        slideSetup: PageSetupSpec,
        pictures: List<ByteArray>,
        schemeColors: IntArray,
        txStyles: Map<Int, TxMasterStyleAtom>,
        wrapperLookup: IdentityHashMapWrapperLookup,
        groupStack: List<GroupTransform>,
        isMaster: Boolean,
        out: MutableList<SlideElement>
    ) {
        if (rec !is EscherContainerRecord) return

        if (rec.recordId == EscherContainerRecord.SPGR_CONTAINER) {
            val spgrSp = rec.childRecords.filterIsInstance<EscherContainerRecord>()
                .firstOrNull { it.recordId == EscherContainerRecord.SP_CONTAINER }
            val spgrRec = spgrSp?.childRecords?.filterIsInstance<EscherSpgrRecord>()?.firstOrNull()
            val nextStack = if (spgrRec != null) {
                val rawBounds = extractBounds(spgrSp, groupStack)
                if (rawBounds != null) {
                    val gt = GroupTransform(
                        gx = rawBounds.xPt, gy = rawBounds.yPt, gw = rawBounds.wPt, gh = rawBounds.hPt,
                        cx = UnitConv.masterToPt(spgrRec.rectX1),
                        cy = UnitConv.masterToPt(spgrRec.rectY1),
                        cw = UnitConv.masterToPt(spgrRec.rectX2 - spgrRec.rectX1).coerceAtLeast(1.0),
                        ch = UnitConv.masterToPt(spgrRec.rectY2 - spgrRec.rectY1).coerceAtLeast(1.0)
                    )
                    groupStack + gt
                } else groupStack
            } else groupStack

            for (child in rec.childRecords) {
                if (child === spgrSp) continue
                walkEscherShapes(child, slideSetup, pictures, schemeColors, txStyles, wrapperLookup, nextStack, isMaster, out)
            }
            return
        }

        if (rec.recordId == EscherContainerRecord.SP_CONTAINER) {
            val spRec = rec.childRecords.filterIsInstance<EscherSpRecord>().firstOrNull()
            if (spRec != null && ((spRec.flags and EscherSpRecord.FLAG_PATRIARCH) != 0 || (spRec.flags and EscherSpRecord.FLAG_BACKGROUND) != 0)) {
                return
            }
            val bounds = extractBounds(rec, groupStack)
            val opt = rec.childRecords.filterIsInstance<EscherOptRecord>().firstOrNull()
            val pibProp = opt?.lookup<EscherSimpleProperty>(260)
            val fillColorProp = opt?.lookup<EscherSimpleProperty>(385)
            val fillOpacityProp = opt?.lookup<EscherSimpleProperty>(386)
            val fillBackProp = opt?.lookup<EscherSimpleProperty>(387)
            val fillTypeProp = opt?.lookup<EscherSimpleProperty>(384)
            val fillBlipProp = opt?.lookup<EscherSimpleProperty>(390)
            val noFillProp = opt?.lookup<EscherSimpleProperty>(447)
            val lineColorProp = opt?.lookup<EscherSimpleProperty>(448)
            val lineHitProp = opt?.lookup<EscherSimpleProperty>(511)

            val isFilled = noFillProp == null || (noFillProp.propertyValue and 0x10) != 0
            val hasLine = lineHitProp == null || (lineHitProp.propertyValue and 0x08) != 0
            val effectivePibProp = pibProp ?: if ((fillTypeProp?.propertyValue ?: 0) in 2..3) fillBlipProp else null

            if (effectivePibProp != null && bounds != null) {
                val picIdx = effectivePibProp.propertyValue - 1
                val bytes = pictures.getOrNull(picIdx)
                if (bytes != null && bytes.isNotEmpty()) {
                    val rotDeg = (opt?.lookup<EscherSimpleProperty>(4)?.propertyValue ?: 0) / 65536f
                    val cropTop = ((opt?.lookup<EscherSimpleProperty>(256)?.propertyValue ?: 0) / 65536f).coerceIn(-2.0f, 0.95f)
                    val cropBottom = ((opt?.lookup<EscherSimpleProperty>(257)?.propertyValue ?: 0) / 65536f).coerceIn(-2.0f, 0.95f)
                    val cropLeft = ((opt?.lookup<EscherSimpleProperty>(258)?.propertyValue ?: 0) / 65536f).coerceIn(-2.0f, 0.95f)
                    val cropRight = ((opt?.lookup<EscherSimpleProperty>(259)?.propertyValue ?: 0) / 65536f).coerceIn(-2.0f, 0.95f)
                    val flipH = spRec != null && (spRec.flags and EscherSpRecord.FLAG_FLIPHORIZ) != 0
                    val flipV = spRec != null && (spRec.flags and EscherSpRecord.FLAG_FLIPVERT) != 0
                    out.add(
                        SlideElement.ImageElement(
                            xPt = bounds.xPt,
                            yPt = bounds.yPt,
                            widthPt = bounds.wPt.coerceAtLeast(8.0),
                            heightPt = bounds.hPt.coerceAtLeast(8.0),
                            rotationDeg = rotDeg,
                            imageSource = ImageSource.Bytes(bytes, "ppt_pic_${picIdx}_${bytes.size}_${bytes.contentHashCode()}"),
                            isMasterDecorative = isMaster,
                            cropLeftPct = cropLeft,
                            cropTopPct = cropTop,
                            cropRightPct = cropRight,
                            cropBottomPct = cropBottom,
                            flipH = flipH,
                            flipV = flipV
                        )
                    )
                }
            }

            val tbRec = rec.childRecords.filterIsInstance<EscherTextboxRecord>().firstOrNull()
            if (tbRec != null && !(isMaster && isMasterPlaceholder(rec))) {
                val wrapper = wrapperLookup.resolve(tbRec)
                val parsedParas = parseTextboxWrapper(wrapper, schemeColors, txStyles, isMaster)
                if (parsedParas.isNotEmpty()) {
                    val b = bounds ?: RectBounds(48.0, 48.0, slideSetup.widthPt - 96.0, 120.0)
                    val fillColor = if (isFilled && effectivePibProp == null) fillColorProp?.propertyValue?.let { applyEscherOpacity(bgrToArgb(it, schemeColors), fillOpacityProp?.propertyValue) } else null
                    val strokeColor = if (hasLine) lineColorProp?.propertyValue?.let { bgrToArgb(it, schemeColors) } else null
                    out.add(
                        SlideElement.ShapeElement(
                            xPt = b.xPt,
                            yPt = b.yPt,
                            widthPt = b.wPt.coerceAtLeast(16.0),
                            heightPt = b.hPt.coerceAtLeast(16.0),
                            shapeKind = mapPptShapeKind(spRec?.shapeType ?: 202, fillColor != null || strokeColor != null),
                            fillColorArgb = fillColor,
                            strokeColorArgb = strokeColor,
                            isTextBox = fillColor == null && strokeColor == null,
                            paragraphs = parsedParas,
                            isMasterDecorative = isMaster,
                            expandShapeToFitText = true
                        )
                    )
                }
            } else if (effectivePibProp == null && bounds != null && (bounds.wPt > 4.0 || bounds.hPt > 4.0)) {
                val fillColor = if (isFilled) fillColorProp?.propertyValue?.let { applyEscherOpacity(bgrToArgb(it, schemeColors), fillOpacityProp?.propertyValue) } else null
                val fillEnd = if (isFilled && (fillTypeProp?.propertyValue ?: 0) in 4..7) fillBackProp?.propertyValue?.let { applyEscherOpacity(bgrToArgb(it, schemeColors), fillOpacityProp?.propertyValue) } else null
                val strokeColor = if (hasLine) lineColorProp?.propertyValue?.let { bgrToArgb(it, schemeColors) } else null
                if (fillColor != null || strokeColor != null) {
                    val isLine = spRec?.shapeType == 20.toShort() || (bounds.hPt <= 3.0 && bounds.wPt > 10.0) || (bounds.wPt <= 3.0 && bounds.hPt > 10.0)
                    out.add(
                        SlideElement.ShapeElement(
                            xPt = bounds.xPt,
                            yPt = bounds.yPt,
                            widthPt = bounds.wPt.coerceAtLeast(1.0),
                            heightPt = bounds.hPt.coerceAtLeast(1.0),
                            shapeKind = if (isLine) ShapeKind.LINE else mapPptShapeKind(spRec?.shapeType ?: 1, true),
                            fillColorArgb = if (isLine) null else fillColor,
                            fillGradientEndArgb = if (isLine) null else fillEnd,
                            strokeColorArgb = strokeColor,
                            isMasterDecorative = isMaster
                        )
                    )
                }
            }
            return
        }

        for (child in rec.childRecords) {
            walkEscherShapes(child, slideSetup, pictures, schemeColors, txStyles, wrapperLookup, groupStack, isMaster, out)
        }
    }

    private fun mapPptShapeKind(shapeType: Short, hasFillOrStroke: Boolean): ShapeKind = when (shapeType.toInt()) {
        1 -> if (hasFillOrStroke) ShapeKind.RECTANGLE else ShapeKind.TEXT_BOX
        2 -> ShapeKind.ROUNDED_RECT
        3 -> ShapeKind.ELLIPSE
        4 -> ShapeKind.DIAMOND
        5 -> ShapeKind.TRIANGLE
        6 -> ShapeKind.RIGHT_TRIANGLE
        7 -> ShapeKind.PARALLELOGRAM
        8 -> ShapeKind.TRAPEZOID
        9 -> ShapeKind.HEXAGON
        12 -> ShapeKind.STAR_5
        13 -> ShapeKind.ARROW_RIGHT
        15 -> ShapeKind.HOME_PLATE
        20 -> ShapeKind.LINE
        55 -> ShapeKind.CHEVRON
        66 -> ShapeKind.ARROW_RIGHT
        67 -> ShapeKind.ARROW_LEFT
        68 -> ShapeKind.UP_ARROW
        69 -> ShapeKind.DOWN_ARROW
        else -> if (hasFillOrStroke) ShapeKind.RECTANGLE else ShapeKind.TEXT_BOX
    }

    private fun parseTextboxWrapper(
        wrapper: EscherTextboxWrapper?,
        schemeColors: IntArray,
        txStyles: Map<Int, TxMasterStyleAtom>,
        isMaster: Boolean
    ): List<SlideTextParagraph> {
        if (wrapper == null) return emptyList()
        val children = wrapper.childRecords ?: return emptyList()

        val texts = mutableListOf<String>()
        children.forEach { collectTextsRecursive(it, texts) }
        val raw = texts.joinToString("\r")
        if (raw.isBlank()) return emptyList()

        val trimmed = raw.trim()
        if (isMaster && (
                raw.contains("Click to edit Master", ignoreCase = true) ||
                raw.contains("Click to add", ignoreCase = true) ||
                trimmed == "*" ||
                trimmed == "<#>" ||
                trimmed == "‹#›"
            )
        ) {
            return emptyList()
        }

        val headerType = children.filterIsInstance<TextHeaderAtom>().firstOrNull()?.textType ?: 1
        val isTitle = headerType == 0 || headerType == 6
        val masterStyle = txStyles[headerType] ?: txStyles[if (isTitle) 0 else 1]

        var baseSize = if (isTitle) 28f else 18f
        var baseBold = isTitle
        var baseAlign = if (headerType == 6) TextAlignMode.CENTER else TextAlignMode.LEFT
        var baseColor = if (isTitle) schemeColors[3] else schemeColors[1]
        var baseBullet = false

        masterStyle?.let { ms ->
            try {
                ms.paragraphStyles?.firstOrNull()?.let { p0 ->
                    p0.findByName<TextProp>("alignment")?.value?.let { a ->
                        baseAlign = mapPptAlign(a)
                    }
                    p0.findByName<TextProp>("bullet.char")?.value?.let { if (it != 0) baseBullet = true }
                }
                ms.characterStyles?.firstOrNull()?.let { c0 ->
                    c0.findByName<TextProp>("font.size")?.value?.let { if (it in 6..96) baseSize = it.toFloat() }
                    c0.findByName<TextProp>("char_flags")?.value?.let { if ((it and 0x01) != 0) baseBold = true }
                    c0.findByName<TextProp>("font.color")?.value?.let { baseColor = bgrToArgb(it, schemeColors) }
                }
            } catch (_: Throwable) {
            }
        }

        val styleAtom = children.filterIsInstance<StyleTextPropAtom>().firstOrNull()
        val pCols = styleAtom?.paragraphStyles.orEmpty()
        val cCols = styleAtom?.characterStyles.orEmpty()

        // Build character-level spans from StyleTextPropAtom
        data class CharSpan(val endPos: Int, val size: Float, val bold: Boolean, val italic: Boolean, val underline: Boolean, val color: Int)
        val charSpans = mutableListOf<CharSpan>()
        var cPos = 0
        for (cc in cCols) {
            val len = cc.charactersCovered.coerceAtLeast(0)
            cPos += len
            val sz = cc.findByName<TextProp>("font.size")?.value?.takeIf { it in 6..96 }?.toFloat() ?: baseSize
            val flags = cc.findByName<TextProp>("char_flags")?.value
            val b = if (flags != null) (flags and 0x01) != 0 else baseBold
            val it = if (flags != null) (flags and 0x02) != 0 else false
            val ul = if (flags != null) (flags and 0x04) != 0 else false
            val clr = cc.findByName<TextProp>("font.color")?.value?.let { bgrToArgb(it, schemeColors) } ?: baseColor
            charSpans.add(CharSpan(cPos, sz, b, it, ul, clr))
        }

        data class ParaSpan(val endPos: Int, val align: TextAlignMode, val bulleted: Boolean)
        val paraSpans = mutableListOf<ParaSpan>()
        var pPos = 0
        for (pc in pCols) {
            val len = pc.charactersCovered.coerceAtLeast(0)
            pPos += len
            val algn = pc.findByName<TextProp>("alignment")?.value?.let { mapPptAlign(it) } ?: baseAlign
            val bul = pc.findByName<TextProp>("bullet.char")?.value?.let { it != 0 } ?: baseBullet
            paraSpans.add(ParaSpan(pPos, algn, bul))
        }

        val normalized = raw
            .replace("\r\n", "\r")
            .replace('\n', '\r')
            .replace('\u000B', '\n')
            .filter { it == '\r' || it == '\n' || it.code >= 0x20 }
        val outParas = mutableListOf<SlideTextParagraph>()
        var cursor = 0
        val parts = normalized.split('\r')
        for ((pIdx, part) in parts.withIndex()) {
            val startIdx = cursor
            val endIdx = startIdx + part.length
            cursor = endIdx + 1 // +1 for '\r'

            // Skip trailing empty split after final '\r'
            if (pIdx == parts.lastIndex && part.isEmpty()) continue

            val pStyle = paraSpans.firstOrNull { startIdx < it.endPos } ?: paraSpans.lastOrNull()
            val pAlign = pStyle?.align ?: baseAlign
            val pBullet = pStyle?.bulleted ?: baseBullet

            if (part.isEmpty()) {
                val spSize = charSpans.firstOrNull { startIdx < it.endPos }?.size ?: baseSize
                outParas.add(
                    SlideTextParagraph(
                        runs = listOf(TextRunSpec("", fontSizePt = spSize)),
                        alignment = pAlign,
                        isSpacerOnly = true
                    )
                )
                continue
            }

            if (charSpans.isEmpty()) {
                outParas.add(
                    SlideTextParagraph(
                        runs = listOf(TextRunSpec(part, fontSizePt = baseSize, bold = baseBold, colorArgb = baseColor)),
                        alignment = pAlign,
                        bulleted = pBullet
                    )
                )
            } else {
                val runs = mutableListOf<TextRunSpec>()
                var rStart = startIdx
                for (cs in charSpans) {
                    if (cs.endPos <= rStart) continue
                    val rEnd = minOf(endIdx, cs.endPos)
                    if (rEnd > rStart) {
                        val sub = part.substring(rStart - startIdx, rEnd - startIdx)
                        runs.add(
                            TextRunSpec(
                                text = sub,
                                fontSizePt = cs.size,
                                bold = cs.bold,
                                italic = cs.italic,
                                underline = cs.underline,
                                colorArgb = cs.color
                            )
                        )
                        rStart = rEnd
                    }
                    if (rStart >= endIdx) break
                }
                if (rStart < endIdx) {
                    val last = charSpans.last()
                    runs.add(
                        TextRunSpec(
                            text = part.substring(rStart - startIdx),
                            fontSizePt = last.size,
                            bold = last.bold,
                            italic = last.italic,
                            underline = last.underline,
                            colorArgb = last.color
                        )
                    )
                }
                if (runs.isNotEmpty()) {
                    outParas.add(SlideTextParagraph(runs = runs, alignment = pAlign, bulleted = pBullet))
                }
            }
        }
        return outParas
    }

    private fun mapPptAlign(a: Int): TextAlignMode = when (a) {
        1 -> TextAlignMode.CENTER
        2 -> TextAlignMode.RIGHT
        3 -> TextAlignMode.JUSTIFY
        else -> TextAlignMode.LEFT
    }

    private fun extractBounds(spContainer: EscherContainerRecord, groupStack: List<GroupTransform>): RectBounds? {
        for (child in spContainer.childRecords) {
            when (child) {
                is EscherClientAnchorRecord -> {
                    val x: Double
                    val y: Double
                    val r: Double
                    val b: Double
                    if (child.recordSize <= 16) {
                        x = UnitConv.masterToPt(child.col1.toInt())
                        y = UnitConv.masterToPt(child.flag.toInt())
                        r = UnitConv.masterToPt(child.dx1.toInt())
                        b = UnitConv.masterToPt(child.row1.toInt())
                    } else {
                        val topM = (child.col1.toInt() shl 16) or (child.flag.toInt() and 0xFFFF)
                        val leftM = (child.row1.toInt() shl 16) or (child.dx1.toInt() and 0xFFFF)
                        val rightM = (child.dx2.toInt() shl 16) or (child.col2.toInt() and 0xFFFF)
                        val bottomM = (child.dy2.toInt() shl 16) or (child.row2.toInt() and 0xFFFF)
                        x = UnitConv.masterToPt(leftM)
                        y = UnitConv.masterToPt(topM)
                        r = UnitConv.masterToPt(rightM)
                        b = UnitConv.masterToPt(bottomM)
                    }
                    val w = abs(r - x)
                    val h = abs(b - y)
                    if (w > 0.5 || h > 0.5) {
                        return RectBounds(minOf(x, r), minOf(y, b), w.coerceAtLeast(1.0), h.coerceAtLeast(1.0))
                    }
                }
                is EscherChildAnchorRecord -> {
                    val rx = UnitConv.masterToPt(child.dx1)
                    val ry = UnitConv.masterToPt(child.dy1)
                    val rw = abs(UnitConv.masterToPt(child.dx2 - child.dx1))
                    val rh = abs(UnitConv.masterToPt(child.dy2 - child.dy1))
                    var mapped = RectBounds(rx, ry, rw.coerceAtLeast(1.0), rh.coerceAtLeast(1.0))
                    for (gt in groupStack.asReversed()) {
                        mapped = gt.map(mapped.xPt, mapped.yPt, mapped.wPt, mapped.hPt)
                    }
                    if (mapped.wPt > 0.5 || mapped.hPt > 0.5) return mapped
                }
            }
        }
        return null
    }

    private fun applyEscherOpacity(argb: Int, opacityFixed16_16: Int?): Int {
        if (opacityFixed16_16 == null || opacityFixed16_16 !in 0..65535) return argb
        val alpha = ((opacityFixed16_16 * 255L) / 65536L).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (argb and 0x00FFFFFF)
    }

    private fun isMasterPlaceholder(spContainer: EscherContainerRecord): Boolean {
        val clientData = spContainer.childRecords.filterIsInstance<EscherClientDataRecord>().firstOrNull() ?: return false
        val raw = clientData.remainingData ?: return false
        if (raw.size < 8) return false
        return try {
            val childRecs = Record.findChildRecords(raw, 0, raw.size)
            childRecs.filterIsInstance<OEPlaceholderAtom>().any { it.placeholderId != 0 }
        } catch (_: Throwable) {
            false
        }
    }

    private fun bgrToArgb(bgr: Int, schemeColors: IntArray = DEFAULT_SCHEME_COLORS): Int {
        val flag = (bgr ushr 24) and 0xFF
        if (flag == 0x08) {
            val idx = bgr and 0xFF
            return schemeColors.getOrElse(idx) { schemeColors[1] }
        }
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
     * Parses raw PNG/JPEG/DIB BLIP records from HSLF Pictures stream using BStoreContainer
     * offsets when available, falling back to sequential scan. Zero java.awt.* dependencies.
     */
    private fun extractPicturesWithoutAwt(hslfImpl: HSLFSlideShowImpl, docRecord: Document?): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        try {
            val dir = hslfImpl.directory ?: return out
            if (!dir.hasEntry("Pictures")) return out
            val all = dir.createDocumentInputStream("Pictures").use { it.readBytes() }

            val bseList = docRecord?.ppDrawingGroup?.dggContainer?.childRecords
                ?.filterIsInstance<EscherContainerRecord>()
                ?.filter { it.recordId == EscherContainerRecord.BSTORE_CONTAINER }
                ?.flatMap { it.childRecords }
                ?.filterIsInstance<EscherBSERecord>()
                .orEmpty()

            if (bseList.isNotEmpty()) {
                for (bse in bseList) {
                    val off = bse.offset
                    if (off >= 0 && off + 8 <= all.size) {
                        val verInst = LittleEndian.getUShort(all, off)
                        val recType = LittleEndian.getUShort(all, off + 2)
                        val recLen = LittleEndian.getUInt(all, off + 4).toInt()
                        val inst = verInst ushr 4
                        val extraHeader = blipHeaderBytes(recType, inst)
                        val start = off + 8 + extraHeader
                        val end = (off + 8 + recLen).coerceAtMost(all.size)
                        if (extraHeader > 0 && start < end) {
                            out.add(wrapDibAsBmpIfNeeded(recType, all.copyOfRange(start, end)))
                        } else {
                            out.add(ByteArray(0))
                        }
                    } else {
                        out.add(ByteArray(0))
                    }
                }
                return out
            }

            var pos = 0
            while (pos + 8 <= all.size) {
                val verInst = LittleEndian.getUShort(all, pos)
                val recType = LittleEndian.getUShort(all, pos + 2)
                val recLen = LittleEndian.getUInt(all, pos + 4).toInt()
                pos += 8
                if (recLen <= 0 || pos + recLen > all.size) break
                val inst = verInst ushr 4
                val extraHeader = blipHeaderBytes(recType, inst)
                if (extraHeader > 0 && extraHeader < recLen) {
                    out.add(wrapDibAsBmpIfNeeded(recType, all.copyOfRange(pos + extraHeader, pos + recLen)))
                } else {
                    out.add(ByteArray(0))
                }
                pos += recLen
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun wrapDibAsBmpIfNeeded(recType: Int, raw: ByteArray): ByteArray {
        if (recType != 0xF01F || raw.size < 40) return raw
        if (raw[0] == 'B'.code.toByte() && raw[1] == 'M'.code.toByte()) return raw
        val biSize = LittleEndian.getInt(raw, 0).coerceAtLeast(40)
        val bitCount = LittleEndian.getUShort(raw, 14)
        val clrUsed = LittleEndian.getInt(raw, 32)
        val compression = LittleEndian.getInt(raw, 16)
        val paletteEntries = when {
            clrUsed > 0 -> clrUsed
            bitCount <= 8 -> 1 shl bitCount
            else -> 0
        }
        val maskBytes = if (compression == 3 && biSize == 40) 12 else 0
        val bfOffBits = 14 + biSize + paletteEntries * 4 + maskBytes
        val fileSize = 14 + raw.size
        val bmp = ByteArray(fileSize)
        bmp[0] = 'B'.code.toByte()
        bmp[1] = 'M'.code.toByte()
        LittleEndian.putInt(bmp, 2, fileSize)
        LittleEndian.putInt(bmp, 10, bfOffBits)
        System.arraycopy(raw, 0, bmp, 14, raw.size)
        return bmp
    }

    private fun blipHeaderBytes(recType: Int, inst: Int): Int = when (recType) {
        0xF01D, 0xF01E, 0xF01F, 0xF029, 0xF02A -> {
            val hasSecondaryUid = (inst and 0x01) == 0x01
            if (hasSecondaryUid) 33 else 17
        }
        0xF01A, 0xF01B, 0xF01C -> 50
        else -> 0
    }

    private data class RectBounds(val xPt: Double, val yPt: Double, val wPt: Double, val hPt: Double)
}
