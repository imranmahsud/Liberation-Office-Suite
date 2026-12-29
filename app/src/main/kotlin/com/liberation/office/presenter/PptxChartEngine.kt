package com.liberation.office.presenter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.UnitConv
import com.liberation.office.core.XmlDomUtils
import com.liberation.office.tabulator.CellCoord
import com.liberation.office.tabulator.CellValue
import com.liberation.office.tabulator.NumberFormatEngine
import com.liberation.office.tabulator.WorkbookModel
import com.liberation.office.tabulator.XlsxCodec
import org.w3c.dom.Element
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared typography configurator for Presenter shapes, tables, and charts.
 * Uses API-28 variable weight 700 for bold and detects single-weight OEM custom system fonts
 * (such as custom Samsung One UI fonts where Typeface.BOLD returns identical glyph outlines to
 * Typeface.NORMAL) so bold headings, KPIs, and table totals always render visibly bold.
 */
object SlideTypography {
    private data class TfKey(val familyBucket: Int, val bold: Boolean, val italic: Boolean)

    private val typefaceCache = ConcurrentHashMap<TfKey, Typeface>()
    private val fakeBoldNeededCache = ConcurrentHashMap<Int, Boolean>()

    private fun familyBucket(fontFamily: String): Int = when {
        fontFamily.contains("Times", true) || fontFamily.contains("Georgia", true) || fontFamily.contains("Cambria", true) -> 1
        fontFamily.contains("Courier", true) || fontFamily.contains("Consolas", true) || fontFamily.contains("Mono", true) -> 2
        else -> 0
    }

    private fun baseTypeface(bucket: Int): Typeface = when (bucket) {
        1 -> Typeface.SERIF
        2 -> Typeface.MONOSPACE
        else -> Typeface.SANS_SERIF
    }

    private fun resolveTypeface(bucket: Int, bold: Boolean, italic: Boolean): Typeface {
        return typefaceCache.getOrPut(TfKey(bucket, bold, italic)) {
            val base = baseTypeface(bucket)
            if (Build.VERSION.SDK_INT >= 28) {
                Typeface.create(base, if (bold) 700 else 400, italic)
            } else {
                val style = when {
                    bold && italic -> Typeface.BOLD_ITALIC
                    bold -> Typeface.BOLD
                    italic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
                Typeface.create(base, style)
            }
        }
    }

    private fun needsFakeBold(bucket: Int): Boolean {
        return fakeBoldNeededCache.getOrPut(bucket) {
            try {
                val normalTf = resolveTypeface(bucket, bold = false, italic = false)
                val boldTf = resolveTypeface(bucket, bold = true, italic = false)
                if (normalTf === boldTf) {
                    true
                } else {
                    val pNorm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 20f
                        typeface = normalTf
                        isFakeBoldText = false
                    }
                    val pBold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 20f
                        typeface = boldTf
                        isFakeBoldText = false
                    }
                    val sample = "ABCDEFGHMMMM1234"
                    val wNorm = pNorm.measureText(sample)
                    val wBold = pBold.measureText(sample)
                    // Under unit tests on JVM android.jar stub, measureText returns 0f -> false
                    wNorm > 1f && abs(wBold - wNorm) < 0.05f
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun configurePaint(
        paint: Paint,
        fontFamily: String = "Calibri",
        fontSizePt: Float,
        bold: Boolean = false,
        italic: Boolean = false,
        underline: Boolean = false,
        colorArgb: Int = 0xFF0F172A.toInt()
    ) {
        val bucket = familyBucket(fontFamily)
        paint.flags = paint.flags or Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        paint.color = colorArgb
        paint.textSize = fontSizePt.coerceAtLeast(5f)
        paint.typeface = resolveTypeface(bucket, bold, italic)
        paint.isFakeBoldText = bold && needsFakeBold(bucket)
        paint.isUnderlineText = underline
    }
}

/**
 * ECMA-376 DrawingML Chart (`<c:chartSpace>`) parser.
 */
object OoxmlChartParser {

    fun parse(
        chartBytes: ByteArray,
        chartPath: String,
        pkg: OoxmlPackage,
        theme: ThemePalette,
        resolveColorFn: (Element) -> Int?
    ): ChartSpec? {
        val doc = try {
            XmlDomUtils.parse(chartBytes)
        } catch (_: Throwable) {
            return null
        }
        val root = doc.documentElement ?: return null

        val chartFileName = chartPath.substringAfterLast('/')
        val chartDir = chartPath.substringBeforeLast('/', "ppt/charts")
        val chartRels = parsePartRels(pkg, "$chartDir/_rels/$chartFileName.rels", "$chartDir/")

        val colorStylePalette = loadColorStylePalette(pkg, chartRels, resolveColorFn)
        val defaultPalette = if (colorStylePalette.isNotEmpty()) {
            colorStylePalette + buildThemeSeriesPalette(theme)
        } else {
            buildThemeSeriesPalette(theme)
        }.distinct()

        // Optional embedded Excel workbook fallback if caches are omitted
        val externalDataEl = XmlDomUtils.firstChildByLocalName(root, "externalData")
        val extRid = externalDataEl?.let { XmlDomUtils.relAttr(it, "id") ?: XmlDomUtils.attr(it, "id") }
        val embeddedXlsxPath = extRid?.let { chartRels[it] }?.takeIf { it.endsWith(".xlsx", ignoreCase = true) }
        var lazyWorkbook: WorkbookModel? = null
        fun getEmbeddedWorkbook(): WorkbookModel? {
            if (lazyWorkbook != null) return lazyWorkbook
            val p = embeddedXlsxPath ?: return null
            val b = pkg.getBytes(p) ?: return null
            lazyWorkbook = try {
                XlsxCodec.read(b, p.substringAfterLast('/'))
            } catch (_: Throwable) {
                null
            }
            return lazyWorkbook
        }

        val roundedCorners = XmlDomUtils.firstChildByLocalName(root, "roundedCorners")
            ?.let { XmlDomUtils.attr(it, "val") != "0" } ?: false

        val chartSpPr = XmlDomUtils.firstChildByLocalName(root, "spPr")
        val bgFill = parseSpPrFill(chartSpPr, resolveColorFn)
        val (borderClr, borderW) = parseSpPrStroke(chartSpPr, resolveColorFn)

        val chartEl = XmlDomUtils.firstChildByLocalName(root, "chart") ?: return null

        // Chart title
        val autoTitleDeleted = XmlDomUtils.firstChildByLocalName(chartEl, "autoTitleDeleted")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: false
        val titleEl = XmlDomUtils.firstChildByLocalName(chartEl, "title")
        var chartTitle: String? = null
        var titleFontSz = 13.5f
        var titleBold = true
        var titleColor = theme.dk1
        if (!autoTitleDeleted && titleEl != null) {
            val txEl = XmlDomUtils.firstChildByLocalName(titleEl, "tx")
            val richEl = txEl?.let { XmlDomUtils.firstChildByLocalName(it, "rich") }
            if (richEl != null) {
                val txt = extractRichText(richEl)
                if (txt.isNotBlank()) {
                    chartTitle = txt
                    val style = extractTxPrStyle(richEl, resolveColorFn)
                        ?: XmlDomUtils.firstChildByLocalName(titleEl, "txPr")?.let { extractTxPrStyle(it, resolveColorFn) }
                    if (style != null) {
                        style.fontSizePt?.let { titleFontSz = it }
                        style.bold?.let { titleBold = it }
                        style.colorArgb?.let { titleColor = it }
                    }
                }
            } else {
                val vTxt = txEl?.let { XmlDomUtils.findAllByLocalName(it, "v") }
                    ?.joinToString(" ") { it.textContent.orEmpty() }?.trim().orEmpty()
                if (vTxt.isNotBlank()) chartTitle = vTxt
            }
        }

        // Legend
        val legendEl = XmlDomUtils.firstChildByLocalName(chartEl, "legend")
        val legendPos = if (legendEl == null) {
            ChartLegendPos.NONE
        } else {
            val posVal = XmlDomUtils.firstChildByLocalName(legendEl, "legendPos")
                ?.let { XmlDomUtils.attr(it, "val") } ?: "r"
            when (posVal) {
                "t" -> ChartLegendPos.TOP
                "b" -> ChartLegendPos.BOTTOM
                "l" -> ChartLegendPos.LEFT
                "tr" -> ChartLegendPos.TOP_RIGHT
                else -> ChartLegendPos.RIGHT
            }
        }
        val legendStyle = legendEl?.let { XmlDomUtils.firstChildByLocalName(it, "txPr") }
            ?.let { extractTxPrStyle(it, resolveColorFn) }
        val legendFontSize = legendStyle?.fontSizePt ?: 10.5f
        val legendColor = legendStyle?.colorArgb ?: theme.dk1

        // Plot Area
        val plotAreaEl = XmlDomUtils.firstChildByLocalName(chartEl, "plotArea") ?: return null
        val plotSpPr = XmlDomUtils.firstChildByLocalName(plotAreaEl, "spPr")
        val plotFill = parseSpPrFill(plotSpPr, resolveColorFn)
        val (plotBorderClr, _) = parseSpPrStroke(plotSpPr, resolveColorFn)

        // Axes
        val catAxEl = XmlDomUtils.firstChildByLocalName(plotAreaEl, "catAx")
            ?: XmlDomUtils.firstChildByLocalName(plotAreaEl, "dateAx")
            ?: XmlDomUtils.firstChildByLocalName(plotAreaEl, "serAx")
        val valAxEls = XmlDomUtils.childElementsByLocalName(plotAreaEl, "valAx")
        val valAxEl = valAxEls.firstOrNull()
        // For scatter charts (two valAx, no catAx): first valAx is X, second valAx is Y
        val effectiveCatAx = catAxEl ?: if (valAxEls.size >= 2) valAxEls[0] else null
        val effectiveValAx = if (catAxEl == null && valAxEls.size >= 2) valAxEls[1] else valAxEl

        val catAxis = parseAxis(effectiveCatAx, defaultVisible = true, theme = theme, resolveColorFn = resolveColorFn, isValueAxis = false)
        val valAxis = parseAxis(effectiveValAx, defaultVisible = true, theme = theme, resolveColorFn = resolveColorFn, isValueAxis = true)

        // Plot groups
        val plotGroups = mutableListOf<ChartPlotGroupSpec>()
        var globalSeriesCounter = 0

        for (child in XmlDomUtils.childElements(plotAreaEl)) {
            val tag = child.localName ?: child.nodeName.substringAfter(':')
            val (kind, is3D) = when (tag) {
                "barChart", "bar3DChart" -> {
                    val dir = XmlDomUtils.firstChildByLocalName(child, "barDir")
                        ?.let { XmlDomUtils.attr(it, "val") } ?: "col"
                    val k = if (dir == "bar") ChartPlotKind.BAR_HORIZONTAL else ChartPlotKind.BAR_VERTICAL
                    k to (tag == "bar3DChart")
                }
                "lineChart", "line3DChart", "stockChart" -> ChartPlotKind.LINE to (tag == "line3DChart")
                "areaChart", "area3DChart" -> ChartPlotKind.AREA to (tag == "area3DChart")
                "pieChart", "pie3DChart", "ofPieChart" -> ChartPlotKind.PIE to (tag == "pie3DChart")
                "doughnutChart" -> ChartPlotKind.DOUGHNUT to false
                "scatterChart", "bubbleChart" -> ChartPlotKind.SCATTER to false
                "radarChart" -> ChartPlotKind.RADAR to false
                else -> continue
            }

            val groupingStr = XmlDomUtils.firstChildByLocalName(child, "grouping")
                ?.let { XmlDomUtils.attr(it, "val") }
                ?: XmlDomUtils.firstChildByLocalName(child, "radarStyle")?.let { "standard" }
                ?: if (kind == ChartPlotKind.BAR_HORIZONTAL || kind == ChartPlotKind.BAR_VERTICAL) "clustered" else "standard"

            val grouping = when (groupingStr) {
                "stacked" -> ChartGrouping.STACKED
                "percentStacked" -> ChartGrouping.PERCENT_STACKED
                "clustered" -> ChartGrouping.CLUSTERED
                else -> ChartGrouping.STANDARD
            }

            val varyColors = XmlDomUtils.firstChildByLocalName(child, "varyColors")
                ?.let { XmlDomUtils.attr(it, "val") == "1" }
                ?: (kind == ChartPlotKind.PIE || kind == ChartPlotKind.DOUGHNUT)

            val gapWidth = XmlDomUtils.firstChildByLocalName(child, "gapWidth")
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() } ?: 150f
            val overlap = XmlDomUtils.firstChildByLocalName(child, "overlap")
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() }
                ?: if (grouping == ChartGrouping.STACKED || grouping == ChartGrouping.PERCENT_STACKED) 100f else 0f
            val holeSize = XmlDomUtils.firstChildByLocalName(child, "holeSize")
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() } ?: 50f
            val firstSliceAng = XmlDomUtils.firstChildByLocalName(child, "firstSliceAng")
                ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() } ?: 0f

            val groupDLbls = XmlDomUtils.firstChildByLocalName(child, "dLbls")
                ?.let { parseDLblsDefaults(it, null, resolveColorFn) }

            val serList = mutableListOf<ChartSeriesSpec>()
            for (serEl in XmlDomUtils.childElementsByLocalName(child, "ser")) {
                val paletteClr = defaultPalette[globalSeriesCounter % defaultPalette.size]
                globalSeriesCounter++

                val serName = XmlDomUtils.firstChildByLocalName(serEl, "tx")?.let { tx ->
                    parseStringSequence(tx, ::getEmbeddedWorkbook).joinToString(" ").trim()
                }.orEmpty()

                val serSpPr = XmlDomUtils.firstChildByLocalName(serEl, "spPr")
                val explicitFill = parseSpPrFill(serSpPr, resolveColorFn)
                val (explicitStroke, explicitStrokeW) = parseSpPrStroke(serSpPr, resolveColorFn)

                val fillClr = explicitFill ?: explicitStroke ?: paletteClr
                val strokeClr = explicitStroke ?: if (kind == ChartPlotKind.LINE || kind == ChartPlotKind.SCATTER || kind == ChartPlotKind.RADAR) fillClr else null

                val pointFills = mutableMapOf<Int, Int>()
                val pointStrokes = mutableMapOf<Int, Int>()
                val pointExplosions = mutableMapOf<Int, Float>()
                for (dPt in XmlDomUtils.childElementsByLocalName(serEl, "dPt")) {
                    val idx = XmlDomUtils.firstChildByLocalName(dPt, "idx")
                        ?.let { XmlDomUtils.attr(it, "val")?.toIntOrNull() } ?: continue
                    val ptSpPr = XmlDomUtils.firstChildByLocalName(dPt, "spPr")
                    parseSpPrFill(ptSpPr, resolveColorFn)?.let { pointFills[idx] = it }
                    parseSpPrStroke(ptSpPr, resolveColorFn).first?.let { pointStrokes[idx] = it }
                    XmlDomUtils.firstChildByLocalName(dPt, "explosion")
                        ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() }
                        ?.let { pointExplosions[idx] = it }
                }

                val serExplosion = XmlDomUtils.firstChildByLocalName(serEl, "explosion")
                    ?.let { XmlDomUtils.attr(it, "val")?.toFloatOrNull() } ?: 0f

                val catContainer = XmlDomUtils.firstChildByLocalName(serEl, "cat")
                    ?: XmlDomUtils.firstChildByLocalName(serEl, "xVal")
                val categories = catContainer?.let { parseStringSequence(it, ::getEmbeddedWorkbook) }.orEmpty()

                val xValues = if (kind == ChartPlotKind.SCATTER) {
                    XmlDomUtils.firstChildByLocalName(serEl, "xVal")
                        ?.let { parseNumericSequence(it, ::getEmbeddedWorkbook).first }.orEmpty()
                } else emptyList()

                val valContainer = XmlDomUtils.firstChildByLocalName(serEl, "val")
                    ?: XmlDomUtils.firstChildByLocalName(serEl, "yVal")
                val (values, valNumFmt) = valContainer?.let { parseNumericSequence(it, ::getEmbeddedWorkbook) }
                    ?: (emptyList<Double>() to null)

                val serDLblsEl = XmlDomUtils.firstChildByLocalName(serEl, "dLbls")
                val serDefaultDLbls = if (serDLblsEl != null) {
                    parseDLblsDefaults(serDLblsEl, groupDLbls, resolveColorFn)
                } else groupDLbls

                val pointDLbls = mutableMapOf<Int, ChartDataLabelSpec>()
                if (serDLblsEl != null) {
                    for (dLbl in XmlDomUtils.childElementsByLocalName(serDLblsEl, "dLbl")) {
                        val idx = XmlDomUtils.firstChildByLocalName(dLbl, "idx")
                            ?.let { XmlDomUtils.attr(it, "val")?.toIntOrNull() } ?: continue
                        pointDLbls[idx] = parsePointDLbl(dLbl, serDefaultDLbls, resolveColorFn)
                    }
                }

                val markerEl = XmlDomUtils.firstChildByLocalName(serEl, "marker")
                val markerSym = markerEl?.let { XmlDomUtils.firstChildByLocalName(it, "symbol") }
                    ?.let { XmlDomUtils.attr(it, "val") }
                val showMarkers = markerSym != "none"
                val smooth = XmlDomUtils.firstChildByLocalName(serEl, "smooth")
                    ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: false

                if (values.isNotEmpty() || categories.isNotEmpty()) {
                    serList.add(
                        ChartSeriesSpec(
                            name = serName,
                            categories = categories,
                            values = values,
                            xValues = xValues,
                            fillColorArgb = fillClr,
                            hasExplicitSeriesFill = explicitFill != null,
                            strokeColorArgb = strokeClr,
                            strokeWidthPt = explicitStrokeW ?: if (kind == ChartPlotKind.LINE) 2.2f else 1.0f,
                            pointFillOverrides = pointFills,
                            pointStrokeOverrides = pointStrokes,
                            pointExplosionsPct = pointExplosions,
                            seriesExplosionPct = serExplosion,
                            defaultDataLabels = serDefaultDLbls,
                            pointDataLabels = pointDLbls,
                            valueNumFmt = valNumFmt,
                            smoothLine = smooth,
                            showMarkers = showMarkers
                        )
                    )
                }
            }

            plotGroups.add(
                ChartPlotGroupSpec(
                    kind = kind,
                    grouping = grouping,
                    varyColors = varyColors,
                    gapWidthPct = gapWidth,
                    overlapPct = overlap,
                    holeSizePct = holeSize,
                    firstSliceAngleDeg = firstSliceAng,
                    is3D = is3D,
                    series = serList,
                    groupDataLabels = groupDLbls,
                    paletteColors = defaultPalette
                )
            )
        }

        return ChartSpec(
            title = chartTitle,
            titleFontSizePt = titleFontSz,
            titleBold = titleBold,
            titleColorArgb = titleColor,
            backgroundFillArgb = bgFill,
            borderColorArgb = borderClr,
            borderWidthPt = borderW ?: 0.75f,
            roundedCorners = roundedCorners,
            plotAreaFillArgb = plotFill,
            plotAreaBorderArgb = plotBorderClr,
            legendPos = legendPos,
            legendFontSizePt = legendFontSize,
            legendColorArgb = legendColor,
            catAxis = catAxis,
            valAxis = valAxis,
            plotGroups = plotGroups
        )
    }

    private fun buildThemeSeriesPalette(theme: ThemePalette): List<Int> = listOf(
        theme.accent1,
        theme.accent2,
        theme.accent3,
        theme.accent4,
        theme.accent5,
        theme.accent6,
        blendColor(theme.accent1, Color.WHITE, 0.32f),
        blendColor(theme.accent2, Color.WHITE, 0.32f),
        blendColor(theme.accent3, Color.WHITE, 0.32f),
        blendColor(theme.accent4, Color.WHITE, 0.32f)
    )

    private fun blendColor(c1: Int, c2: Int, ratio2: Float): Int {
        val r1 = 1f - ratio2
        val r = (Color.red(c1) * r1 + Color.red(c2) * ratio2).roundToInt().coerceIn(0, 255)
        val g = (Color.green(c1) * r1 + Color.green(c2) * ratio2).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(c1) * r1 + Color.blue(c2) * ratio2).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun loadColorStylePalette(
        pkg: OoxmlPackage,
        chartRels: Map<String, String>,
        resolveColorFn: (Element) -> Int?
    ): List<Int> {
        val colorsPath = chartRels.values.firstOrNull { it.contains("colors") && it.endsWith(".xml") } ?: return emptyList()
        val bytes = pkg.getBytes(colorsPath) ?: return emptyList()
        return try {
            val doc = XmlDomUtils.parse(bytes)
            val list = mutableListOf<Int>()
            for (child in XmlDomUtils.childElements(doc.documentElement)) {
                // Wrap child inside temporary parent-like lookup or resolve child directly if it's srgbClr/schemeClr
                resolveDirectColorNode(child, doc.documentElement, resolveColorFn)?.let { list.add(it) }
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun resolveDirectColorNode(node: Element, parentWrapper: Element, resolveColorFn: (Element) -> Int?): Int? {
        val local = node.localName ?: node.nodeName.substringAfter(':')
        if (local == "srgbClr" || local == "schemeClr" || local == "sysClr") {
            val doc = node.ownerDocument
            val tmp = doc.createElement("solidFill")
            tmp.appendChild(node.cloneNode(true))
            return resolveColorFn(tmp)
        }
        return resolveColorFn(parentWrapper)
    }

    private fun parsePartRels(pkg: OoxmlPackage, relsPath: String, basePrefix: String): Map<String, String> {
        val bytes = pkg.getBytes(relsPath) ?: return emptyMap()
        return try {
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
            map
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun parseSpPrFill(spPr: Element?, resolveColorFn: (Element) -> Int?): Int? {
        if (spPr == null) return null
        if (XmlDomUtils.firstChildByLocalName(spPr, "noFill") != null) return null
        XmlDomUtils.firstChildByLocalName(spPr, "solidFill")?.let { sf ->
            return resolveColorFn(sf)
        }
        XmlDomUtils.firstChildByLocalName(spPr, "gradFill")?.let { gf ->
            val gs = XmlDomUtils.firstChildByLocalName(gf, "gsLst")
                ?.let { XmlDomUtils.firstChildByLocalName(it, "gs") }
            if (gs != null) return resolveColorFn(gs)
        }
        return null
    }

    private fun parseSpPrStroke(spPr: Element?, resolveColorFn: (Element) -> Int?): Pair<Int?, Float?> {
        if (spPr == null) return null to null
        val ln = XmlDomUtils.firstChildByLocalName(spPr, "ln") ?: return null to null
        if (XmlDomUtils.firstChildByLocalName(ln, "noFill") != null) return null to null
        val wPt = XmlDomUtils.attr(ln, "w")?.toLongOrNull()?.let { UnitConv.emuToPt(it).toFloat() }
        val clr = XmlDomUtils.firstChildByLocalName(ln, "solidFill")?.let { resolveColorFn(it) }
        return clr to wPt
    }

    private data class TxStyleExtract(
        val fontSizePt: Float? = null,
        val bold: Boolean? = null,
        val colorArgb: Int? = null
    )

    private fun extractTxPrStyle(txRoot: Element, resolveColorFn: (Element) -> Int?): TxStyleExtract? {
        var sz: Float? = null
        var bold: Boolean? = null
        var clr: Int? = null
        for (p in XmlDomUtils.childElementsByLocalName(txRoot, "p")) {
            val defRPr = XmlDomUtils.firstChildByLocalName(p, "pPr")
                ?.let { XmlDomUtils.firstChildByLocalName(it, "defRPr") }
            val rPr = XmlDomUtils.firstChildByLocalName(p, "r")
                ?.let { XmlDomUtils.firstChildByLocalName(it, "rPr") }
                ?: XmlDomUtils.firstChildByLocalName(p, "fld")
                    ?.let { XmlDomUtils.firstChildByLocalName(it, "rPr") }

            val candSz = rPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull()?.div(100f) }
                ?: defRPr?.let { XmlDomUtils.attr(it, "sz")?.toFloatOrNull()?.div(100f) }
            val candBold = rPr?.let { XmlDomUtils.attr(it, "b")?.let { b -> b == "1" } }
                ?: defRPr?.let { XmlDomUtils.attr(it, "b")?.let { b -> b == "1" } }
            val candClr = rPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let(resolveColorFn)
                ?: defRPr?.let { XmlDomUtils.firstChildByLocalName(it, "solidFill") }?.let(resolveColorFn)

            if (sz == null && candSz != null) sz = candSz
            if (bold == null && candBold != null) bold = candBold
            if (clr == null && candClr != null) clr = candClr
        }
        return if (sz != null || bold != null || clr != null) TxStyleExtract(sz, bold, clr) else null
    }

    private fun extractRichText(richEl: Element): String {
        return XmlDomUtils.childElementsByLocalName(richEl, "p").mapNotNull { p ->
            val sb = StringBuilder()
            for (ch in XmlDomUtils.childElements(p)) {
                when (ch.localName ?: ch.nodeName.substringAfter(':')) {
                    "r", "fld" -> sb.append(XmlDomUtils.firstChildByLocalName(ch, "t")?.textContent.orEmpty())
                    "br" -> sb.append('\n')
                }
            }
            sb.toString().takeIf { it.isNotEmpty() }
        }.joinToString("\n").trim()
    }

    private fun parseAxis(
        axEl: Element?,
        defaultVisible: Boolean,
        theme: ThemePalette,
        resolveColorFn: (Element) -> Int?,
        isValueAxis: Boolean
    ): ChartAxisSpec {
        if (axEl == null) {
            return ChartAxisSpec(visible = defaultVisible, labelColorArgb = theme.dk1)
        }
        val deleted = XmlDomUtils.firstChildByLocalName(axEl, "delete")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: false
        val tickLblPos = XmlDomUtils.firstChildByLocalName(axEl, "tickLblPos")
            ?.let { XmlDomUtils.attr(it, "val") }
        val visible = !deleted && tickLblPos != "none"

        val scaling = XmlDomUtils.firstChildByLocalName(axEl, "scaling")
        val reversed = scaling?.let { XmlDomUtils.firstChildByLocalName(it, "orientation") }
            ?.let { XmlDomUtils.attr(it, "val") == "maxMin" } ?: false
        val minVal = scaling?.let { XmlDomUtils.firstChildByLocalName(it, "min") }
            ?.let { XmlDomUtils.attr(it, "val")?.toDoubleOrNull() }
        val maxVal = scaling?.let { XmlDomUtils.firstChildByLocalName(it, "max") }
            ?.let { XmlDomUtils.attr(it, "val")?.toDoubleOrNull() }
        val majorUnit = XmlDomUtils.firstChildByLocalName(axEl, "majorUnit")
            ?.let { XmlDomUtils.attr(it, "val")?.toDoubleOrNull() }

        val pos = XmlDomUtils.firstChildByLocalName(axEl, "axPos")
            ?.let { XmlDomUtils.attr(it, "val") } ?: if (isValueAxis) "l" else "b"

        val axSpPr = XmlDomUtils.firstChildByLocalName(axEl, "spPr")
        val axLn = axSpPr?.let { XmlDomUtils.firstChildByLocalName(it, "ln") }
        val hasExplicitNoLine = axLn != null && XmlDomUtils.firstChildByLocalName(axLn, "noFill") != null
        val (parsedLineClr, parsedLineW) = parseSpPrStroke(axSpPr, resolveColorFn)
        val lineClr = when {
            hasExplicitNoLine -> null
            parsedLineClr != null -> parsedLineClr
            visible -> 0xFF94A3B8.toInt()
            else -> null
        }

        val majorTick = XmlDomUtils.firstChildByLocalName(axEl, "majorTickMark")
            ?.let { XmlDomUtils.attr(it, "val") }
        val majorTickOut = majorTick == "out" || majorTick == "cross"

        val gridEl = XmlDomUtils.firstChildByLocalName(axEl, "majorGridlines")
        val gridSpPr = gridEl?.let { XmlDomUtils.firstChildByLocalName(it, "spPr") }
        val gridNoFill = gridSpPr?.let { XmlDomUtils.firstChildByLocalName(it, "ln") }
            ?.let { XmlDomUtils.firstChildByLocalName(it, "noFill") != null } ?: false
        val showGrid = visible && gridEl != null && !gridNoFill
        val gridClr = parseSpPrStroke(gridSpPr, resolveColorFn).first ?: 0xFFE2E8F0.toInt()

        val txStyle = XmlDomUtils.firstChildByLocalName(axEl, "txPr")
            ?.let { extractTxPrStyle(it, resolveColorFn) }
        val numFmt = XmlDomUtils.firstChildByLocalName(axEl, "numFmt")
            ?.let { XmlDomUtils.attr(it, "formatCode") } ?: "General"

        val axTitle = XmlDomUtils.firstChildByLocalName(axEl, "title")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "tx") }
            ?.let { tx ->
                XmlDomUtils.firstChildByLocalName(tx, "rich")?.let { extractRichText(it) }
                    ?: XmlDomUtils.findAllByLocalName(tx, "v").joinToString(" ") { it.textContent.orEmpty() }.trim()
            }?.takeIf { it.isNotBlank() }

        return ChartAxisSpec(
            visible = visible,
            reversed = reversed,
            minVal = minVal,
            maxVal = maxVal,
            majorUnit = majorUnit,
            position = pos,
            lineColorArgb = lineClr,
            lineWidthPt = parsedLineW ?: 0.8f,
            majorTickOut = majorTickOut,
            showMajorGridlines = showGrid,
            gridlineColorArgb = gridClr,
            labelFontSizePt = txStyle?.fontSizePt ?: 10.5f,
            labelBold = txStyle?.bold ?: false,
            labelColorArgb = txStyle?.colorArgb ?: theme.dk1,
            numFmt = numFmt,
            title = axTitle
        )
    }

    private fun parseDLblPos(el: Element): ChartDataLabelPos? {
        val raw = XmlDomUtils.firstChildByLocalName(el, "dLblPos")
            ?.let { XmlDomUtils.attr(it, "val") } ?: return null
        return when (raw) {
            "ctr" -> ChartDataLabelPos.CENTER
            "inEnd" -> ChartDataLabelPos.INSIDE_END
            "inBase" -> ChartDataLabelPos.INSIDE_BASE
            "outEnd", "t", "r", "bestFit" -> ChartDataLabelPos.OUTSIDE_END
            else -> ChartDataLabelPos.AUTO
        }
    }

    private fun parseDLblsDefaults(
        dLblsEl: Element,
        fallback: ChartDataLabelSpec?,
        resolveColorFn: (Element) -> Int?
    ): ChartDataLabelSpec {
        val deleted = XmlDomUtils.firstChildByLocalName(dLblsEl, "delete")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: false
        val showVal = XmlDomUtils.firstChildByLocalName(dLblsEl, "showVal")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: fallback?.showVal ?: false
        val showCat = XmlDomUtils.firstChildByLocalName(dLblsEl, "showCatName")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: fallback?.showCatName ?: false
        val showSer = XmlDomUtils.firstChildByLocalName(dLblsEl, "showSerName")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: fallback?.showSerName ?: false
        val showPct = XmlDomUtils.firstChildByLocalName(dLblsEl, "showPercent")
            ?.let { XmlDomUtils.attr(it, "val") == "1" } ?: fallback?.showPercent ?: false
        val numFmt = XmlDomUtils.firstChildByLocalName(dLblsEl, "numFmt")
            ?.let { XmlDomUtils.attr(it, "formatCode") } ?: fallback?.numFmt
        val txStyle = XmlDomUtils.firstChildByLocalName(dLblsEl, "txPr")
            ?.let { extractTxPrStyle(it, resolveColorFn) }
        val spPr = XmlDomUtils.firstChildByLocalName(dLblsEl, "spPr")
        val fill = parseSpPrFill(spPr, resolveColorFn) ?: fallback?.fillColorArgb
        val stroke = parseSpPrStroke(spPr, resolveColorFn).first ?: fallback?.strokeColorArgb
        val pos = parseDLblPos(dLblsEl) ?: fallback?.pos ?: ChartDataLabelPos.AUTO

        return ChartDataLabelSpec(
            showVal = showVal,
            showCatName = showCat,
            showSerName = showSer,
            showPercent = showPct,
            numFmt = numFmt,
            fontSizePt = txStyle?.fontSizePt ?: fallback?.fontSizePt,
            bold = txStyle?.bold ?: fallback?.bold,
            colorArgb = txStyle?.colorArgb ?: fallback?.colorArgb,
            fillColorArgb = fill,
            strokeColorArgb = stroke,
            pos = pos,
            deleted = deleted
        )
    }

    private fun parsePointDLbl(
        dLblEl: Element,
        fallback: ChartDataLabelSpec?,
        resolveColorFn: (Element) -> Int?
    ): ChartDataLabelSpec {
        val base = parseDLblsDefaults(dLblEl, fallback, resolveColorFn)
        val rich = XmlDomUtils.firstChildByLocalName(dLblEl, "tx")
            ?.let { XmlDomUtils.firstChildByLocalName(it, "rich") }
        val richText = rich?.let { extractRichText(it) }?.takeIf { it.isNotBlank() }
        val richStyle = rich?.let { extractTxPrStyle(it, resolveColorFn) }
        return base.copy(
            customText = richText,
            fontSizePt = richStyle?.fontSizePt ?: base.fontSizePt,
            bold = richStyle?.bold ?: base.bold,
            colorArgb = richStyle?.colorArgb ?: base.colorArgb
        )
    }

    private fun parseStringSequence(
        container: Element,
        workbookProvider: () -> WorkbookModel?
    ): List<String> {
        XmlDomUtils.firstChildByLocalName(container, "v")?.textContent?.let {
            return listOf(it)
        }
        val strCache = XmlDomUtils.findAllByLocalName(container, "strCache").firstOrNull()
            ?: XmlDomUtils.findAllByLocalName(container, "strLit").firstOrNull()
        if (strCache != null) {
            return extractIndexedPoints(strCache)
        }
        val multiCache = XmlDomUtils.findAllByLocalName(container, "multiLvlStrCache").firstOrNull()
        if (multiCache != null) {
            val lvls = XmlDomUtils.childElementsByLocalName(multiCache, "lvl")
            if (lvls.isNotEmpty()) {
                val leaf = extractIndexedPoints(lvls.first())
                if (lvls.size == 1) return leaf
                val upper = extractIndexedPoints(lvls.last())
                return leaf.mapIndexed { idx, s ->
                    val u = upper.getOrNull(idx).orEmpty()
                    if (u.isNotBlank() && u != s) "$u - $s" else s
                }
            }
        }
        val numCache = XmlDomUtils.findAllByLocalName(container, "numCache").firstOrNull()
            ?: XmlDomUtils.findAllByLocalName(container, "numLit").firstOrNull()
        if (numCache != null) {
            val fmt = XmlDomUtils.firstChildByLocalName(numCache, "formatCode")?.textContent ?: "General"
            return extractIndexedPoints(numCache).map { raw ->
                raw.toDoubleOrNull()?.let { formatChartNumber(it, fmt) } ?: raw
            }
        }
        val fText = XmlDomUtils.findAllByLocalName(container, "f").firstOrNull()?.textContent?.trim()
        if (!fText.isNullOrBlank()) {
            resolveCellsFromWorkbook(fText, workbookProvider())?.let { cells ->
                return cells.map { it.first }
            }
        }
        return emptyList()
    }

    private fun parseNumericSequence(
        container: Element,
        workbookProvider: () -> WorkbookModel?
    ): Pair<List<Double>, String?> {
        val numCache = XmlDomUtils.findAllByLocalName(container, "numCache").firstOrNull()
            ?: XmlDomUtils.findAllByLocalName(container, "numLit").firstOrNull()
        if (numCache != null) {
            val fmt = XmlDomUtils.firstChildByLocalName(numCache, "formatCode")?.textContent?.trim()
            val pts = extractIndexedPoints(numCache).map { it.trim().toDoubleOrNull() ?: 0.0 }
            return pts to fmt
        }
        val fText = XmlDomUtils.findAllByLocalName(container, "f").firstOrNull()?.textContent?.trim()
        if (!fText.isNullOrBlank()) {
            resolveCellsFromWorkbook(fText, workbookProvider())?.let { cells ->
                return cells.map { it.second } to null
            }
        }
        return emptyList<Double>() to null
    }

    private fun extractIndexedPoints(cacheEl: Element): List<String> {
        val declaredCount = XmlDomUtils.firstChildByLocalName(cacheEl, "ptCount")
            ?.let { XmlDomUtils.attr(it, "val")?.toIntOrNull() } ?: 0
        val map = mutableMapOf<Int, String>()
        var maxIdx = -1
        for (pt in XmlDomUtils.childElementsByLocalName(cacheEl, "pt")) {
            val idx = XmlDomUtils.attr(pt, "idx")?.toIntOrNull() ?: (maxIdx + 1)
            val v = XmlDomUtils.firstChildByLocalName(pt, "v")?.textContent.orEmpty()
            map[idx] = v
            if (idx > maxIdx) maxIdx = idx
        }
        val count = max(declaredCount, maxIdx + 1)
        if (count <= 0) return emptyList()
        return List(count) { i -> map[i].orEmpty() }
    }

    private fun resolveCellsFromWorkbook(ref: String, wb: WorkbookModel?): List<Pair<String, Double>>? {
        if (wb == null) return null
        val bang = ref.lastIndexOf('!')
        val sheetName = if (bang > 0) ref.substring(0, bang).trim().removeSurrounding("'") else ""
        val rangePart = (if (bang >= 0) ref.substring(bang + 1) else ref).replace("$", "").trim()
        val sheet = wb.sheets.firstOrNull { it.name.equals(sheetName, ignoreCase = true) }
            ?: wb.sheets.firstOrNull() ?: return null
        val parts = rangePart.split(':')
        val start = parseA1(parts[0]) ?: return null
        val end = if (parts.size >= 2) (parseA1(parts[1]) ?: start) else start
        val out = mutableListOf<Pair<String, Double>>()
        for (r in min(start.row, end.row)..max(start.row, end.row)) {
            for (c in min(start.col, end.col)..max(start.col, end.col)) {
                val cell = sheet.cells[CellCoord(r, c)]
                val ev = cell?.evaluated ?: CellValue.Empty
                val num = when (ev) {
                    is CellValue.NumberVal -> ev.value
                    is CellValue.TextVal -> ev.value.toDoubleOrNull() ?: 0.0
                    else -> 0.0
                }
                val str = when (ev) {
                    is CellValue.TextVal -> ev.value
                    is CellValue.NumberVal -> NumberFormatEngine.formatNumber(ev.value, cell?.style?.numberFormat ?: "General")
                    is CellValue.BoolVal -> ev.value.toString()
                    else -> ""
                }
                out.add(str to num)
            }
        }
        return out
    }

    private fun parseA1(cellRef: String): CellCoord? {
        val m = Regex("^([A-Za-z]+)(\\d+)$").matchEntire(cellRef.trim()) ?: return null
        var col = 0
        for (ch in m.groupValues[1].uppercase()) {
            col = col * 26 + (ch.code - 'A'.code + 1)
        }
        val row = (m.groupValues[2].toIntOrNull() ?: return null) - 1
        return CellCoord(row.coerceAtLeast(0), (col - 1).coerceAtLeast(0))
    }

    fun formatChartNumber(value: Double, formatCode: String?): String {
        val fmt = formatCode?.trim().orEmpty()
        if (fmt.isNotEmpty() && fmt.contains(';')) {
            val sections = fmt.split(';')
            if (abs(value) < 1e-9 && sections.size >= 3) {
                val zeroSec = sections[2].trim()
                if (zeroSec.isEmpty()) return ""
                return formatSingleSection(0.0, zeroSec)
            }
            if (value < 0 && sections.size >= 2) {
                return "-" + formatSingleSection(abs(value), sections[1].replace("-", "").trim())
            }
            return formatSingleSection(value, sections[0].trim())
        }
        return formatSingleSection(value, fmt)
    }

    private fun formatSingleSection(value: Double, section: String): String {
        if (section.isEmpty() || section.equals("General", ignoreCase = true) || section.equals("Standard", ignoreCase = true)) {
            val roundedLong = value.roundToInt().toDouble()
            return if (abs(value - value.toLong().toDouble()) < 1e-7) {
                value.toLong().toString()
            } else if (abs(value - roundedLong) < 1e-6) {
                value.roundToInt().toString()
            } else {
                "%.2f".format(value).trimEnd('0').trimEnd('.')
            }
        }
        return NumberFormatEngine.formatNumber(value, section)
    }
}

/**
 * Pure `android.graphics.Canvas` vector renderer for OOXML Presentation charts.
 */
object SlideChartRenderer {

    private data class LegendEntry(val label: String, val colorArgb: Int)

    fun drawChart(
        canvas: Canvas,
        chart: ChartSpec,
        x: Float,
        y: Float,
        w: Float,
        h: Float
    ) {
        if (w <= 8f || h <= 8f) return
        canvas.save()
        canvas.clipRect(x, y, x + w, y + h)

        val cornerR = if (chart.roundedCorners) 6f else 0f
        if (chart.backgroundFillArgb != null) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = chart.backgroundFillArgb
                style = Paint.Style.FILL
            }
            if (cornerR > 0f) {
                canvas.drawRoundRect(RectF(x, y, x + w, y + h), cornerR, cornerR, bgPaint)
            } else {
                canvas.drawRect(x, y, x + w, y + h, bgPaint)
            }
        }
        if (chart.borderColorArgb != null && chart.borderWidthPt > 0f) {
            val bPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = chart.borderColorArgb
                style = Paint.Style.STROKE
                strokeWidth = chart.borderWidthPt
            }
            if (cornerR > 0f) {
                canvas.drawRoundRect(RectF(x, y, x + w, y + h), cornerR, cornerR, bPaint)
            } else {
                canvas.drawRect(x, y, x + w, y + h, bPaint)
            }
        }

        val nonEmptyGroups = chart.plotGroups.filter { grp -> grp.series.any { it.values.isNotEmpty() } }
        if (nonEmptyGroups.isEmpty()) {
            canvas.restore()
            return
        }

        var contentLeft = x + 4f
        var contentTop = y + 4f
        var contentRight = x + w - 4f
        var contentBottom = y + h - 4f

        // 1. Chart Title
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (!chart.title.isNullOrBlank()) {
            SlideTypography.configurePaint(
                textPaint,
                fontSizePt = chart.titleFontSizePt,
                bold = chart.titleBold,
                colorArgb = chart.titleColorArgb
            )
            val titleLines = wrapText(chart.title, textPaint, (contentRight - contentLeft - 8f).coerceAtLeast(30f), maxLines = 2)
            val lineH = chart.titleFontSizePt * 1.22f
            textPaint.textAlign = Paint.Align.CENTER
            for (line in titleLines) {
                canvas.drawText(line, (contentLeft + contentRight) * 0.5f, contentTop + chart.titleFontSizePt, textPaint)
                contentTop += lineH
            }
            textPaint.textAlign = Paint.Align.LEFT
            contentTop += 4f
        }

        // 2. Legend
        val legendEntries = buildLegendEntries(nonEmptyGroups)
        if (chart.legendPos != ChartLegendPos.NONE && legendEntries.isNotEmpty()) {
            SlideTypography.configurePaint(
                textPaint,
                fontSizePt = chart.legendFontSizePt,
                bold = false,
                colorArgb = chart.legendColorArgb
            )
            when (chart.legendPos) {
                ChartLegendPos.TOP -> {
                    val consumedH = drawHorizontalLegend(
                        canvas, legendEntries, textPaint, chart.legendFontSizePt,
                        contentLeft, contentTop, contentRight - contentLeft, alignBottom = false
                    )
                    contentTop += consumedH + 5f
                }
                ChartLegendPos.BOTTOM -> {
                    val consumedH = drawHorizontalLegend(
                        canvas, legendEntries, textPaint, chart.legendFontSizePt,
                        contentLeft, contentBottom, contentRight - contentLeft, alignBottom = true
                    )
                    contentBottom -= (consumedH + 5f)
                }
                ChartLegendPos.RIGHT, ChartLegendPos.TOP_RIGHT -> {
                    val maxItemW = legendEntries.maxOf { textPaint.measureText(it.label) + chart.legendFontSizePt + 10f }
                    val colW = maxItemW.coerceAtMost((contentRight - contentLeft) * 0.34f)
                    drawVerticalLegend(
                        canvas, legendEntries, textPaint, chart.legendFontSizePt,
                        contentRight - colW + 4f, contentTop, colW, contentBottom - contentTop,
                        topAligned = chart.legendPos == ChartLegendPos.TOP_RIGHT
                    )
                    contentRight -= (colW + 4f)
                }
                ChartLegendPos.LEFT -> {
                    val maxItemW = legendEntries.maxOf { textPaint.measureText(it.label) + chart.legendFontSizePt + 10f }
                    val colW = maxItemW.coerceAtMost((contentRight - contentLeft) * 0.34f)
                    drawVerticalLegend(
                        canvas, legendEntries, textPaint, chart.legendFontSizePt,
                        contentLeft, contentTop, colW, contentBottom - contentTop,
                        topAligned = false
                    )
                    contentLeft += colW + 6f
                }
                ChartLegendPos.NONE -> {}
            }
        }

        if (contentRight - contentLeft < 16f || contentBottom - contentTop < 16f) {
            canvas.restore()
            return
        }

        // 3. Dispatch plot renderer
        val primary = nonEmptyGroups.first()
        when (primary.kind) {
            ChartPlotKind.PIE, ChartPlotKind.DOUGHNUT -> {
                drawPieOrDoughnut(canvas, chart, primary, contentLeft, contentTop, contentRight, contentBottom)
            }
            ChartPlotKind.BAR_HORIZONTAL -> {
                drawHorizontalBarPlot(canvas, chart, nonEmptyGroups, contentLeft, contentTop, contentRight, contentBottom)
            }
            else -> {
                drawCartesianVerticalPlot(canvas, chart, nonEmptyGroups, contentLeft, contentTop, contentRight, contentBottom)
            }
        }

        canvas.restore()
    }

    private fun buildLegendEntries(groups: List<ChartPlotGroupSpec>): List<LegendEntry> {
        val first = groups.first()
        if (first.kind == ChartPlotKind.PIE || first.kind == ChartPlotKind.DOUGHNUT) {
            val ser = first.series.firstOrNull() ?: return emptyList()
            return ser.values.indices.map { idx ->
                val cat = ser.categories.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Slice ${idx + 1}"
                val clr = resolvePointColor(first, ser, idx)
                LegendEntry(cat, clr)
            }
        }
        val out = mutableListOf<LegendEntry>()
        for (grp in groups) {
            for (ser in grp.series) {
                val label = ser.name.ifBlank { "Series ${out.size + 1}" }
                out.add(LegendEntry(label, ser.fillColorArgb))
            }
        }
        return out
    }

    private fun resolvePointColor(group: ChartPlotGroupSpec, ser: ChartSeriesSpec, ptIdx: Int): Int {
        ser.pointFillOverrides[ptIdx]?.let { return it }
        if (group.kind == ChartPlotKind.PIE || group.kind == ChartPlotKind.DOUGHNUT) {
            if (group.paletteColors.isNotEmpty()) {
                return group.paletteColors[ptIdx % group.paletteColors.size]
            }
        }
        if (group.varyColors && group.series.size == 1 && !ser.hasExplicitSeriesFill && group.paletteColors.isNotEmpty()) {
            return group.paletteColors[ptIdx % group.paletteColors.size]
        }
        return ser.fillColorArgb
    }

    private fun drawHorizontalLegend(
        canvas: Canvas,
        entries: List<LegendEntry>,
        textPaint: Paint,
        fontSizePt: Float,
        x: Float,
        anchorY: Float,
        availW: Float,
        alignBottom: Boolean
    ): Float {
        val swatch = (fontSizePt * 0.68f).coerceIn(6f, 10f)
        val itemGap = 13f
        val swatchTextGap = 4.5f
        val rowH = fontSizePt * 1.32f

        val rows = mutableListOf<List<Pair<LegendEntry, Float>>>()
        var curRow = mutableListOf<Pair<LegendEntry, Float>>()
        var curW = 0f
        for (e in entries) {
            val iw = swatch + swatchTextGap + textPaint.measureText(e.label)
            if (curRow.isNotEmpty() && curW + itemGap + iw > availW && rows.size < 2) {
                rows.add(curRow)
                curRow = mutableListOf()
                curW = 0f
            }
            if (curRow.isNotEmpty()) curW += itemGap
            curRow.add(e to iw)
            curW += iw
        }
        if (curRow.isNotEmpty()) rows.add(curRow)

        val totalH = rows.size * rowH
        val startY = if (alignBottom) anchorY - totalH else anchorY
        val swPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        textPaint.textAlign = Paint.Align.LEFT

        rows.forEachIndexed { rIdx, row ->
            val rowTotalW = row.sumOf { it.second.toDouble() }.toFloat() + itemGap * (row.size - 1).coerceAtLeast(0)
            var cx = x + ((availW - rowTotalW).coerceAtLeast(0f)) * 0.5f
            val baselineY = startY + rIdx * rowH + fontSizePt * 0.95f
            for ((entry, iw) in row) {
                swPaint.color = entry.colorArgb
                val sy = baselineY - swatch * 0.88f
                canvas.drawRect(cx, sy, cx + swatch, sy + swatch, swPaint)
                val maxLblW = (availW - swatch - swatchTextGap).coerceAtLeast(24f)
                val lbl = ellipsize(entry.label, textPaint, maxLblW)
                canvas.drawText(lbl, cx + swatch + swatchTextGap, baselineY, textPaint)
                cx += iw + itemGap
            }
        }
        return totalH
    }

    private fun drawVerticalLegend(
        canvas: Canvas,
        entries: List<LegendEntry>,
        textPaint: Paint,
        fontSizePt: Float,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        topAligned: Boolean
    ) {
        val swatch = (fontSizePt * 0.68f).coerceIn(6f, 9.5f)
        val rowH = fontSizePt * 1.4f
        val maxItems = (h / rowH).toInt().coerceAtLeast(1)
        val shown = entries.take(maxItems)
        val totalH = shown.size * rowH
        var cy = if (topAligned) y + 2f else y + ((h - totalH).coerceAtLeast(0f)) * 0.5f
        val swPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        textPaint.textAlign = Paint.Align.LEFT
        for (entry in shown) {
            val baselineY = cy + fontSizePt * 0.95f
            swPaint.color = entry.colorArgb
            val sy = baselineY - swatch * 0.88f
            canvas.drawRect(x, sy, x + swatch, sy + swatch, swPaint)
            val lbl = ellipsize(entry.label, textPaint, (w - swatch - 6f).coerceAtLeast(16f))
            canvas.drawText(lbl, x + swatch + 4.5f, baselineY, textPaint)
            cy += rowH
        }
    }

    // =========================================================================
    // Horizontal Bar Plot (clustered, stacked, percentStacked)
    // =========================================================================
    private fun drawHorizontalBarPlot(
        canvas: Canvas,
        chart: ChartSpec,
        groups: List<ChartPlotGroupSpec>,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        val barGroup = groups.first { it.kind == ChartPlotKind.BAR_HORIZONTAL }
        val seriesList = barGroup.series
        if (seriesList.isEmpty()) return

        val catCount = seriesList.maxOf { max(it.values.size, it.categories.size) }
        if (catCount <= 0) return

        val rawCategories = List(catCount) { idx ->
            seriesList.firstNotNullOfOrNull { it.categories.getOrNull(idx)?.takeIf { s -> s.isNotBlank() } }
                ?: (idx + 1).toString()
        }

        // In OOXML barDir="bar": default minMax places index 0 at BOTTOM; maxMin (reversed=true) places index 0 at TOP!
        val orderedIndices = if (chart.catAxis.reversed) {
            (0 until catCount).toList()
        } else {
            (catCount - 1 downTo 0).toList()
        }

        val catPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        SlideTypography.configurePaint(
            catPaint,
            fontSizePt = chart.catAxis.labelFontSizePt,
            bold = chart.catAxis.labelBold,
            colorArgb = chart.catAxis.labelColorArgb
        )

        val availW = right - left
        val maxCatLabelAreaW = availW * 0.45f
        val catLabelColW = if (chart.catAxis.visible) {
            val widest = rawCategories.maxOfOrNull { catPaint.measureText(it) } ?: 0f
            (widest + 6f).coerceIn(24f, maxCatLabelAreaW)
        } else 0f

        val tickPad = if (chart.catAxis.visible && chart.catAxis.majorTickOut) 4.5f else 2f
        val plotLeft = left + catLabelColW + tickPad

        // Value axis space at bottom/top if visible
        val valAxOnTop = chart.valAxis.position == "t"
        val valAxisReserveH = if (chart.valAxis.visible) (chart.valAxis.labelFontSizePt * 1.45f + 4f) else 2f
        val plotTop = top + if (chart.valAxis.visible && valAxOnTop) valAxisReserveH else 3f
        val plotBottom = bottom - if (chart.valAxis.visible && !valAxOnTop) valAxisReserveH else 3f
        val plotH = (plotBottom - plotTop).coerceAtLeast(16f)

        // Compute value domain & outside-label headroom
        val isPctStack = barGroup.grouping == ChartGrouping.PERCENT_STACKED
        val isStack = barGroup.grouping == ChartGrouping.STACKED || isPctStack

        var dataMin = 0.0
        var dataMax = 0.0
        for (cIdx in 0 until catCount) {
            if (isPctStack) {
                dataMax = 100.0
            } else if (isStack) {
                var posSum = 0.0
                var negSum = 0.0
                for (s in seriesList) {
                    val v = s.values.getOrNull(cIdx) ?: 0.0
                    if (v >= 0.0) posSum += v else negSum += v
                }
                dataMax = max(dataMax, posSum)
                dataMin = min(dataMin, negSum)
            } else {
                for (s in seriesList) {
                    val v = s.values.getOrNull(cIdx) ?: 0.0
                    dataMax = max(dataMax, v)
                    dataMin = min(dataMin, v)
                }
            }
        }

        val axisMin = chart.valAxis.minVal ?: if (dataMin < 0.0) niceFloor(dataMin) else 0.0
        var axisMax = chart.valAxis.maxVal ?: when {
            isPctStack -> 100.0
            dataMax <= 0.0 -> 1.0
            chart.valAxis.visible -> niceCeil(dataMax)
            else -> dataMax
        }
        if (axisMax <= axisMin) axisMax = axisMin + 1.0

        // Measure widest outside-end label so we reserve right padding when valAxis.maxVal wasn't pre-padded
        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var maxOutsideLblW = 0f
        if (!isStack) {
            for (s in seriesList) {
                for (cIdx in 0 until catCount) {
                    val spec = resolvePointDLblSpec(barGroup, s, cIdx) ?: continue
                    if (!spec.hasVisibleContent) continue
                    val effPos = effectiveBarLabelPos(spec.pos, isStack = false)
                    if (effPos == ChartDataLabelPos.OUTSIDE_END) {
                        val v = s.values.getOrNull(cIdx) ?: 0.0
                        val txt = formatDataLabelText(spec, s, cIdx, v, 0.0)
                        if (txt.isNotEmpty()) {
                            SlideTypography.configurePaint(lblPaint, fontSizePt = spec.fontSizePt ?: 10.5f, bold = spec.bold ?: false)
                            maxOutsideLblW = max(maxOutsideLblW, lblPaint.measureText(txt))
                        }
                    }
                }
            }
        }

        val explicitMaxLeavesRoom = chart.valAxis.maxVal != null && dataMax > 0.0 && chart.valAxis.maxVal > dataMax * 1.06
        val rightPad = when {
            maxOutsideLblW <= 0f -> 6f
            explicitMaxLeavesRoom -> (maxOutsideLblW * 0.35f + 6f)
            else -> (maxOutsideLblW + 10f)
        }
        val plotRight = (right - rightPad).coerceAtLeast(plotLeft + 24f)
        val plotW = plotRight - plotLeft

        // Plot area background
        if (chart.plotAreaFillArgb != null) {
            val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = chart.plotAreaFillArgb; style = Paint.Style.FILL }
            canvas.drawRect(plotLeft, plotTop, plotRight, plotBottom, pFill)
        }

        fun valToX(v: Double): Float {
            val t = ((v - axisMin) / (axisMax - axisMin)).toFloat().coerceIn(0f, 1f)
            return plotLeft + t * plotW
        }
        val zeroX = valToX(0.0.coerceIn(axisMin, axisMax))

        // Value axis ticks & gridlines
        if (chart.valAxis.visible || chart.valAxis.showMajorGridlines) {
            val step = chart.valAxis.majorUnit ?: niceStep(axisMax - axisMin, 5)
            val vPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            SlideTypography.configurePaint(
                vPaint,
                fontSizePt = chart.valAxis.labelFontSizePt,
                bold = chart.valAxis.labelBold,
                colorArgb = chart.valAxis.labelColorArgb
            )
            vPaint.textAlign = Paint.Align.CENTER
            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = chart.valAxis.gridlineColorArgb
                style = Paint.Style.STROKE
                strokeWidth = 0.65f
            }
            var tickV = ceil(axisMin / step) * step
            var guard = 0
            while (tickV <= axisMax + step * 0.001 && guard < 40) {
                val tx = valToX(tickV)
                if (chart.valAxis.showMajorGridlines) {
                    canvas.drawLine(tx, plotTop, tx, plotBottom, gridPaint)
                }
                if (chart.valAxis.visible) {
                    val lbl = OoxmlChartParser.formatChartNumber(tickV, chart.valAxis.numFmt)
                    val ty = if (valAxOnTop) plotTop - 5f else plotBottom + chart.valAxis.labelFontSizePt + 2f
                    canvas.drawText(lbl, tx, ty, vPaint)
                }
                tickV += step
                guard++
            }
            chart.valAxis.lineColorArgb?.takeIf { chart.valAxis.visible }?.let { lc ->
                val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lc; style = Paint.Style.STROKE; strokeWidth = chart.valAxis.lineWidthPt }
                val ly = if (valAxOnTop) plotTop else plotBottom
                canvas.drawLine(plotLeft, ly, plotRight, ly, lp)
            }
        }

        // Draw bars & category labels per slot
        val slotH = plotH / catCount
        val gapFraction = (barGroup.gapWidthPct / 100f).coerceIn(0.15f, 4.0f)
        val clusterThickness = (slotH / (1f + gapFraction)).coerceIn(3f, slotH * 0.86f)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        orderedIndices.forEachIndexed { visualSlot, cIdx ->
            val slotTop = plotTop + visualSlot * slotH
            val slotCenterY = slotTop + slotH * 0.5f

            // Category label
            if (chart.catAxis.visible) {
                val catText = rawCategories[cIdx]
                val maxLabelW = (catLabelColW - 4f).coerceAtLeast(16f)
                val wrappedCat = wrapText(catText, catPaint, maxLabelW, maxLines = 2)
                catPaint.textAlign = Paint.Align.RIGHT
                val lineH = chart.catAxis.labelFontSizePt * 1.12f
                val totalTxtH = wrappedCat.size * lineH
                var ty = slotCenterY - totalTxtH * 0.5f + chart.catAxis.labelFontSizePt * 0.85f
                val labelRightX = plotLeft - (if (chart.catAxis.majorTickOut) 5f else 4f)
                for (ln in wrappedCat) {
                    canvas.drawText(ln, labelRightX, ty, catPaint)
                    ty += lineH
                }
            }

            if (isStack) {
                val totalAbs = seriesList.sumOf { abs(it.values.getOrNull(cIdx) ?: 0.0) }
                var posAcc = 0.0
                var negAcc = 0.0
                val barTop = slotCenterY - clusterThickness * 0.5f
                val barBottom = barTop + clusterThickness

                for (s in seriesList) {
                    val rawV = s.values.getOrNull(cIdx) ?: 0.0
                    val plotV = if (isPctStack) {
                        if (totalAbs > 0.0) (rawV / totalAbs) * 100.0 else 0.0
                    } else rawV

                    val startVal: Double
                    val endVal: Double
                    if (plotV >= 0.0) {
                        startVal = posAcc
                        posAcc += plotV
                        endVal = posAcc
                    } else {
                        startVal = negAcc
                        negAcc += plotV
                        endVal = negAcc
                    }

                    val x0 = valToX(startVal)
                    val x1 = valToX(endVal)
                    val segLeft = min(x0, x1)
                    val segRight = max(x0, x1)
                    val segColor = resolvePointColor(barGroup, s, cIdx)

                    if (segRight - segLeft >= 0.4f) {
                        barPaint.color = segColor
                        canvas.drawRect(segLeft, barTop, segRight, barBottom, barPaint)
                    }

                    val dSpec = resolvePointDLblSpec(barGroup, s, cIdx)
                    if (dSpec != null && dSpec.hasVisibleContent) {
                        val pct = if (totalAbs > 0.0) (abs(rawV) / totalAbs) * 100.0 else 0.0
                        val txt = formatDataLabelText(dSpec, s, cIdx, rawV, pct)
                        if (txt.isNotEmpty() && (segRight - segLeft >= 1f || abs(rawV) > 0.0)) {
                            val sz = (dSpec.fontSizePt ?: 10f).coerceAtMost(clusterThickness * 0.92f).coerceAtLeast(6.5f)
                            val clr = dSpec.colorArgb ?: contrastTextOn(segColor)
                            SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = clr)
                            val tw = lblPaint.measureText(txt)
                            if (segRight - segLeft >= tw * 0.7f || seriesList.size == 1) {
                                lblPaint.textAlign = Paint.Align.CENTER
                                canvas.drawText(txt, (segLeft + segRight) * 0.5f, slotCenterY + sz * 0.35f, lblPaint)
                            }
                        }
                    }
                }
            } else {
                val serCount = seriesList.size.coerceAtLeast(1)
                val singleBarH = (clusterThickness / serCount).coerceAtLeast(2f)
                val clusterTop = slotCenterY - clusterThickness * 0.5f

                seriesList.forEachIndexed { sIdx, s ->
                    val rawV = s.values.getOrNull(cIdx) ?: 0.0
                    val bTop = clusterTop + sIdx * singleBarH
                    val bBottom = bTop + singleBarH
                    val bCenterY = (bTop + bBottom) * 0.5f

                    val xEnd = valToX(rawV)
                    val segLeft = min(zeroX, xEnd)
                    val segRight = max(zeroX, xEnd)
                    val segColor = resolvePointColor(barGroup, s, cIdx)

                    if (segRight - segLeft >= 0.5f) {
                        barPaint.color = segColor
                        canvas.drawRect(segLeft, bTop, segRight, bBottom, barPaint)
                    }

                    val dSpec = resolvePointDLblSpec(barGroup, s, cIdx)
                    if (dSpec != null && dSpec.hasVisibleContent) {
                        val txt = formatDataLabelText(dSpec, s, cIdx, rawV, 0.0)
                        if (txt.isNotEmpty()) {
                            val effPos = effectiveBarLabelPos(dSpec.pos, isStack = false)
                            val sz = (dSpec.fontSizePt ?: 10.5f).coerceIn(6.5f, 14f)
                            when (effPos) {
                                ChartDataLabelPos.CENTER, ChartDataLabelPos.INSIDE_END, ChartDataLabelPos.INSIDE_BASE -> {
                                    val clr = dSpec.colorArgb ?: contrastTextOn(segColor)
                                    SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = clr)
                                    val tw = lblPaint.measureText(txt)
                                    if (segRight - segLeft >= tw + 4f) {
                                        lblPaint.textAlign = Paint.Align.CENTER
                                        val lx = when (effPos) {
                                            ChartDataLabelPos.INSIDE_END -> segRight - tw * 0.5f - 3f
                                            ChartDataLabelPos.INSIDE_BASE -> segLeft + tw * 0.5f + 3f
                                            else -> (segLeft + segRight) * 0.5f
                                        }
                                        canvas.drawText(txt, lx, bCenterY + sz * 0.35f, lblPaint)
                                    } else {
                                        SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = dSpec.colorArgb ?: chart.catAxis.labelColorArgb)
                                        lblPaint.textAlign = Paint.Align.LEFT
                                        canvas.drawText(txt, segRight + 4.5f, bCenterY + sz * 0.35f, lblPaint)
                                    }
                                }
                                else -> {
                                    val clr = dSpec.colorArgb ?: chart.catAxis.labelColorArgb
                                    SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = clr)
                                    if (rawV >= 0.0) {
                                        lblPaint.textAlign = Paint.Align.LEFT
                                        val lx = (segRight + 4.5f).coerceAtMost(right - lblPaint.measureText(txt) - 1f)
                                        canvas.drawText(txt, max(segRight + 2f, lx), bCenterY + sz * 0.35f, lblPaint)
                                    } else {
                                        lblPaint.textAlign = Paint.Align.RIGHT
                                        canvas.drawText(txt, segLeft - 4.5f, bCenterY + sz * 0.35f, lblPaint)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Category axis spine line and tick marks (drawn on top of bar left edge for crisp alignment)
        if (chart.catAxis.visible && chart.catAxis.lineColorArgb != null) {
            val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = chart.catAxis.lineColorArgb
                style = Paint.Style.STROKE
                strokeWidth = chart.catAxis.lineWidthPt.coerceAtLeast(0.75f)
            }
            canvas.drawLine(zeroX, plotTop, zeroX, plotBottom, spinePaint)
            if (chart.catAxis.majorTickOut) {
                for (i in 0..catCount) {
                    val ty = plotTop + i * slotH
                    canvas.drawLine(plotLeft - 3.5f, ty, plotLeft, ty, spinePaint)
                }
            }
        }
    }

    // =========================================================================
    // Vertical Column / Line / Area / Scatter / Combo Plot
    // =========================================================================
    private fun drawCartesianVerticalPlot(
        canvas: Canvas,
        chart: ChartSpec,
        groups: List<ChartPlotGroupSpec>,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        val allSeries = groups.flatMap { it.series }
        if (allSeries.isEmpty()) return

        val isScatter = groups.all { it.kind == ChartPlotKind.SCATTER }
        val catCount = if (isScatter) {
            allSeries.maxOf { it.values.size }
        } else {
            allSeries.maxOf { max(it.values.size, it.categories.size) }
        }
        if (catCount <= 0) return

        val rawCategories = List(catCount) { idx ->
            allSeries.firstNotNullOfOrNull { it.categories.getOrNull(idx)?.takeIf { s -> s.isNotBlank() } }
                ?: (idx + 1).toString()
        }

        // Value domain across all groups
        var dataMin = 0.0
        var dataMax = 0.0
        var hasPctStack = false
        for (grp in groups) {
            if (grp.grouping == ChartGrouping.PERCENT_STACKED) {
                hasPctStack = true
                dataMax = max(dataMax, 100.0)
            } else if (grp.grouping == ChartGrouping.STACKED) {
                for (cIdx in 0 until catCount) {
                    var posSum = 0.0
                    var negSum = 0.0
                    for (s in grp.series) {
                        val v = s.values.getOrNull(cIdx) ?: 0.0
                        if (v >= 0.0) posSum += v else negSum += v
                    }
                    dataMax = max(dataMax, posSum)
                    dataMin = min(dataMin, negSum)
                }
            } else {
                for (s in grp.series) {
                    for (v in s.values) {
                        dataMax = max(dataMax, v)
                        dataMin = min(dataMin, v)
                    }
                }
            }
        }

        val hasOutsideTopLabels = groups.any { grp ->
            grp.grouping != ChartGrouping.STACKED && grp.grouping != ChartGrouping.PERCENT_STACKED &&
                grp.series.any { s ->
                    (0 until catCount).any { idx ->
                        val sp = resolvePointDLblSpec(grp, s, idx)
                        sp != null && sp.hasVisibleContent && effectiveBarLabelPos(sp.pos, false) == ChartDataLabelPos.OUTSIDE_END
                    }
                }
        }

        val axisMin = chart.valAxis.minVal ?: if (dataMin < 0.0) niceFloor(dataMin) else 0.0
        var axisMax = chart.valAxis.maxVal ?: when {
            hasPctStack -> 100.0
            dataMax <= 0.0 -> 1.0
            else -> niceCeil(if (hasOutsideTopLabels) dataMax * 1.10 else dataMax)
        }
        if (axisMax <= axisMin) axisMax = axisMin + 1.0
        val step = chart.valAxis.majorUnit ?: niceStep(axisMax - axisMin, 5)

        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        SlideTypography.configurePaint(
            valPaint,
            fontSizePt = chart.valAxis.labelFontSizePt,
            bold = chart.valAxis.labelBold,
            colorArgb = chart.valAxis.labelColorArgb
        )

        var maxValLabelW = 0f
        if (chart.valAxis.visible) {
            var tv = ceil(axisMin / step) * step
            var g = 0
            while (tv <= axisMax + step * 0.001 && g < 40) {
                val lbl = OoxmlChartParser.formatChartNumber(tv, chart.valAxis.numFmt)
                maxValLabelW = max(maxValLabelW, valPaint.measureText(lbl))
                tv += step
                g++
            }
        }

        val catLabelReserveH = if (chart.catAxis.visible) (chart.catAxis.labelFontSizePt * 2.35f + 4f) else 4f
        val topPad = if (hasOutsideTopLabels) 14f else 6f
        val plotLeft = left + (if (chart.valAxis.visible) maxValLabelW + 8f else 4f)
        val plotRight = right - 6f
        val plotTop = top + topPad
        val plotBottom = (bottom - catLabelReserveH).coerceAtLeast(plotTop + 20f)
        val plotW = (plotRight - plotLeft).coerceAtLeast(20f)
        val plotH = (plotBottom - plotTop).coerceAtLeast(20f)

        if (chart.plotAreaFillArgb != null) {
            val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = chart.plotAreaFillArgb; style = Paint.Style.FILL }
            canvas.drawRect(plotLeft, plotTop, plotRight, plotBottom, pFill)
        }

        fun valToY(v: Double): Float {
            val t = ((v - axisMin) / (axisMax - axisMin)).toFloat().coerceIn(0f, 1f)
            return if (chart.valAxis.reversed) plotTop + t * plotH else plotBottom - t * plotH
        }
        val zeroY = valToY(0.0.coerceIn(axisMin, axisMax))

        // Value axis gridlines & labels
        if (chart.valAxis.visible || chart.valAxis.showMajorGridlines) {
            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = chart.valAxis.gridlineColorArgb
                style = Paint.Style.STROKE
                strokeWidth = 0.65f
            }
            valPaint.textAlign = Paint.Align.RIGHT
            var tv = ceil(axisMin / step) * step
            var g = 0
            while (tv <= axisMax + step * 0.001 && g < 40) {
                val ty = valToY(tv)
                if (chart.valAxis.showMajorGridlines) {
                    canvas.drawLine(plotLeft, ty, plotRight, ty, gridPaint)
                }
                if (chart.valAxis.visible) {
                    val lbl = OoxmlChartParser.formatChartNumber(tv, chart.valAxis.numFmt)
                    canvas.drawText(lbl, plotLeft - 5f, ty + chart.valAxis.labelFontSizePt * 0.34f, valPaint)
                }
                tv += step
                g++
            }
            chart.valAxis.lineColorArgb?.takeIf { chart.valAxis.visible }?.let { lc ->
                val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lc; style = Paint.Style.STROKE; strokeWidth = chart.valAxis.lineWidthPt }
                canvas.drawLine(plotLeft, plotTop, plotLeft, plotBottom, lp)
            }
        }

        val slotW = plotW / catCount
        val orderedCats = if (chart.catAxis.reversed) (catCount - 1 downTo 0).toList() else (0 until catCount).toList()

        // Category labels
        if (chart.catAxis.visible) {
            val catPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            SlideTypography.configurePaint(
                catPaint,
                fontSizePt = chart.catAxis.labelFontSizePt,
                bold = chart.catAxis.labelBold,
                colorArgb = chart.catAxis.labelColorArgb
            )
            catPaint.textAlign = Paint.Align.CENTER
            val labelStride = if (slotW < 22f) ceil(22f / slotW).toInt().coerceAtLeast(1) else 1
            orderedCats.forEachIndexed { visualSlot, cIdx ->
                if (visualSlot % labelStride == 0) {
                    val cx = plotLeft + (visualSlot + 0.5f) * slotW
                    val wrapped = wrapText(rawCategories[cIdx], catPaint, (slotW * labelStride - 3f).coerceAtLeast(18f), maxLines = 2)
                    var ty = plotBottom + chart.catAxis.labelFontSizePt + 3f
                    for (ln in wrapped) {
                        canvas.drawText(ln, cx, ty, catPaint)
                        ty += chart.catAxis.labelFontSizePt * 1.12f
                    }
                }
            }
        }

        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Render each group in order (bars/areas first, lines on top)
        val sortedGroups = groups.sortedBy {
            when (it.kind) {
                ChartPlotKind.AREA -> 0
                ChartPlotKind.BAR_VERTICAL -> 1
                else -> 2
            }
        }

        for (grp in sortedGroups) {
            when (grp.kind) {
                ChartPlotKind.BAR_VERTICAL -> {
                    val gapFrac = (grp.gapWidthPct / 100f).coerceIn(0.2f, 4.0f)
                    val clusterW = (slotW / (1f + gapFrac)).coerceIn(3f, slotW * 0.85f)
                    val isPct = grp.grouping == ChartGrouping.PERCENT_STACKED
                    val isStk = grp.grouping == ChartGrouping.STACKED || isPct
                    val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

                    orderedCats.forEachIndexed { visualSlot, cIdx ->
                        val slotCenterX = plotLeft + (visualSlot + 0.5f) * slotW
                        if (isStk) {
                            val totalAbs = grp.series.sumOf { abs(it.values.getOrNull(cIdx) ?: 0.0) }
                            var posAcc = 0.0
                            var negAcc = 0.0
                            val bLeft = slotCenterX - clusterW * 0.5f
                            val bRight = bLeft + clusterW
                            for (s in grp.series) {
                                val rawV = s.values.getOrNull(cIdx) ?: 0.0
                                val plotV = if (isPct) {
                                    if (totalAbs > 0.0) (rawV / totalAbs) * 100.0 else 0.0
                                } else rawV
                                val v0: Double
                                val v1: Double
                                if (plotV >= 0.0) {
                                    v0 = posAcc; posAcc += plotV; v1 = posAcc
                                } else {
                                    v0 = negAcc; negAcc += plotV; v1 = negAcc
                                }
                                val y0 = valToY(v0)
                                val y1 = valToY(v1)
                                val segTop = min(y0, y1)
                                val segBottom = max(y0, y1)
                                val clr = resolvePointColor(grp, s, cIdx)
                                if (segBottom - segTop >= 0.5f) {
                                    barPaint.color = clr
                                    canvas.drawRect(bLeft, segTop, bRight, segBottom, barPaint)
                                }
                                val dSpec = resolvePointDLblSpec(grp, s, cIdx)
                                if (dSpec != null && dSpec.hasVisibleContent && segBottom - segTop >= 9f) {
                                    val pct = if (totalAbs > 0.0) (abs(rawV) / totalAbs) * 100.0 else 0.0
                                    val txt = formatDataLabelText(dSpec, s, cIdx, rawV, pct)
                                    if (txt.isNotEmpty()) {
                                        val sz = (dSpec.fontSizePt ?: 9.5f).coerceIn(6.5f, 12.5f)
                                        SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = dSpec.colorArgb ?: contrastTextOn(clr))
                                        lblPaint.textAlign = Paint.Align.CENTER
                                        canvas.drawText(txt, slotCenterX, (segTop + segBottom) * 0.5f + sz * 0.35f, lblPaint)
                                    }
                                }
                            }
                        } else {
                            val serCount = grp.series.size.coerceAtLeast(1)
                            val singleW = (clusterW / serCount).coerceAtLeast(2f)
                            val clusterLeft = slotCenterX - clusterW * 0.5f
                            grp.series.forEachIndexed { sIdx, s ->
                                val rawV = s.values.getOrNull(cIdx) ?: 0.0
                                val bLeft = clusterLeft + sIdx * singleW
                                val bRight = bLeft + singleW
                                val bCx = (bLeft + bRight) * 0.5f
                                val yVal = valToY(rawV)
                                val segTop = min(zeroY, yVal)
                                val segBottom = max(zeroY, yVal)
                                val clr = resolvePointColor(grp, s, cIdx)
                                if (segBottom - segTop >= 0.5f) {
                                    barPaint.color = clr
                                    canvas.drawRect(bLeft, segTop, bRight, segBottom, barPaint)
                                }
                                val dSpec = resolvePointDLblSpec(grp, s, cIdx)
                                if (dSpec != null && dSpec.hasVisibleContent) {
                                    val txt = formatDataLabelText(dSpec, s, cIdx, rawV, 0.0)
                                    if (txt.isNotEmpty()) {
                                        val effPos = effectiveBarLabelPos(dSpec.pos, isStack = false)
                                        val sz = (dSpec.fontSizePt ?: 9.5f).coerceIn(6.5f, 12.5f)
                                        if (effPos == ChartDataLabelPos.CENTER && segBottom - segTop >= sz + 4f) {
                                            SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = dSpec.colorArgb ?: contrastTextOn(clr))
                                            lblPaint.textAlign = Paint.Align.CENTER
                                            canvas.drawText(txt, bCx, (segTop + segBottom) * 0.5f + sz * 0.35f, lblPaint)
                                        } else {
                                            SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = dSpec.colorArgb ?: chart.valAxis.labelColorArgb)
                                            lblPaint.textAlign = Paint.Align.CENTER
                                            val ly = if (rawV >= 0.0) (segTop - 3.5f).coerceAtLeast(top + sz) else (segBottom + sz + 2f)
                                            canvas.drawText(txt, bCx, ly, lblPaint)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                ChartPlotKind.LINE, ChartPlotKind.AREA, ChartPlotKind.RADAR -> {
                    val isPct = grp.grouping == ChartGrouping.PERCENT_STACKED
                    val isStk = grp.grouping == ChartGrouping.STACKED || isPct
                    val acc = DoubleArray(catCount)
                    val prevYs = FloatArray(catCount) { zeroY }

                    for (s in grp.series) {
                        val ptsX = FloatArray(orderedCats.size)
                        val ptsY = FloatArray(orderedCats.size)
                        val rawVals = DoubleArray(orderedCats.size)

                        orderedCats.forEachIndexed { visualSlot, cIdx ->
                            val rawV = s.values.getOrNull(cIdx) ?: 0.0
                            rawVals[visualSlot] = rawV
                            val plotV = if (isPct) {
                                val tot = grp.series.sumOf { abs(it.values.getOrNull(cIdx) ?: 0.0) }
                                if (tot > 0.0) (rawV / tot) * 100.0 else 0.0
                            } else rawV
                            val effectiveV = if (isStk) {
                                acc[cIdx] += plotV
                                acc[cIdx]
                            } else plotV
                            ptsX[visualSlot] = plotLeft + (visualSlot + 0.5f) * slotW
                            ptsY[visualSlot] = valToY(effectiveV)
                        }

                        if (ptsX.isNotEmpty()) {
                            val lineClr = s.strokeColorArgb ?: s.fillColorArgb
                            if (grp.kind == ChartPlotKind.AREA) {
                                val areaPath = Path()
                                areaPath.moveTo(ptsX[0], prevYs[orderedCats[0]])
                                for (i in ptsX.indices) areaPath.lineTo(ptsX[i], ptsY[i])
                                for (i in ptsX.indices.reversed()) areaPath.lineTo(ptsX[i], prevYs[orderedCats[i]])
                                areaPath.close()
                                val aPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = (s.fillColorArgb and 0x00FFFFFF) or (0xB8 shl 24)
                                    style = Paint.Style.FILL
                                }
                                canvas.drawPath(areaPath, aPaint)
                            }

                            val linePath = Path()
                            linePath.moveTo(ptsX[0], ptsY[0])
                            for (i in 1 until ptsX.size) linePath.lineTo(ptsX[i], ptsY[i])
                            val lPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = lineClr
                                style = Paint.Style.STROKE
                                strokeWidth = s.strokeWidthPt.coerceAtLeast(1.6f)
                                strokeJoin = Paint.Join.ROUND
                                strokeCap = Paint.Cap.ROUND
                            }
                            canvas.drawPath(linePath, lPaint)

                            val mPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineClr; style = Paint.Style.FILL }
                            for (i in ptsX.indices) {
                                val cIdx = orderedCats[i]
                                if (s.showMarkers && grp.kind != ChartPlotKind.AREA) {
                                    canvas.drawCircle(ptsX[i], ptsY[i], 2.8f, mPaint)
                                }
                                prevYs[cIdx] = ptsY[i]
                                val dSpec = resolvePointDLblSpec(grp, s, cIdx)
                                if (dSpec != null && dSpec.hasVisibleContent) {
                                    val txt = formatDataLabelText(dSpec, s, cIdx, rawVals[i], 0.0)
                                    if (txt.isNotEmpty()) {
                                        val sz = (dSpec.fontSizePt ?: 9.5f).coerceIn(6.5f, 12f)
                                        SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = dSpec.colorArgb ?: chart.valAxis.labelColorArgb)
                                        lblPaint.textAlign = Paint.Align.CENTER
                                        canvas.drawText(txt, ptsX[i], (ptsY[i] - 5f).coerceAtLeast(top + sz), lblPaint)
                                    }
                                }
                            }
                        }
                    }
                }
                ChartPlotKind.SCATTER -> {
                    val allX = grp.series.flatMap { s ->
                        if (s.xValues.isNotEmpty()) s.xValues else s.values.indices.map { (it + 1).toDouble() }
                    }
                    val xMin = chart.catAxis.minVal ?: (allX.minOrNull() ?: 0.0)
                    var xMax = chart.catAxis.maxVal ?: (allX.maxOrNull() ?: 1.0)
                    if (xMax <= xMin) xMax = xMin + 1.0
                    val ptPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                    for (s in grp.series) {
                        ptPaint.color = s.fillColorArgb
                        for (i in s.values.indices) {
                            val xv = s.xValues.getOrNull(i) ?: (i + 1).toDouble()
                            val yv = s.values[i]
                            val px = plotLeft + (((xv - xMin) / (xMax - xMin)).toFloat().coerceIn(0f, 1f)) * plotW
                            val py = valToY(yv)
                            canvas.drawCircle(px, py, 3.5f, ptPaint)
                        }
                    }
                }
                else -> {}
            }
        }

        // Category axis baseline
        if (chart.catAxis.visible && chart.catAxis.lineColorArgb != null) {
            val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = chart.catAxis.lineColorArgb
                style = Paint.Style.STROKE
                strokeWidth = chart.catAxis.lineWidthPt.coerceAtLeast(0.75f)
            }
            canvas.drawLine(plotLeft, zeroY, plotRight, zeroY, spinePaint)
        }
    }

    // =========================================================================
    // Pie & Doughnut Plot
    // =========================================================================
    private fun drawPieOrDoughnut(
        canvas: Canvas,
        chart: ChartSpec,
        group: ChartPlotGroupSpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        val ser = group.series.firstOrNull() ?: return
        val nonNegValues = ser.values.map { abs(it) }
        val total = nonNegValues.sum()
        if (total <= 0.0) return

        val anyOutsideLabels = ser.values.indices.any { idx ->
            val sp = resolvePointDLblSpec(group, ser, idx)
            sp != null && sp.hasVisibleContent && (sp.showCatName || sp.customText != null || sp.pos == ChartDataLabelPos.OUTSIDE_END)
        }

        val availW = right - left
        val availH = bottom - top
        val padFactor = if (anyOutsideLabels) 0.64f else 0.84f
        val radius = (min(availW, availH) * 0.5f * padFactor).coerceAtLeast(14f)
        val cx = (left + right) * 0.5f
        val cy = (top + bottom) * 0.5f

        val slicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.0f
            color = chart.backgroundFillArgb ?: Color.WHITE
        }
        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val leaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.75f
            color = 0xFF94A3B8.toInt()
        }

        // OOXML 0 degrees starts at 12 o'clock (-90 deg in Android Canvas)
        var startDeg = -90f + group.firstSliceAngleDeg
        val holeRatio = if (group.kind == ChartPlotKind.DOUGHNUT) (group.holeSizePct / 100f).coerceIn(0.2f, 0.85f) else 0f

        for (idx in nonNegValues.indices) {
            val v = nonNegValues[idx]
            if (v <= 0.0) continue
            val sweep = ((v / total) * 360.0).toFloat()
            val midDeg = startDeg + sweep * 0.5f
            val midRad = Math.toRadians(midDeg.toDouble())

            val explosionPct = ser.pointExplosionsPct[idx] ?: ser.seriesExplosionPct
            val offsetDist = if (explosionPct > 0f) (radius * (explosionPct / 100f)).coerceAtMost(radius * 0.25f) else 0f
            val scx = cx + (cos(midRad) * offsetDist).toFloat()
            val scy = cy + (sin(midRad) * offsetDist).toFloat()

            val clr = resolvePointColor(group, ser, idx)
            slicePaint.color = clr
            val oval = RectF(scx - radius, scy - radius, scx + radius, scy + radius)

            if (holeRatio > 0f) {
                val innerR = radius * holeRatio
                val innerOval = RectF(scx - innerR, scy - innerR, scx + innerR, scy + innerR)
                val ringPath = Path()
                if (sweep >= 359.9f) {
                    ringPath.addOval(oval, Path.Direction.CW)
                    ringPath.addOval(innerOval, Path.Direction.CCW)
                } else {
                    ringPath.arcTo(oval, startDeg, sweep)
                    ringPath.arcTo(innerOval, startDeg + sweep, -sweep)
                    ringPath.close()
                }
                canvas.drawPath(ringPath, slicePaint)
                ser.pointStrokeOverrides[idx]?.let { strokePaint.color = it }
                if (nonNegValues.count { it > 0.0 } > 1) {
                    canvas.drawPath(ringPath, strokePaint)
                }
            } else {
                canvas.drawArc(oval, startDeg, sweep, true, slicePaint)
                ser.pointStrokeOverrides[idx]?.let { strokePaint.color = it }
                if (nonNegValues.count { it > 0.0 } > 1) {
                    canvas.drawArc(oval, startDeg, sweep, true, strokePaint)
                }
            }

            // Slice Data Label
            val dSpec = resolvePointDLblSpec(group, ser, idx)
            if (dSpec != null && dSpec.hasVisibleContent) {
                val pct = (v / total) * 100.0
                val txt = formatDataLabelText(dSpec, ser, idx, ser.values[idx], pct)
                if (txt.isNotEmpty()) {
                    val sz = (dSpec.fontSizePt ?: 9.5f).coerceIn(6.5f, 12.5f)
                    val placeOutside = anyOutsideLabels || sweep < 22f
                    if (placeOutside) {
                        val edgeX = scx + (cos(midRad) * radius).toFloat()
                        val edgeY = scy + (sin(midRad) * radius).toFloat()
                        val elbowX = scx + (cos(midRad) * (radius + 9f)).toFloat()
                        val elbowY = scy + (sin(midRad) * (radius + 9f)).toFloat()
                        val isRightHalf = cos(midRad) >= 0.0
                        val endX = elbowX + if (isRightHalf) 6f else -6f
                        canvas.drawLine(edgeX, edgeY, elbowX, elbowY, leaderPaint)
                        canvas.drawLine(elbowX, elbowY, endX, elbowY, leaderPaint)

                        SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: false, colorArgb = dSpec.colorArgb ?: chart.legendColorArgb)
                        lblPaint.textAlign = if (isRightHalf) Paint.Align.LEFT else Paint.Align.RIGHT
                        val availLblW = if (isRightHalf) (right - endX - 3f) else (endX - left - 3f)
                        val clippedTxt = ellipsize(txt.replace('\n', ' '), lblPaint, availLblW.coerceAtLeast(24f))
                        val tx = if (isRightHalf) endX + 2.5f else endX - 2.5f
                        canvas.drawText(clippedTxt, tx, elbowY + sz * 0.35f, lblPaint)
                    } else {
                        val midR = if (holeRatio > 0f) radius * (1f + holeRatio) * 0.5f else radius * 0.63f
                        val lx = scx + (cos(midRad) * midR).toFloat()
                        val ly = scy + (sin(midRad) * midR).toFloat()
                        SlideTypography.configurePaint(lblPaint, fontSizePt = sz, bold = dSpec.bold ?: true, colorArgb = dSpec.colorArgb ?: contrastTextOn(clr))
                        lblPaint.textAlign = Paint.Align.CENTER
                        canvas.drawText(txt.replace('\n', ' '), lx, ly + sz * 0.35f, lblPaint)
                    }
                }
            }

            startDeg += sweep
        }
    }

    private fun resolvePointDLblSpec(
        group: ChartPlotGroupSpec,
        ser: ChartSeriesSpec,
        ptIdx: Int
    ): ChartDataLabelSpec? = ser.pointDataLabels[ptIdx] ?: ser.defaultDataLabels ?: group.groupDataLabels

    private fun effectiveBarLabelPos(pos: ChartDataLabelPos, isStack: Boolean): ChartDataLabelPos =
        if (pos == ChartDataLabelPos.AUTO) {
            if (isStack) ChartDataLabelPos.CENTER else ChartDataLabelPos.OUTSIDE_END
        } else pos

    private fun formatDataLabelText(
        spec: ChartDataLabelSpec,
        ser: ChartSeriesSpec,
        ptIdx: Int,
        rawVal: Double,
        pctOfTotal: Double
    ): String {
        val fmt = spec.numFmt ?: ser.valueNumFmt
        val formattedVal = OoxmlChartParser.formatChartNumber(rawVal, fmt)
        spec.customText?.let { custom ->
            return custom
                .replace("[VALUE]", formattedVal)
                .replace("[CATEGORY NAME]", ser.categories.getOrNull(ptIdx).orEmpty())
                .replace("[SERIES NAME]", ser.name)
                .replace("[PERCENTAGE]", "${pctOfTotal.roundToInt()}%")
                .trim()
        }
        val parts = mutableListOf<String>()
        if (spec.showSerName && ser.name.isNotBlank()) parts.add(ser.name)
        if (spec.showCatName) {
            ser.categories.getOrNull(ptIdx)?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        }
        if (spec.showVal && formattedVal.isNotEmpty()) {
            parts.add(formattedVal)
        }
        if (spec.showPercent) {
            parts.add("${pctOfTotal.roundToInt()}%")
        }
        return parts.joinToString(", ")
    }

    private fun contrastTextOn(bgArgb: Int): Int {
        val lum = (Color.red(bgArgb) * 299 + Color.green(bgArgb) * 587 + Color.blue(bgArgb) * 114) / 1000
        return if (lum < 138) Color.WHITE else 0xFF1E293B.toInt()
    }

    private fun ellipsize(text: String, paint: Paint, maxW: Float): String {
        if (paint.measureText(text) <= maxW) return text
        val dots = "…"
        val target = (maxW - paint.measureText(dots)).coerceAtLeast(4f)
        var end = text.length
        while (end > 1 && paint.measureText(text, 0, end) > target) {
            end--
        }
        return text.substring(0, end).trimEnd() + dots
    }

    private fun wrapText(text: String, paint: Paint, maxW: Float, maxLines: Int): List<String> {
        if (paint.measureText(text) <= maxW || maxLines <= 1) {
            return listOf(if (maxLines <= 1) ellipsize(text, paint, maxW) else text)
        }
        val words = text.split(' ')
        val lines = mutableListOf<String>()
        val sb = StringBuilder()
        for (w in words) {
            val cand = if (sb.isEmpty()) w else "$sb $w"
            if (sb.isNotEmpty() && paint.measureText(cand) > maxW) {
                lines.add(sb.toString())
                sb.setLength(0)
                sb.append(w)
            } else {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(w)
            }
        }
        if (sb.isNotEmpty()) lines.add(sb.toString())
        return if (lines.size <= maxLines) {
            lines
        } else {
            lines.take(maxLines - 1) + listOf(ellipsize(lines.drop(maxLines - 1).joinToString(" "), paint, maxW))
        }
    }

    private fun niceStep(span: Double, targetTicks: Int): Double {
        if (span <= 0.0) return 1.0
        val raw = span / targetTicks.coerceAtLeast(1)
        val exp = floor(log10(raw))
        val base = 10.0.pow(exp)
        val frac = raw / base
        val niceFrac = when {
            frac <= 1.0 -> 1.0
            frac <= 2.0 -> 2.0
            frac <= 2.5 -> 2.5
            frac <= 5.0 -> 5.0
            else -> 10.0
        }
        return niceFrac * base
    }

    private fun niceCeil(v: Double): Double {
        if (v <= 0.0) return 1.0
        val step = niceStep(v, 5)
        return ceil(v / step) * step
    }

    private fun niceFloor(v: Double): Double {
        if (v >= 0.0) return 0.0
        val step = niceStep(abs(v), 5)
        return -ceil(abs(v) / step) * step
    }
}
