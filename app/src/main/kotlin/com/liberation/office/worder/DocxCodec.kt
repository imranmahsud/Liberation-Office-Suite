package com.liberation.office.worder

import com.liberation.office.core.DocumentMetrics
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OfficeAppKind
import com.liberation.office.core.OfficeMetadataSanitizer
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageOrientation
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.UnitConv
import com.liberation.office.core.XmlDomUtils
import org.w3c.dom.Element

object DocxCodec {

    private const val NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    private data class ResolvedStyle(
        val fontFamily: String = "Calibri",
        val fontSizePt: Float = 11f,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val colorArgb: Int = 0xFF000000.toInt(),
        val alignment: TextAlignMode = TextAlignMode.LEFT,
        val spaceBeforePt: Float = 0f,
        val spaceAfterPt: Float = 6f,
        val lineMultiplier: Float = 1.15f,
        val leftIndentPt: Float = 0f
    )

    fun read(bytes: ByteArray, fileName: String): WordDocumentModel =
        read(OoxmlPackage.readFromBytes(bytes), fileName)

    fun read(pkg: OoxmlPackage, fileName: String): WordDocumentModel {
        val docBytes = pkg.getBytes("word/document.xml")
            ?: return WordDocumentModel.createBlankA4Portrait(fileName).copy(originalOoxmlPackage = pkg)

        val dom = XmlDomUtils.parse(docBytes)
        val body = XmlDomUtils.firstChildByLocalName(dom.documentElement, "body")
            ?: return WordDocumentModel.createBlankA4Portrait(fileName).copy(originalOoxmlPackage = pkg)

        val relMap = parseRels(pkg, "word/_rels/document.xml.rels")
        val styleMap = parseStyles(pkg)
        val numMap = parseNumbering(pkg)
        var pageSetup = PageSetupSpec.A4_PORTRAIT_WORD
        val blocks = mutableListOf<BlockElement>()

        fun processBlockElement(el: Element) {
            when (el.localName ?: el.nodeName.substringAfter(':')) {
                "p" -> parseParagraphOrMedia(el, pkg, relMap, styleMap, numMap, blocks)
                "tbl" -> blocks.add(parseTable(el, styleMap, numMap))
                "sdt" -> {
                    XmlDomUtils.firstChildByLocalName(el, "sdtContent")?.let { content ->
                        for (c in XmlDomUtils.childElements(content)) processBlockElement(c)
                    }
                }
                "sectPr" -> pageSetup = parseSectPr(el)
            }
        }

        for (child in XmlDomUtils.childElements(body)) {
            processBlockElement(child)
        }

        XmlDomUtils.findAllByLocalName(body, "sectPr").lastOrNull()?.let {
            pageSetup = parseSectPr(it)
        }

        if (blocks.isEmpty()) {
            blocks.add(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(""))))
        }

        val headerText = extractHeaderOrFooterText(pkg, "word/header1.xml")
        val footerText = extractHeaderOrFooterText(pkg, "word/footer1.xml")

        return WordDocumentModel(
            title = fileName,
            pageSetup = pageSetup,
            headerFooter = HeaderFooterSpec(headerText = headerText, footerText = footerText),
            blocks = blocks,
            originalOoxmlPackage = pkg
        )
    }

    fun write(doc: WordDocumentModel): ByteArray {
        val pkg = doc.originalOoxmlPackage ?: createSkeletonDocxPackage()
        val mediaRefs = mutableListOf<Pair<String, String>>()
        val nextRelStart = 10

        val bodyXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<w:document xmlns:w="$NS_W" xmlns:r="$NS_R" """)
            append("""xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" """)
            append("""xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """)
            append("""xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">""")
            append("<w:body>")

            var imgCounter = 1
            for (block in doc.blocks) {
                when (block) {
                    is BlockElement.PageBreakBlock -> append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
                    is BlockElement.HorizontalRuleBlock -> append("""<w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="6" w:space="1" w:color="94A3B8"/></w:pBdr></w:pPr></w:p>""")
                    is BlockElement.ParagraphBlock -> append(serializeParagraph(block))
                    is BlockElement.TableBlock -> append(serializeTable(block))
                    is BlockElement.InlineImageBlock -> {
                        val ext = if (block.mimeType.contains("jpeg")) "jpg" else "png"
                        val target = block.mediaPath ?: "media/image${imgCounter++}.$ext"
                        val rawBytes = block.imageSource?.readBytes() ?: block.imageBytes
                        pkg.putBytes("word/$target", rawBytes)
                        val rId = "rId${nextRelStart + mediaRefs.size}"
                        mediaRefs.add(rId to target)
                        append(serializeInlineImage(rId, imgCounter, block))
                    }
                }
            }

            val ps = doc.pageSetup
            val wTwips = UnitConv.ptToTwips(ps.widthPt)
            val hTwips = UnitConv.ptToTwips(ps.heightPt)
            val orientAttr = if (ps.orientation == PageOrientation.LANDSCAPE) """ w:orient="landscape"""" else """ w:orient="portrait""""
            val m = ps.margins
            append("<w:sectPr>")
            if (doc.headerFooter.headerText.isNotBlank()) {
                append("""<w:headerReference w:type="default" r:id="rId8"/>""")
                pkg.putText("word/header1.xml", buildSimpleHfXml("hdr", doc.headerFooter.headerText))
            }
            if (doc.headerFooter.footerText.isNotBlank() || doc.headerFooter.showPageNumbers) {
                append("""<w:footerReference w:type="default" r:id="rId9"/>""")
                val fText = doc.headerFooter.footerText.ifBlank { "Page " }
                pkg.putText("word/footer1.xml", buildSimpleHfXml("ftr", fText, includePageNum = doc.headerFooter.showPageNumbers))
            }
            append("""<w:pgSz w:w="$wTwips" w:h="$hTwips"$orientAttr/>""")
            append(
                """<w:pgMar w:top="${UnitConv.ptToTwips(m.top)}" w:right="${UnitConv.ptToTwips(m.right)}" """ +
                    """w:bottom="${UnitConv.ptToTwips(m.bottom)}" w:left="${UnitConv.ptToTwips(m.left)}" """ +
                    """w:header="${UnitConv.ptToTwips(m.header)}" w:footer="${UnitConv.ptToTwips(m.footer)}" w:gutter="0"/>"""
            )
            append("</w:sectPr>")
            append("</w:body></w:document>")
        }

        pkg.putText("word/document.xml", bodyXml)
        updateDocumentRels(pkg, doc.headerFooter, mediaRefs)

        val pages = PaginationEngine.paginate(doc)
        OfficeMetadataSanitizer.sanitizeOoxml(
            pkg = pkg,
            appKind = OfficeAppKind.WORDER,
            metrics = DocumentMetrics(
                pages = pages.size,
                words = doc.wordCount(),
                characters = doc.charCount(),
                paragraphs = doc.paragraphCount()
            )
        )
        return pkg.toByteArray()
    }

    private fun parseStyles(pkg: OoxmlPackage): Map<String, ResolvedStyle> {
        val bytes = pkg.getBytes("word/styles.xml") ?: return emptyMap()
        val doc = XmlDomUtils.parse(bytes)
        val root = doc.documentElement

        var defaultFont = "Calibri"
        var defaultSz = 11f
        XmlDomUtils.firstChildByLocalName(root, "docDefaults")?.let { dd ->
            XmlDomUtils.firstChildByLocalName(dd, "rPrDefault")?.let { rpd ->
                XmlDomUtils.firstChildByLocalName(rpd, "rPr")?.let { rPr ->
                    XmlDomUtils.firstChildByLocalName(rPr, "rFonts")?.let { rf ->
                        defaultFont = XmlDomUtils.attr(rf, "ascii") ?: XmlDomUtils.attr(rf, "hAnsi") ?: defaultFont
                    }
                    XmlDomUtils.firstChildByLocalName(rPr, "sz")?.let { sz ->
                        XmlDomUtils.attr(sz, "val")?.toFloatOrNull()?.let { defaultSz = it / 2f }
                    }
                }
            }
        }

        val rawMap = mutableMapOf<String, Element>()
        for (st in XmlDomUtils.childElementsByLocalName(root, "style")) {
            val id = XmlDomUtils.attr(st, "styleId") ?: continue
            rawMap[id] = st
        }

        val resolved = mutableMapOf<String, ResolvedStyle>()
        fun resolve(id: String, depth: Int = 0): ResolvedStyle {
            resolved[id]?.let { return it }
            if (depth > 8) return ResolvedStyle(fontFamily = defaultFont, fontSizePt = defaultSz)
            val el = rawMap[id] ?: return ResolvedStyle(fontFamily = defaultFont, fontSizePt = defaultSz)
            val basedOnId = XmlDomUtils.firstChildByLocalName(el, "basedOn")?.let { XmlDomUtils.attr(it, "val") }
            val parent = if (basedOnId != null) resolve(basedOnId, depth + 1) else ResolvedStyle(fontFamily = defaultFont, fontSizePt = defaultSz)

            val pPr = XmlDomUtils.firstChildByLocalName(el, "pPr")
            val rPr = XmlDomUtils.firstChildByLocalName(el, "rPr")
            val fontFam = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "rFonts") }
                ?.let { XmlDomUtils.attr(it, "ascii") ?: XmlDomUtils.attr(it, "hAnsi") } ?: parent.fontFamily
            val sz = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "sz") }
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(2f) } ?: parent.fontSizePt
            val bold = parseOnOff(rPr?.let { XmlDomUtils.firstChildByLocalName(it, "b") }) ?: parent.bold
            val italic = parseOnOff(rPr?.let { XmlDomUtils.firstChildByLocalName(it, "i") }) ?: parent.italic
            val color = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "color") }?.let { parseWordColor(it) } ?: parent.colorArgb
            val jc = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "jc") }?.let { XmlDomUtils.attr(it, "val") }
            val align = when (jc) {
                "center" -> TextAlignMode.CENTER
                "right", "end" -> TextAlignMode.RIGHT
                "both", "distribute" -> TextAlignMode.JUSTIFY
                "left", "start" -> TextAlignMode.LEFT
                else -> parent.alignment
            }
            val spacing = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "spacing") }
            val afterPt = spacing?.let { XmlDomUtils.attr(it, "after")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: parent.spaceAfterPt
            val beforePt = spacing?.let { XmlDomUtils.attr(it, "before")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: parent.spaceBeforePt

            val st = ResolvedStyle(fontFam, sz, bold, italic, color, align, beforePt, afterPt, parent.lineMultiplier, parent.leftIndentPt)
            resolved[id] = st
            return st
        }

        for (id in rawMap.keys) resolve(id)
        resolved["__default__"] = ResolvedStyle(fontFamily = defaultFont, fontSizePt = defaultSz)
        return resolved
    }

    private fun parseNumbering(pkg: OoxmlPackage): Map<Pair<String, Int>, ListKind> {
        val bytes = pkg.getBytes("word/numbering.xml") ?: return emptyMap()
        val doc = XmlDomUtils.parse(bytes)
        val root = doc.documentElement
        val abstractLevels = mutableMapOf<Pair<String, Int>, ListKind>()
        for (abs in XmlDomUtils.childElementsByLocalName(root, "abstractNum")) {
            val absId = XmlDomUtils.attr(abs, "abstractNumId") ?: continue
            for (lvl in XmlDomUtils.childElementsByLocalName(abs, "lvl")) {
                val ilvl = XmlDomUtils.attr(lvl, "ilvl")?.toIntOrNull() ?: 0
                val fmt = XmlDomUtils.firstChildByLocalName(lvl, "numFmt")?.let { XmlDomUtils.attr(it, "val") } ?: "bullet"
                val kind = when (fmt) {
                    "decimal" -> ListKind.DECIMAL
                    "lowerLetter" -> ListKind.LOWER_ALPHA
                    "lowerRoman" -> ListKind.LOWER_ROMAN
                    else -> ListKind.BULLET
                }
                abstractLevels[absId to ilvl] = kind
            }
        }
        val numMap = mutableMapOf<Pair<String, Int>, ListKind>()
        for (num in XmlDomUtils.childElementsByLocalName(root, "num")) {
            val numId = XmlDomUtils.attr(num, "numId") ?: continue
            val absId = XmlDomUtils.firstChildByLocalName(num, "abstractNumId")?.let { XmlDomUtils.attr(it, "val") } ?: continue
            for ((k, v) in abstractLevels) {
                if (k.first == absId) numMap[numId to k.second] = v
            }
        }
        return numMap
    }

    private fun parseOnOff(el: Element?): Boolean? {
        if (el == null) return null
        val v = XmlDomUtils.attr(el, "val")?.lowercase()
        return when (v) {
            "0", "false", "off" -> false
            else -> true
        }
    }

    private fun parseWordColor(el: Element): Int? {
        val hex = XmlDomUtils.attr(el, "val")?.trim() ?: return null
        if (hex.equals("auto", true) || hex.length != 6) return null
        return (0xFF000000L or (hex.toLongOrNull(16) ?: return null)).toInt()
    }

    private fun parseSectPr(sectPr: Element): PageSetupSpec {
        val pgSz = XmlDomUtils.firstChildByLocalName(sectPr, "pgSz")
        val wTwips = pgSz?.let { XmlDomUtils.attr(it, "w")?.toLongOrNull() } ?: 11906L
        val hTwips = pgSz?.let { XmlDomUtils.attr(it, "h")?.toLongOrNull() } ?: 16838L
        val pgMar = XmlDomUtils.firstChildByLocalName(sectPr, "pgMar")
        val margins = if (pgMar != null) {
            MarginsPt(
                top = UnitConv.twipsToPt(XmlDomUtils.attr(pgMar, "top")?.toLongOrNull() ?: 1440L),
                bottom = UnitConv.twipsToPt(XmlDomUtils.attr(pgMar, "bottom")?.toLongOrNull() ?: 1440L),
                left = UnitConv.twipsToPt(XmlDomUtils.attr(pgMar, "left")?.toLongOrNull() ?: 1440L),
                right = UnitConv.twipsToPt(XmlDomUtils.attr(pgMar, "right")?.toLongOrNull() ?: 1440L),
                header = UnitConv.twipsToPt(XmlDomUtils.attr(pgMar, "header")?.toLongOrNull() ?: 720L),
                footer = UnitConv.twipsToPt(XmlDomUtils.attr(pgMar, "footer")?.toLongOrNull() ?: 720L)
            )
        } else MarginsPt.NORMAL_1_INCH

        return PageSetupSpec.fromDimensionsPt(
            widthPt = UnitConv.twipsToPt(wTwips),
            heightPt = UnitConv.twipsToPt(hTwips),
            margins = margins
        )
    }

    private fun parseParagraphOrMedia(
        pEl: Element,
        pkg: OoxmlPackage,
        relMap: Map<String, String>,
        styleMap: Map<String, ResolvedStyle>,
        numMap: Map<Pair<String, Int>, ListKind>,
        out: MutableList<BlockElement>
    ) {
        val brs = XmlDomUtils.findAllByLocalName(pEl, "br")
        if (brs.any { XmlDomUtils.attr(it, "type") == "page" } &&
            XmlDomUtils.findAllByLocalName(pEl, "t").isEmpty()
        ) {
            out.add(BlockElement.PageBreakBlock())
            return
        }

        // Inline (<wp:inline>), floating (<wp:anchor>), and VML (<v:imagedata>) images
        val blips = XmlDomUtils.findAllByLocalName(pEl, "blip")
        val vmlImgs = XmlDomUtils.findAllByLocalName(pEl, "imagedata")
        val rId = blips.firstOrNull()?.let { XmlDomUtils.attr(it, "embed") }
            ?: vmlImgs.firstOrNull()?.let { XmlDomUtils.attr(it, "id") }
        val target = rId?.let { relMap[it] }
        val imgSrc = target?.let { pkg.getImageSource(it) }
        if (imgSrc != null) {
            val ext = XmlDomUtils.findAllByLocalName(pEl, "extent").firstOrNull()
            val cx = ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: UnitConv.ptToEmu(240.0)
            val cy = ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: UnitConv.ptToEmu(160.0)
            out.add(
                BlockElement.InlineImageBlock(
                    mimeType = if (target.endsWith("jpg", true) || target.endsWith("jpeg", true)) "image/jpeg" else "image/png",
                    widthPt = UnitConv.emuToPt(cx),
                    heightPt = UnitConv.emuToPt(cy),
                    mediaPath = target.removePrefix("word/"),
                    imageSource = imgSrc
                )
            )
        }

        out.add(parseParagraph(pEl, styleMap, numMap))
    }

    private fun parseParagraph(
        pEl: Element,
        styleMap: Map<String, ResolvedStyle>,
        numMap: Map<Pair<String, Int>, ListKind>
    ): BlockElement.ParagraphBlock {
        val pPr = XmlDomUtils.firstChildByLocalName(pEl, "pPr")
        val pStyleVal = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "pStyle") }
            ?.let { XmlDomUtils.attr(it, "val") }.orEmpty()
        val resolved = styleMap[pStyleVal] ?: styleMap["Normal"] ?: styleMap["__default__"] ?: ResolvedStyle()

        val jcVal = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "jc") }
            ?.let { XmlDomUtils.attr(it, "val") }
        val alignment = when (jcVal) {
            "center" -> TextAlignMode.CENTER
            "right", "end" -> TextAlignMode.RIGHT
            "both", "distribute" -> TextAlignMode.JUSTIFY
            "left", "start" -> TextAlignMode.LEFT
            else -> resolved.alignment
        }

        val styleId = when {
            pStyleVal.equals("Heading1", true) || pStyleVal == "1" -> ParagraphStyleId.HEADING_1
            pStyleVal.equals("Heading2", true) || pStyleVal == "2" -> ParagraphStyleId.HEADING_2
            pStyleVal.equals("Heading3", true) || pStyleVal == "3" -> ParagraphStyleId.HEADING_3
            pStyleVal.equals("Title", true) -> ParagraphStyleId.TITLE
            pStyleVal.equals("Subtitle", true) -> ParagraphStyleId.SUBTITLE
            pStyleVal.equals("Quote", true) -> ParagraphStyleId.QUOTE
            else -> ParagraphStyleId.NORMAL
        }

        val spacing = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "spacing") }
        val beforePt = spacing?.let { XmlDomUtils.attr(it, "before")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: resolved.spaceBeforePt
        val afterPt = spacing?.let { XmlDomUtils.attr(it, "after")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: resolved.spaceAfterPt
        val lineRaw = spacing?.let { XmlDomUtils.attr(it, "line")?.toFloatOrNull() }
        val lineMult = if (lineRaw != null && lineRaw > 100f) (lineRaw / 240f).coerceIn(1f, 3f) else resolved.lineMultiplier

        val ind = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "ind") }
        val leftInd = ind?.let { XmlDomUtils.attr(it, "left")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: resolved.leftIndentPt
        val rightInd = ind?.let { XmlDomUtils.attr(it, "right")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: 0f
        val firstInd = ind?.let { XmlDomUtils.attr(it, "firstLine")?.toLongOrNull() }?.let { UnitConv.twipsToPt(it).toFloat() } ?: 0f

        val numPr = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "numPr") }
        val numId = numPr?.let { XmlDomUtils.firstChildByLocalName(it, "numId") }?.let { XmlDomUtils.attr(it, "val") }
        val listLevel = numPr?.let { XmlDomUtils.firstChildByLocalName(it, "ilvl") }
            ?.let { XmlDomUtils.attr(it, "val")?.toIntOrNull() } ?: 0
        val listKind = if (numId != null && numId != "0") {
            numMap[numId to listLevel] ?: ListKind.BULLET
        } else ListKind.NONE

        val runs = mutableListOf<TextRunSpec>()
        fun collectRuns(container: Element) {
            for (child in XmlDomUtils.childElements(container)) {
                val local = child.localName ?: child.nodeName.substringAfter(':')
                when (local) {
                    "r" -> {
                        val rPr = XmlDomUtils.firstChildByLocalName(child, "rPr")
                        val sb = StringBuilder()
                        for (rc in XmlDomUtils.childElements(child)) {
                            when (rc.localName ?: rc.nodeName.substringAfter(':')) {
                                "t" -> sb.append(rc.textContent.orEmpty())
                                "tab" -> sb.append("    ")
                                "br" -> if (XmlDomUtils.attr(rc, "type") != "page") sb.append("\n")
                            }
                        }
                        val text = sb.toString()
                        if (text.isEmpty()) continue

                        val bold = parseOnOff(rPr?.let { XmlDomUtils.firstChildByLocalName(it, "b") }) ?: resolved.bold
                        val italic = parseOnOff(rPr?.let { XmlDomUtils.firstChildByLocalName(it, "i") }) ?: resolved.italic
                        val underline = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "u") }?.let { XmlDomUtils.attr(it, "val") != "none" } ?: false
                        val strike = parseOnOff(rPr?.let { XmlDomUtils.firstChildByLocalName(it, "strike") }) ?: false
                        val szHalf = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "sz") }?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() }
                        val fontSize = if (szHalf != null) szHalf / 2f else resolved.fontSizePt
                        val fontFamily = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "rFonts") }
                            ?.let { XmlDomUtils.attr(it, "ascii") ?: XmlDomUtils.attr(it, "hAnsi") } ?: resolved.fontFamily
                        val colorArgb = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "color") }?.let { parseWordColor(it) } ?: resolved.colorArgb
                        val vert = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "vertAlign") }?.let { XmlDomUtils.attr(it, "val") }

                        runs.add(
                            TextRunSpec(
                                text = text,
                                fontFamily = fontFamily,
                                fontSizePt = fontSize,
                                bold = bold,
                                italic = italic,
                                underline = underline,
                                strikethrough = strike,
                                superscript = vert == "superscript",
                                subscript = vert == "subscript",
                                colorArgb = colorArgb
                            )
                        )
                    }
                    "hyperlink", "ins", "smartTag" -> collectRuns(child)
                    "sdt" -> XmlDomUtils.firstChildByLocalName(child, "sdtContent")?.let { collectRuns(it) }
                }
            }
        }
        collectRuns(pEl)

        return BlockElement.ParagraphBlock(
            runs = if (runs.isEmpty()) listOf(TextRunSpec("", fontFamily = resolved.fontFamily, fontSizePt = resolved.fontSizePt, bold = resolved.bold)) else runs,
            styleId = styleId,
            alignment = alignment,
            lineSpacingMultiplier = lineMult,
            spaceBeforePt = beforePt,
            spaceAfterPt = afterPt,
            leftIndentPt = leftInd,
            rightIndentPt = rightInd,
            firstLineIndentPt = firstInd,
            listKind = listKind,
            listLevel = listLevel
        )
    }

    private fun parseTable(
        tblEl: Element,
        styleMap: Map<String, ResolvedStyle>,
        numMap: Map<Pair<String, Int>, ListKind>
    ): BlockElement.TableBlock {
        val widths = mutableListOf<Double>()
        XmlDomUtils.firstChildByLocalName(tblEl, "tblGrid")?.let { grid ->
            for (gc in XmlDomUtils.childElementsByLocalName(grid, "gridCol")) {
                val wTwips = XmlDomUtils.attr(gc, "w")?.toLongOrNull() ?: 1440L
                widths.add(UnitConv.twipsToPt(wTwips))
            }
        }
        val rows = XmlDomUtils.childElementsByLocalName(tblEl, "tr").map { tr ->
            val cells = XmlDomUtils.childElementsByLocalName(tr, "tc").map { tc ->
                val tcPr = XmlDomUtils.firstChildByLocalName(tc, "tcPr")
                val span = tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "gridSpan") }
                    ?.let { XmlDomUtils.attr(it, "val")?.toIntOrNull() } ?: 1
                val vMergeEl = tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "vMerge") }
                val isVMergeCont = vMergeEl != null && XmlDomUtils.attr(vMergeEl, "val") != "restart"
                val shdHex = tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "shd") }?.let { XmlDomUtils.attr(it, "fill") }
                val shdArgb = if (shdHex != null && shdHex.length == 6 && !shdHex.equals("auto", true)) {
                    (0xFF000000L or (shdHex.toLongOrNull(16) ?: 0L)).toInt()
                } else null
                val paras = XmlDomUtils.childElementsByLocalName(tc, "p").map { parseParagraph(it, styleMap, numMap) }
                BlockElement.TableCellSpec(
                    paragraphs = if (paras.isEmpty()) listOf(BlockElement.ParagraphBlock()) else paras,
                    shadingColorArgb = shdArgb,
                    gridSpan = span.coerceAtLeast(1),
                    isVMergeContinue = isVMergeCont
                )
            }
            BlockElement.TableRowSpec(cells = cells)
        }
        val colCount = rows.maxOfOrNull { r -> r.cells.sumOf { it.gridSpan } } ?: 1
        val finalWidths = if (widths.size == colCount) widths else List(colCount) { 450.0 / colCount }
        return BlockElement.TableBlock(colWidthsPt = finalWidths, rows = rows)
    }

    private fun serializeParagraph(p: BlockElement.ParagraphBlock): String {
        val sb = StringBuilder()
        sb.append("<w:p><w:pPr>")
        val styleName = when (p.styleId) {
            ParagraphStyleId.HEADING_1 -> "Heading1"
            ParagraphStyleId.HEADING_2 -> "Heading2"
            ParagraphStyleId.HEADING_3 -> "Heading3"
            ParagraphStyleId.TITLE -> "Title"
            ParagraphStyleId.SUBTITLE -> "Subtitle"
            ParagraphStyleId.QUOTE -> "Quote"
            ParagraphStyleId.NORMAL -> "Normal"
        }
        sb.append("""<w:pStyle w:val="$styleName"/>""")
        if (p.listKind != ListKind.NONE) {
            val numId = if (p.listKind == ListKind.BULLET) 1 else 2
            sb.append("""<w:numPr><w:ilvl w:val="${p.listLevel}"/><w:numId w:val="$numId"/></w:numPr>""")
        }
        val jc = when (p.alignment) {
            TextAlignMode.LEFT -> "left"
            TextAlignMode.CENTER -> "center"
            TextAlignMode.RIGHT -> "right"
            TextAlignMode.JUSTIFY -> "both"
        }
        sb.append("""<w:jc w:val="$jc"/>""")
        val lineVal = (p.lineSpacingMultiplier * 240f).toInt()
        sb.append("""<w:spacing w:before="${UnitConv.ptToTwips(p.spaceBeforePt.toDouble())}" w:after="${UnitConv.ptToTwips(p.spaceAfterPt.toDouble())}" w:line="$lineVal" w:lineRule="auto"/>""")
        if (p.leftIndentPt != 0f || p.rightIndentPt != 0f || p.firstLineIndentPt != 0f) {
            sb.append(
                """<w:ind w:left="${UnitConv.ptToTwips(p.leftIndentPt.toDouble())}" """ +
                    """w:right="${UnitConv.ptToTwips(p.rightIndentPt.toDouble())}" """ +
                    """w:firstLine="${UnitConv.ptToTwips(p.firstLineIndentPt.toDouble())}"/>"""
            )
        }
        sb.append("</w:pPr>")
        for (r in p.runs) {
            sb.append("<w:r><w:rPr>")
            sb.append("""<w:rFonts w:ascii="${XmlDomUtils.escapeXml(r.fontFamily)}" w:hAnsi="${XmlDomUtils.escapeXml(r.fontFamily)}"/>""")
            if (r.bold) sb.append("<w:b/>")
            if (r.italic) sb.append("<w:i/>")
            if (r.underline) sb.append("""<w:u w:val="single"/>""")
            if (r.strikethrough) sb.append("<w:strike/>")
            val hex = "%06X".format(r.colorArgb and 0xFFFFFF)
            sb.append("""<w:color w:val="$hex"/>""")
            val halfPts = (r.fontSizePt * 2f).toInt()
            sb.append("""<w:sz w:val="$halfPts"/><w:szCs w:val="$halfPts"/>""")
            if (r.superscript) sb.append("""<w:vertAlign w:val="superscript"/>""")
            else if (r.subscript) sb.append("""<w:vertAlign w:val="subscript"/>""")
            sb.append("</w:rPr>")
            sb.append("""<w:t xml:space="preserve">${XmlDomUtils.escapeXml(r.text)}</w:t>""")
            sb.append("</w:r>")
        }
        sb.append("</w:p>")
        return sb.toString()
    }

    private fun serializeTable(t: BlockElement.TableBlock): String {
        val sb = StringBuilder()
        sb.append("<w:tbl><w:tblPr><w:tblBorders>")
        for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) {
            sb.append("""<w:$side w:val="single" w:sz="4" w:space="0" w:color="94A3B8"/>""")
        }
        sb.append("</w:tblBorders></w:tblPr><w:tblGrid>")
        for (w in t.colWidthsPt) {
            sb.append("""<w:gridCol w:w="${UnitConv.ptToTwips(w)}"/>""")
        }
        sb.append("</w:tblGrid>")
        for (row in t.rows) {
            sb.append("<w:tr>")
            for (cIdx in row.cells.indices) {
                val cell = row.cells[cIdx]
                val cw = UnitConv.ptToTwips(t.colWidthsPt.getOrElse(cIdx) { 100.0 })
                sb.append("""<w:tc><w:tcPr><w:tcW w:w="$cw" w:type="dxa"/>""")
                if (cell.gridSpan > 1) sb.append("""<w:gridSpan w:val="${cell.gridSpan}"/>""")
                sb.append("</w:tcPr>")
                for (p in cell.paragraphs) sb.append(serializeParagraph(p))
                sb.append("</w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
        return sb.toString()
    }

    private fun serializeInlineImage(rId: String, docPrId: Int, img: BlockElement.InlineImageBlock): String {
        val cx = UnitConv.ptToEmu(img.widthPt)
        val cy = UnitConv.ptToEmu(img.heightPt)
        return """<w:p><w:r><w:drawing><wp:inline><wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$docPrId" name="Picture $docPrId"/>""" +
            """<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">""" +
            """<pic:pic><pic:nvPicPr><pic:cNvPr id="$docPrId" name="Picture $docPrId"/><pic:cNvPicPr/></pic:nvPicPr>""" +
            """<pic:blipFill><a:blip r:embed="$rId"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""" +
            """<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>""" +
            """</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"""
    }

    private fun buildSimpleHfXml(rootTag: String, text: String, includePageNum: Boolean = false): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<w:$rootTag xmlns:w="$NS_W"><w:p><w:pPr><w:jc w:val="center"/></w:pPr>""")
        sb.append("""<w:r><w:t xml:space="preserve">${XmlDomUtils.escapeXml(text)}</w:t></w:r>""")
        if (includePageNum) {
            sb.append("""<w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText> PAGE </w:instrText></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>""")
        }
        sb.append("</w:p></w:$rootTag>")
        return sb.toString()
    }

    private fun extractHeaderOrFooterText(pkg: OoxmlPackage, path: String): String {
        val bytes = pkg.getBytes(path) ?: return ""
        return try {
            val doc = XmlDomUtils.parse(bytes)
            XmlDomUtils.findAllByLocalName(doc.documentElement, "t").joinToString("") { it.textContent.orEmpty() }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun parseRels(pkg: OoxmlPackage, path: String): Map<String, String> {
        val bytes = pkg.getBytes(path) ?: return emptyMap()
        val doc = XmlDomUtils.parse(bytes)
        val map = mutableMapOf<String, String>()
        for (rel in XmlDomUtils.childElementsByLocalName(doc.documentElement, "Relationship")) {
            val id = XmlDomUtils.attr(rel, "Id") ?: continue
            val target = XmlDomUtils.attr(rel, "Target") ?: continue
            val norm = if (target.startsWith("/")) target.trimStart('/') else "word/$target"
            map[id] = OoxmlPackage.normalizePath(norm)
        }
        return map
    }

    private fun updateDocumentRels(
        pkg: OoxmlPackage,
        hf: HeaderFooterSpec,
        mediaRefs: List<Pair<String, String>>
    ) {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        sb.append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        sb.append("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>""")
        if (hf.headerText.isNotBlank()) {
            sb.append("""<Relationship Id="rId8" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>""")
        }
        if (hf.footerText.isNotBlank() || hf.showPageNumbers) {
            sb.append("""<Relationship Id="rId9" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>""")
        }
        val usedIds = mutableSetOf("rId1", "rId2", "rId8", "rId9")
        for ((rId, target) in mediaRefs) {
            usedIds.add(rId)
            sb.append("""<Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$target"/>""")
        }
        val managedTargets = setOf("styles.xml", "numbering.xml", "header1.xml", "footer1.xml") + mediaRefs.map { it.second }
        val existingRels = pkg.getBytes("word/_rels/document.xml.rels")
        if (existingRels != null) {
            val doc = XmlDomUtils.parse(existingRels)
            var nextExtra = 100
            for (rel in XmlDomUtils.childElementsByLocalName(doc.documentElement, "Relationship")) {
                val target = XmlDomUtils.attr(rel, "Target") ?: continue
                val type = XmlDomUtils.attr(rel, "Type") ?: continue
                if (target !in managedTargets && !type.endsWith("/image")) {
                    var id = XmlDomUtils.attr(rel, "Id") ?: "rId${nextExtra++}"
                    while (id in usedIds) id = "rId${nextExtra++}"
                    usedIds.add(id)
                    sb.append("""<Relationship Id="$id" Type="${XmlDomUtils.escapeXml(type)}" Target="${XmlDomUtils.escapeXml(target)}"/>""")
                }
            }
        }
        sb.append("</Relationships>")
        pkg.putText("word/_rels/document.xml.rels", sb.toString())

        pkg.getBytes("[Content_Types].xml")?.let { ctBytes ->
            val ctDoc = XmlDomUtils.parse(ctBytes)
            val root = ctDoc.documentElement
            val defaults = XmlDomUtils.childElementsByLocalName(root, "Default").mapNotNull { XmlDomUtils.attr(it, "Extension") }.toSet()
            if ("png" !in defaults) {
                val el = ctDoc.createElementNS(root.namespaceURI, "Default")
                el.setAttribute("Extension", "png"); el.setAttribute("ContentType", "image/png"); root.appendChild(el)
            }
            if ("jpg" !in defaults) {
                val el = ctDoc.createElementNS(root.namespaceURI, "Default")
                el.setAttribute("Extension", "jpg"); el.setAttribute("ContentType", "image/jpeg"); root.appendChild(el)
            }
            val overrides = XmlDomUtils.childElementsByLocalName(root, "Override").mapNotNull { XmlDomUtils.attr(it, "PartName") }.toSet()
            if (hf.headerText.isNotBlank() && "/word/header1.xml" !in overrides) {
                val el = ctDoc.createElementNS(root.namespaceURI, "Override")
                el.setAttribute("PartName", "/word/header1.xml")
                el.setAttribute("ContentType", "application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml")
                root.appendChild(el)
            }
            if ((hf.footerText.isNotBlank() || hf.showPageNumbers) && "/word/footer1.xml" !in overrides) {
                val el = ctDoc.createElementNS(root.namespaceURI, "Override")
                el.setAttribute("PartName", "/word/footer1.xml")
                el.setAttribute("ContentType", "application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml")
                root.appendChild(el)
            }
            pkg.putBytes("[Content_Types].xml", XmlDomUtils.serialize(ctDoc))
        }
    }

    private fun createSkeletonDocxPackage(): OoxmlPackage {
        val pkg = OoxmlPackage()
        pkg.putText(
            "[Content_Types].xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
                """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
                """<Default Extension="xml" ContentType="application/xml"/>""" +
                """<Default Extension="png" ContentType="image/png"/>""" +
                """<Default Extension="jpg" ContentType="image/jpeg"/>""" +
                """<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""" +
                """<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>""" +
                """<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>""" +
                """<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>""" +
                """<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>""" +
                """<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""" +
                """<Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-package.extended-properties+xml"/>""" +
                """</Types>"""
        )
        pkg.putText(
            "_rels/.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>""" +
                """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>""" +
                """<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>""" +
                """</Relationships>"""
        )
        pkg.putText(
            "word/styles.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<w:styles xmlns:w="$NS_W">""" +
                """<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>""" +
                """<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="40"/></w:rPr></w:style>""" +
                """<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="30"/></w:rPr></w:style>""" +
                """<w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:rPr><w:b/><w:sz w:val="52"/></w:rPr></w:style>""" +
                """</w:styles>"""
        )
        pkg.putText(
            "word/numbering.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<w:numbering xmlns:w="$NS_W">""" +
                """<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/><w:lvlText w:val="•"/></w:lvl></w:abstractNum>""" +
                """<w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl></w:abstractNum>""" +
                """<w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>""" +
                """<w:num w:numId="2"><w:abstractNumId w:val="1"/></w:num>""" +
                """</w:numbering>"""
        )
        return pkg
    }
}
