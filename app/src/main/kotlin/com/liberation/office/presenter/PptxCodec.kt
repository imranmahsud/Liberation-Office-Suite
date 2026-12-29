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

    private data class LevelStyle(
        val fontSizePt: Float? = null,
        val bold: Boolean? = null,
        val alignment: TextAlignMode? = null,
        val colorArgb: Int? = null,
        val allCaps: Boolean? = null,
        val bulleted: Boolean? = null,
        val bulletChar: String? = null,
        val marginLeftPt: Float? = null,
        val firstLineIndentPt: Float? = null,
        val spaceBeforePt: Float? = null,
        val spaceBeforePct: Float? = null,
        val spaceAfterPt: Float? = null,
        val spaceAfterPct: Float? = null
    ) {
        fun mergeFallback(fb: LevelStyle?): LevelStyle {
            if (fb == null) return this
            return LevelStyle(
                fontSizePt = fontSizePt ?: fb.fontSizePt,
                bold = bold ?: fb.bold,
                alignment = alignment ?: fb.alignment,
                colorArgb = colorArgb ?: fb.colorArgb,
                allCaps = allCaps ?: fb.allCaps,
                bulleted = bulleted ?: fb.bulleted,
                bulletChar = bulletChar ?: fb.bulletChar,
                marginLeftPt = marginLeftPt ?: fb.marginLeftPt,
                firstLineIndentPt = firstLineIndentPt ?: fb.firstLineIndentPt,
                spaceBeforePt = spaceBeforePt ?: fb.spaceBeforePt,
                spaceBeforePct = spaceBeforePct ?: fb.spaceBeforePct,
                spaceAfterPt = spaceAfterPt ?: fb.spaceAfterPt,
                spaceAfterPct = spaceAfterPct ?: fb.spaceAfterPct
            )
        }
    }

    private data class PlaceholderDefaults(
        val phType: String? = null,
        val xPt: Double? = null,
        val yPt: Double? = null,
        val wPt: Double? = null,
        val hPt: Double? = null,
        val anchor: TextVerticalAnchor? = null,
        val lInsPt: Float? = null,
        val tInsPt: Float? = null,
        val rInsPt: Float? = null,
        val bInsPt: Float? = null,
        val shrinkOnOverflow: Boolean? = null,
        val expandToFit: Boolean? = null,
        val levelStyles: Map<Int, LevelStyle> = emptyMap()
    ) {
        fun level(lvl: Int): LevelStyle? = levelStyles[lvl] ?: levelStyles[0]

        fun mergeFallback(fallback: PlaceholderDefaults?, includeGeometry: Boolean = true): PlaceholderDefaults {
            if (fallback == null) return this
            val mergedLevels = mutableMapOf<Int, LevelStyle>()
            for (k in (levelStyles.keys + fallback.levelStyles.keys)) {
                val cur = levelStyles[k]
                val fb = fallback.levelStyles[k]
                mergedLevels[k] = cur?.mergeFallback(fb) ?: fb!!
            }
            return PlaceholderDefaults(
                phType = phType ?: fallback.phType,
                xPt = if (includeGeometry) (xPt ?: fallback.xPt) else xPt,
                yPt = if (includeGeometry) (yPt ?: fallback.yPt) else yPt,
                wPt = if (includeGeometry) (wPt ?: fallback.wPt) else wPt,
                hPt = if (includeGeometry) (hPt ?: fallback.hPt) else hPt,
                anchor = anchor ?: fallback.anchor,
                lInsPt = lInsPt ?: fallback.lInsPt,
                tInsPt = tInsPt ?: fallback.tInsPt,
                rInsPt = rInsPt ?: fallback.rInsPt,
                bInsPt = bInsPt ?: fallback.bInsPt,
                shrinkOnOverflow = shrinkOnOverflow ?: fallback.shrinkOnOverflow,
                expandToFit = expandToFit ?: fallback.expandToFit,
                levelStyles = mergedLevels
            )
        }
    }

    private data class LayoutStaticPlaceholder(
        val phType: String?,
        val phIdx: String?,
        val spElement: Element,
        val rels: Map<String, String>
    )

    private data class ThemeData(
        val palette: ThemePalette,
        val bgFillStyleNodes: List<Element> = emptyList()
    )

    private data class LayerTemplate(
        val themeData: ThemeData,
        val background: SlideBackgroundSpec?,
        val decorativeElements: List<SlideElement>,
        val placeholdersByType: Map<String, PlaceholderDefaults>,
        val placeholdersByIdx: Map<String, PlaceholderDefaults>,
        val staticPlaceholders: List<LayoutStaticPlaceholder> = emptyList(),
        val clrMap: Map<String, String>,
        val showMasterSp: Boolean = true,
        val titleStyle: PlaceholderDefaults? = null,
        val bodyStyle: PlaceholderDefaults? = null,
        val otherStyle: PlaceholderDefaults? = null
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

        val defaultThemeData = parseThemeData(pkg, "ppt/theme/theme1.xml")
        val themeCache = mutableMapOf("ppt/theme/theme1.xml" to defaultThemeData)
        val presRels = parseRels(pkg, "ppt/_rels/presentation.xml.rels", "ppt/")
        val presDefaultTxStyle = XmlDomUtils.firstChildByLocalName(presDoc.documentElement, "defaultTextStyle")
            ?.let { extractTxStyleDefaults(it, defaultThemeData.palette, emptyMap()) }

        val slideTargets = mutableListOf<String>()
        XmlDomUtils.firstChildByLocalName(presDoc.documentElement, "sldIdLst")?.let { lst ->
            for (sldId in XmlDomUtils.childElementsByLocalName(lst, "sldId")) {
                val rId = XmlDomUtils.relAttr(sldId, "id") ?: XmlDomUtils.attr(sldId, "id")
                val target = rId?.let { presRels[it] }
                if (target != null) slideTargets.add(target)
            }
        }
        if (slideTargets.isEmpty()) {
            slideTargets.addAll(
                pkg.listPaths("ppt/slides/slide")
                    .filter { it.endsWith(".xml") }
                    .sortedWith(compareBy({ Regex("(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
            )
        }

        val layerCache = mutableMapOf<String, LayerTemplate>()

        fun loadLayer(
            layerPath: String,
            inheritedTheme: ThemeData = defaultThemeData,
            inheritedClrMap: Map<String, String> = emptyMap(),
            isLayout: Boolean = false
        ): LayerTemplate? {
            layerCache[layerPath]?.let { return it }
            val bytes = pkg.getBytes(layerPath) ?: return null
            val doc = XmlDomUtils.parse(bytes)
            val root = doc.documentElement
            val fileNameOnly = layerPath.substringAfterLast('/')
            val parentDir = layerPath.substringBeforeLast('/', "")
            val relsPath = if (parentDir.isEmpty()) "_rels/$fileNameOnly.rels" else "$parentDir/_rels/$fileNameOnly.rels"
            val basePrefix = if (parentDir.isEmpty()) "" else "$parentDir/"
            val rels = parseRels(pkg, relsPath, basePrefix)

            val resolvedThemePath = rels.values.firstOrNull { it.contains("theme/") && it.endsWith(".xml") }
            val layerTheme = if (resolvedThemePath != null) {
                themeCache.getOrPut(resolvedThemePath) { parseThemeData(pkg, resolvedThemePath) }
            } else inheritedTheme

            val clrMap = inheritedClrMap.toMutableMap()
            XmlDomUtils.firstChildByLocalName(root, "clrMap")?.let { cm ->
                for (attrName in listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6")) {
                    XmlDomUtils.attr(cm, attrName)?.let { clrMap[attrName] = it }
                }
            }
            XmlDomUtils.firstChildByLocalName(root, "clrMapOvr")?.let { ovr ->
                XmlDomUtils.firstChildByLocalName(ovr, "overrideClrMapping")?.let { cm ->
                    for (attrName in listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6")) {
                        XmlDomUtils.attr(cm, attrName)?.let { clrMap[attrName] = it }
                    }
                }
            }

            val showMasterSp = XmlDomUtils.attr(root, "showMasterSp") != "0"
            val bg = parseBackground(root, pkg, rels, layerTheme, clrMap)
            val decorative = mutableListOf<SlideElement>()
            val byType = mutableMapOf<String, PlaceholderDefaults>()
            val byIdx = mutableMapOf<String, PlaceholderDefaults>()
            val staticPhs = mutableListOf<LayoutStaticPlaceholder>()

            val spTree = XmlDomUtils.firstChildByLocalName(root, "cSld")
                ?.let { XmlDomUtils.firstChildByLocalName(it, "spTree") }
                ?: XmlDomUtils.findAllByLocalName(root, "spTree").firstOrNull()
            if (spTree != null) {
                parseLayerSpTree(
                    spTree = spTree,
                    pkg = pkg,
                    rels = rels,
                    themeData = layerTheme,
                    clrMap = clrMap,
                    offsetXPt = 0.0,
                    offsetYPt = 0.0,
                    scaleX = 1.0,
                    scaleY = 1.0,
                    isLayout = isLayout,
                    decorative = decorative,
                    byType = byType,
                    byIdx = byIdx,
                    staticPlaceholders = staticPhs
                )
            }

            val txStyles = XmlDomUtils.firstChildByLocalName(root, "txStyles")
            val titleStyle = txStyles?.let { XmlDomUtils.firstChildByLocalName(it, "titleStyle") }
                ?.let { extractTxStyleDefaults(it, layerTheme.palette, clrMap) }
            val bodyStyle = txStyles?.let { XmlDomUtils.firstChildByLocalName(it, "bodyStyle") }
                ?.let { extractTxStyleDefaults(it, layerTheme.palette, clrMap) }
            val otherStyle = txStyles?.let { XmlDomUtils.firstChildByLocalName(it, "otherStyle") }
                ?.let { extractTxStyleDefaults(it, layerTheme.palette, clrMap) }

            val tpl = LayerTemplate(
                themeData = layerTheme,
                background = bg,
                decorativeElements = decorative,
                placeholdersByType = byType,
                placeholdersByIdx = byIdx,
                staticPlaceholders = staticPhs,
                clrMap = clrMap,
                showMasterSp = showMasterSp,
                titleStyle = titleStyle,
                bodyStyle = bodyStyle,
                otherStyle = otherStyle
            )
            layerCache[layerPath] = tpl
            return tpl
        }

        val slides = slideTargets.mapIndexedNotNull { slideIdx, path ->
            val sBytes = pkg.getBytes(path) ?: return@mapIndexedNotNull null
            val slideFileName = path.substringAfterLast('/')
            val relsPath = "ppt/slides/_rels/$slideFileName.rels"
            val slideRels = parseRels(pkg, relsPath, "ppt/slides/")

            val layoutPath = slideRels.values.firstOrNull { it.contains("slideLayout") }
            val masterPath = layoutPath?.let { lp ->
                val lName = lp.substringAfterLast('/')
                val lRels = parseRels(pkg, "ppt/slideLayouts/_rels/$lName.rels", "ppt/slideLayouts/")
                lRels.values.firstOrNull { it.contains("slideMaster") }
            } ?: pkg.listPaths("ppt/slideMasters/slideMaster").firstOrNull { it.endsWith(".xml") }
            val masterTpl = masterPath?.let { loadLayer(it, isLayout = false) }
            val layoutTpl = layoutPath?.let { loadLayer(it, masterTpl?.themeData ?: defaultThemeData, masterTpl?.clrMap.orEmpty(), isLayout = true) }
            val slideThemeData = layoutTpl?.themeData ?: masterTpl?.themeData ?: defaultThemeData

            parseSlide(sBytes, path, slideIdx, pkg, slideRels, slideThemeData, masterTpl, layoutTpl, presDefaultTxStyle)
        }.toMutableList()

        if (slides.isEmpty()) {
            return PresentationDeck.createBlankA4Landscape(fileName).copy(
                slideSetup = slideSetup,
                theme = defaultThemeData.palette,
                originalOoxmlPackage = pkg
            )
        }

        return PresentationDeck(
            title = fileName,
            slideSetup = slideSetup,
            theme = defaultThemeData.palette,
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
            val chartRefs = mutableListOf<Pair<String, String>>()
            val slideXml = buildSlideXml(
                slide = slide,
                registerImage = { img ->
                    val ext = if (img.mimeType.contains("jpeg")) "jpg" else "png"
                    val mediaName = "image${imgCounter++}.$ext"
                    val rawBytes = img.imageSource?.readBytes() ?: img.imageBytes
                    pkg.putBytes("ppt/media/$mediaName", rawBytes)
                    val rId = "rId${mediaRefs.size + chartRefs.size + 2}"
                    mediaRefs.add(rId to "../media/$mediaName")
                    rId
                },
                registerChart = { ch ->
                    val relTarget = ch.chartRelTarget
                        ?: ch.chartPartPath?.removePrefix("ppt/")?.let { "../$it" }
                    if (relTarget != null) {
                        val rId = "rId${mediaRefs.size + chartRefs.size + 2}"
                        chartRefs.add(rId to relTarget)
                        rId
                    } else null
                }
            )
            pkg.putText(path, slideXml)

            val notesTarget = if (slide.speakerNotes.isNotBlank()) {
                val notesPath = "ppt/notesSlides/notesSlide${i + 1}.xml"
                pkg.putText(notesPath, buildNotesXml(slide.speakerNotes))
                "../notesSlides/notesSlide${i + 1}.xml"
            } else null

            pkg.putText(relsPath, buildSlideRelsXml(pkg, relsPath, mediaRefs, chartRefs, notesTarget))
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

    private fun isElementHidden(el: Element): Boolean {
        for (nvName in listOf("nvSpPr", "nvPicPr", "nvGrpSpPr", "nvCxnSpPr", "nvGraphicFramePr")) {
            val nv = XmlDomUtils.firstChildByLocalName(el, nvName) ?: continue
            val cNvPr = XmlDomUtils.firstChildByLocalName(nv, "cNvPr") ?: continue
            if (XmlDomUtils.attr(cNvPr, "hidden") == "1") return true
        }
        return false
    }

    private fun isPromptText(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        return t.contains("Click to edit", ignoreCase = true) ||
            t.contains("Edit Master text styles", ignoreCase = true) ||
            t.contains("Click to add", ignoreCase = true) ||
            t.contains("Click icon to add", ignoreCase = true) ||
            t.contains("Insert product photo", ignoreCase = true) ||
            Regex("^Insert\\s+.*(photo|picture|image).*", RegexOption.IGNORE_CASE).matches(t) ||
            t.equals("Edit date or title/role", ignoreCase = true) ||
            t.equals("‹#›") ||
            t.equals("<#>")
    }

    private fun selectAlternateContentBranch(altContent: Element): Element? {
        val choice = XmlDomUtils.firstChildByLocalName(altContent, "Choice")
        val fallback = XmlDomUtils.firstChildByLocalName(altContent, "Fallback")
        val req = choice?.let { XmlDomUtils.attr(it, "Requires") }.orEmpty()
        return if (req == "a14" && choice != null) choice else (fallback ?: choice)
    }

    private fun resolvePlaceholderDefaults(
        phType: String?,
        phIdx: String?,
        masterTpl: LayerTemplate?,
        layoutTpl: LayerTemplate?
    ): PlaceholderDefaults? {
        val lDef = phIdx?.let { layoutTpl?.placeholdersByIdx?.get(it) }
            ?: phType?.let { layoutTpl?.placeholdersByType?.get(it) }
            ?: if (phType == "ctrTitle") layoutTpl?.placeholdersByType?.get("title")
            else if (phType == null) layoutTpl?.placeholdersByType?.get("body")
            else null

        val mTypeDef = when (phType) {
            "ctrTitle", "title" -> masterTpl?.placeholdersByType?.get("ctrTitle") ?: masterTpl?.placeholdersByType?.get("title")
            "subTitle" -> masterTpl?.placeholdersByType?.get("subTitle")
            null -> masterTpl?.placeholdersByType?.get("body")
            else -> masterTpl?.placeholdersByType?.get(phType)
        }
        val mIdxDef = if (phType == "subTitle" || phType == "ctrTitle" || phType == "title") {
            null
        } else {
            phIdx?.let { masterTpl?.placeholdersByIdx?.get(it) }
        }
        val masterTxStyle = when (phType) {
            "ctrTitle", "title" -> masterTpl?.titleStyle
            "subTitle", "body", null -> masterTpl?.bodyStyle
            else -> masterTpl?.otherStyle
        }
        val mCombined = when {
            mTypeDef != null -> mTypeDef.mergeFallback(masterTxStyle)
            mIdxDef != null -> mIdxDef.mergeFallback(masterTxStyle)
            else -> masterTxStyle
        }
        return when {
            lDef != null -> lDef.mergeFallback(mCombined)
            else -> mCombined
        }
    }

    private fun parseLayerSpTree(
        spTree: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        themeData: ThemeData,
        clrMap: Map<String, String>,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double,
        isLayout: Boolean,
        decorative: MutableList<SlideElement>,
        byType: MutableMap<String, PlaceholderDefaults>,
        byIdx: MutableMap<String, PlaceholderDefaults>,
        staticPlaceholders: MutableList<LayoutStaticPlaceholder>
    ) {
        val theme = themeData.palette
        for (child in XmlDomUtils.childElements(spTree)) {
            val local = child.localName ?: child.nodeName.substringAfter(':')
            if (isElementHidden(child)) continue
            when (local) {
                "sp" -> {
                    val nvPr = XmlDomUtils.firstChildByLocalName(child, "nvSpPr")
                        ?.let { XmlDomUtils.firstChildByLocalName(it, "nvPr") }
                    val ph = nvPr?.let { XmlDomUtils.firstChildByLocalName(it, "ph") }
                    if (ph != null) {
                        val phType = XmlDomUtils.attr(ph, "type")
                        val phIdx = XmlDomUtils.attr(ph, "idx")
                        val def = extractPlaceholderDefaults(child, theme, clrMap, phType)
                        if (phType != null) byType[phType] = def
                        if (phIdx != null) byIdx[phIdx] = def
                        if (phType == null && phIdx == null) byType["body"] = def
                        if (isLayout) {
                            val hasCustomPrompt = XmlDomUtils.attr(ph, "hasCustomPrompt") == "1"
                            val isMediaPh = phType in setOf("pic", "obj", "chart", "tbl", "dgm", "media", "clipArt")
                            val spText = XmlDomUtils.findAllByLocalName(child, "t").joinToString("") { it.textContent.orEmpty() }
                            val hasBlip = XmlDomUtils.firstChildByLocalName(child, "spPr")
                                ?.let { XmlDomUtils.firstChildByLocalName(it, "blipFill") } != null
                            if (!isMediaPh && !hasCustomPrompt && (hasBlip || !isPromptText(spText))) {
                                staticPlaceholders.add(LayoutStaticPlaceholder(phType, phIdx, child, rels))
                            }
                        }
                    } else {
                        val startSize = decorative.size
                        val shape = parseShape(child, pkg, rels, theme, clrMap, null, null, offsetXPt, offsetYPt, scaleX, scaleY, out = decorative)
                        for (idx in startSize until decorative.size) {
                            val added = decorative[idx]
                            if (added is SlideElement.ImageElement) {
                                decorative[idx] = added.copy(isMasterDecorative = true)
                            }
                        }
                        if (shape != null) {
                            decorative.add(shape.copy(isMasterDecorative = true))
                        }
                    }
                }
                "cxnSp" -> parseConnector(child, theme, clrMap, offsetXPt, offsetYPt, scaleX, scaleY)?.let {
                    decorative.add(it.copy(isMasterDecorative = true))
                }
                "pic" -> {
                    val nvPr = XmlDomUtils.firstChildByLocalName(child, "nvPicPr")
                        ?.let { XmlDomUtils.firstChildByLocalName(it, "nvPr") }
                    val ph = nvPr?.let { XmlDomUtils.firstChildByLocalName(it, "ph") }
                    if (ph != null) {
                        val phType = XmlDomUtils.attr(ph, "type")
                        val phIdx = XmlDomUtils.attr(ph, "idx")
                        val spPr = XmlDomUtils.firstChildByLocalName(child, "spPr")
                        val xfrm = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "xfrm") }
                        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
                        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
                        val def = PlaceholderDefaults(
                            phType = phType,
                            xPt = off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) },
                            yPt = off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) },
                            wPt = ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) },
                            hPt = ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) }
                        )
                        if (phType != null) byType[phType] = def
                        if (phIdx != null) byIdx[phIdx] = def
                    } else {
                        parsePicture(child, pkg, rels, offsetXPt, offsetYPt, scaleX, scaleY)?.let {
                            decorative.add(it.copy(isMasterDecorative = true))
                        }
                    }
                }
                "grpSp" -> {
                    val gt = computeGroupTransform(child, offsetXPt, offsetYPt, scaleX, scaleY)
                    val gOut = if (gt.hasPostTransform) mutableListOf<SlideElement>() else decorative
                    parseLayerSpTree(child, pkg, rels, themeData, clrMap, gt.offX, gt.offY, gt.scaleX, gt.scaleY, isLayout, gOut, byType, byIdx, staticPlaceholders)
                    if (gt.hasPostTransform) {
                        applyGroupPostTransform(gOut, gt)
                        decorative.addAll(gOut)
                    }
                }
                "AlternateContent" -> {
                    val branch = selectAlternateContentBranch(child)
                    if (branch != null) {
                        parseLayerSpTree(branch, pkg, rels, themeData, clrMap, offsetXPt, offsetYPt, scaleX, scaleY, isLayout, decorative, byType, byIdx, staticPlaceholders)
                    }
                }
            }
        }
    }

    private fun extractLevelStyles(
        lstStyleRoot: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>
    ): Map<Int, LevelStyle> {
        val map = mutableMapOf<Int, LevelStyle>()
        for (lvl in 0..8) {
            val tag = "lvl${lvl + 1}pPr"
            val pPr = XmlDomUtils.firstChildByLocalName(lstStyleRoot, tag) ?: continue
            val algn = XmlDomUtils.attr(pPr, "algn")
            val align = when (algn) {
                "ctr" -> TextAlignMode.CENTER
                "r" -> TextAlignMode.RIGHT
                "just" -> TextAlignMode.JUSTIFY
                "l" -> TextAlignMode.LEFT
                else -> null
            }
            val buCharEl = XmlDomUtils.firstChildByLocalName(pPr, "buChar")
            val bulleted = when {
                XmlDomUtils.firstChildByLocalName(pPr, "buNone") != null -> false
                buCharEl != null -> true
                XmlDomUtils.firstChildByLocalName(pPr, "buAutoNum") != null -> true
                else -> null
            }
            val bulletChar = buCharEl?.let { XmlDomUtils.attr(it, "char") }?.takeIf { it.isNotEmpty() }
            val marL = XmlDomUtils.attr(pPr, "marL")?.toLongOrNull()?.let { UnitConv.emuToPt(it).toFloat() }
            val indent = XmlDomUtils.attr(pPr, "indent")?.toLongOrNull()?.let { UnitConv.emuToPt(it).toFloat() }
            val spcBefEl = XmlDomUtils.firstChildByLocalName(pPr, "spcBef")
            val spcBefPt = spcBefEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPts") }
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100f) }
            val spcBefPct = spcBefEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPct") }
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100000f) }
            val spcAftEl = XmlDomUtils.firstChildByLocalName(pPr, "spcAft")
            val spcAftPt = spcAftEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPts") }
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100f) }
            val spcAftPct = spcAftEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPct") }
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100000f) }

            val defRPr = XmlDomUtils.firstChildByLocalName(pPr, "defRPr")
            val sz = defRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f)
            val bold = defRPr?.let { XmlDomUtils.attr(it, "b") }?.let { it == "1" }
            val allCaps = defRPr?.let { XmlDomUtils.attr(it, "cap") }?.let { it == "all" }
            val clr = defRPr?.let { resolveRunFillColor(it, theme, clrMap) }
            map[lvl] = LevelStyle(
                fontSizePt = sz,
                bold = bold,
                alignment = align,
                colorArgb = clr,
                allCaps = allCaps,
                bulleted = bulleted,
                bulletChar = bulletChar,
                marginLeftPt = marL,
                firstLineIndentPt = indent,
                spaceBeforePt = spcBefPt,
                spaceBeforePct = spcBefPct,
                spaceAfterPt = spcAftPt,
                spaceAfterPct = spcAftPct
            )
        }
        return map
    }

    private fun extractTxStyleDefaults(
        styleRoot: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>
    ): PlaceholderDefaults? {
        val levels = extractLevelStyles(styleRoot, theme, clrMap)
        if (levels.isEmpty()) return null
        return PlaceholderDefaults(levelStyles = levels)
    }

    private fun extractPlaceholderDefaults(
        sp: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        phType: String? = null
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
            "t" -> TextVerticalAnchor.TOP
            else -> null
        }
        val lInsPt = bodyPr?.let { XmlDomUtils.attr(it, "lIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() }
        val tInsPt = bodyPr?.let { XmlDomUtils.attr(it, "tIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() }
        val rInsPt = bodyPr?.let { XmlDomUtils.attr(it, "rIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() }
        val bInsPt = bodyPr?.let { XmlDomUtils.attr(it, "bIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() }
        val shrinkOnOverflow = bodyPr?.let { XmlDomUtils.firstChildByLocalName(it, "normAutofit") != null }
        val expandToFit = bodyPr?.let { XmlDomUtils.firstChildByLocalName(it, "spAutoFit") != null }

        val lstStyle = txBody?.let { XmlDomUtils.firstChildByLocalName(it, "lstStyle") }
        val levels = if (lstStyle != null) extractLevelStyles(lstStyle, theme, clrMap).toMutableMap() else mutableMapOf()

        // Also check first paragraph's pPr/endParaRPr/rPr if lstStyle had no lvl1pPr
        if (0 !in levels && txBody != null) {
            val firstP = XmlDomUtils.childElementsByLocalName(txBody, "p").firstOrNull()
            val pPr = firstP?.let { XmlDomUtils.firstChildByLocalName(it, "pPr") }
            val algn = pPr?.let { XmlDomUtils.attr(it, "algn") }?.let {
                when (it) {
                    "ctr" -> TextAlignMode.CENTER
                    "r" -> TextAlignMode.RIGHT
                    "just" -> TextAlignMode.JUSTIFY
                    "l" -> TextAlignMode.LEFT
                    else -> null
                }
            }
            val rPr = firstP?.let { XmlDomUtils.firstChildByLocalName(it, "r") }
                ?.let { XmlDomUtils.firstChildByLocalName(it, "rPr") }
                ?: firstP?.let { XmlDomUtils.firstChildByLocalName(it, "endParaRPr") }
            val sz = rPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f)
            val bold = rPr?.let { XmlDomUtils.attr(it, "b") }?.let { it == "1" }
            val clr = rPr?.let { resolveRunFillColor(it, theme, clrMap) }
            if (algn != null || sz != null || bold != null || clr != null) {
                levels[0] = LevelStyle(sz, bold, algn, clr)
            }
        }

        return PlaceholderDefaults(
            phType = phType,
            xPt = xPt,
            yPt = yPt,
            wPt = wPt,
            hPt = hPt,
            anchor = anchor,
            lInsPt = lInsPt,
            tInsPt = tInsPt,
            rInsPt = rInsPt,
            bInsPt = bInsPt,
            shrinkOnOverflow = shrinkOnOverflow,
            expandToFit = expandToFit,
            levelStyles = levels
        )
    }

    private fun parseGradientFill(
        gradFill: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        phClrArgb: Int? = null
    ): SlideBackgroundSpec.LinearGradient? {
        val gsLst = XmlDomUtils.firstChildByLocalName(gradFill, "gsLst") ?: return null
        val stops = XmlDomUtils.childElementsByLocalName(gsLst, "gs").mapNotNull { gs ->
            val pos = (XmlDomUtils.attr(gs, "pos")?.toFloatOrNull() ?: 0f) / 100000f
            val clr = resolveColor(gs, theme, clrMap, phClrArgb) ?: return@mapNotNull null
            pos.coerceIn(0f, 1f) to clr
        }.sortedBy { it.first }
        if (stops.isEmpty()) return null
        val lin = XmlDomUtils.firstChildByLocalName(gradFill, "lin")
        val ang = (lin?.let { XmlDomUtils.attr(it, "ang")?.toFloatOrNull() }?.div(60000f)) ?: 135f
        return SlideBackgroundSpec.LinearGradient(
            startArgb = stops.first().second,
            endArgb = stops.last().second,
            angleDeg = ang,
            stops = stops
        )
    }

    private data class BlipFillInfo(
        val imageSource: ImageSource,
        val target: String,
        val alphaPct: Float,
        val cropL: Float,
        val cropT: Float,
        val cropR: Float,
        val cropB: Float,
        val fillL: Float,
        val fillT: Float,
        val fillR: Float,
        val fillB: Float
    )

    private fun parseBlipFillImage(
        blipFill: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>
    ): BlipFillInfo? {
        val blip = XmlDomUtils.firstChildByLocalName(blipFill, "blip") ?: return null
        val rId = (XmlDomUtils.relAttr(blip, "embed") ?: XmlDomUtils.attr(blip, "embed"))?.takeIf { it.isNotBlank() }
            ?: (XmlDomUtils.relAttr(blip, "link") ?: XmlDomUtils.attr(blip, "link"))?.takeIf { it.isNotBlank() }
            ?: return null
        val target = rels[rId] ?: return null
        val imgSrc = resolveImageSource(pkg, target) ?: return null
        val alphaModFix = XmlDomUtils.firstChildByLocalName(blip, "alphaModFix")
        val alphaPct = (alphaModFix?.let { XmlDomUtils.attr(it, "amt")?.toFloatOrNull() }?.div(100000f) ?: 1.0f).coerceIn(0f, 1f)
        val srcRect = XmlDomUtils.firstChildByLocalName(blipFill, "srcRect")
        val cropL = ((srcRect?.let { XmlDomUtils.attr(it, "l")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-2.0f, 0.98f)
        val cropT = ((srcRect?.let { XmlDomUtils.attr(it, "t")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-2.0f, 0.98f)
        val cropR = ((srcRect?.let { XmlDomUtils.attr(it, "r")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-2.0f, 0.98f)
        val cropB = ((srcRect?.let { XmlDomUtils.attr(it, "b")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-2.0f, 0.98f)
        val fillRect = XmlDomUtils.firstChildByLocalName(blipFill, "stretch")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "fillRect") }
        val fillL = ((fillRect?.let { XmlDomUtils.attr(it, "l")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-1.0f, 0.95f)
        val fillT = ((fillRect?.let { XmlDomUtils.attr(it, "t")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-1.0f, 0.95f)
        val fillR = ((fillRect?.let { XmlDomUtils.attr(it, "r")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-1.0f, 0.95f)
        val fillB = ((fillRect?.let { XmlDomUtils.attr(it, "b")?.toFloatOrNull() } ?: 0f) / 100000f).coerceIn(-1.0f, 0.95f)
        return BlipFillInfo(imgSrc, target, alphaPct, cropL, cropT, cropR, cropB, fillL, fillT, fillR, fillB)
    }

    private fun parseBackground(
        root: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        themeData: ThemeData,
        clrMap: Map<String, String>
    ): SlideBackgroundSpec? {
        val theme = themeData.palette
        val cSld = XmlDomUtils.firstChildByLocalName(root, "cSld") ?: root
        val bgEl = XmlDomUtils.firstChildByLocalName(cSld, "bg") ?: return null

        val bgPr = XmlDomUtils.firstChildByLocalName(bgEl, "bgPr")
        if (bgPr != null) {
            val blipFill = XmlDomUtils.firstChildByLocalName(bgPr, "blipFill")
            if (blipFill != null) {
                parseBlipFillImage(blipFill, pkg, rels)?.let { info ->
                    return SlideBackgroundSpec.Image(
                        imageSource = info.imageSource,
                        alphaPct = info.alphaPct,
                        cropLeftPct = info.cropL,
                        cropTopPct = info.cropT,
                        cropRightPct = info.cropR,
                        cropBottomPct = info.cropB,
                        fillLeftPct = info.fillL,
                        fillTopPct = info.fillT,
                        fillRightPct = info.fillR,
                        fillBottomPct = info.fillB
                    )
                }
            }
            val gradFill = XmlDomUtils.firstChildByLocalName(bgPr, "gradFill")
            if (gradFill != null) {
                parseGradientFill(gradFill, theme, clrMap)?.let { return it }
            }
            val solid = XmlDomUtils.firstChildByLocalName(bgPr, "solidFill")
            if (solid != null) {
                resolveColor(solid, theme, clrMap)?.let { return SlideBackgroundSpec.Solid(it) }
            }
        }

        val bgRef = XmlDomUtils.firstChildByLocalName(bgEl, "bgRef")
        if (bgRef != null) {
            val phClr = resolveColor(bgRef, theme, clrMap)
            val idx = XmlDomUtils.attr(bgRef, "idx")?.toIntOrNull() ?: 0
            val styleIdx = if (idx >= 1001) idx - 1001 else idx - 1
            val styleNode = themeData.bgFillStyleNodes.getOrNull(styleIdx)
            if (styleNode != null) {
                val local = styleNode.localName ?: styleNode.nodeName.substringAfter(':')
                when (local) {
                    "gradFill" -> parseGradientFill(styleNode, theme, clrMap, phClr)?.let { return it }
                    "solidFill" -> resolveColor(styleNode, theme, clrMap, phClr)?.let { return SlideBackgroundSpec.Solid(it) }
                }
            }
            if (phClr != null) return SlideBackgroundSpec.Solid(phClr)
        }
        return null
    }

    private fun parseThemeData(pkg: OoxmlPackage, themePath: String = "ppt/theme/theme1.xml"): ThemeData {
        val bytes = pkg.getBytes(themePath) ?: return ThemeData(ThemePalette())
        return try {
            val doc = XmlDomUtils.parse(bytes)
            val themeEl = XmlDomUtils.findAllByLocalName(doc.documentElement, "themeElements").firstOrNull()
                ?: return ThemeData(ThemePalette())
            val clrScheme = XmlDomUtils.firstChildByLocalName(themeEl, "clrScheme")
                ?: return ThemeData(ThemePalette())
            fun readClr(tag: String, fallback: Int): Int {
                val el = XmlDomUtils.firstChildByLocalName(clrScheme, tag) ?: return fallback
                val srgb = XmlDomUtils.firstChildByLocalName(el, "srgbClr")?.let { XmlDomUtils.attr(it, "val") }
                val sys = XmlDomUtils.firstChildByLocalName(el, "sysClr")?.let { XmlDomUtils.attr(it, "lastClr") }
                val hex = srgb ?: sys ?: return fallback
                return (0xFF000000L or (hex.toLongOrNull(16) ?: return fallback)).toInt()
            }
            val palette = ThemePalette(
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
            val bgNodes = XmlDomUtils.firstChildByLocalName(themeEl, "fmtScheme")
                ?.let { XmlDomUtils.firstChildByLocalName(it, "bgFillStyleLst") }
                ?.let { XmlDomUtils.childElements(it) }
                .orEmpty()
            ThemeData(palette, bgNodes)
        } catch (_: Throwable) {
            ThemeData(ThemePalette())
        }
    }

    private fun parseSlide(
        bytes: ByteArray,
        path: String,
        slideIndex: Int,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        themeData: ThemeData,
        masterTpl: LayerTemplate?,
        layoutTpl: LayerTemplate?,
        presDefaultTxStyle: PlaceholderDefaults? = null
    ): SlideModel {
        val doc = XmlDomUtils.parse(bytes)
        val root = doc.documentElement
        val theme = themeData.palette
        val clrMap = (layoutTpl?.clrMap ?: masterTpl?.clrMap ?: emptyMap()).toMutableMap()
        XmlDomUtils.firstChildByLocalName(root, "clrMapOvr")?.let { ovr ->
            XmlDomUtils.firstChildByLocalName(ovr, "overrideClrMapping")?.let { cm ->
                for (attrName in listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6")) {
                    XmlDomUtils.attr(cm, attrName)?.let { clrMap[attrName] = it }
                }
            }
        }

        val bg = parseBackground(root, pkg, rels, themeData, clrMap)
            ?: layoutTpl?.background
            ?: masterTpl?.background
            ?: SlideBackgroundSpec.Solid(0xFFFFFFFF.toInt())

        val slideBgArgb = when (bg) {
            is SlideBackgroundSpec.Solid -> bg.colorArgb
            is SlideBackgroundSpec.LinearGradient -> bg.startArgb
            is SlideBackgroundSpec.Image -> 0xFFFFFFFF.toInt()
        }

        val elements = mutableListOf<SlideElement>()
        val showMasterSp = XmlDomUtils.attr(root, "showMasterSp") != "0"
        if (showMasterSp) {
            if (layoutTpl?.showMasterSp != false) {
                masterTpl?.decorativeElements?.let { elements.addAll(it) }
            }
            layoutTpl?.decorativeElements?.let { elements.addAll(it) }
        }

        val overriddenPhKeys = mutableSetOf<String>()
        val spTree = XmlDomUtils.firstChildByLocalName(root, "cSld")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "spTree") }
            ?: XmlDomUtils.findAllByLocalName(root, "spTree").firstOrNull()

        if (spTree != null) {
            for (ph in XmlDomUtils.findAllByLocalName(spTree, "ph")) {
                XmlDomUtils.attr(ph, "type")?.let { overriddenPhKeys.add("T:$it") }
                XmlDomUtils.attr(ph, "idx")?.let { overriddenPhKeys.add("I:$it") }
            }
        }

        // Render un-overridden static layout placeholders (e.g. footer banners on cover layouts)
        if (layoutTpl != null && layoutTpl.staticPlaceholders.isNotEmpty()) {
            for (lph in layoutTpl.staticPlaceholders) {
                val tKey = lph.phType?.let { "T:$it" }
                val iKey = lph.phIdx?.let { "I:$it" }
                if ((tKey != null && tKey in overriddenPhKeys) || (iKey != null && iKey in overriddenPhKeys)) continue
                parseShape(
                    sp = lph.spElement,
                    pkg = pkg,
                    rels = lph.rels,
                    theme = theme,
                    clrMap = clrMap,
                    masterTpl = masterTpl,
                    layoutTpl = null,
                    offsetXPt = 0.0,
                    offsetYPt = 0.0,
                    scaleX = 1.0,
                    scaleY = 1.0,
                    slideBgArgb = slideBgArgb,
                    slideIndex = slideIndex,
                    presDefaultTxStyle = presDefaultTxStyle,
                    out = elements
                )?.let { elements.add(it.copy(isMasterDecorative = true)) }
            }
        }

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
                slideBgArgb = slideBgArgb,
                slideIndex = slideIndex,
                presDefaultTxStyle = presDefaultTxStyle,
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

    private data class GroupTransform(
        val offX: Double,
        val offY: Double,
        val scaleX: Double,
        val scaleY: Double,
        val groupX: Double = 0.0,
        val groupY: Double = 0.0,
        val groupW: Double = 0.0,
        val groupH: Double = 0.0,
        val rawFlipH: Boolean = false,
        val rawFlipV: Boolean = false,
        val rotDeg: Float = 0f
    ) {
        val hasPostTransform: Boolean
            get() = rawFlipH || rawFlipV || (rotDeg > 0.01f && rotDeg < 359.99f)
    }

    private fun applyGroupPostTransform(elements: MutableList<SlideElement>, gt: GroupTransform) {
        if (!gt.hasPostTransform || gt.groupW <= 0.0 || gt.groupH <= 0.0) return
        val gCx = gt.groupX + gt.groupW / 2.0
        val gCy = gt.groupY + gt.groupH / 2.0
        val hasRot = gt.rotDeg > 0.01f && gt.rotDeg < 359.99f
        val rad = Math.toRadians(gt.rotDeg.toDouble())
        val cosA = kotlin.math.cos(rad)
        val sinA = kotlin.math.sin(rad)

        for (i in elements.indices) {
            val el = elements[i]
            var cx = el.xPt + el.widthPt / 2.0
            var cy = el.yPt + el.heightPt / 2.0
            var rot = el.rotationDeg
            if (gt.rawFlipH) {
                cx = 2.0 * gCx - cx
                rot = -rot
            }
            if (gt.rawFlipV) {
                cy = 2.0 * gCy - cy
                rot = -rot
            }
            if (hasRot) {
                val dx = cx - gCx
                val dy = cy - gCy
                cx = gCx + dx * cosA - dy * sinA
                cy = gCy + dx * sinA + dy * cosA
                rot += gt.rotDeg
            }
            val nx = cx - el.widthPt / 2.0
            val ny = cy - el.heightPt / 2.0
            val nRot = ((rot % 360f) + 360f) % 360f
            elements[i] = when (el) {
                is SlideElement.ShapeElement -> el.copy(
                    xPt = nx,
                    yPt = ny,
                    rotationDeg = nRot,
                    flipH = el.flipH xor gt.rawFlipH,
                    flipV = el.flipV xor gt.rawFlipV
                )
                is SlideElement.ImageElement -> el.copy(
                    xPt = nx,
                    yPt = ny,
                    rotationDeg = nRot,
                    flipH = el.flipH xor gt.rawFlipH,
                    flipV = el.flipV xor gt.rawFlipV
                )
                is SlideElement.TableElement -> el.copy(
                    xPt = nx,
                    yPt = ny,
                    rotationDeg = nRot
                )
                is SlideElement.ChartElement -> el.copy(
                    xPt = nx,
                    yPt = ny,
                    rotationDeg = nRot
                )
            }
        }
    }

    private fun computeGroupTransform(
        grpSp: Element,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double
    ): GroupTransform {
        val grpPr = XmlDomUtils.firstChildByLocalName(grpSp, "grpSpPr")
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

        val rotDeg = (((xfrm?.let { XmlDomUtils.attr(it, "rot")?.toFloatOrNull() } ?: 0f) / 60000f) % 360f + 360f) % 360f
        val flipH = xfrm?.let { XmlDomUtils.attr(it, "flipH") == "1" } ?: false
        val flipV = xfrm?.let { XmlDomUtils.attr(it, "flipV") == "1" } ?: false

        val sx = if (cw > 0.0 && gw > 0.0) scaleX * (gw / cw) else scaleX
        val sy = if (ch > 0.0 && gh > 0.0) scaleY * (gh / ch) else scaleY
        val nextOffX = offsetXPt + gx * scaleX - cx0 * sx
        val nextOffY = offsetYPt + gy * scaleY - cy0 * sy
        return GroupTransform(
            offX = nextOffX,
            offY = nextOffY,
            scaleX = sx,
            scaleY = sy,
            groupX = offsetXPt + gx * scaleX,
            groupY = offsetYPt + gy * scaleY,
            groupW = gw * scaleX,
            groupH = gh * scaleY,
            rawFlipH = flipH,
            rawFlipV = flipV,
            rotDeg = rotDeg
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
        slideBgArgb: Int = 0xFFFFFFFF.toInt(),
        slideIndex: Int = 0,
        presDefaultTxStyle: PlaceholderDefaults? = null,
        out: MutableList<SlideElement>
    ) {
        for (child in XmlDomUtils.childElements(parent)) {
            val local = child.localName ?: child.nodeName.substringAfter(':')
            if (isElementHidden(child)) continue
            when (local) {
                "sp" -> parseShape(child, pkg, rels, theme, clrMap, masterTpl, layoutTpl, offsetXPt, offsetYPt, scaleX, scaleY, slideBgArgb, slideIndex, presDefaultTxStyle, out = out)?.let { out.add(it) }
                "cxnSp" -> parseConnector(child, theme, clrMap, offsetXPt, offsetYPt, scaleX, scaleY)?.let { out.add(it) }
                "pic" -> parsePicture(child, pkg, rels, offsetXPt, offsetYPt, scaleX, scaleY, masterTpl, layoutTpl)?.let { out.add(it) }
                "graphicFrame" -> {
                    val tbl = parseTableFrame(child, theme, clrMap, offsetXPt, offsetYPt, scaleX, scaleY)
                    if (tbl != null) {
                        out.add(tbl)
                    } else {
                        parseSmartArtOrChartFrame(child, pkg, rels, theme, clrMap, offsetXPt, offsetYPt, scaleX, scaleY, slideBgArgb, slideIndex, out)
                    }
                }
                "grpSp" -> {
                    val gt = computeGroupTransform(child, offsetXPt, offsetYPt, scaleX, scaleY)
                    val gOut = if (gt.hasPostTransform) mutableListOf<SlideElement>() else out
                    parseSpTreeChildren(child, pkg, rels, theme, clrMap, masterTpl, layoutTpl, gt.offX, gt.offY, gt.scaleX, gt.scaleY, slideBgArgb, slideIndex, presDefaultTxStyle, gOut)
                    if (gt.hasPostTransform) {
                        applyGroupPostTransform(gOut, gt)
                        out.addAll(gOut)
                    }
                }
                "AlternateContent" -> {
                    val branch = selectAlternateContentBranch(child)
                    if (branch != null) {
                        parseSpTreeChildren(branch, pkg, rels, theme, clrMap, masterTpl, layoutTpl, offsetXPt, offsetYPt, scaleX, scaleY, slideBgArgb, slideIndex, presDefaultTxStyle, out)
                    }
                }
            }
        }
    }

    private fun parseSmartArtOrChartFrame(
        gf: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        theme: ThemePalette,
        clrMap: Map<String, String>,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double,
        slideBgArgb: Int,
        slideIndex: Int,
        out: MutableList<SlideElement>
    ) {
        val xfrm = XmlDomUtils.firstChildByLocalName(gf, "xfrm")
        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
        val gx = offsetXPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 72L) * scaleX
        val gy = offsetYPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 120L) * scaleY
        val gw = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: UnitConv.ptToEmu(400.0)) * scaleX
        val gh = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: UnitConv.ptToEmu(220.0)) * scaleY

        // 0. Embedded OLE object preview picture (PDF, Think-Cell, Excel, embedded slide)
        val oleContainer = XmlDomUtils.findAllByLocalName(gf, "Fallback").firstOrNull() ?: gf
        val olePic = XmlDomUtils.findAllByLocalName(oleContainer, "oleObj").firstOrNull()
            ?.let { XmlDomUtils.firstChildByLocalName(it, "pic") }
        if (olePic != null && !isElementHidden(olePic)) {
            val parsedPic = parsePicture(olePic, pkg, rels, offsetXPt, offsetYPt, scaleX, scaleY)
            if (parsedPic != null) {
                val hasOwnXfrm = XmlDomUtils.firstChildByLocalName(olePic, "spPr")
                    ?.let { XmlDomUtils.firstChildByLocalName(it, "xfrm") }
                    ?.let { XmlDomUtils.firstChildByLocalName(it, "off") != null && XmlDomUtils.firstChildByLocalName(it, "ext") != null } == true
                out.add(
                    if (hasOwnXfrm) parsedPic else parsedPic.copy(
                        xPt = gx,
                        yPt = gy,
                        widthPt = gw.coerceAtLeast(16.0),
                        heightPt = gh.coerceAtLeast(16.0)
                    )
                )
                return
            }
        }

        // 1. SmartArt diagram drawing fallback (ppt/diagrams/drawing*.xml)
        val relIds = XmlDomUtils.findAllByLocalName(gf, "relIds").firstOrNull()
        if (relIds != null) {
            val dmRid = XmlDomUtils.relAttr(relIds, "dm") ?: XmlDomUtils.attr(relIds, "dm")
            val dmTarget = dmRid?.let { rels[it] }
            val numMatch = dmTarget?.let { Regex("(\\d+)\\.xml$").find(it)?.groupValues?.get(1) }
            val drawingPath = rels.values.firstOrNull {
                it.contains("diagrams/drawing") && (numMatch == null || it.endsWith("drawing$numMatch.xml"))
            }
            val dBytes = drawingPath?.let { pkg.getBytes(it) }
            if (dBytes != null) {
                val dDoc = XmlDomUtils.parse(dBytes)
                val dSpTree = XmlDomUtils.findAllByLocalName(dDoc.documentElement, "spTree").firstOrNull()
                if (dSpTree != null) {
                    val dFileName = drawingPath.substringAfterLast('/')
                    val dRels = parseRels(pkg, "ppt/diagrams/_rels/$dFileName.rels", "ppt/diagrams/")
                    val mergedRels = rels + dRels
                    val hasSlideSpaceCoords = XmlDomUtils.findAllByLocalName(dSpTree, "off").any { offEl ->
                        val ox = UnitConv.emuToPt(XmlDomUtils.attr(offEl, "x")?.toLongOrNull() ?: 0L)
                        val oy = UnitConv.emuToPt(XmlDomUtils.attr(offEl, "y")?.toLongOrNull() ?: 0L)
                        (gx > 20.0 && ox >= gx * 0.5) || (gy > 20.0 && oy >= gy * 0.5)
                    }
                    val dOffX = if (hasSlideSpaceCoords) offsetXPt else gx
                    val dOffY = if (hasSlideSpaceCoords) offsetYPt else gy
                    parseSpTreeChildren(dSpTree, pkg, mergedRels, theme, clrMap, null, null, dOffX, dOffY, scaleX, scaleY, slideBgArgb, slideIndex, null, out)
                    return
                }
            }
        }

        // 2. Native OOXML Chart (<c:chartSpace>)
        val chartEl = XmlDomUtils.findAllByLocalName(gf, "chart").firstOrNull()
        if (chartEl != null) {
            val cRid = XmlDomUtils.relAttr(chartEl, "id") ?: XmlDomUtils.attr(chartEl, "id")
            val cTarget = cRid?.let { rels[it] }
            val chartBytes = cTarget?.let { pkg.getBytes(it) }
            val parsedChart = if (cTarget != null && chartBytes != null) {
                OoxmlChartParser.parse(chartBytes, cTarget, pkg, theme) { el -> resolveColor(el, theme, clrMap) }
            } else null

            if (parsedChart != null) {
                val relTarget = cTarget?.removePrefix("ppt/")?.let { "../$it" }
                out.add(
                    SlideElement.ChartElement(
                        xPt = gx,
                        yPt = gy,
                        widthPt = gw.coerceAtLeast(40.0),
                        heightPt = gh.coerceAtLeast(40.0),
                        chart = parsedChart,
                        chartPartPath = cTarget,
                        chartRelTarget = relTarget
                    )
                )
                return
            }

            val titleText = chartBytes?.let { cb ->
                val cDoc = XmlDomUtils.parse(cb)
                val titleNode = XmlDomUtils.findAllByLocalName(cDoc.documentElement, "title").firstOrNull()
                val t = titleNode?.let { XmlDomUtils.findAllByLocalName(it, "t").joinToString(" ") { n -> n.textContent.orEmpty() }.trim() }
                t?.takeIf { it.isNotBlank() }
            } ?: "Chart"
            out.add(
                SlideElement.ShapeElement(
                    xPt = gx,
                    yPt = gy,
                    widthPt = gw.coerceAtLeast(80.0),
                    heightPt = gh.coerceAtLeast(60.0),
                    shapeKind = ShapeKind.ROUNDED_RECT,
                    fillColorArgb = theme.lt2,
                    strokeColorArgb = theme.accent1,
                    strokeWidthPt = 1.2f,
                    verticalAnchor = TextVerticalAnchor.MIDDLE,
                    paragraphs = listOf(
                        SlideTextParagraph(
                            runs = listOf(TextRunSpec("[Chart] $titleText", fontSizePt = 14f, bold = true, colorArgb = theme.dk1)),
                            alignment = TextAlignMode.CENTER
                        )
                    )
                )
            )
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
        val flipH = XmlDomUtils.attr(xfrm, "flipH") == "1"
        val flipV = XmlDomUtils.attr(xfrm, "flipV") == "1"
        val ln = XmlDomUtils.firstChildByLocalName(spPr, "ln")
        if (ln != null && XmlDomUtils.firstChildByLocalName(ln, "noFill") != null) return null
        val styleLnRef = XmlDomUtils.firstChildByLocalName(cxn, "style")?.let { XmlDomUtils.firstChildByLocalName(it, "lnRef") }
        val stroke = ln?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let { resolveColor(it, theme, clrMap) }
            ?: styleLnRef?.takeIf { XmlDomUtils.attr(it, "idx") != "0" }?.let { resolveColor(it, theme, clrMap) }
            ?: theme.dk1
        val strokeW = ln?.let { XmlDomUtils.attr(it, "w")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 1.5f
        val strokeDash = ln?.let { XmlDomUtils.firstChildByLocalName(it, "prstDash") }?.let { XmlDomUtils.attr(it, "val") }
        return SlideElement.ShapeElement(
            xPt = xPt,
            yPt = yPt,
            widthPt = wPt.coerceAtLeast(1.0),
            heightPt = hPt.coerceAtLeast(1.0),
            shapeKind = ShapeKind.LINE,
            strokeColorArgb = stroke,
            strokeWidthPt = strokeW,
            strokeDashKind = strokeDash,
            flipH = flipH,
            flipV = flipV
        )
    }

    private fun parseCustomGeometry(spPr: Element, fallbackW: Double, fallbackH: Double): CustomGeometrySpec? {
        val custGeom = XmlDomUtils.firstChildByLocalName(spPr, "custGeom") ?: return null
        val pathLst = XmlDomUtils.firstChildByLocalName(custGeom, "pathLst") ?: return null
        val pathEl = XmlDomUtils.firstChildByLocalName(pathLst, "path") ?: return null
        val pw = XmlDomUtils.attr(pathEl, "w")?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: UnitConv.ptToEmu(fallbackW.coerceAtLeast(1.0)).toDouble()
        val ph = XmlDomUtils.attr(pathEl, "h")?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: UnitConv.ptToEmu(fallbackH.coerceAtLeast(1.0)).toDouble()

        val cmds = mutableListOf<CustomPathCmd>()
        for (cmdEl in XmlDomUtils.childElements(pathEl)) {
            when (cmdEl.localName ?: cmdEl.nodeName.substringAfter(':')) {
                "moveTo" -> {
                    val pt = XmlDomUtils.firstChildByLocalName(cmdEl, "pt") ?: continue
                    val x = XmlDomUtils.attr(pt, "x")?.toDoubleOrNull() ?: continue
                    val y = XmlDomUtils.attr(pt, "y")?.toDoubleOrNull() ?: continue
                    cmds.add(CustomPathCmd.MoveTo(x, y))
                }
                "lnTo" -> {
                    val pt = XmlDomUtils.firstChildByLocalName(cmdEl, "pt") ?: continue
                    val x = XmlDomUtils.attr(pt, "x")?.toDoubleOrNull() ?: continue
                    val y = XmlDomUtils.attr(pt, "y")?.toDoubleOrNull() ?: continue
                    cmds.add(CustomPathCmd.LineTo(x, y))
                }
                "cubicBezTo" -> {
                    val pts = XmlDomUtils.childElementsByLocalName(cmdEl, "pt")
                    if (pts.size >= 3) {
                        val x1 = XmlDomUtils.attr(pts[0], "x")?.toDoubleOrNull() ?: continue
                        val y1 = XmlDomUtils.attr(pts[0], "y")?.toDoubleOrNull() ?: continue
                        val x2 = XmlDomUtils.attr(pts[1], "x")?.toDoubleOrNull() ?: continue
                        val y2 = XmlDomUtils.attr(pts[1], "y")?.toDoubleOrNull() ?: continue
                        val x = XmlDomUtils.attr(pts[2], "x")?.toDoubleOrNull() ?: continue
                        val y = XmlDomUtils.attr(pts[2], "y")?.toDoubleOrNull() ?: continue
                        cmds.add(CustomPathCmd.CubicTo(x1, y1, x2, y2, x, y))
                    }
                }
                "quadBezTo" -> {
                    val pts = XmlDomUtils.childElementsByLocalName(cmdEl, "pt")
                    if (pts.size >= 2) {
                        val x1 = XmlDomUtils.attr(pts[0], "x")?.toDoubleOrNull() ?: continue
                        val y1 = XmlDomUtils.attr(pts[0], "y")?.toDoubleOrNull() ?: continue
                        val x = XmlDomUtils.attr(pts[1], "x")?.toDoubleOrNull() ?: continue
                        val y = XmlDomUtils.attr(pts[1], "y")?.toDoubleOrNull() ?: continue
                        cmds.add(CustomPathCmd.QuadTo(x1, y1, x, y))
                    }
                }
                "close" -> cmds.add(CustomPathCmd.Close)
            }
        }
        return if (cmds.isNotEmpty()) CustomGeometrySpec(pw, ph, cmds) else null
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
        slideBgArgb: Int = 0xFFFFFFFF.toInt(),
        slideIndex: Int = 0,
        presDefaultTxStyle: PlaceholderDefaults? = null,
        out: MutableList<SlideElement>? = null
    ): SlideElement.ShapeElement? {
        val nvPr = XmlDomUtils.firstChildByLocalName(sp, "nvSpPr")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "nvPr") }
        val ph = nvPr?.let { XmlDomUtils.firstChildByLocalName(it, "ph") }
        val phType = ph?.let { XmlDomUtils.attr(it, "type") }
        val phIdx = ph?.let { XmlDomUtils.attr(it, "idx") }

        val phDef = if (ph != null) resolvePlaceholderDefaults(phType, phIdx, masterTpl, layoutTpl) else null

        val spPr = XmlDomUtils.firstChildByLocalName(sp, "spPr")
        if (spPr == null && ph == null) return null
        val xfrm = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "xfrm") }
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
        val flipH = xfrm?.let { XmlDomUtils.attr(it, "flipH") == "1" } ?: false
        val flipV = xfrm?.let { XmlDomUtils.attr(it, "flipV") == "1" } ?: false

        val custGeom = spPr?.let { parseCustomGeometry(it, rawW, rawH) }
        val prstGeomEl = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "prstGeom") }
        val prst = prstGeomEl?.let { XmlDomUtils.attr(it, "prst") } ?: "rect"
        val shapeKind = ShapeKind.entries.firstOrNull { it.prstGeom == prst } ?: ShapeKind.RECTANGLE
        val cornerRadiusRatio = prstGeomEl?.let { XmlDomUtils.firstChildByLocalName(it, "avLst") }
            ?.let { avLst ->
                XmlDomUtils.childElementsByLocalName(avLst, "gd")
                    .firstOrNull { g -> XmlDomUtils.attr(g, "name").orEmpty().startsWith("adj") }
                    ?.let { g -> XmlDomUtils.attr(g, "fmla") }
                    ?.trim()
                    ?.removePrefix("val")
                    ?.trim()
                    ?.toFloatOrNull()
                    ?.div(100000f)
                    ?.coerceIn(0f, 0.5f)
            }

        // Support <p:spPr><a:blipFill> image-filled shapes (suppress shape fillRef overpainting!)
        val blipFill = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "blipFill") }
        val blipImgInfo = blipFill?.let { parseBlipFillImage(it, pkg, rels) }
        if (blipImgInfo != null && out != null) {
            out.add(
                SlideElement.ImageElement(
                    xPt = xPt,
                    yPt = yPt,
                    widthPt = wPt,
                    heightPt = hPt,
                    rotationDeg = rot,
                    mimeType = if (blipImgInfo.target.endsWith("jpg", true) || blipImgInfo.target.endsWith("jpeg", true)) "image/jpeg" else "image/png",
                    mediaPath = blipImgInfo.target,
                    imageSource = blipImgInfo.imageSource,
                    alphaPct = blipImgInfo.alphaPct,
                    cropLeftPct = blipImgInfo.cropL,
                    cropTopPct = blipImgInfo.cropT,
                    cropRightPct = blipImgInfo.cropR,
                    cropBottomPct = blipImgInfo.cropB,
                    flipH = flipH,
                    flipV = flipV,
                    fillLeftPct = blipImgInfo.fillL,
                    fillTopPct = blipImgInfo.fillT,
                    fillRightPct = blipImgInfo.fillR,
                    fillBottomPct = blipImgInfo.fillB,
                    clipShapeKind = if (custGeom == null && shapeKind != ShapeKind.RECTANGLE) shapeKind else null,
                    clipCustomGeometry = custGeom
                )
            )
        }

        val useBgFill = XmlDomUtils.attr(sp, "useBgFill") == "1"
        val styleEl = XmlDomUtils.firstChildByLocalName(sp, "style")
        val hasNoFill = blipImgInfo != null || (spPr != null && XmlDomUtils.firstChildByLocalName(spPr, "noFill") != null)
        var fillGradEnd: Int? = null
        var gradStops: List<Pair<Float, Int>> = emptyList()
        var gradAngle = 90f

        val fill = if (useBgFill) {
            null
        } else if (hasNoFill) {
            null
        } else {
            val solid = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let { resolveColor(it, theme, clrMap) }
            if (solid != null) {
                solid
            } else {
                val gradFill = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "gradFill") }
                val parsedGrad = gradFill?.let { parseGradientFill(it, theme, clrMap) }
                if (parsedGrad != null) {
                    fillGradEnd = parsedGrad.endArgb
                    gradStops = parsedGrad.stops
                    gradAngle = parsedGrad.angleDeg
                    parsedGrad.startArgb
                } else {
                    styleEl?.let { XmlDomUtils.firstChildByLocalName(it, "fillRef") }
                        ?.takeIf { XmlDomUtils.attr(it, "idx") != "0" }
                        ?.let { resolveColor(it, theme, clrMap) }
                }
            }
        }

        val ln = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "ln") }
        val stroke = if (ln != null && XmlDomUtils.firstChildByLocalName(ln, "noFill") == null) {
            XmlDomUtils.firstChildByLocalName(ln, "solidFill")?.let { resolveColor(it, theme, clrMap) }
        } else if (ln == null && !useBgFill && blipImgInfo == null) {
            styleEl?.let { XmlDomUtils.firstChildByLocalName(it, "lnRef") }
                ?.takeIf { XmlDomUtils.attr(it, "idx") != "0" }
                ?.let { resolveColor(it, theme, clrMap) }
        } else null
        val strokeW = ln?.let { XmlDomUtils.attr(it, "w")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: 1.5f
        val strokeDash = ln?.let { XmlDomUtils.firstChildByLocalName(it, "prstDash") }?.let { XmlDomUtils.attr(it, "val") }

        val fontRefColor = styleEl?.let { XmlDomUtils.firstChildByLocalName(it, "fontRef") }
            ?.takeIf { XmlDomUtils.attr(it, "idx") != "none" }
            ?.let { resolveColor(it, theme, clrMap) }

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
        val noAutofit = bodyPr?.let { XmlDomUtils.firstChildByLocalName(it, "noAutofit") } != null
        val noTextWrap = bodyPr?.let { XmlDomUtils.attr(it, "wrap") == "none" } ?: false
        val fontScale = normAutofit?.let { XmlDomUtils.attr(it, "fontScale")?.toFloatOrNull() }?.div(100000f) ?: 1.0f
        val lIns = bodyPr?.let { XmlDomUtils.attr(it, "lIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: phDef?.lInsPt ?: 7.2f
        val tIns = bodyPr?.let { XmlDomUtils.attr(it, "tIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: phDef?.tInsPt ?: 3.6f
        val rIns = bodyPr?.let { XmlDomUtils.attr(it, "rIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: phDef?.rInsPt ?: 7.2f
        val bIns = bodyPr?.let { XmlDomUtils.attr(it, "bIns")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() } ?: phDef?.bInsPt ?: 3.6f

        val lstStyle = txBody?.let { XmlDomUtils.firstChildByLocalName(it, "lstStyle") }
        val shapeLevelStyles = if (lstStyle != null) extractLevelStyles(lstStyle, theme, clrMap) else emptyMap()

        val midX = xPt + wPt * 0.5
        val midY = yPt + hPt * 0.5
        val underlyingBannerFill = if ((fill == null || ((fill ushr 24) and 0xFF) < 128) && out != null) {
            out.asReversed().firstOrNull { prev ->
                prev is SlideElement.ShapeElement &&
                    prev.fillColorArgb != null &&
                    ((prev.fillColorArgb ushr 24) and 0xFF) >= 160 &&
                    midX >= prev.xPt && midX <= prev.xPt + prev.widthPt &&
                    midY >= prev.yPt && midY <= prev.yPt + prev.heightPt
            }?.let { (it as SlideElement.ShapeElement).fillColorArgb }
        } else null
        val refSurfaceArgb = when {
            fill != null && ((fill ushr 24) and 0xFF) >= 128 -> fill
            underlyingBannerFill != null -> underlyingBannerFill
            else -> slideBgArgb
        }
        val contrastDefault = if (isDarkColor(refSurfaceArgb)) 0xFFFFFFFF.toInt() else theme.dk1

        val paragraphs = mutableListOf<SlideTextParagraph>()
        if (txBody != null) {
            var autoNumCounter = 1
            for (pEl in XmlDomUtils.childElementsByLocalName(txBody, "p")) {
                val pPr = XmlDomUtils.firstChildByLocalName(pEl, "pPr")
                val lvl = pPr?.let { XmlDomUtils.attr(it, "lvl")?.toIntOrNull() }?.coerceIn(0, 8) ?: 0
                val shapeLvlStyle = shapeLevelStyles[lvl] ?: shapeLevelStyles[0]
                val phLvlStyle = phDef?.level(lvl)
                val presLvlStyle = presDefaultTxStyle?.level(lvl)

                val defaultSz = shapeLvlStyle?.fontSizePt
                    ?: phLvlStyle?.fontSizePt
                    ?: if (phType == "ctrTitle" || phType == "title") 32f else (presLvlStyle?.fontSizePt ?: 18f)
                val defaultBold = shapeLvlStyle?.bold
                    ?: phLvlStyle?.bold
                    ?: (phType == "ctrTitle" || phType == "title")
                val defaultAlign = shapeLvlStyle?.alignment
                    ?: phLvlStyle?.alignment
                    ?: if (phType == "ctrTitle" || phType == "subTitle") TextAlignMode.CENTER else (presLvlStyle?.alignment ?: TextAlignMode.LEFT)
                val defaultColor = shapeLvlStyle?.colorArgb
                    ?: fontRefColor
                    ?: phLvlStyle?.colorArgb
                    ?: contrastDefault

                val algn = pPr?.let { XmlDomUtils.attr(it, "algn") }
                val align = when (algn) {
                    "ctr" -> TextAlignMode.CENTER
                    "r" -> TextAlignMode.RIGHT
                    "just" -> TextAlignMode.JUSTIFY
                    "l" -> TextAlignMode.LEFT
                    else -> defaultAlign
                }
                val pDefRPr = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "defRPr") }
                val endParaRPr = XmlDomUtils.firstChildByLocalName(pEl, "endParaRPr")
                val pSz = pDefRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f) ?: defaultSz
                val pBold = pDefRPr?.let { XmlDomUtils.attr(it, "b") }?.let { it == "1" } ?: defaultBold
                val pColor = pDefRPr?.let { resolveRunFillColor(it, theme, clrMap) } ?: defaultColor
                val pAllCaps = pDefRPr?.let { XmlDomUtils.attr(it, "cap") == "all" } ?: phLvlStyle?.allCaps ?: false

                val buCharEl = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "buChar") }
                val buAutoNumEl = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "buAutoNum") }
                val bulleted = when {
                    pPr?.let { XmlDomUtils.firstChildByLocalName(it, "buNone") != null } == true -> false
                    buCharEl != null || buAutoNumEl != null -> true
                    else -> shapeLvlStyle?.bulleted ?: phLvlStyle?.bulleted ?: false
                }
                val bulletChar = when {
                    buCharEl != null -> XmlDomUtils.attr(buCharEl, "char")?.takeIf { it.isNotEmpty() } ?: "•"
                    buAutoNumEl != null -> {
                        val startAt = XmlDomUtils.attr(buAutoNumEl, "startAt")?.toIntOrNull() ?: 1
                        val n = (startAt - 1) + autoNumCounter++
                        val numType = XmlDomUtils.attr(buAutoNumEl, "type").orEmpty()
                        when {
                            numType.startsWith("alphaLc") -> "${('a' + ((n - 1) % 26))}."
                            numType.startsWith("alphaUc") -> "${('A' + ((n - 1) % 26))}."
                            else -> "$n."
                        }
                    }
                    else -> shapeLvlStyle?.bulletChar ?: phLvlStyle?.bulletChar ?: "•"
                }
                if (!bulleted) autoNumCounter = 1

                val bulletColor = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "buClr") }
                    ?.let { resolveColor(it, theme, clrMap) }
                val bulletSzPct = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "buSzPct") }
                    ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100000f) }
                    ?.coerceIn(0.5f, 1.5f) ?: 1.0f

                val marLPt = pPr?.let { XmlDomUtils.attr(it, "marL")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() }
                    ?: shapeLvlStyle?.marginLeftPt
                    ?: phLvlStyle?.marginLeftPt
                    ?: 0f
                val indentPt = pPr?.let { XmlDomUtils.attr(it, "indent")?.toLongOrNull() }?.let { UnitConv.emuToPt(it).toFloat() }
                    ?: shapeLvlStyle?.firstLineIndentPt
                    ?: phLvlStyle?.firstLineIndentPt
                    ?: 0f

                val lnSpcEl = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "lnSpc") }
                val lnSpcMult = lnSpcEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPct") }
                    ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100000f) }
                    ?.let { (it * 1.18f).coerceIn(0.95f, 2.5f) }
                    ?: 1.2f

                val spcBefEl = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "spcBef") }
                val spcBefPts = spcBefEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPts") }
                    ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100f) }
                    ?: spcBefEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPct") }
                        ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100000f)?.times(pSz) }
                    ?: shapeLvlStyle?.spaceBeforePt
                    ?: shapeLvlStyle?.spaceBeforePct?.times(pSz)
                    ?: phLvlStyle?.spaceBeforePt
                    ?: phLvlStyle?.spaceBeforePct?.times(pSz)
                    ?: 0f

                val spcAftEl = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "spcAft") }
                val spcAftPts = spcAftEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPts") }
                    ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100f) }
                    ?: spcAftEl?.let { XmlDomUtils.firstChildByLocalName(it, "spcPct") }
                        ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100000f)?.times(pSz) }
                    ?: shapeLvlStyle?.spaceAfterPt
                    ?: shapeLvlStyle?.spaceAfterPct?.times(pSz)
                    ?: phLvlStyle?.spaceAfterPt
                    ?: phLvlStyle?.spaceAfterPct?.times(pSz)
                    ?: 0f

                val runs = mutableListOf<TextRunSpec>()
                for (childNode in XmlDomUtils.childElements(pEl)) {
                    val cLocal = childNode.localName ?: childNode.nodeName.substringAfter(':')
                    when (cLocal) {
                        "r", "fld" -> {
                            var txt = XmlDomUtils.firstChildByLocalName(childNode, "t")?.textContent.orEmpty()
                            if (cLocal == "fld" && XmlDomUtils.attr(childNode, "type") == "slidenum") {
                                txt = (slideIndex + 1).toString()
                            }
                            val rPr = XmlDomUtils.firstChildByLocalName(childNode, "rPr")
                            val sz = rPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f) ?: pSz
                            val bold = rPr?.let { XmlDomUtils.attr(it, "b") }?.let { it == "1" } ?: pBold
                            val italic = rPr?.let { XmlDomUtils.attr(it, "i") == "1" } ?: false
                            val underline = rPr?.let { XmlDomUtils.attr(it, "u") }?.let { it != "none" } ?: false
                            val allCaps = rPr?.let { XmlDomUtils.attr(it, "cap") == "all" } ?: pAllCaps
                            if (allCaps) txt = txt.uppercase()
                            val fontFam = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "latin") }
                                ?.let { XmlDomUtils.attr(it, "typeface") } ?: "Calibri"
                            val color = rPr?.let { resolveRunFillColor(it, theme, clrMap) } ?: pColor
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
                        "br" -> runs.add(TextRunSpec(text = "\n", fontSizePt = pSz))
                        "m" -> {
                            val mathText = XmlDomUtils.findAllByLocalName(childNode, "t").joinToString("") { it.textContent.orEmpty() }
                            if (mathText.isNotEmpty()) {
                                runs.add(TextRunSpec(text = mathText, fontSizePt = pSz, colorArgb = pColor))
                            }
                        }
                    }
                }
                if (runs.isNotEmpty()) {
                    paragraphs.add(
                        SlideTextParagraph(
                            runs = runs,
                            alignment = align,
                            bulleted = bulleted,
                            spaceBeforePt = spcBefPts,
                            spaceAfterPt = spcAftPts,
                            lineSpacingMult = lnSpcMult,
                            marginLeftPt = marLPt,
                            firstLineIndentPt = indentPt,
                            bulletChar = bulletChar,
                            bulletColorArgb = bulletColor,
                            bulletSizePct = bulletSzPct,
                            allCaps = pAllCaps
                        )
                    )
                } else {
                    val endSz = endParaRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f) ?: pSz
                    paragraphs.add(
                        SlideTextParagraph(
                            runs = listOf(TextRunSpec("", fontSizePt = endSz)),
                            alignment = align,
                            spaceBeforePt = spcBefPts,
                            spaceAfterPt = spcAftPts,
                            isSpacerOnly = true
                        )
                    )
                }
            }
        }

        // Trim leading/trailing spacer-only paragraphs if no real text exists
        val hasRealText = paragraphs.any { !it.isSpacerOnly && it.fullText().isNotBlank() }
        val finalParagraphs = if (hasRealText) paragraphs else emptyList()

        if (ph != null && finalParagraphs.isEmpty() && fill == null && stroke == null) {
            return null
        }
        if (blipImgInfo != null && finalParagraphs.isEmpty() && stroke == null) {
            return null
        }

        val expandShape = spAutofit || (phDef?.expandToFit == true && normAutofit == null && !noAutofit)

        return SlideElement.ShapeElement(
            xPt = xPt,
            yPt = yPt,
            widthPt = wPt,
            heightPt = hPt,
            rotationDeg = rot,
            shapeKind = shapeKind,
            fillColorArgb = fill,
            fillGradientEndArgb = fillGradEnd,
            gradientStops = gradStops,
            gradientAngleDeg = gradAngle,
            strokeColorArgb = stroke,
            strokeWidthPt = strokeW,
            strokeDashKind = strokeDash,
            cornerRadiusRatio = cornerRadiusRatio,
            flipH = flipH,
            flipV = flipV,
            customGeometry = custGeom,
            paragraphs = finalParagraphs,
            isTextBox = fill == null && stroke == null && custGeom == null,
            verticalAnchor = vAnchor,
            autoFitFont = normAutofit != null || (phDef?.shrinkOnOverflow == true && !spAutofit && !noAutofit),
            expandShapeToFitText = expandShape,
            noTextWrap = noTextWrap,
            fontScalePct = fontScale,
            insetLeftPt = lIns,
            insetTopPt = tIns,
            insetRightPt = rIns,
            insetBottomPt = bIns
        )
    }

    private fun resolveRunFillColor(
        rPr: Element,
        theme: ThemePalette,
        clrMap: Map<String, String>
    ): Int? {
        XmlDomUtils.firstChildByLocalName(rPr, "solidFill")?.let {
            resolveColor(it, theme, clrMap)?.let { c -> return c }
        }
        XmlDomUtils.firstChildByLocalName(rPr, "gradFill")?.let { gf ->
            parseGradientFill(gf, theme, clrMap)?.let { return it.startArgb }
        }
        return null
    }

    private fun isDarkColor(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000 < 128
    }

    private fun resolveImageSource(pkg: OoxmlPackage, target: String): ImageSource? {
        if (!target.endsWith(".emf", ignoreCase = true)) {
            return pkg.getImageSource(target)
        }
        val bytes = pkg.getBytes(target) ?: return null
        val extracted = extractRasterFromEmf(bytes) ?: return pkg.getImageSource(target)
        return ImageSource.Bytes(extracted, "emf_raster_${target}_${extracted.size}_${extracted.contentHashCode()}")
    }

    private fun extractRasterFromEmf(emfBytes: ByteArray): ByteArray? {
        // 1. Scan EMF records for EMR_BITBLT (76), EMR_SETDIBITSTODEVICE (80), EMR_STRETCHDIBITS (81)
        var pos = 0
        while (pos + 8 <= emfBytes.size) {
            val recType = readLeInt(emfBytes, pos)
            val recSize = readLeInt(emfBytes, pos + 4)
            if (recSize < 8 || pos + recSize > emfBytes.size) break
            val dibOffsets = when (recType) {
                81 -> intArrayOf(48, 52, 56, 60) // EMR_STRETCHDIBITS: offBmiSrc, cbBmiSrc, offBitsSrc, cbBitsSrc
                80 -> intArrayOf(48, 52, 56, 60) // EMR_SETDIBITSTODEVICE
                76 -> intArrayOf(60, 64, 68, 72) // EMR_BITBLT
                else -> null
            }
            if (dibOffsets != null && pos + dibOffsets[3] + 4 <= pos + recSize) {
                val offBmi = readLeInt(emfBytes, pos + dibOffsets[0])
                val cbBmi = readLeInt(emfBytes, pos + dibOffsets[1])
                val offBits = readLeInt(emfBytes, pos + dibOffsets[2])
                val cbBits = readLeInt(emfBytes, pos + dibOffsets[3])
                if (cbBmi >= 40 && cbBits > 0 &&
                    offBmi > 0 && offBmi + cbBmi <= recSize &&
                    offBits >= offBmi + cbBmi && offBits + cbBits <= recSize
                ) {
                    val fileSize = 14 + cbBmi + cbBits
                    val bfOffBits = 14 + cbBmi
                    val bmp = ByteArray(fileSize)
                    bmp[0] = 'B'.code.toByte()
                    bmp[1] = 'M'.code.toByte()
                    writeLeInt(bmp, 2, fileSize)
                    writeLeInt(bmp, 10, bfOffBits)
                    System.arraycopy(emfBytes, pos + offBmi, bmp, 14, cbBmi)
                    System.arraycopy(emfBytes, pos + offBits, bmp, bfOffBits, cbBits)
                    return bmp
                }
            }
            pos += recSize
        }

        // 2. Scan for embedded PNG or JPEG streams inside GDI+ / EMF comments
        for (i in 0 until (emfBytes.size - 8)) {
            if (emfBytes[i] == 0x89.toByte() && emfBytes[i + 1] == 0x50.toByte() &&
                emfBytes[i + 2] == 0x4E.toByte() && emfBytes[i + 3] == 0x47.toByte()
            ) {
                for (j in (i + 8) until (emfBytes.size - 4)) {
                    if (emfBytes[j] == 0x49.toByte() && emfBytes[j + 1] == 0x45.toByte() &&
                        emfBytes[j + 2] == 0x4E.toByte() && emfBytes[j + 3] == 0x44.toByte()
                    ) {
                        val end = (j + 8).coerceAtMost(emfBytes.size)
                        return emfBytes.copyOfRange(i, end)
                    }
                }
            }
            if (emfBytes[i] == 0xFF.toByte() && emfBytes[i + 1] == 0xD8.toByte() && emfBytes[i + 2] == 0xFF.toByte()) {
                val end = findJpegEnd(emfBytes, i)
                if (end > i + 16) {
                    return emfBytes.copyOfRange(i, end)
                }
            }
        }
        return null
    }

    private fun findJpegEnd(bytes: ByteArray, start: Int): Int {
        var p = start + 2
        while (p + 4 <= bytes.size) {
            if (bytes[p] != 0xFF.toByte()) break
            while (p < bytes.size && bytes[p] == 0xFF.toByte()) p++
            if (p >= bytes.size) break
            val marker = bytes[p].toInt() and 0xFF
            p++
            if (marker == 0xD9) return p
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (p + 2 > bytes.size) break
            val segLen = ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
            if (segLen < 2 || p + segLen > bytes.size) break
            p += segLen
            if (marker == 0xDA) {
                // Scan entropy-coded data until real EOI (skipping stuffed 0xFF 0x00 and RSTn)
                while (p + 1 < bytes.size) {
                    if (bytes[p] == 0xFF.toByte()) {
                        val next = bytes[p + 1].toInt() and 0xFF
                        if (next == 0xD9) return p + 2
                        if (next == 0x00 || next in 0xD0..0xD7 || next == 0xFF) {
                            p += 2
                            continue
                        }
                    }
                    p++
                }
                break
            }
        }
        return -1
    }

    private fun readLeInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun writeLeInt(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun parsePicture(
        pic: Element,
        pkg: OoxmlPackage,
        rels: Map<String, String>,
        offsetXPt: Double,
        offsetYPt: Double,
        scaleX: Double,
        scaleY: Double,
        masterTpl: LayerTemplate? = null,
        layoutTpl: LayerTemplate? = null
    ): SlideElement.ImageElement? {
        val blipFill = XmlDomUtils.firstChildByLocalName(pic, "blipFill") ?: return null
        val info = parseBlipFillImage(blipFill, pkg, rels) ?: return null
        val nvPr = XmlDomUtils.firstChildByLocalName(pic, "nvPicPr")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "nvPr") }
        val ph = nvPr?.let { XmlDomUtils.firstChildByLocalName(it, "ph") }
        val phType = ph?.let { XmlDomUtils.attr(it, "type") }
        val phIdx = ph?.let { XmlDomUtils.attr(it, "idx") }
        val phDef = if (ph != null) resolvePlaceholderDefaults(phType, phIdx, masterTpl, layoutTpl) else null

        val spPr = XmlDomUtils.firstChildByLocalName(pic, "spPr") ?: if (ph == null) return null else null
        val xfrm = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "xfrm") }
        val off = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "off") }
        val ext = xfrm?.let { XmlDomUtils.firstChildByLocalName(it, "ext") }
        val rawX = off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.xPt ?: 48.0
        val rawY = off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.yPt ?: 48.0
        val rawW = ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.wPt ?: 240.0
        val rawH = ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: phDef?.hPt ?: 160.0

        val rot = (xfrm?.let { XmlDomUtils.attr(it, "rot")?.toFloatOrNull() } ?: 0f) / 60000f
        val flipH = xfrm?.let { XmlDomUtils.attr(it, "flipH") == "1" } ?: false
        val flipV = xfrm?.let { XmlDomUtils.attr(it, "flipV") == "1" } ?: false
        val custGeom = spPr?.let { parseCustomGeometry(it, rawW, rawH) }
        val prst = spPr?.let { XmlDomUtils.firstChildByLocalName(it, "prstGeom") }?.let { XmlDomUtils.attr(it, "prst") } ?: "rect"
        val shapeKind = ShapeKind.entries.firstOrNull { it.prstGeom == prst }

        return SlideElement.ImageElement(
            xPt = offsetXPt + rawX * scaleX,
            yPt = offsetYPt + rawY * scaleY,
            widthPt = rawW * scaleX,
            heightPt = rawH * scaleY,
            rotationDeg = rot,
            mimeType = if (info.target.endsWith("jpg", true) || info.target.endsWith("jpeg", true)) "image/jpeg" else "image/png",
            mediaPath = info.target,
            imageSource = info.imageSource,
            alphaPct = info.alphaPct,
            cropLeftPct = info.cropL,
            cropTopPct = info.cropT,
            cropRightPct = info.cropR,
            cropBottomPct = info.cropB,
            flipH = flipH,
            flipV = flipV,
            fillLeftPct = info.fillL,
            fillTopPct = info.fillT,
            fillRightPct = info.fillR,
            fillBottomPct = info.fillB,
            clipShapeKind = if (custGeom == null && shapeKind != null && shapeKind != ShapeKind.RECTANGLE) shapeKind else null,
            clipCustomGeometry = custGeom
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

        val tblPr = XmlDomUtils.firstChildByLocalName(tbl, "tblPr")
        val hasFirstRow = tblPr?.let { XmlDomUtils.attr(it, "firstRow") == "1" } ?: false
        val hasLastRow = tblPr?.let { XmlDomUtils.attr(it, "lastRow") == "1" } ?: false
        val hasBandRow = tblPr?.let { XmlDomUtils.attr(it, "bandRow") == "1" } ?: false

        val trElements = XmlDomUtils.childElementsByLocalName(tbl, "tr")
        val totalRowsCount = trElements.size

        val rowHeightsPt = mutableListOf<Double>()
        val cellFills = mutableListOf<List<Int?>>()
        val cellGridSpans = mutableListOf<List<Int>>()
        val cellRowSpans = mutableListOf<List<Int>>()
        val cellVMergeCont = mutableListOf<List<Boolean>>()
        val cellTextColors = mutableListOf<List<Int?>>()
        val cellTextBold = mutableListOf<List<Boolean>>()
        val cellAlignments = mutableListOf<List<TextAlignMode>>()
        val cellFontSizesPt = mutableListOf<List<Float?>>()
        val cellParagraphs = mutableListOf<List<List<SlideTextParagraph>>>()
        val cellVerticalAnchors = mutableListOf<List<TextVerticalAnchor>>()
        val cellBorders = mutableListOf<List<TableCellBorders>>()
        val cellMarginsPt = mutableListOf<List<MarginsPt>>()

        fun parseBorderEdge(tcPr: Element?, tagName: String): TableBorderEdge {
            val ln = tcPr?.let { XmlDomUtils.firstChildByLocalName(it, tagName) } ?: return TableBorderEdge()
            if (XmlDomUtils.firstChildByLocalName(ln, "noFill") != null) {
                return TableBorderEdge(isHidden = true)
            }
            val wPt = XmlDomUtils.attr(ln, "w")?.toLongOrNull()?.let { UnitConv.emuToPt(it).toFloat() } ?: 0.6f
            val clr = XmlDomUtils.firstChildByLocalName(ln, "solidFill")?.let { resolveColor(it, theme, clrMap) }
            return TableBorderEdge(colorArgb = clr, widthPt = wPt, isHidden = false)
        }

        val rows = trElements.mapIndexed { rIdx, tr ->
            val rowH = UnitConv.emuToPt(XmlDomUtils.attr(tr, "h")?.toLongOrNull() ?: UnitConv.ptToEmu(24.0)) * scaleY
            rowHeightsPt.add(rowH.coerceAtLeast(10.0))
            val rowFills = mutableListOf<Int?>()
            val rowGridSpans = mutableListOf<Int>()
            val rowRowSpans = mutableListOf<Int>()
            val rowVMerge = mutableListOf<Boolean>()
            val rowColors = mutableListOf<Int?>()
            val rowBold = mutableListOf<Boolean>()
            val rowAlign = mutableListOf<TextAlignMode>()
            val rowFontSizes = mutableListOf<Float?>()
            val rowParas = mutableListOf<List<SlideTextParagraph>>()
            val rowVAnchors = mutableListOf<TextVerticalAnchor>()
            val rowBorders = mutableListOf<TableCellBorders>()
            val rowMargins = mutableListOf<MarginsPt>()

            val isHeaderRow = hasFirstRow && rIdx == 0
            val isTotalRow = hasLastRow && rIdx == totalRowsCount - 1 && totalRowsCount > 1
            val defaultRowFill = when {
                isHeaderRow -> theme.accent1
                isTotalRow -> theme.lt2
                hasBandRow && rIdx % 2 == 1 -> theme.lt2
                else -> 0xFFFFFFFF.toInt()
            }

            val rowTexts = XmlDomUtils.childElementsByLocalName(tr, "tc").map { tc ->
                val tcPr = XmlDomUtils.firstChildByLocalName(tc, "tcPr")
                val noFill = tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "noFill") != null } ?: false
                val explicitFill = if (noFill) null else {
                    tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let { resolveColor(it, theme, clrMap) }
                        ?: tcPr?.let { XmlDomUtils.firstChildByLocalName(it, "gradFill") }
                            ?.let { parseGradientFill(it, theme, clrMap)?.startArgb }
                }
                val resolvedCellFill = explicitFill ?: defaultRowFill
                rowFills.add(resolvedCellFill)

                val gSpan = XmlDomUtils.attr(tc, "gridSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val rSpan = XmlDomUtils.attr(tc, "rowSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val vMerge = XmlDomUtils.attr(tc, "vMerge") == "1" || XmlDomUtils.attr(tc, "hMerge") == "1"
                rowGridSpans.add(gSpan)
                rowRowSpans.add(rSpan)
                rowVMerge.add(vMerge)

                val vAnchor = when (tcPr?.let { XmlDomUtils.attr(it, "anchor") }) {
                    "ctr" -> TextVerticalAnchor.MIDDLE
                    "b" -> TextVerticalAnchor.BOTTOM
                    else -> TextVerticalAnchor.TOP
                }
                rowVAnchors.add(vAnchor)

                val marL = tcPr?.let { XmlDomUtils.attr(it, "marL")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: 6.0
                val marR = tcPr?.let { XmlDomUtils.attr(it, "marR")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: 6.0
                val marT = tcPr?.let { XmlDomUtils.attr(it, "marT")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: 3.2
                val marB = tcPr?.let { XmlDomUtils.attr(it, "marB")?.toLongOrNull() }?.let { UnitConv.emuToPt(it) } ?: 3.2
                rowMargins.add(MarginsPt(left = marL, top = marT, right = marR, bottom = marB))

                rowBorders.add(
                    TableCellBorders(
                        left = parseBorderEdge(tcPr, "lnL"),
                        top = parseBorderEdge(tcPr, "lnT"),
                        right = parseBorderEdge(tcPr, "lnR"),
                        bottom = parseBorderEdge(tcPr, "lnB")
                    )
                )

                val cellDarkBg = isDarkColor(resolvedCellFill)
                val fallbackTxtColor = if (cellDarkBg) 0xFFFFFFFF.toInt() else theme.dk1
                val fallbackBold = isHeaderRow || isTotalRow

                val pElements = XmlDomUtils.findAllByLocalName(tc, "p")
                val firstP = pElements.firstOrNull()
                val firstPPr = firstP?.let { XmlDomUtils.firstChildByLocalName(it, "pPr") }
                val algn = when (firstPPr?.let { XmlDomUtils.attr(it, "algn") }) {
                    "ctr" -> TextAlignMode.CENTER
                    "r" -> TextAlignMode.RIGHT
                    "just" -> TextAlignMode.JUSTIFY
                    else -> TextAlignMode.LEFT
                }
                rowAlign.add(algn)

                val firstRPr = firstP?.let { XmlDomUtils.findAllByLocalName(it, "rPr").firstOrNull() }
                val tColor = firstRPr?.let { resolveRunFillColor(it, theme, clrMap) } ?: fallbackTxtColor
                val tBold = firstRPr?.let { XmlDomUtils.attr(it, "b")?.let { b -> b == "1" } } ?: fallbackBold
                val tSize = firstRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull() }?.div(100f)
                rowColors.add(tColor)
                rowBold.add(tBold)
                rowFontSizes.add(tSize)

                val parsedCellParas = mutableListOf<SlideTextParagraph>()
                for (pEl in pElements) {
                    val pPr = XmlDomUtils.firstChildByLocalName(pEl, "pPr")
                    val pAlign = when (pPr?.let { XmlDomUtils.attr(it, "algn") }) {
                        "ctr" -> TextAlignMode.CENTER
                        "r" -> TextAlignMode.RIGHT
                        "just" -> TextAlignMode.JUSTIFY
                        else -> algn
                    }
                    val pDefRPr = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "defRPr") }
                    val defSz = pDefRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull()?.div(100f) } ?: tSize ?: 11f
                    val defB = pDefRPr?.let { XmlDomUtils.attr(it, "b")?.let { b -> b == "1" } } ?: fallbackBold
                    val defClr = pDefRPr?.let { resolveRunFillColor(it, theme, clrMap) } ?: fallbackTxtColor

                    val spcAft = pPr?.let { XmlDomUtils.firstChildByLocalName(it, "spcAft") }
                        ?.let { XmlDomUtils.firstChildByLocalName(it, "spcPts") }
                        ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull()?.div(100f) } ?: 0f

                    val runs = mutableListOf<TextRunSpec>()
                    for (ch in XmlDomUtils.childElements(pEl)) {
                        when (ch.localName ?: ch.nodeName.substringAfter(':')) {
                            "r", "fld" -> {
                                val txt = XmlDomUtils.firstChildByLocalName(ch, "t")?.textContent.orEmpty()
                                val rPr = XmlDomUtils.firstChildByLocalName(ch, "rPr")
                                val rSz = rPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull()?.div(100f) } ?: defSz
                                val rBold = rPr?.let { XmlDomUtils.attr(it, "b")?.let { b -> b == "1" } } ?: defB
                                val rItalic = rPr?.let { XmlDomUtils.attr(it, "i") == "1" } ?: false
                                val rUnderline = rPr?.let { XmlDomUtils.attr(it, "u")?.let { u -> u != "none" } } ?: false
                                val rFam = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "latin") }
                                    ?.let { XmlDomUtils.attr(it, "typeface") } ?: "Calibri"
                                val rClr = rPr?.let { resolveRunFillColor(it, theme, clrMap) } ?: defClr
                                runs.add(
                                    TextRunSpec(
                                        text = txt,
                                        fontFamily = rFam,
                                        fontSizePt = rSz,
                                        bold = rBold,
                                        italic = rItalic,
                                        underline = rUnderline,
                                        colorArgb = rClr
                                    )
                                )
                            }
                            "br" -> runs.add(TextRunSpec(text = "\n", fontSizePt = defSz))
                        }
                    }
                    if (runs.isNotEmpty()) {
                        parsedCellParas.add(
                            SlideTextParagraph(
                                runs = runs,
                                alignment = pAlign,
                                spaceAfterPt = spcAft,
                                lineSpacingMult = 1.14f
                            )
                        )
                    }
                }
                rowParas.add(parsedCellParas)

                pElements.joinToString("\n") { pEl ->
                    XmlDomUtils.findAllByLocalName(pEl, "t").joinToString("") { it.textContent.orEmpty() }
                }
            }
            cellFills.add(rowFills)
            cellGridSpans.add(rowGridSpans)
            cellRowSpans.add(rowRowSpans)
            cellVMergeCont.add(rowVMerge)
            cellTextColors.add(rowColors)
            cellTextBold.add(rowBold)
            cellAlignments.add(rowAlign)
            cellFontSizesPt.add(rowFontSizes)
            cellParagraphs.add(rowParas)
            cellVerticalAnchors.add(rowVAnchors)
            cellBorders.add(rowBorders)
            cellMarginsPt.add(rowMargins)
            rowTexts
        }
        return SlideElement.TableElement(
            xPt = offsetXPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "x")?.toLongOrNull() } ?: 72L) * scaleX,
            yPt = offsetYPt + UnitConv.emuToPt(off?.let { XmlDomUtils.attr(it, "y")?.toLongOrNull() } ?: 120L) * scaleY,
            widthPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cx")?.toLongOrNull() } ?: UnitConv.ptToEmu(500.0)) * scaleX,
            heightPt = UnitConv.emuToPt(ext?.let { XmlDomUtils.attr(it, "cy")?.toLongOrNull() } ?: UnitConv.ptToEmu(180.0)) * scaleY,
            rows = rows,
            headerFillArgb = theme.accent1,
            cellFillArgb = 0xFFFFFFFF.toInt(),
            colWidthsPt = colWidths,
            rowHeightsPt = rowHeightsPt,
            cellFills = cellFills,
            cellGridSpans = cellGridSpans,
            cellRowSpans = cellRowSpans,
            cellVMergeContinue = cellVMergeCont,
            cellTextColors = cellTextColors,
            cellTextBold = cellTextBold,
            cellAlignments = cellAlignments,
            cellFontSizesPt = cellFontSizesPt,
            cellParagraphs = cellParagraphs,
            cellVerticalAnchors = cellVerticalAnchors,
            cellBorders = cellBorders,
            cellMarginsPt = cellMarginsPt
        )
    }

    private fun resolveColor(
        fillEl: Element,
        theme: ThemePalette,
        clrMap: Map<String, String> = emptyMap(),
        phClrArgb: Int? = null
    ): Int? {
        val srgbEl = XmlDomUtils.firstChildByLocalName(fillEl, "srgbClr")
        if (srgbEl != null) {
            val hex = XmlDomUtils.attr(srgbEl, "val") ?: return null
            val base = (0xFF000000L or (hex.toLongOrNull(16) ?: return null)).toInt()
            return applyColorTransforms(base, srgbEl)
        }
        val sysEl = XmlDomUtils.firstChildByLocalName(fillEl, "sysClr")
        if (sysEl != null) {
            val hex = XmlDomUtils.attr(sysEl, "lastClr") ?: XmlDomUtils.attr(sysEl, "val") ?: return null
            val parsed = hex.toLongOrNull(16) ?: return null
            val base = (0xFF000000L or parsed).toInt()
            return applyColorTransforms(base, sysEl)
        }
        val schemeEl = XmlDomUtils.firstChildByLocalName(fillEl, "schemeClr") ?: return null
        val rawScheme = XmlDomUtils.attr(schemeEl, "val") ?: return null
        if (rawScheme == "phClr") {
            return phClrArgb?.let { applyColorTransforms(it, schemeEl) }
        }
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
        var alpha = ((argb ushr 24) and 0xFF) / 255.0

        XmlDomUtils.firstChildByLocalName(clrNode, "alpha")?.let { a ->
            alpha = (XmlDomUtils.attr(a, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
        }
        XmlDomUtils.firstChildByLocalName(clrNode, "alphaMod")?.let { am ->
            alpha *= (XmlDomUtils.attr(am, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
        }
        XmlDomUtils.firstChildByLocalName(clrNode, "alphaOff")?.let { ao ->
            alpha += (XmlDomUtils.attr(ao, "val")?.toDoubleOrNull() ?: 0.0) / 100000.0
        }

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

        val satMod = XmlDomUtils.firstChildByLocalName(clrNode, "satMod")?.let {
            (XmlDomUtils.attr(it, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
        }
        val lumMod = XmlDomUtils.firstChildByLocalName(clrNode, "lumMod")?.let {
            (XmlDomUtils.attr(it, "val")?.toDoubleOrNull() ?: 100000.0) / 100000.0
        }
        val lumOff = XmlDomUtils.firstChildByLocalName(clrNode, "lumOff")?.let {
            (XmlDomUtils.attr(it, "val")?.toDoubleOrNull() ?: 0.0) / 100000.0
        }
        if (satMod != null || lumMod != null || lumOff != null) {
            val hsl = rgbToHsl(r, g, b)
            var h = hsl[0]
            var s = hsl[1]
            var l = hsl[2]
            if (satMod != null) s = (s * satMod).coerceIn(0.0, 1.0)
            if (lumMod != null) l = l * lumMod
            if (lumOff != null) l += lumOff
            l = l.coerceIn(0.0, 1.0)
            val rgbOut = hslToRgb(h, s, l)
            r = rgbOut[0]; g = rgbOut[1]; b = rgbOut[2]
        }

        val ai = (alpha.coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        val ri = (r * 255.0).roundToInt().coerceIn(0, 255)
        val gi = (g * 255.0).roundToInt().coerceIn(0, 255)
        val bi = (b * 255.0).roundToInt().coerceIn(0, 255)
        return (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    private fun rgbToHsl(r: Double, g: Double, b: Double): DoubleArray {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        var h = 0.0
        val l = (max + min) / 2.0
        val d = max - min
        val s = if (d == 0.0) 0.0 else d / (1.0 - kotlin.math.abs(2.0 * l - 1.0))
        if (d != 0.0) {
            h = when (max) {
                r -> ((g - b) / d) % 6.0
                g -> (b - r) / d + 2.0
                else -> (r - g) / d + 4.0
            } / 6.0
            if (h < 0.0) h += 1.0
        }
        return doubleArrayOf(h, s, l)
    }

    private fun hslToRgb(h: Double, s: Double, l: Double): DoubleArray {
        if (s == 0.0) return doubleArrayOf(l, l, l)
        val q = if (l < 0.5) l * (1.0 + s) else l + s - l * s
        val p = 2.0 * l - q
        fun hue2rgb(tIn: Double): Double {
            var t = tIn
            if (t < 0.0) t += 1.0
            if (t > 1.0) t -= 1.0
            return when {
                t < 1.0 / 6.0 -> p + (q - p) * 6.0 * t
                t < 1.0 / 2.0 -> q
                t < 2.0 / 3.0 -> p + (q - p) * (2.0 / 3.0 - t) * 6.0
                else -> p
            }
        }
        return doubleArrayOf(hue2rgb(h + 1.0 / 3.0), hue2rgb(h), hue2rgb(h - 1.0 / 3.0))
    }

    private fun buildSlideXml(
        slide: SlideModel,
        registerImage: (SlideElement.ImageElement) -> String,
        registerChart: (SlideElement.ChartElement) -> String? = { null }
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
            val isLineLike = el is SlideElement.ShapeElement &&
                (el.shapeKind == ShapeKind.LINE || el.shapeKind == ShapeKind.STRAIGHT_CONNECTOR)
            val cx = UnitConv.ptToEmu(el.widthPt.coerceAtLeast(if (isLineLike) 0.0 else 8.0))
            val cy = UnitConv.ptToEmu(el.heightPt.coerceAtLeast(if (isLineLike) 0.0 else 8.0))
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
                is SlideElement.ChartElement -> {
                    val rId = registerChart(el)
                    if (rId != null) {
                        sb.append("""<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="$id" name="Chart $id"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>""")
                        sb.append("""<p:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></p:xfrm>""")
                        sb.append("""<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/chart">""")
                        sb.append("""<c:chart xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:r="$NS_R" r:id="$rId"/>""")
                        sb.append("""</a:graphicData></a:graphic></p:graphicFrame>""")
                    }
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
        chartRefs: List<Pair<String, String>> = emptyList(),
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
            sb.append("""<Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="${XmlDomUtils.escapeXml(target)}"/>""")
        }
        for ((rId, target) in chartRefs) {
            sb.append("""<Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/chart" Target="${XmlDomUtils.escapeXml(target)}"/>""")
        }
        if (notesTarget != null) {
            sb.append("""<Relationship Id="rId${mediaRefs.size + chartRefs.size + 10}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="${XmlDomUtils.escapeXml(notesTarget)}"/>""")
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
