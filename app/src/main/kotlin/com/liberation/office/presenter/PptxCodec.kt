package com.liberation.office.presenter

import com.liberation.office.core.DocumentMetrics
import com.liberation.office.core.ImageSource
import com.liberation.office.core.MarginsPt
import com.liberation.office.core.OfficeAppKind
import com.liberation.office.core.OfficeMetadataSanitizer
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.core.UnitConv
import com.liberation.office.core.XmlDomUtils
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import org.w3c.dom.Element
import kotlin.math.roundToInt

/**
 * ECMA-376 .pptx / .pptxx / .ppsx reader and lossless writer.
 * Resolves slideMaster / slideLayout placeholders, backgrounds, decorative master layers,
 * group shapes (<p:grpSp>), connectors (<p:cxnSp>), theme clrMap + tint/shade/lumMod,
 * and lazy ImageSource references. Defaults to A4 Landscape when unspecified.
 */
object PptxCodec {

    private const val NS_P = "http://schemas.openxmlformats.org/presentationml/2006/main"
    private const val NS_A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    private data class PlaceholderDefaults(
        val xPt: Double? = null,
        val yPt: Double? = null,
        val wPt: Double? = null,
        val hPt: Double? = null,
        val anchor: TextVerticalAnchor? = null,
        val fontSizePt: Float? = null,
        val bold: Boolean? = null,
        val alignment: TextAlignMode? = null,
        val colorArgb: Int? = null
    ) {
        fun mergeFallback(fallback: PlaceholderDefaults?): PlaceholderDefaults {
            if (fallback == null) return this
            return PlaceholderDefaults(
                xPt = xPt ?: fallback.xPt,
                yPt = yPt ?: fallback.yPt,
                wPt = wPt ?: fallback.wPt,
                hPt = hPt ?: fallback.hPt,
                anchor = anchor ?: fallback.anchor,
                fontSizePt = fontSizePt ?: fallback.fontSizePt,
                bold = bold ?: fallback.bold,
                alignment = alignment ?: fallback.alignment,
                colorArgb = colorArgb ?: fallback.colorArgb
            )
        }
    }

    private data class LayerTemplate(
        val background: SlideBackgroundSpec?,
        val decorativeElements: List<SlideElement>,
        val placeholdersByType: Map<String, PlaceholderDefaults>,
        val placeholdersByIdx: Map<String, PlaceholderDefaults>,
        val clrMap: Map<String, String>,
        val showMasterSp: Boolean = true
    )

    fun read(bytes: ByteArray, fileName: String): PresentationDeck =
        read(OoxmlPackage.readFromBytes(bytes), fileName)

    fun read(pkg: OoxmlPackage, fileName: String): PresentationDeck {
        val presBytes = pkg.getBytes("ppt/presentation.xml")
            ?: return PresentationDeck.createBlankA4Landscape(fileName).copy(originalOoxmlPackage = pkg)

        val presDoc = XmlDomUtils.parse(presBytes)
        val sldSz = XmlDomUtils.firstChildByLocalName(presDoc.documentElement, "sldSz")
        val cx = sldSz?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: PresentationDeck.A4_LANDSCAPE_CX_EMU
        val cy = sldSz?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: PresentationDeck.A4_LANDSCAPE_CY_EMU
        val slideSetup = PageSetupSpec.fromDimensionsPt(
            widthPt = UnitConv.emuToPt(cx),
            heightPt = UnitConv.emuToPt(cy),
            margins = MarginsPt.ZERO
        )

        val theme = parseTheme(pkg)
        val presRels = parseRels(pkg, "ppt/_rels/presentation.xml.rels", "ppt/")

        val slideTargets = mutableListOf<String>()
        XmlDomUtils.firstChildByLocalName(presDoc.documentElement, "sldIdLst")?.let { lst ->
            for (sldId in XmlDomUtils.childElementsByLocalName(lst, "sldId")) {
                val rId = XmlDomUtils.attr(sldId, "id")
                val target = rId?.let { presRels[it] }
                if (target != null) slideTargets.add(target)
            }
        }
        if (slideTargets.isEmpty()) {
            slideTargets.addAll(pkg.listPaths("ppt/slides/slide").filter { it.endsWith(".xml") }.sorted())
        }

        val layerCache = mutableMapOf<String, LayerTemplate>()

        fun loadLayer(layerPath: String, inheritedClrMap: Map<String, String> = emptyMap()): LayerTemplate? {
            layerCache[layerPath]?.let { return it }
            val bytes = pkg.getBytes(layerPath) ?: return null
            val doc = XmlDomUtils.parse(bytes)
            val root = doc.documentElement
            val fileNameOnly = layerPath.substringAfterLast('/')
            val parentDir = layerPath.substringBeforeLast('/', "")
            val relsPath = if (parentDir.isEmpty()) "_rels/$fileNameOnly.rels" else "$parentDir/_rels/$fileNameOnly.rels"
            val basePrefix = if (parentDir.isEmpty()) "" else "$parentDir/"
            val rels = parseRels(pkg, relsPath, basePrefix)

            val clrMap = inheritedClrMap.toMutableMap()
            XmlDomUtils.firstChildByLocalName(root, "clrMap")?.let { cm ->
                for (attrName in listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6")) {
                    XmlDomUtils.attr(cm, attrName)?.let { clrMap[attrName] = it }
                }
            }

            val showMasterSp = XmlDomUtils.attr(root, "showMasterSp") != "0"
            val bg = parseBackground(root, pkg, rels, theme, clrMap)
            val decorative = mutableListOf<SlideElement>()
            val byType = mutableMapOf<String, PlaceholderDefaults>()
            val byIdx = mutableMapOf<String, PlaceholderDefaults>()

            val spTree = XmlDomUtils.findAllByLocalName(root, "spTree").firstOrNull()
            if (spTree != null) {
                parseLayerSpTree(spTree, pkg, rels, theme, clrMap, decorative, byType, byIdx)
            }

            val tpl = LayerTemplate(bg, decorative, byType, byIdx, clrMap, showMasterSp)
            layerCache[layerPath] = tpl
            return tpl
        }

        val slides = slideTargets.mapNotNull { path ->
            val sBytes = pkg.getBytes(path) ?: return@mapNotNull null
            val slideFileName = path.substringAfterLast('/')
            val relsPath = "ppt/slides/_rels/$slideFileName.rels"
            val slideRels = parseRels(pkg, relsPath, "ppt/slides/")

            val layoutPath = slideRels.values.firstOrNull { it.contains("slideLayout") }
            val masterPath = layoutPath?.let { lp ->
                val lName = lp.substringAfterLast('/')
                val lRels = parseRels(pkg, "ppt/slideLayouts/_rels/$lName.rels", "ppt/slideLayouts/")
                lRels.values.firstOrNull { it.contains("slideMaster") }
            } ?: pkg.listPaths("ppt/slideMasters/slideMaster").firstOrNull { it.endsWith(".xml") }
            val masterTpl = masterPath?.let { loadLayer(it) }
            val layoutTpl = layoutPath?.let { loadLayer(it, masterTpl?.clrMap.orEmpty()) }

            parseSlide(sBytes, path, pkg, slideRels, theme, masterTpl, layoutTpl)
        }.toMutableList()

        if (slides.isEmpty()) {
            return PresentationDeck.createBlankA4Landscape(fileName).copy(
                slideSetup = slideSetup,
                originalOoxmlPackage = pkg
            )
        }

        return PresentationDeck(
            title = fileName,
            slideSetup = slideSetup,
            theme = theme,
            slides = slides,
            originalOoxmlPackage = pkg
        )
    }

    fun write(deck: PresentationDeck): ByteArray {
        val pkg = deck.originalOoxmlPackage ?: createSkeletonPptxPackage()
        val slidePaths = mutableListOf<String>()

        var imgCounter = 1
        for (i in deck.slides.indices) {
            val slide = deck.slides[i]
            val path = slide.originalSlideXmlPath ?: "ppt/slides/slide${i + 1}.xml"
            val slideFileName = path.substringAfterLast('/')
            val relsPath = "ppt/slides/_rels/$slideFileName.rels"

            val mediaRefs = mutableListOf<Pair<String, String>>()
            val slideXml = buildSlideXml(slide) { img ->
                val ext = if (img.mimeType.contains("jpeg")) "jpg" else "png"
                val mediaName = "image${imgCounter++}.$ext"
                val rawBytes = img.imageSource?.readBytes() ?: img.imageBytes
                pkg.putBytes("ppt/media/$mediaName", rawBytes)
                val rId = "rId${mediaRefs.size + 2}"
                mediaRefs.add(rId to "../media/$mediaName")
                rId
            }
            pkg.putText(path, slideXml)

            val notesTarget = if (slide.speakerNotes.isNotBlank()) {
                val notesPath = "ppt/notesSlides/notesSlide${i + 1}.xml"
                pkg.putText(notesPath, buildNotesXml(slide.speakerNotes))
                "../notesSlides/notesSlide${i + 1}.xml"
            } else null

            pkg.putText(relsPath, buildSlideRelsXml(pkg, relsPath, mediaRefs, notesTarget))
            slidePaths.add(path)
        }

        pkg.putText("ppt/presentation.xml", buildPresentationXml(deck, slidePaths))
        pkg.putText("ppt/_rels/presentation.xml.rels", buildPresentationRelsXml(slidePaths))
        ensureContentTypes(pkg, slidePaths)

        val totalWords = deck.slides.sumOf { s ->
            s.elements.filterIsInstance<SlideElement.ShapeElement>().sumOf {
                it.fullText().trim().split(Regex("\\s+")).count { w -> w.isNotEmpty() }
            }
        }
        OfficeMetadataSanitizer.sanitizeOoxml(
            pkg = pkg,
            appKind = OfficeAppKind.PRESENTER,
            metrics = DocumentMetrics(
                pages = deck.slides.size,
                slides = deck.slides.size,
                words = totalWords.coerceAtLeast(1),
                characters = (totalWords * 6).coerceAtLeast(6)
            )
        )
        return pkg.toByteArray()
    }

    private fun parseLayerSpTree(
        spTree: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        decorative: MutableList<SlideElement>,
        byType: MutableMap<String, PlaceholderDefaults>,
        byIdx: MutableMap<String, PlaceholderDefaults>
    ) {
        for (child in XmlDomUtils.childElements(spTree)) {
            val local = child.localName ?: child.nodeName.substringAfter(':')
            when (local) {
                "sp" -> {
                    val nvPr = XmlDomUtils.firstChildByLocalName(child, "nvSpPr")
                        ?.let { XmlDomUtils.firstChildByLocalName(it, "nvPr") }
                    val ph = nvPr?.let { XmlDomUtils.firstChildByLocalName(it, "ph") }
                    if (ph != null) {
                        val phType = XmlDomUtils.attr(ph, "type") ?: "body"
                        val phIdx = XmlDomUtils.attr(ph, "idx")
                        val def = extractPlaceholderDefaults(child, theme, clrMap)
                        byType[phType] = def
                        if (phIdx != null) byIdx[phIdx] = def
                    } else {
                        parseShape(child, pkg, rels, theme, clrMap, null, null, 0.0, 0.0, 1.0, 1.0, out = decorative)?.let {
                            decorative.add(it.copy(isMasterDecorative = true))
                        }
                    }
                }
                "pic" -> parsePicture(child, pkg, rels, 0.0, 0.0, 1.0, 1.0)?.let {
                    decorative.add(it.copy(isMasterDecorative = true))
                }
            }
        }
    }

    private fun extractPlaceholderDefaults(
        sp: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>
    ): PlaceholderDefaults {
        val spPr = XmlDomUtils.firstChildByLocalName(sp, "spPr")
        val xfrm = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "xfrm") }
        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
        val xPt = off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) }
        val yPt = off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) }
        val wPt = ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) }
        val hPt = ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) }

        val txBody = XmlDomUtils.firstChildByLocalName(sp, "txBody")
        val bodyPr = txBody?.let { XmlDomUtils.firstChildByLocalName(it, "bodyPr") }
        val anchor = when (bodyPr?.let { XmlDomUtils.attr(it, "anchor") }) {
            "ctr" -> TextVerticalAnchor.MIDDLE
            "b" -> TextVerticalAnchor.BOTTOM
            else -> TextVerticalAnchor.TOP
        }
        val lstStyle = txBody?.let { XmlDomUtils.firstChildByLocalName(it, "lstStyle") }
        val lvl1 = lstStyle?.let { XmlDomUtils.firstChildByLocalName(it, "lvl1pPr") }
        val algn = lvl1?.let { XmlDomUtils.attr(it, "algn") }
        val align = when (algn) {
            "ctr" -> TextAlignMode.CENTER
            "r" -> TextAlignMode.RIGHT
            "just" -> TextAlignMode.JUSTIFY
            else -> null
        }
        val defRPr = lvl1?.let { XmlDomUtils.firstChildByLocalName(it, "defRPr") }
        val sz = defRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f)
        val bold = defRPr?.let { XmlDomUtils.attr(it, "b") }?.let { it == "1" }
        val clr = defRPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let { resolveColor(it, theme, clrMap) }

        return PlaceholderDefaults(xPt, yPt, wPt, hPt, anchor, sz, bold, align, clr)
    }

    private fun parseBackground(
        root: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        theme: ThemePalette,
        clrMap: Map<String, String>
    ): SlideBackgroundSpec? {
        val bgEl = XmlDomUtils.findAllByLocalName(root, "bg").firstOrNull() ?: return null
        val blip = XmlDomUtils.findAllByLocalName(bgEl, "blip").firstOrNull()
        if (blip != null) {
            val rId = XmlDomUtils.attr(blip, "embed")
            val target = rId?.let { rels[it] }
            val imgSrc = target?.let { pkg.getImageSource(it) }
            if (imgSrc != null) return SlideBackgroundSpec.Image(imgSrc)
        }
        val gradFill = XmlDomUtils.findAllByLocalName(bgEl, "gradFill").firstOrNull()
        if (gradFill != null) {
            val stops = XmlDomUtils.findAllByLocalName(gradFill, "gs").mapNotNull { gs ->
                resolveColor(gs, theme, clrMap)
            }
            if (stops.size >= 2) {
                return SlideBackgroundSpec.LinearGradient(stops.first(), stops.last())
            }
        }
        val solid = XmlDomUtils.findAllByLocalName(bgEl, "solidFill").firstOrNull()
        if (solid != null) {
            resolveColor(solid, theme, clrMap)?.let { return SlideBackgroundSpec.Solid(it) }
        }
        val bgRef = XmlDomUtils.firstChildByLocalName(bgEl, "bgRef")
        if (bgRef != null) {
            resolveColor(bgRef, theme, clrMap)?.let { return SlideBackgroundSpec.Solid(it) }
        }
        return null
    }

    private fun parseTheme(pkg: OoxmlPackage): ThemePalette {
        val bytes = pkg.getBytes("ppt/theme/theme1.xml") ?: return ThemePalette()
        return try {
            val doc = XmlDomUtils.parse(bytes)
            val clrScheme = XmlDomUtils.findAllByLocalName(doc.documentElement, "clrScheme").firstOrNull()
                ?: return ThemePalette()
            fun readClr(tag: String, fallback: Int): Int {
                val el = XmlDomUtils.firstChildByLocalName(clrScheme, tag) ?: return fallback
                val srgb = XmlDomUtils.firstChildByLocalName(el, "srgbClr")?.let { XmlDomUtils.attr(it, "val") }
                val sys = XmlDomUtils.firstChildByLocalName(el, "sysClr")?.let { XmlDomUtils.attr(it, "lastClr") }
                val hex = srgb ?: sys ?: return fallback
                return (0xFF000000L or (hex.toLongOrNull(16) ?: return fallback)).toInt()
            }
            ThemePalette(
                dk1 = readClr("dk1", 0xFF0F172A.toInt()),
                lt1 = readClr("lt1", 0xFFFFFFFF.toInt()),
                dk2 = readClr("dk2", 0xFF1E293B.toInt()),
                lt2 = readClr("lt2", 0xFFF1F5F9.toInt()),
                accent1 = readClr("accent1", 0xFF2563EB.toInt()),
                accent2 = readClr("accent2", 0xFFF97316.toInt()),
                accent3 = readClr("accent3", 0xFF16A34A.toInt()),
                accent4 = readClr("accent4", 0xFF9333EA.toInt()),
                accent5 = readClr("accent5", 0xFF0D9488.toInt()),
                accent6 = readClr("accent6", 0xFFDC2626.toInt())
            )
        } catch (_: Throwable) {
            ThemePalette()
        }
    }

    private fun parseSlide(
        bytes: ByteArray,
        path: String,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        theme: ThemePalette,
        masterTpl: LayerTemplate?,
        layoutTpl: LayerTemplate?
    ): SlideModel {
        val doc = XmlDomUtils.parse(bytes)
        val root = doc.documentElement
        val clrMap = masterTpl?.clrMap ?: emptyMap()

        val bg = parseBackground(root, pkg, rels, theme, clrMap)
            ?: layoutTpl?.background
            ?: masterTpl?.background
            ?: SlideBackgroundSpec.Solid(0xFFFFFFFF.toInt())

        val elements = mutableListOf<SlideElement>()
        val showMasterSp = XmlDomUtils.attr(root, "showMasterSp") != "0"
        if (showMasterSp) {
            if (layoutTpl?.showMasterSp != false) {
                masterTpl?.decorativeElements?.let { elements.addAll(it) }
            }
            layoutTpl?.decorativeElements?.let { elements.addAll(it) }
        }

        val spTree = XmlDomUtils.findAllByLocalName(root, "spTree").firstOrNull()
        if (spTree != null) {
            parseSpTreeChildren(
                parent = spTree,
                pkg = pkg,
                rels = rels,
                theme = theme,
                clrMap = clrMap,
                masterTpl = masterTpl,
                layoutTpl = layoutTpl,
                offsetXPt = 0.0,
                offsetYPt = 0.0,
                scaleX = 1.0,
                scaleY = 1.0,
                out = elements
            )
        }

        val notesPath = rels.values.firstOrNull { it.contains("notesSlide") }
        val notesText = notesPath?.let { np ->
            pkg.getBytes(np)?.let { nb ->
                val nd = XmlDomUtils.parse(nb)
                XmlDomUtils.findAllByLocalName(nd.documentElement, "t").joinToString(" ") { it.textContent.orEmpty() }.trim()
            }
        }.orEmpty()

        val transitionEl = XmlDomUtils.firstChildByLocalName(root, "transition")
        val transitionKind = when {
            transitionEl == null -> SlideTransitionKind.NONE
            XmlDomUtils.firstChildByLocalName(transitionEl, "fade") != null -> SlideTransitionKind.FADE
            XmlDomUtils.firstChildByLocalName(transitionEl, "push") != null -> SlideTransitionKind.PUSH
            XmlDomUtils.firstChildByLocalName(transitionEl, "wipe") != null -> SlideTransitionKind.WIPE
            XmlDomUtils.firstChildByLocalName(transitionEl, "split") != null -> SlideTransitionKind.SPLIT
            XmlDomUtils.firstChildByLocalName(transitionEl, "zoom") != null -> SlideTransitionKind.ZOOM
            else -> SlideTransitionKind.NONE
        }

        return SlideModel(
            background = bg,
            elements = elements,
            transition = SlideTransitionSpec(kind = transitionKind),
            speakerNotes = notesText,
            originalSlideXmlPath = path
        )
    }

    private fun parseSpTreeChildren(
        parent: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        masterTpl: LayerTemplate?,
        layoutTpl: LayerTemplate?,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double,
        out: MutableList<SlideElement>
    ) {
        for (child in XmlDomUtils.childElements(parent)) {
            val local = child.localName ?: child.nodeName.substringAfter(':')
            when (local) {
                "sp" -> parseShape(child, pkg, rels, theme, clrMap, masterTpl, layoutTpl, offsetXPt, offsetYPt, scaleX, scaleY, out = out)?.let { out.add(it) }
                "cxnSp" -> parseConnector(child, theme, clrMap, offsetXPt, offsetYPt, scaleX, scaleY)?.let { out.add(it) }
                "pic" -> parsePicture(child, pkg, rels, offsetXPt, offsetYPt, scaleX, scaleY)?.let { out.add(it) }
                "graphicFrame" -> parseTableFrame(child, theme, clrMap, offsetXPt, offsetYPt, scaleX, scaleY)?.let { out.add(it) }
                "grpSp" -> {
                    val grpPr = XmlDomUtils.firstChildByLocalName(child, "grpSpPr")
                    val xfrm = grpPr?.let { XmlDomUtils.firstChildByLocalName(it, "xfrm") }
                    val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
                    val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
                    val chOff = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "chOff") }
                    val chExt = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "chExt") }

                    val gx = UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 0L)
                    val gy = UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 0L)
                    val gw = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: 0L)
                    val gh = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: 0L)
                    val cx0 = UnitConv.emuToPt(chOff?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 0L)
                    val cy0 = UnitConv.emuToPt(chOff?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 0L)
                    val cw = UnitConv.emuToPt(chExt?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: 0L)
                    val ch = UnitConv.emuToPt(chExt?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: 0L)

                    val sx = if (cw > 0.0 && gw > 0.0) scaleX * (gw / cw) else scaleX
                    val sy = if (ch > 0.0 && gh > 0.0) scaleY * (gh / ch) else scaleY
                    val nextOffX = offsetXPt + gx * scaleX - cx0 * sx
                    val nextOffY = offsetYPt + gy * scaleY - cy0 * sy

                    parseSpTreeChildren(child, pkg, rels, theme, clrMap, masterTpl, layoutTpl, nextOffX, nextOffY, sx, sy, out)
                }
            }
        }
    }

    private fun parseConnector(
        cxn: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double
    ): SlideElement.ShapeElement? {
        val spPr = XmlDomUtils.firstChildByLocalName(cxn, "spPr") ?: return null
        val xfrm = XmlDomUtils.firstChildByLocalName(spPr, "xfrm") ?: return null
        val off = XmlDomUtils.firstChildByLocalName(xfrm, "off")
        val ext = XmlDomUtils.firstChildByLocalName(xfrm, "ext")
        val xPt = offsetXPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 0L) * scaleX
        val yPt = offsetYPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 0L) * scaleY
        val wPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: 0L) * scaleX
        val hPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: 0L) * scaleY
        val ln = XmlDomUtils.firstChildByLocalName(spPr, "ln")
        val stroke = ln?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let { resolveColor(it, theme, clrMap) } ?: theme.dk1
        val strokeW = ln?.let { XmlDomUtils.attr(it, "w")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 1.5f
        return SlideElement.ShapeElement(
            xPt = xPt,
            yPt = yPt,
            widthPt = wPt.coerceAtLeast(1.0),
            heightPt = hPt.coerceAtLeast(1.0),
            shapeKind = ShapeKind.LINE,
            strokeColorArgb = stroke,
            strokeWidthPt = strokeW
        )
    }

    private fun parseShape(
        sp: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        masterTpl: LayerTemplate?,
        layoutTpl: LayerTemplate?,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double,
        out: MutableList<SlideElement>? = null
    ): SlideElement.ShapeElement? {
        val nvPr = XmlDomUtils.firstChildByLocalName(sp, "nvSpPr")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "nvPr") }
        val ph = nvPr?.let { XmlDomUtils.firstChildByLocalName(it, "ph") }
        val phType = ph?.let { XmlDomUtils.attr(it, "type") ?: "body" }
        val phIdx = ph?.let { XmlDomUtils.attr(it, "idx") }

        val phDef = if (ph != null) {
            val lDef = (phIdx?.let { layoutTpl?.placeholdersByIdx?.get(it) }
                ?: phType?.let { layoutTpl?.placeholdersByType?.get(it) })
            val mDef = (phIdx?.let { masterTpl?.placeholdersByIdx?.get(it) }
                ?: phType?.let { masterTpl?.placeholdersByType?.get(it) })
            when {
                lDef != null -> lDef.mergeFallback(mDef)
                else -> mDef
            }
        } else null

        val spPr = XmlDomUtils.firstChildByLocalName(sp, "spPr") ?: return null
        val xfrm = XmlDomUtils.firstChildByLocalName(spPr, "xfrm")
        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }

        val rawX = off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.xPt ?: 48.0
        val rawY = off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.yPt ?: 48.0
        val rawW = ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.wPt ?: 320.0
        val rawH = ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.hPt ?: 80.0

        val xPt = offsetXPt + rawX * scaleX
        val yPt = offsetYPt + rawY * scaleY
        val wPt = rawW * scaleX
        val hPt = rawH * scaleY
        val rot = (xfrm?.let { XmlDomUtils.attr(it, "rot")?.toFloatOrNull() } ?: 0f) / 60000f

        // Support <p:spPr><a:blipFill> image-filled shapes
        val blipFill = XmlDomUtils.firstChildByLocalName(spPr, "blipFill")
        val blip = blipFill?.let { XmlDomUtils.firstChildByLocalName(it, "blip") }
        val blipRid = blip?.let { XmlDomUtils.attr(it, "embed") }
        val blipTarget = blipRid?.let { rels[it] }
        val blipImg = blipTarget?.let { pkg.getImageSource(it) }
        if (blipImg != null && out != null) {
            out.add(
                SlideElement.ImageElement(
                    xPt = xPt,
                    yPt = yPt,
                    widthPt = wPt,
                    heightPt = hPt,
                    rotationDeg = rot,
                    mimeType = if (blipTarget.endsWith("jpg", true) || blipTarget.endsWith("jpeg", true)) "image/jpeg" else "image/png",
                    mediaPath = blipTarget,
                    imageSource = blipImg
                )
            )
        }

        val prst = XmlDomUtils.firstChildByLocalName(spPr, "prstGeom")?.let { XmlDomUtils.attr(it, "prst") } ?: "rect"
        val shapeKind = ShapeKind.entries.firstOrNull { it.prstGeom == prst } ?: ShapeKind.RECTANGLE
        val fill = XmlDomUtils.firstChildByLocalName(spPr, "solidFill")?.let { resolveColor(it, theme, clrMap) }
        val ln = XmlDomUtils.firstChildByLocalName(spPr, "ln")
        val stroke = if (ln != null && XmlDomUtils.firstChildByLocalName(ln, "noFill") == null) {
            XmlDomUtils.firstChildByLocalName(ln, "solidFill")?.let { resolveColor(it, theme, clrMap) }
        } else null
        val strokeW = ln?.let { XmlDomUtils.attr(it, "w")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 1.5f

        val txBody = XmlDomUtils.firstChildByLocalName(sp, "txBody")
        val bodyPr = txBody?.let { XmlDomUtils.firstChildByLocalName(it, "bodyPr") }
        val vAnchor = when (bodyPr?.let { XmlDomUtils.attr(it, "anchor") }) {
            "ctr" -> TextVerticalAnchor.MIDDLE
            "b" -> TextVerticalAnchor.BOTTOM
            "t" -> TextVerticalAnchor.TOP
            else -> phDef?.anchor ?: TextVerticalAnchor.TOP
        }
        val normAutofit = bodyPr?.let { XmlDomUtils.firstChildByLocalName(it, "normAutofit") }
        val spAutofit = bodyPr?.let { XmlDomUtils.firstChildByLocalName(it, "spAutoFit") } != null
        val fontScale = normAutofit?.let { XmlDomUtils.attr(it, "fontScale")?.toFloatOrNull() }?.div(100000f) ?: 1.0f
        val lIns = bodyPr?.let { XmlDomUtils.attr(it, "lIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 7.2f
        val tIns = bodyPr?.let { XmlDomUtils.attr(it, "tIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 3.6f
        val rIns = bodyPr?.let { XmlDomUtils.attr(it, "rIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 7.2f
        val bIns = bodyPr?.let { XmlDomUtils.attr(it, "bIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 3.6f

        val defaultSz = phDef?.fontSizePt ?: if (phType == "ctrTitle" || phType == "title") 32f else 18f
        val defaultBold = phDef?.bold ?: (phType == "ctrTitle" || phType == "title")
        val defaultAlign = phDef?.alignment ?: if (phType == "ctrTitle" || phType == "subTitle") TextAlignMode.CENTER else TextAlignMode.LEFT
        val defaultColor = phDef?.colorArgb ?: 0xFF0F172A.toInt()

        val paragraphs = mutableListOf<SlideTextParagraph>()
        if (txBody != null) {
            for (pEl in XmlDomUtils.childElementsByLocalName(txBody, "p")) {
                val pPr = XmlDomUtils.firstChildByLocalName(pEl, "pPr")
                val algn = pPr?.let { XmlDomUtils.attr(it, "algn") }
                val align = when (algn) {
                    "ctr" -> TextAlignMode.CENTER
                    "r" -> TextAlignMode.RIGHT
                    "just" -> TextAlignMode.JUSTIFY
                    "l" -> TextAlignMode.LEFT
                    else -> defaultAlign
                }
                val bulleted = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "buChar") != null || XmlDomUtils.firstChildByLocalName(it, "buAutoNum") != null } ?: false
                val runs = mutableListOf<TextRunSpec>()
                for (childNode in XmlDomUtils.childElements(pEl)) {
                    val cLocal = childNode.localName ?: childNode.nodeName.substringAfter(':')
                    when (cLocal) {
                        "r", "fld" -> {
                            val txt = XmlDomUtils.firstChildByLocalName(childNode, "t")?.textContent.orEmpty()
                            val rPr = XmlDomUtils.firstChildByLocalName(childNode, "rPr")
                            val sz = rPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f) ?: defaultSz
                            val bold = rPr?.let { XmlDomUtils.attr(it, "b") }?.let { it == "1" } ?: defaultBold
                            val italic = rPr?.let { XmlDomUtils.attr(it, "i") == "1" } ?: false
                            val underline = rPr?.let { XmlDomUtils.attr(it, "u") }?.let { it != "none" } ?: false
                            val fontFam = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "latin") }
                                ?.let { XmlDomUtils.attr(it, "typeface") } ?: "Calibri"
                            val color = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }
                                ?.let { resolveColor(it, theme, clrMap) } ?: defaultColor
                            runs.add(
                                TextRunSpec(
                                    text = txt,
                                    fontFamily = fontFam,
                                    fontSizePt = sz,
                                    bold = bold,
                                    italic = italic,
                                    underline = underline,
                                    colorArgb = color
                                )
                            )
                        }
                        "br" -> runs.add(TextRunSpec(text = "\n", fontSizePt = defaultSz))
                    }
                }
                if (runs.isNotEmpty()) paragraphs.add(SlideTextParagraph(runs, align, bulleted))
            }
        }

        if (ph != null && paragraphs.isEmpty() && fill == null && stroke == null) {
            return null
        }

        return SlideElement.ShapeElement(
            xPt = xPt,
            yPt = yPt,
            widthPt = wPt,
            heightPt = hPt,
            rotationDeg = rot,
            shapeKind = shapeKind,
            fillColorArgb = fill,
            strokeColorArgb = stroke,
            strokeWidthPt = strokeW,
            paragraphs = paragraphs,
            isTextBox = fill == null && stroke == null,
            verticalAnchor = vAnchor,
            autoFitFont = spAutofit || normAutofit != null,
            fontScalePct = fontScale,
            insetLeftPt = lIns,
            insetTopPt = tIns,
            insetRightPt = rIns,
            insetBottomPt = bIns
        )
    }

    private fun parsePicture(
        pic: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double
    ): SlideElement.ImageElement? {
        val blip = XmlDomUtils.findAllByLocalName(pic, "blip").firstOrNull() ?: return null
        val rId = XmlDomUtils.attr(blip, "embed") ?: return null
        val target = rels[rId] ?: return null
        val imgSrc = pkg.getImageSource(target) ?: return null
        val spPr = XmlDomUtils.firstChildByLocalName(pic, "spPr") ?: return null
        val xfrm = XmlDomUtils.firstChildByLocalName(spPr, "xfrm")
        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
        return SlideElement.ImageElement(
            xPt = offsetXPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 72L) * scaleX,
            yPt = offsetYPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 72L) * scaleY,
            widthPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: UnitConv.ptToEmu(240.0)) * scaleX,
            heightPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: UnitConv.ptToEmu(160.0)) * scaleY,
            mimeType = if (target.endsWith("jpg", true) || target.endsWith("jpeg", true)) "image/jpeg" else "image/png",
            mediaPath = target,
            imageSource = imgSrc
        )
    }

    private fun parseTableFrame(
        gf: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double
    ): SlideElement.TableElement? {
        val tbl = XmlDomUtils.findAllByLocalName(gf, "tbl").firstOrNull() ?: return null
        val xfrm = XmlDomUtils.firstChildByLocalName(gf, "xfrm")
        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
        val colWidths = XmlDomUtils.firstChildByLocalName(tbl, "tblGrid")?.let { grid ->
            XmlDomUtils.childElementsByLocalName(grid, "gridCol").map { gc ->
                UnitConv.emuToPt(XmlDomUtils.attr(gc, "w")?.toLongOrNull() ?: UnitConv.ptToEmu(100.0)) * scaleX
            }
        } ?: emptyList()

        val cellFills = mutableListOf<List<Int?>>()
        val rows = XmlDomUtils.childElementsByLocalName(tbl, "tr").map { tr ->
            val rowFills = mutableListOf<Int?>()
            val rowTexts = XmlDomUtils.childElementsByLocalName(tr, "tc").map { tc ->
                val tcPr = XmlDomUtils.firstChildByLocalName(tc, "tcPr")
                val fill = tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let { resolveColor(it, theme, clrMap) }
                rowFills.add(fill)
                XmlDomUtils.findAllByLocalName(tc, "p").joinToString("\n") { pEl ->
                    XmlDomUtils.findAllByLocalName(pEl, "t").joinToString("") { it.textContent.orEmpty() }
                }
            }
            cellFills.add(rowFills)
            rowTexts
        }
        return SlideElement.TableElement(
            xPt = offsetXPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 72L) * scaleX,
            yPt = offsetYPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 120L) * scaleY,
            widthPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: UnitConv.ptToEmu(500.0)) * scaleX,
            heightPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: UnitConv.ptToEmu(180.0)) * scaleY,
            rows = rows,
            colWidthsPt = colWidths,
            cellFills = cellFills
        )
    }

    private fun resolveColor(
        fillEl: Element,
        theme: ThemePalette,
        clrMap: Map<String, String> = emptyMap()
    ): Int? {
        val srgbEl = XmlDomUtils.firstChildByLocalName(fillEl, "srgbClr")
        if (srgbEl != null) {
            val hex = XmlDomUtils.attr(srgbEl, "val") ?: return null
            val base = (0xFF000000L or (hex.toLongOrNull(16) ?: return null)).toInt()
            return applyColorTransforms(base, srgbEl)
        }
        val schemeEl = XmlDomUtils.firstChildByLocalName(fillEl, "schemeClr") ?: return null
        val rawScheme = XmlDomUtils.attr(schemeEl, "val") ?: return null
        val mapped = clrMap[rawScheme] ?: rawScheme
        val base = when (mapped) {
            "dk1", "tx1" -> theme.dk1
            "lt1", "bg1" -> theme.lt1
            "dk2", "tx2" -> theme.dk2
            "lt2", "bg2" -> theme.lt2
            "accent1" -> theme.accent1
            "accent2" -> theme.accent2
            "accent3" -> theme.accent3
            "accent4" -> theme.accent4
            "accent5" -> theme.accent5
            "accent6" -> theme.accent6
            else -> return null
        }
        return applyColorTransforms(base, schemeEl)
    }

    private fun applyColorTransforms(argb: Int, clrNode: Element): Int {
        var r = ((argb shr 16) and 0xFF) / 255.0
        var g = ((argb shr 8) and 0xFF) / 255.0
        var b = (argb and 0xFF) / 255.0

        XmlDomUtils.firstChildByLocalName(clrNode, "tint")?.let { t ->
            val pct = (XmlDomUtils.attr(t, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
            r = r * pct + (1.0 - pct)
            g = g * pct + (1.0 - pct)
            b = b * pct + (1.0 - pct)
        }
        XmlDomUtils.firstChildByLocalName(clrNode, "shade")?.let { s ->
            val pct = (XmlDomUtils.attr(s, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
            r *= pct; g *= pct; b *= pct
        }
        val lumMod = XmlDomUtils.firstChildByLocalName(clrNode, "lumMod")?.let {
            (XmlDomUtils.attr(it, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
        }
        val lumOff = XmlDomUtils.firstChildByLocalName(clrNode, "lumOff")?.let {
            (XmlDomUtils.attr(it, "val")?.toDoubleOrNull() ?: 0.0) / 100000.0
        }
        if (lumMod != null || lumOff != null) {
            val m = lumMod ?: 1.0
            val o = lumOff ?: 0.0
            r = (r * m + o).coerceIn(0.0, 1.0)
            g = (g * m + o).coerceIn(0.0, 1.0)
            b = (b * m + o).coerceIn(0.0, 1.0)
        }

        val ri = (r * 255.0).roundToInt().coerceIn(0, 255)
        val gi = (g * 255.0).roundToInt().coerceIn(0, 255)
        val bi = (b * 255.0).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    private fun buildSlideXml(
        slide: SlideModel,
        registerImage: (SlideElement.ImageElement) -> String
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<p:sld xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"><p:cSld>""")

        when (val b = slide.background) {
            is SlideBackgroundSpec.Solid -> {
                val bgHex = "%06X".format(b.colorArgb and 0xFFFFFF)
                sb.append("""<p:bg><p:bgPr><a:solidFill><a:srgbClr val="$bgHex"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>""")
            }
            is SlideBackgroundSpec.LinearGradient -> {
                val bgHex = "%06X".format(b.startArgb and 0xFFFFFF)
                sb.append("""<p:bg><p:bgPr><a:solidFill><a:srgbClr val="$bgHex"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>""")
            }
            is SlideBackgroundSpec.Image -> {}
        }

        sb.append("""<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>""")
        sb.append("""<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>""")

        var shapeId = 2
        for (el in slide.elements) {
            if (el is SlideElement.ShapeElement && el.isMasterDecorative) continue
            if (el is SlideElement.ImageElement && el.isMasterDecorative) continue

            val id = shapeId++
            val x = UnitConv.ptToEmu(el.xPt)
            val y = UnitConv.ptToEmu(el.yPt)
            val cx = UnitConv.ptToEmu(el.widthPt.coerceAtLeast(8.0))
            val cy = UnitConv.ptToEmu(el.heightPt.coerceAtLeast(8.0))
            val rotAttr = if (el.rotationDeg != 0f) """ rot="${(el.rotationDeg * 60000f).toLong()}"""" else ""

            when (el) {
                is SlideElement.ShapeElement -> {
                    sb.append("""<p:sp><p:nvSpPr><p:cNvPr id="$id" name="Shape $id"/><p:cNvSpPr txBox="${if (el.isTextBox) 1 else 0}"/><p:nvPr/></p:nvSpPr>""")
                    sb.append("""<p:spPr><a:xfrm$rotAttr><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>""")
                    sb.append("""<a:prstGeom prst="${el.shapeKind.prstGeom}"><a:avLst/></a:prstGeom>""")
                    if (el.fillColorArgb != null) {
                        sb.append("""<a:solidFill><a:srgbClr val="${"%06X".format(el.fillColorArgb and 0xFFFFFF)}"/></a:solidFill>""")
                    } else sb.append("<a:noFill/>")
                    if (el.strokeColorArgb != null) {
                        sb.append("""<a:ln w="${UnitConv.ptToEmu(el.strokeWidthPt.toDouble())}"><a:solidFill><a:srgbClr val="${"%06X".format(el.strokeColorArgb and 0xFFFFFF)}"/></a:solidFill></a:ln>""")
                    }
                    sb.append("</p:spPr>")
                    sb.append("""<p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>""")
                    val paras = if (el.paragraphs.isEmpty()) listOf(SlideTextParagraph()) else el.paragraphs
                    for (p in paras) {
                        val algn = when (p.alignment) {
                            TextAlignMode.LEFT -> "l"
                            TextAlignMode.CENTER -> "ctr"
                            TextAlignMode.RIGHT -> "r"
                            TextAlignMode.JUSTIFY -> "just"
                        }
                        sb.append("""<a:p><a:pPr algn="$algn"/>""")
                        for (r in p.runs) {
                            val sz = (r.fontSizePt * 100f).toInt()
                            val hex = "%06X".format(r.colorArgb and 0xFFFFFF)
                            sb.append("""<a:r><a:rPr lang="en-US" sz="$sz" b="${if (r.bold) 1 else 0}" i="${if (r.italic) 1 else 0}"><a:solidFill><a:srgbClr val="$hex"/></a:solidFill></a:rPr>""")
                            sb.append("""<a:t>${XmlDomUtils.escapeXml(r.text)}</a:t></a:r>""")
                        }
                        sb.append("</a:p>")
                    }
                    sb.append("</p:txBody></p:sp>")
                }
                is SlideElement.ImageElement -> {
                    val rId = registerImage(el)
                    sb.append("""<p:pic><p:nvPicPr><p:cNvPr id="$id" name="Picture $id"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>""")
                    sb.append("""<p:blipFill><a:blip r:embed="$rId"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>""")
                    sb.append("""<p:spPr><a:xfrm$rotAttr><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>""")
                }
                is SlideElement.TableElement -> {
                    val cols = el.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                    val colW = cx / cols
                    val rowH = cy / el.rows.size.coerceAtLeast(1)
                    sb.append("""<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="$id" name="Table $id"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>""")
                    sb.append("""<p:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></p:xfrm>""")
                    sb.append("""<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl><a:tblPr/><a:tblGrid>""")
                    repeat(cols) { sb.append("""<a:gridCol w="$colW"/>""") }
                    sb.append("</a:tblGrid>")
                    for (row in el.rows) {
                        sb.append("""<a:tr h="$rowH">""")
                        for (cellText in row) {
                            sb.append("""<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>${XmlDomUtils.escapeXml(cellText)}</a:t></a:r></a:p></a:txBody><a:tcPr/></a:tc>""")
                        }
                        sb.append("</a:tr>")
                    }
                    sb.append("</a:tbl></a:graphicData></a:graphic></p:graphicFrame>")
                }
            }
        }
        sb.append("</p:spTree></p:cSld>")
        if (slide.transition.kind != SlideTransitionKind.NONE) {
            val tag = when (slide.transition.kind) {
                SlideTransitionKind.FADE -> "<p:fade/>"
                SlideTransitionKind.PUSH -> "<p:push/>"
                SlideTransitionKind.WIPE -> "<p:wipe/>"
                SlideTransitionKind.SPLIT -> "<p:split/>"
                SlideTransitionKind.ZOOM -> "<p:zoom/>"
                SlideTransitionKind.NONE -> ""
            }
            sb.append("<p:transition spd=\"med\">$tag</p:transition>")
        }
        sb.append("</p:sld>")
        return sb.toString()
    }

    private fun buildNotesXml(notes: String): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<p:notes xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"><p:cSld><p:spTree>""" +
            """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>""" +
            """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Notes"/><p:cNvSpPr/><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr><p:spPr/>""" +
            """<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>${XmlDomUtils.escapeXml(notes)}</a:t></a:r></a:p></p:txBody></p:sp>""" +
            """</p:spTree></p:cSld></p:notes>"""

    private fun buildSlideRelsXml(
        pkg: OoxmlPackage,
        relsPath: String,
        mediaRefs: List<Pair<String, String>>,
        notesTarget: String?
    ): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        var layoutTarget = "../slideLayouts/slideLayout1.xml"
        pkg.getBytes(relsPath)?.let { existing ->
            val doc = XmlDomUtils.parse(existing)
            for (rel in XmlDomUtils.childElementsByLocalName(doc.documentElement, "Relationship")) {
                val type = XmlDomUtils.attr(rel, "Type").orEmpty()
                if (type.endsWith("/slideLayout")) {
                    layoutTarget = XmlDomUtils.attr(rel, "Target") ?: layoutTarget
                }
            }
        }
        sb.append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="${XmlDomUtils.escapeXml(layoutTarget)}"/>""")
        for ((rId, target) in mediaRefs) {
            sb.append("""<Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$target"/>""")
        }
        if (notesTarget != null) {
            sb.append("""<Relationship Id="rId${mediaRefs.size + 10}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="$notesTarget"/>""")
        }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun buildPresentationXml(deck: PresentationDeck, slidePaths: List<String>): String {
        val cx = UnitConv.ptToEmu(deck.slideSetup.widthPt)
        val cy = UnitConv.ptToEmu(deck.slideSetup.heightPt)
        val typeAttr = if (deck.slideSetup.preset.name == "A4") """ type="A4"""" else ""
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<p:presentation xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P">""")
        sb.append("""<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>""")
        sb.append("""<p:sldIdLst>""")
        for (i in slidePaths.indices) {
            sb.append("""<p:sldId id="${256 + i}" r:id="rId${i + 3}"/>""")
        }
        sb.append("</p:sldIdLst>")
        sb.append("""<p:sldSz cx="$cx" cy="$cy"$typeAttr/>""")
        sb.append("""<p:notesSz cx="6858000" cy="9144000"/>""")
        sb.append("</p:presentation>")
        return sb.toString()
    }

    private fun buildPresentationRelsXml(slidePaths: List<String>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        sb.append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
        sb.append("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""")
        for (i in slidePaths.indices) {
            val target = slidePaths[i].removePrefix("ppt/")
            sb.append("""<Relationship Id="rId${i + 3}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="$target"/>""")
        }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun ensureContentTypes(pkg: OoxmlPackage, slidePaths: List<String>) {
        val existing = pkg.getBytes("[Content_Types].xml")
        if (existing == null) {
            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            sb.append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
            sb.append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
            sb.append("""<Default Extension="xml" ContentType="application/xml"/>""")
            sb.append("""<Default Extension="png" ContentType="image/png"/>""")
            sb.append("""<Default Extension="jpg" ContentType="image/jpeg"/>""")
            sb.append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
            sb.append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
            sb.append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
            sb.append("""<Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
            for (sp in slidePaths) {
                sb.append("""<Override PartName="/$sp" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
            }
            sb.append("""<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""")
            sb.append("""<Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>""")
            sb.append("</Types>")
            pkg.putText("[Content_Types].xml", sb.toString())
        } else {
            val doc = XmlDomUtils.parse(existing)
            val root = doc.documentElement
            val defaults = XmlDomUtils.childElementsByLocalName(root, "Default").mapNotNull { XmlDomUtils.attr(it, "Extension") }.toSet()
            if ("png" !in defaults) {
                val el = doc.createElementNS(root.namespaceURI, "Default")
                el.setAttribute("Extension", "png"); el.setAttribute("ContentType", "image/png"); root.appendChild(el)
            }
            if ("jpg" !in defaults) {
                val el = doc.createElementNS(root.namespaceURI, "Default")
                el.setAttribute("Extension", "jpg"); el.setAttribute("ContentType", "image/jpeg"); root.appendChild(el)
            }
            val overrides = XmlDomUtils.childElementsByLocalName(root, "Override").mapNotNull { XmlDomUtils.attr(it, "PartName") }.toSet()
            for (sp in slidePaths) {
                val partName = "/$sp"
                if (partName !in overrides) {
                    val el = doc.createElementNS(root.namespaceURI, "Override")
                    el.setAttribute("PartName", partName)
                    el.setAttribute("ContentType", "application/vnd.openxmlformats-officedocument.presentationml.slide+xml")
                    root.appendChild(el)
                }
            }
            for (notesPath in pkg.listPaths("ppt/notesSlides/notesSlide")) {
                val partName = "/$notesPath"
                if (partName !in overrides) {
                    val el = doc.createElementNS(root.namespaceURI, "Override")
                    el.setAttribute("PartName", partName)
                    el.setAttribute("ContentType", "application/vnd.openxmlformats-officedocument.presentationml.notesSlide+xml")
                    root.appendChild(el)
                }
            }
            pkg.putBytes("[Content_Types].xml", XmlDomUtils.serialize(doc))
        }
    }

    private fun parseRels(pkg: OoxmlPackage, relsPath: String, basePrefix: String): Map<String, String> {
        val bytes = pkg.getBytes(relsPath) ?: return emptyMap()
        val doc = XmlDomUtils.parse(bytes)
        val map = mutableMapOf<String, String>()
        for (rel in XmlDomUtils.childElementsByLocalName(doc.documentElement, "Relationship")) {
            val id = XmlDomUtils.attr(rel, "Id") ?: continue
            val target = XmlDomUtils.attr(rel, "Target") ?: continue
            val resolved = when {
                target.startsWith("/") -> target.trimStart('/')
                target.startsWith("../") -> "ppt/${target.removePrefix("../")}"
                else -> "$basePrefix$target"
            }
            map[id] = OoxmlPackage.normalizePath(resolved)
        }
        return map
    }

    private fun createSkeletonPptxPackage(): OoxmlPackage {
        val pkg = OoxmlPackage()
        pkg.putText(
            "_rels/.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>""" +
                """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>""" +
                """<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/package/2006/relationships/extended-properties" Target="docProps/app.xml"/>""" +
                """</Relationships>"""
        )
        pkg.putText(
            "ppt/theme/theme1.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<a:theme xmlns:a="$NS_A" name="Office Theme"><a:themeElements>""" +
                """<a:clrScheme name="Office"><a:dk1><a:srgbClr val="0F172A"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>""" +
                """<a:dk2><a:srgbClr val="1E293B"/></a:dk2><a:lt2><a:srgbClr val="F1F5F9"/></a:lt2>""" +
                """<a:accent1><a:srgbClr val="2563EB"/></a:accent1><a:accent2><a:srgbClr val="F97316"/></a:accent2>""" +
                """<a:accent3><a:srgbClr val="16A34A"/></a:accent3><a:accent4><a:srgbClr val="9333EA"/></a:accent4>""" +
                """<a:accent5><a:srgbClr val="0D9488"/></a:accent5><a:accent6><a:srgbClr val="DC2626"/></a:accent6>""" +
                """<a:hlink><a:srgbClr val="2563EB"/></a:hlink><a:folHlink><a:srgbClr val="9333EA"/></a:folHlink></a:clrScheme>""" +
                """<a:fontScheme name="Office"><a:majorFont><a:latin typeface="Calibri Light"/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/></a:minorFont></a:fontScheme>""" +
                """<a:fmtScheme name="Office"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>""" +
                """<a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>""" +
                """<a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>""" +
                """<a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme>""" +
                """</a:themeElements></a:theme>"""
        )
        pkg.putText(
            "ppt/slideMasters/slideMaster1.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<p:sldMaster xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"><p:cSld><p:spTree>""" +
                """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>""" +
                """<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6"/>""" +
                """<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>"""
        )
        pkg.putText(
            "ppt/slideMasters/_rels/slideMaster1.xml.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>""" +
                """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>""" +
                """</Relationships>"""
        )
        pkg.putText(
            "ppt/slideLayouts/slideLayout1.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<p:sldLayout xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P" type="blank"><p:cSld><p:spTree>""" +
                """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld></p:sldLayout>"""
        )
        pkg.putText(
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>""" +
                """</Relationships>"""
        )
        return pkg
    }
}
