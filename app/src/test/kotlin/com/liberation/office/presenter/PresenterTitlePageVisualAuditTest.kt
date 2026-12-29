package com.liberation.office.presenter

import com.liberation.office.core.OoxmlPackage
import com.liberation.office.core.PageSetupSpec
import com.liberation.office.worder.TextAlignMode
import com.liberation.office.worder.TextRunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Extensive read-only Title-Page visual audit across ALL compatible presentations
 * in D:\WhatsappDataSynced\WhatsApp Documents (156 .pptx + 21 .ppt).
 * Renders Slide 1 (and Slide 2 when Slide 1 has 0 text runs) using the desktop JVM's
 * Graphics2D/ImageIO via reflection (so compileDebugUnitTestKotlin needs no java.awt on
 * android.jar), checks occlusion, contrast, prompt leaks, and non-blank pixels, and
 * exports showcase PNGs to build/reports/title_renders.
 */
class PresenterTitlePageVisualAuditTest {

    private val corpusRoot = File("""D:\WhatsappDataSynced\WhatsApp Documents""")
    private val renderOutDir = File("build/reports/title_renders")

    private val showcaseNames = mapOf(
        "01 TNO Study Kick off Presentation 23-12-25.pptx" to "01_TNO",
        "DFC Schemes Photo Presentation 2026.pptx" to "02_DFC_Schemes",
        "KPFRP-Dec-25.pptx" to "03_KPFRP_Dec25",
        "Critical Waterways Feb 2026.pptx" to "04_Critical_Waterways",
        "Format for Divisional Review-1.pptx" to "05_Divisional_Review",
        "Charsadda-1.pptx" to "06_Charsadda1_pptx",
        "ACIOS_Lancet_Presentation.pptx" to "07_ACIOS_Lancet",
        "Budni_Nullah_Hydraulic_Restoration_Blueprint.pptx" to "08_Budni_Nullah",
        "ADP 900 M Final.pptx" to "09_ADP_900M",
        "All Dists - Governance Iniatives_012846.pptx" to "10_Governance_Initiatives",
        "Presentation River Act 14.04.2026.pptx" to "11_River_Act",
        "POC Presentation 2026 (Dec-2026).ppt" to "12_POC_2026_ppt",
        "5300M_WarsakCanalsDivision.ppt" to "13_Warsak_Canals_ppt",
        "Charsadda Presentation Final 11-05-2026.ppt" to "14_Charsadda_Final_ppt",
        "Presentation on GWCC DIVISION Detailed.ppt" to "15_GWCC_Division_ppt",
        "ADP Brief PHP Irri Division DIKhan July 2025.ppt" to "16_DIKhan_Irri_ppt",
        "Updated Presentation CHD Divsion.ppt" to "17_CHD_Division_ppt"
    )

    data class ContrastIssue(
        val fileName: String,
        val slideNumber: Int,
        val snippet: String,
        val ratio: Double,
        val textArgb: Int,
        val bgRgb: Int
    )

    data class OcclusionIssue(
        val fileName: String,
        val slideNumber: Int,
        val snippet: String,
        val overlapFraction: Double,
        val occluderArgb: Int
    )

    @Test
    fun auditAll177TitlePagesVisuallyReadOnly() {
        Assume.assumeTrue("Corpus folder not present", corpusRoot.exists())
        renderOutDir.mkdirs()

        val exts = setOf("ppt", "pptx", "pptxx", "pps", "ppsx")
        val files = corpusRoot.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in exts }
            .sortedBy { it.name.lowercase() }
            .toList()

        assertTrue("Expected compatible presentation files", files.isNotEmpty())
        println("=== Visual Title-Page Audit across ${files.size} files ===")

        val failures = mutableListOf<String>()
        val occlusionIssues = mutableListOf<OcclusionIssue>()
        val contrastWarnings = mutableListOf<ContrastIssue>()
        val savedPngs = mutableListOf<String>()
        var renderedSlidesCount = 0

        for (file in files) {
            val origLen = file.length()
            val origMtime = file.lastModified()
            try {
                val deck = if (file.extension.lowercase() in setOf("ppt", "pps")) {
                    PptBinaryCodec.readFile(file, file.name)
                } else {
                    PptxCodec.read(OoxmlPackage.openReadOnlyFile(file), file.name)
                }
                if (deck.slides.isEmpty()) {
                    failures.add("${file.name}: 0 slides")
                    continue
                }

                val slideIndicesToAudit = mutableListOf(0)
                val s1HasText = deck.slides[0].elements
                    .filterIsInstance<SlideElement.ShapeElement>()
                    .any { it.fullText().isNotBlank() }
                if (!s1HasText && deck.slides.size >= 2) {
                    slideIndicesToAudit.add(1)
                }
                if (file.name == "01 TNO Study Kick off Presentation 23-12-25.pptx" && deck.slides.size >= 2 && 1 !in slideIndicesToAudit) {
                    slideIndicesToAudit.add(1)
                }

                for (sIdx in slideIndicesToAudit) {
                    val slide = deck.slides[sIdx]
                    val slideNum = sIdx + 1
                    renderedSlidesCount++

                    // 1. Prompt-leak check
                    for (el in slide.elements.filterIsInstance<SlideElement.ShapeElement>()) {
                        val t = el.fullText()
                        if (t.contains("Click to edit Master", ignoreCase = true) ||
                            t.contains("Click to add title", ignoreCase = true) ||
                            t.contains("Click to add subtitle", ignoreCase = true)
                        ) {
                            failures.add("${file.name} S$slideNum: leaked prompt '$t'")
                        }
                    }

                    // 2. Z-order occlusion check
                    for (i in slide.elements.indices) {
                        val el = slide.elements[i] as? SlideElement.ShapeElement ?: continue
                        val txt = el.fullText().trim()
                        if (txt.isEmpty() || el.widthPt <= 1.0 || el.heightPt <= 1.0) continue
                        val elArea = (el.widthPt * el.heightPt).coerceAtLeast(1.0)
                        for (j in (i + 1) until slide.elements.size) {
                            val later = slide.elements[j] as? SlideElement.ShapeElement ?: continue
                            if (later.fullText().isNotBlank()) continue
                            val fillArgb = later.fillColorArgb ?: continue
                            if (((fillArgb ushr 24) and 0xFF) < 215) continue
                            val ix1 = max(el.xPt, later.xPt)
                            val iy1 = max(el.yPt, later.yPt)
                            val ix2 = min(el.xPt + el.widthPt, later.xPt + later.widthPt)
                            val iy2 = min(el.yPt + el.heightPt, later.yPt + later.heightPt)
                            if (ix2 > ix1 && iy2 > iy1) {
                                val frac = ((ix2 - ix1) * (iy2 - iy1)) / elArea
                                if (frac > 0.65) {
                                    occlusionIssues.add(
                                        OcclusionIssue(
                                            file.name,
                                            slideNum,
                                            txt.take(50).replace('\n', ' '),
                                            frac,
                                            fillArgb
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // 3. Render slide & audit non-blank pixels + text contrast
                    val renderResult = JvmSlideRenderer.render(slide, deck.slideSetup, widthPx = 1280)
                    val img = renderResult.image
                    val hasExpectContent = slide.elements.isNotEmpty() || slide.background !is SlideBackgroundSpec.Solid
                    if (hasExpectContent && !JvmAwt.hasMultipleDistinctColors(img)) {
                        failures.add("${file.name} S$slideNum: rendered image is blank uniform color")
                    }

                    for (ci in renderResult.contrastAudits) {
                        if (ci.ratio < 1.7) {
                            contrastWarnings.add(
                                ContrastIssue(
                                    file.name,
                                    slideNum,
                                    ci.snippet,
                                    ci.ratio,
                                    ci.textArgb,
                                    ci.bgRgb
                                )
                            )
                        }
                    }

                    val prefix = showcaseNames[file.name]
                    if (prefix != null) {
                        val outFile = File(renderOutDir, "${prefix}_S${slideNum}.png")
                        JvmAwt.writePng(img, outFile)
                        savedPngs.add(outFile.name)
                    }
                }
            } catch (t: Throwable) {
                failures.add("${file.name}: ${t::class.java.simpleName}: ${t.message}")
            } finally {
                assertEquals("File length modified: ${file.name}", origLen, file.length())
                assertEquals("File mtime modified: ${file.name}", origMtime, file.lastModified())
            }
        }

        println("=== Title-Page Visual Summary: ${files.size} files | $renderedSlidesCount slides rendered | ${savedPngs.size} showcase PNGs ===")
        println("Showcase PNGs: ${savedPngs.joinToString(", ")}")
        println("Occlusion issues (${occlusionIssues.size}):")
        occlusionIssues.forEach {
            println("  [OCCLUSION] ${it.fileName} S${it.slideNumber} (${(it.overlapFraction * 100).toInt()}% covered by #${Integer.toHexString(it.occluderArgb)}): '${it.snippet}'")
        }
        println("Low-contrast text warnings (${contrastWarnings.size}):")
        contrastWarnings.take(40).forEach {
            println("  [CONTRAST ${"%.2f".format(it.ratio)}] ${it.fileName} S${it.slideNumber} txt=#${Integer.toHexString(it.textArgb)} bg=#${Integer.toHexString(it.bgRgb)}: '${it.snippet}'")
        }
        if (failures.isNotEmpty()) {
            println("FAILURES (${failures.size}):\n" + failures.joinToString("\n"))
        }

        assertTrue("Showcase PNGs should be exported", savedPngs.size >= 17)
        assertTrue("Title-page visual audit failed (${failures.size}):\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    internal object JvmAwt {
        val cBufferedImage: Class<*> = Class.forName("java.awt.image.BufferedImage")
        val cRenderedImage: Class<*> = Class.forName("java.awt.image.RenderedImage")
        val cImageIO: Class<*> = Class.forName("javax.imageio.ImageIO")
        val cGraphics2D: Class<*> = Class.forName("java.awt.Graphics2D")
        val cColor: Class<*> = Class.forName("java.awt.Color")
        val cFont: Class<*> = Class.forName("java.awt.Font")
        val cFontMetrics: Class<*> = Class.forName("java.awt.FontMetrics")
        val cPaint: Class<*> = Class.forName("java.awt.Paint")
        val cStroke: Class<*> = Class.forName("java.awt.Stroke")
        val cBasicStroke: Class<*> = Class.forName("java.awt.BasicStroke")
        val cComposite: Class<*> = Class.forName("java.awt.Composite")
        val cAlphaComposite: Class<*> = Class.forName("java.awt.AlphaComposite")
        val cLinearGradient: Class<*> = Class.forName("java.awt.LinearGradientPaint")
        val cHints: Class<*> = Class.forName("java.awt.RenderingHints")
        val cHintsKey: Class<*> = Class.forName("java.awt.RenderingHints\$Key")
        val cShape: Class<*> = Class.forName("java.awt.Shape")
        val cImage: Class<*> = Class.forName("java.awt.Image")
        val cImageObserver: Class<*> = Class.forName("java.awt.image.ImageObserver")
        val cAffineTransform: Class<*> = Class.forName("java.awt.geom.AffineTransform")
        val cPath2DFloat: Class<*> = Class.forName("java.awt.geom.Path2D\$Float")
        val cRect2DFloat: Class<*> = Class.forName("java.awt.geom.Rectangle2D\$Float")
        val cRoundRect2DFloat: Class<*> = Class.forName("java.awt.geom.RoundRectangle2D\$Float")
        val cEllipse2DFloat: Class<*> = Class.forName("java.awt.geom.Ellipse2D\$Float")
        val cTextAttribute: Class<*> = Class.forName("java.awt.font.TextAttribute")

        private val ctorBufferedImage = cBufferedImage.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        private val ctorColor = cColor.getConstructor(Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        private val ctorFont = cFont.getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        private val ctorBasicStroke = cBasicStroke.getConstructor(Float::class.javaPrimitiveType)
        private val ctorDashedStroke = cBasicStroke.getConstructor(
            Float::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            FloatArray::class.java,
            Float::class.javaPrimitiveType
        )
        private val cArc2DFloat: Class<*> = Class.forName("java.awt.geom.Arc2D\$Float")
        private val ctorArc = cArc2DFloat.getConstructor(
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        private val ctorRect = cRect2DFloat.getConstructor(Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val ctorRoundRect = cRoundRect2DFloat.getConstructor(Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val ctorEllipse = cEllipse2DFloat.getConstructor(Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val ctorPath = cPath2DFloat.getConstructor()
        private val ctorLinGrad = cLinearGradient.getConstructor(
            Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            FloatArray::class.java, java.lang.reflect.Array.newInstance(cColor, 0)::class.java
        )

        private val mCreateGraphics = cBufferedImage.getMethod("createGraphics")
        private val mGetWidth = cBufferedImage.getMethod("getWidth")
        private val mGetHeight = cBufferedImage.getMethod("getHeight")
        private val mGetRGB = cBufferedImage.getMethod("getRGB", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        private val mGetSubimage = cBufferedImage.getMethod("getSubimage", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)

        private val mReadImage = cImageIO.getMethod("read", InputStream::class.java)
        private val mWriteImage = cImageIO.getMethod("write", cRenderedImage, String::class.java, File::class.java)

        private val mSetRenderingHint = cGraphics2D.getMethod("setRenderingHint", cHintsKey, Any::class.java)
        private val mScale = cGraphics2D.getMethod("scale", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
        private val mRotate = cGraphics2D.getMethod("rotate", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
        private val mGetTransform = cGraphics2D.getMethod("getTransform")
        private val mSetTransform = cGraphics2D.getMethod("setTransform", cAffineTransform)
        private val mSetColor = cGraphics2D.getMethod("setColor", cColor)
        private val mSetPaint = cGraphics2D.getMethod("setPaint", cPaint)
        private val mGetPaint = cGraphics2D.getMethod("getPaint")
        private val mSetStroke = cGraphics2D.getMethod("setStroke", cStroke)
        private val mSetComposite = cGraphics2D.getMethod("setComposite", cComposite)
        private val mGetComposite = cGraphics2D.getMethod("getComposite")
        private val mSetFont = cGraphics2D.getMethod("setFont", cFont)
        private val mGetFontMetrics = cGraphics2D.getMethod("getFontMetrics", cFont)
        private val mGetClip = cGraphics2D.getMethod("getClip")
        private val mSetClip = cGraphics2D.getMethod("setClip", cShape)
        private val mClip = cGraphics2D.getMethod("clip", cShape)
        private val mFill = cGraphics2D.getMethod("fill", cShape)
        private val mDraw = cGraphics2D.getMethod("draw", cShape)
        private val mDrawString = cGraphics2D.getMethod("drawString", String::class.java, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val mDrawImageSub = cGraphics2D.getMethod(
            "drawImage", cImage,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            cImageObserver
        )
        private val mDispose = cGraphics2D.getMethod("dispose")

        private val mDeriveSize = cFont.getMethod("deriveFont", Float::class.javaPrimitiveType)
        private val mDeriveAttrs = cFont.getMethod("deriveFont", Map::class.java)
        private val mStringWidth = cFontMetrics.getMethod("stringWidth", String::class.java)
        private val mFmAscent = cFontMetrics.getMethod("getAscent")
        private val mFmHeight = cFontMetrics.getMethod("getHeight")

        private val mAlphaGetInstance = cAlphaComposite.getMethod("getInstance", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val srcOverConst = cAlphaComposite.getField("SRC_OVER").getInt(null)

        private val mMoveTo = cPath2DFloat.getMethod("moveTo", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val mLineTo = cPath2DFloat.getMethod("lineTo", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val mCurveTo = cPath2DFloat.getMethod("curveTo", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val mQuadTo = cPath2DFloat.getMethod("quadTo", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        private val mClosePath = cPath2DFloat.getMethod("closePath")

        private val typeIntArgb = cBufferedImage.getField("TYPE_INT_ARGB").getInt(null)
        private val colorWhite = cColor.getField("WHITE").get(null)
        private val attrUnderline = cTextAttribute.getField("UNDERLINE").get(null)
        private val attrUnderlineOn = cTextAttribute.getField("UNDERLINE_ON").get(null)

        fun newBufferedImage(w: Int, h: Int): Any = ctorBufferedImage.newInstance(w, h, typeIntArgb)
        fun createGraphics(img: Any): Any = mCreateGraphics.invoke(img)
        fun imgWidth(img: Any): Int = mGetWidth.invoke(img) as Int
        fun imgHeight(img: Any): Int = mGetHeight.invoke(img) as Int
        fun getRGB(img: Any, x: Int, y: Int): Int = mGetRGB.invoke(img, x, y) as Int
        fun getSubimage(img: Any, x: Int, y: Int, w: Int, h: Int): Any = mGetSubimage.invoke(img, x, y, w, h)
        fun readImage(bytes: ByteArray): Any? = try { mReadImage.invoke(null, ByteArrayInputStream(bytes)) } catch (_: Throwable) { null }
        fun writePng(img: Any, file: File) { mWriteImage.invoke(null, img, "PNG", file) }

        fun enableAntialias(g: Any) {
            mSetRenderingHint.invoke(g, cHints.getField("KEY_ANTIALIASING").get(null), cHints.getField("VALUE_ANTIALIAS_ON").get(null))
            mSetRenderingHint.invoke(g, cHints.getField("KEY_TEXT_ANTIALIASING").get(null), cHints.getField("VALUE_TEXT_ANTIALIAS_ON").get(null))
            mSetRenderingHint.invoke(g, cHints.getField("KEY_INTERPOLATION").get(null), cHints.getField("VALUE_INTERPOLATION_BILINEAR").get(null))
        }

        fun color(argb: Int): Any = ctorColor.newInstance(argb, true)
        fun white(): Any = colorWhite
        fun rect(x: Float, y: Float, w: Float, h: Float): Any = ctorRect.newInstance(x, y, w, h)
        fun roundRect(x: Float, y: Float, w: Float, h: Float, r: Float): Any = ctorRoundRect.newInstance(x, y, w, h, r * 2f, r * 2f)
        fun ellipse(x: Float, y: Float, w: Float, h: Float): Any = ctorEllipse.newInstance(x, y, w, h)
        fun pieArc(x: Float, y: Float, w: Float, h: Float, startDegAwt: Float, extentDegAwt: Float): Any =
            ctorArc.newInstance(x, y, w, h, startDegAwt, extentDegAwt, 2) // Arc2D.PIE = 2
        fun newPath(): Any = ctorPath.newInstance()
        fun moveTo(p: Any, x: Float, y: Float) { mMoveTo.invoke(p, x, y) }
        fun lineTo(p: Any, x: Float, y: Float) { mLineTo.invoke(p, x, y) }
        fun curveTo(p: Any, x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) { mCurveTo.invoke(p, x1, y1, x2, y2, x, y) }
        fun quadTo(p: Any, x1: Float, y1: Float, x: Float, y: Float) { mQuadTo.invoke(p, x1, y1, x, y) }
        fun closePath(p: Any) { mClosePath.invoke(p) }

        fun linearGradient(x0: Float, y0: Float, x1: Float, y1: Float, fractions: FloatArray, colorsArgb: List<Int>): Any {
            val arr = java.lang.reflect.Array.newInstance(cColor, colorsArgb.size)
            for (i in colorsArgb.indices) java.lang.reflect.Array.set(arr, i, color(colorsArgb[i]))
            return ctorLinGrad.newInstance(x0, y0, x1, y1, fractions, arr)
        }

        fun font(family: String, bold: Boolean, italic: Boolean, underline: Boolean, sizePt: Float): Any {
            val style = (if (bold) 1 else 0) or (if (italic) 2 else 0)
            val base = ctorFont.newInstance(family, style, sizePt.roundToInt())
            val sized = mDeriveSize.invoke(base, sizePt)
            return if (underline) mDeriveAttrs.invoke(sized, mapOf(attrUnderline to attrUnderlineOn)) else sized
        }

        fun scale(g: Any, sx: Double, sy: Double) { mScale.invoke(g, sx, sy) }
        fun rotate(g: Any, rad: Double, cx: Double, cy: Double) { mRotate.invoke(g, rad, cx, cy) }
        fun getTransform(g: Any): Any = mGetTransform.invoke(g)
        fun setTransform(g: Any, tx: Any) { mSetTransform.invoke(g, tx) }
        fun setColor(g: Any, c: Any) { mSetColor.invoke(g, c) }
        fun setPaint(g: Any, p: Any) { mSetPaint.invoke(g, p) }
        fun getPaint(g: Any): Any = mGetPaint.invoke(g)
        fun setStroke(g: Any, width: Float, dashKind: String? = null) {
            val d = dashKind?.lowercase()
            if (d != null && d != "solid") {
                val u = width.coerceAtLeast(1f)
                val arr = when (d) {
                    "dot", "sysdot" -> floatArrayOf(u * 1.4f, u * 2.2f)
                    "dash", "sysdash" -> floatArrayOf(u * 4.2f, u * 2.8f)
                    "lgdash" -> floatArrayOf(u * 7.5f, u * 3.2f)
                    else -> floatArrayOf(u * 4.2f, u * 2.8f)
                }
                mSetStroke.invoke(g, ctorDashedStroke.newInstance(width, 0, 0, 10f, arr, 0f))
            } else {
                mSetStroke.invoke(g, ctorBasicStroke.newInstance(width))
            }
        }
        fun getComposite(g: Any): Any = mGetComposite.invoke(g)
        fun setComposite(g: Any, comp: Any) { mSetComposite.invoke(g, comp) }
        fun alphaComposite(alpha: Float): Any = mAlphaGetInstance.invoke(null, srcOverConst, alpha)
        fun setFont(g: Any, f: Any) { mSetFont.invoke(g, f) }
        fun fontMetrics(g: Any, f: Any): Any = mGetFontMetrics.invoke(g, f)
        fun stringWidth(fm: Any, s: String): Float = (mStringWidth.invoke(fm, s) as Int).toFloat()
        fun fmAscent(fm: Any): Float = (mFmAscent.invoke(fm) as Int).toFloat()
        fun fmHeight(fm: Any): Float = (mFmHeight.invoke(fm) as Int).toFloat()
        fun getClip(g: Any): Any? = mGetClip.invoke(g)
        fun setClip(g: Any, s: Any?) { mSetClip.invoke(g, s) }
        fun clip(g: Any, s: Any) { mClip.invoke(g, s) }
        fun fill(g: Any, s: Any) { mFill.invoke(g, s) }
        fun draw(g: Any, s: Any) { mDraw.invoke(g, s) }
        fun drawString(g: Any, s: String, x: Float, y: Float) { mDrawString.invoke(g, s, x, y) }
        fun drawImage(g: Any, sub: Any, dx1: Int, dy1: Int, dx2: Int, dy2: Int, sx2: Int, sy2: Int) {
            mDrawImageSub.invoke(g, sub, dx1, dy1, dx2, dy2, 0, 0, sx2, sy2, null)
        }
        fun dispose(g: Any) { mDispose.invoke(g) }

        fun hasMultipleDistinctColors(img: Any): Boolean {
            val w = imgWidth(img)
            val h = imgHeight(img)
            val first = getRGB(img, 0, 0)
            val stepX = (w / 48).coerceAtLeast(1)
            val stepY = (h / 36).coerceAtLeast(1)
            for (y in 0 until h step stepY) {
                for (x in 0 until w step stepX) {
                    if (getRGB(img, x, y) != first) return true
                }
            }
            return false
        }
    }

    internal data class RenderedContrast(val snippet: String, val ratio: Double, val textArgb: Int, val bgRgb: Int)
    internal data class RenderResult(val image: Any, val contrastAudits: List<RenderedContrast>)

    internal object JvmSlideRenderer {

        fun render(slide: SlideModel, setup: PageSetupSpec, widthPx: Int = 1280): RenderResult {
            val wPt = setup.widthPt.toFloat().coerceAtLeast(1f)
            val hPt = setup.heightPt.toFloat().coerceAtLeast(1f)
            val scale = widthPx.toFloat() / wPt
            val heightPx = (hPt * scale).roundToInt().coerceAtLeast(1)

            val img = JvmAwt.newBufferedImage(widthPx, heightPx)
            val g = JvmAwt.createGraphics(img)
            JvmAwt.enableAntialias(g)
            JvmAwt.scale(g, scale.toDouble(), scale.toDouble())

            when (val bg = slide.background) {
                is SlideBackgroundSpec.Solid -> {
                    JvmAwt.setColor(g, JvmAwt.color(bg.colorArgb))
                    JvmAwt.fill(g, JvmAwt.rect(0f, 0f, wPt, hPt))
                }
                is SlideBackgroundSpec.LinearGradient -> {
                    val oldPaint = JvmAwt.getPaint(g)
                    JvmAwt.setPaint(g, createLinearGradientPaint(0f, 0f, wPt, hPt, bg.angleDeg, bg.stops, bg.startArgb, bg.endArgb))
                    JvmAwt.fill(g, JvmAwt.rect(0f, 0f, wPt, hPt))
                    JvmAwt.setPaint(g, oldPaint)
                }
                is SlideBackgroundSpec.Image -> {
                    JvmAwt.setColor(g, JvmAwt.white())
                    JvmAwt.fill(g, JvmAwt.rect(0f, 0f, wPt, hPt))
                    bg.imageSource?.readBytes()?.let { JvmAwt.readImage(it) }?.let { bmp ->
                        drawCroppedImage(g, bmp, 0f, 0f, wPt, hPt, bg.alphaPct, bg.cropLeftPct, bg.cropTopPct, bg.cropRightPct, bg.cropBottomPct)
                    }
                }
            }

            val contrastAudits = mutableListOf<RenderedContrast>()
            for (el in slide.elements) {
                drawElement(g, img, scale, el, setup, contrastAudits)
            }
            JvmAwt.dispose(g)
            return RenderResult(img, contrastAudits)
        }

        private fun createLinearGradientPaint(
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            angleDeg: Float,
            stops: List<Pair<Float, Int>>,
            startArgb: Int,
            endArgb: Int
        ): Any {
            val rad = Math.toRadians(angleDeg.toDouble())
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            val cx = x + w / 2f
            val cy = y + h / 2f
            val halfSpan = (abs(w * dx) + abs(h * dy)) / 2f
            val x0 = cx - dx * halfSpan
            val y0 = cy - dy * halfSpan
            val x1 = cx + dx * halfSpan
            val y1 = cy + dy * halfSpan
            if (abs(x1 - x0) < 0.01f && abs(y1 - y0) < 0.01f) return JvmAwt.color(startArgb)
            val rawStops = if (stops.size >= 2) stops else listOf(0f to startArgb, 1f to endArgb)
            val dedup = mutableListOf<Pair<Float, Int>>()
            var prevF = -1f
            for ((pos, clr) in rawStops) {
                val f = pos.coerceIn(0f, 1f)
                val adj = if (f <= prevF) (prevF + 0.001f).coerceAtMost(1f) else f
                if (adj > prevF) {
                    dedup.add(adj to clr)
                    prevF = adj
                }
            }
            if (dedup.size < 2) return JvmAwt.color(startArgb)
            return JvmAwt.linearGradient(
                x0, y0, x1, y1,
                dedup.map { it.first }.toFloatArray(),
                dedup.map { it.second }
            )
        }

        private fun drawCroppedImage(
            g: Any,
            bmp: Any,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            alphaPct: Float,
            cropL: Float,
            cropT: Float,
            cropR: Float,
            cropB: Float
        ) {
            val bw = JvmAwt.imgWidth(bmp)
            val bh = JvmAwt.imgHeight(bmp)
            val srcL = (bw * cropL).roundToInt().coerceIn(0, bw - 1)
            val srcT = (bh * cropT).roundToInt().coerceIn(0, bh - 1)
            val srcR = (bw * (1f - cropR)).roundToInt().coerceIn(srcL + 1, bw)
            val srcB = (bh * (1f - cropB)).roundToInt().coerceIn(srcT + 1, bh)
            val oldComp = JvmAwt.getComposite(g)
            if (alphaPct < 0.999f) {
                JvmAwt.setComposite(g, JvmAwt.alphaComposite(alphaPct.coerceIn(0f, 1f)))
            }
            val sub = JvmAwt.getSubimage(bmp, srcL, srcT, srcR - srcL, srcB - srcT)
            JvmAwt.drawImage(g, sub, x.roundToInt(), y.roundToInt(), (x + w).roundToInt(), (y + h).roundToInt(), srcR - srcL, srcB - srcT)
            JvmAwt.setComposite(g, oldComp)
        }

        private fun drawElement(
            g: Any,
            canvasImg: Any,
            scale: Float,
            el: SlideElement,
            setup: PageSetupSpec,
            contrastAudits: MutableList<RenderedContrast>
        ) {
            val x = el.xPt.toFloat()
            val y = el.yPt.toFloat()
            val w = el.widthPt.toFloat()
            val h = el.heightPt.toFloat()
            val oldTx = JvmAwt.getTransform(g)
            if (el.rotationDeg != 0f) {
                JvmAwt.rotate(g, Math.toRadians(el.rotationDeg.toDouble()), (x + w / 2f).toDouble(), (y + h / 2f).toDouble())
            }

            when (el) {
                is SlideElement.ShapeElement -> {
                    val fillPaint: Any? = when {
                        el.fillColorArgb != null && (el.fillGradientEndArgb != null || el.gradientStops.size >= 2) ->
                            createLinearGradientPaint(x, y, w, h, el.gradientAngleDeg, el.gradientStops, el.fillColorArgb, el.fillGradientEndArgb ?: el.fillColorArgb)
                        el.fillColorArgb != null -> JvmAwt.color(el.fillColorArgb)
                        else -> null
                    }
                    val strokeColor = el.strokeColorArgb?.let { JvmAwt.color(it) }

                    if (el.customGeometry != null) {
                        val path = buildCustomPath(el.customGeometry, x, y, w, h, el.flipH, el.flipV)
                        if (fillPaint != null) {
                            JvmAwt.setPaint(g, fillPaint)
                            JvmAwt.fill(g, path)
                        }
                        if (strokeColor != null) {
                            JvmAwt.setColor(g, strokeColor)
                            JvmAwt.setStroke(g, el.strokeWidthPt.coerceAtLeast(0.5f), el.strokeDashKind)
                            JvmAwt.draw(g, path)
                        }
                    } else {
                        val awtShape = buildPresetShape(el.shapeKind, x, y, w, h, el.flipH, el.flipV, el.cornerRadiusRatio)
                        if (fillPaint != null && el.shapeKind != ShapeKind.LINE && el.shapeKind != ShapeKind.STRAIGHT_CONNECTOR && el.shapeKind != ShapeKind.ARC) {
                            JvmAwt.setPaint(g, fillPaint)
                            JvmAwt.fill(g, awtShape)
                        }
                        if (strokeColor != null) {
                            JvmAwt.setColor(g, strokeColor)
                            JvmAwt.setStroke(g, el.strokeWidthPt.coerceAtLeast(0.5f), el.strokeDashKind)
                            JvmAwt.draw(g, awtShape)
                        }
                    }
                    drawShapeText(g, canvasImg, scale, el, x, y, w, h, setup, contrastAudits)
                }
                is SlideElement.ImageElement -> {
                    val bytes = el.imageSource?.readBytes() ?: el.imageBytes.takeIf { it.isNotEmpty() }
                    bytes?.let { JvmAwt.readImage(it) }?.let { bmp ->
                        drawCroppedImage(g, bmp, x, y, w, h, el.alphaPct, el.cropLeftPct, el.cropTopPct, el.cropRightPct, el.cropBottomPct)
                    }
                }
                is SlideElement.TableElement -> {
                    val rows = el.rows.size.coerceAtLeast(1)
                    val cols = el.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                    val rawColW = if (el.colWidthsPt.size == cols) el.colWidthsPt else List(cols) { w.toDouble() / cols }
                    val colScale = w / rawColW.sum().toFloat().coerceAtLeast(1f)
                    val rawRowH = if (el.rowHeightsPt.size == rows) el.rowHeightsPt else List(rows) { h.toDouble() / rows }
                    val rowScale = h / rawRowH.sum().toFloat().coerceAtLeast(1f)
                    val rowYs = FloatArray(rows + 1)
                    rowYs[0] = y
                    for (r in 0 until rows) rowYs[r + 1] = rowYs[r] + rawRowH[r].toFloat() * rowScale

                    for (r in 0 until rows) {
                        var cx = x
                        val cy = rowYs[r]
                        for (c in 0 until cols) {
                            val cw = rawColW[c].toFloat() * colScale
                            val isVMergeCont = el.cellVMergeContinue.getOrNull(r)?.getOrNull(c) == true
                            val gSpan = (el.cellGridSpans.getOrNull(r)?.getOrNull(c) ?: 1).coerceIn(1, cols - c)
                            val rSpan = (el.cellRowSpans.getOrNull(r)?.getOrNull(c) ?: 1).coerceIn(1, rows - r)
                            var mw = 0f
                            for (sc in c until (c + gSpan)) mw += rawColW[sc].toFloat() * colScale
                            val mh = (rowYs[(r + rSpan).coerceAtMost(rows)] - cy).coerceAtLeast(8f)
                            if (!isVMergeCont) {
                                val bgArgb = el.cellFills.getOrNull(r)?.getOrNull(c) ?: if (r == 0) el.headerFillArgb else el.cellFillArgb
                                val rect = JvmAwt.rect(cx, cy, mw, mh)
                                JvmAwt.setColor(g, JvmAwt.color(bgArgb))
                                JvmAwt.fill(g, rect)
                                val bdr = el.cellBorders.getOrNull(r)?.getOrNull(c)
                                val bdrClr = bdr?.top?.colorArgb ?: bdr?.left?.colorArgb ?: 0xFFD9D3B8.toInt()
                                val bdrW = bdr?.top?.widthPt ?: 0.55f
                                if (bdr?.top?.isHidden != true) {
                                    JvmAwt.setColor(g, JvmAwt.color(bdrClr))
                                    JvmAwt.setStroke(g, bdrW)
                                    JvmAwt.draw(g, rect)
                                }

                                val isDarkBg = luminance(bgArgb) < 0.25
                                val txtClr = el.cellTextColors.getOrNull(r)?.getOrNull(c) ?: if (isDarkBg) 0xFFFFFFFF.toInt() else 0xFF1E293B.toInt()
                                val txtBold = el.cellTextBold.getOrNull(r)?.getOrNull(c) ?: (r == 0)
                                val txtSz = (el.cellFontSizesPt.getOrNull(r)?.getOrNull(c) ?: 10.5f).coerceIn(6f, 24f)
                                val align = el.cellAlignments.getOrNull(r)?.getOrNull(c) ?: TextAlignMode.LEFT
                                val vAnchor = el.cellVerticalAnchors.getOrNull(r)?.getOrNull(c) ?: TextVerticalAnchor.MIDDLE
                                val paras = el.cellParagraphs.getOrNull(r)?.getOrNull(c)?.takeIf { it.isNotEmpty() }
                                    ?: listOf(SlideTextParagraph(listOf(TextRunSpec(el.rows.getOrNull(r)?.getOrNull(c).orEmpty(), fontSizePt = txtSz, bold = txtBold, colorArgb = txtClr)), alignment = align))
                                val cellShape = SlideElement.ShapeElement(
                                    xPt = cx.toDouble(),
                                    yPt = cy.toDouble(),
                                    widthPt = mw.toDouble(),
                                    heightPt = mh.toDouble(),
                                    paragraphs = paras,
                                    verticalAnchor = vAnchor,
                                    autoFitFont = true,
                                    insetLeftPt = 5f,
                                    insetRightPt = 5f,
                                    insetTopPt = 2f,
                                    insetBottomPt = 2f
                                )
                                drawShapeText(g, canvasImg, scale, cellShape, cx, cy, mw, mh, setup, mutableListOf())
                            }
                            cx += cw
                        }
                    }
                }
                is SlideElement.ChartElement -> {
                    drawJvmChart(g, el.chart, x, y, w, h)
                }
            }
            JvmAwt.setTransform(g, oldTx)
        }

        private fun buildCustomPath(
            geom: CustomGeometrySpec,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            flipH: Boolean,
            flipV: Boolean
        ): Any {
            val pw = geom.pathWidth.toFloat().coerceAtLeast(1f)
            val ph = geom.pathHeight.toFloat().coerceAtLeast(1f)
            fun mx(px: Double): Float {
                val nx = (px.toFloat() / pw).coerceIn(-0.5f, 1.5f)
                return x + (if (flipH) 1f - nx else nx) * w
            }
            fun my(py: Double): Float {
                val ny = (py.toFloat() / ph).coerceIn(-0.5f, 1.5f)
                return y + (if (flipV) 1f - ny else ny) * h
            }
            val p = JvmAwt.newPath()
            for (cmd in geom.commands) {
                when (cmd) {
                    is CustomPathCmd.MoveTo -> JvmAwt.moveTo(p, mx(cmd.x), my(cmd.y))
                    is CustomPathCmd.LineTo -> JvmAwt.lineTo(p, mx(cmd.x), my(cmd.y))
                    is CustomPathCmd.CubicTo -> JvmAwt.curveTo(p, mx(cmd.x1), my(cmd.y1), mx(cmd.x2), my(cmd.y2), mx(cmd.x), my(cmd.y))
                    is CustomPathCmd.QuadTo -> JvmAwt.quadTo(p, mx(cmd.x1), my(cmd.y1), mx(cmd.x), my(cmd.y))
                    CustomPathCmd.Close -> JvmAwt.closePath(p)
                }
            }
            return p
        }

        private fun buildPresetShape(
            kind: ShapeKind,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            flipH: Boolean,
            flipV: Boolean,
            cornerRadiusRatio: Float? = null
        ): Any {
            val p = JvmAwt.newPath()
            when (kind) {
                ShapeKind.RECTANGLE, ShapeKind.TEXT_BOX, ShapeKind.CALLOUT_RECT, ShapeKind.FLOW_PROCESS ->
                    return JvmAwt.rect(x, y, w, h)
                ShapeKind.ROUNDED_RECT, ShapeKind.ROUND_2_RECT -> {
                    val r = if (cornerRadiusRatio != null) minOf(w, h) * cornerRadiusRatio.coerceIn(0f, 0.5f) else (minOf(w, h) * 0.16667f).coerceAtMost(14f)
                    return JvmAwt.roundRect(x, y, w, h, r)
                }
                ShapeKind.SNIP_RECT, ShapeKind.SNIP_2_RECT -> {
                    val c = minOf(w, h) * 0.2f
                    JvmAwt.moveTo(p, x + c, y)
                    JvmAwt.lineTo(p, x + w - c, y)
                    JvmAwt.lineTo(p, x + w, y + c)
                    JvmAwt.lineTo(p, x + w, y + h)
                    JvmAwt.lineTo(p, x, y + h)
                    JvmAwt.lineTo(p, x, y + c)
                    JvmAwt.closePath(p)
                }
                ShapeKind.ELLIPSE, ShapeKind.DONUT, ShapeKind.ARC, ShapeKind.TEARDROP ->
                    return JvmAwt.ellipse(x, y, w, h)
                ShapeKind.TRIANGLE -> {
                    JvmAwt.moveTo(p, x + w / 2f, y); JvmAwt.lineTo(p, x + w, y + h); JvmAwt.lineTo(p, x, y + h); JvmAwt.closePath(p)
                }
                ShapeKind.RIGHT_TRIANGLE -> {
                    JvmAwt.moveTo(p, x, y); JvmAwt.lineTo(p, x + w, y + h); JvmAwt.lineTo(p, x, y + h); JvmAwt.closePath(p)
                }
                ShapeKind.DIAMOND -> {
                    JvmAwt.moveTo(p, x + w / 2f, y); JvmAwt.lineTo(p, x + w, y + h / 2f); JvmAwt.lineTo(p, x + w / 2f, y + h); JvmAwt.lineTo(p, x, y + h / 2f); JvmAwt.closePath(p)
                }
                ShapeKind.PARALLELOGRAM -> {
                    val s = w * 0.18f
                    JvmAwt.moveTo(p, x + s, y); JvmAwt.lineTo(p, x + w, y); JvmAwt.lineTo(p, x + w - s, y + h); JvmAwt.lineTo(p, x, y + h); JvmAwt.closePath(p)
                }
                ShapeKind.TRAPEZOID -> {
                    val s = w * 0.18f
                    JvmAwt.moveTo(p, x + s, y); JvmAwt.lineTo(p, x + w - s, y); JvmAwt.lineTo(p, x + w, y + h); JvmAwt.lineTo(p, x, y + h); JvmAwt.closePath(p)
                }
                ShapeKind.CHEVRON -> {
                    val tip = w * 0.2f
                    JvmAwt.moveTo(p, x, y); JvmAwt.lineTo(p, x + w - tip, y); JvmAwt.lineTo(p, x + w, y + h / 2f); JvmAwt.lineTo(p, x + w - tip, y + h); JvmAwt.lineTo(p, x, y + h); JvmAwt.lineTo(p, x + tip, y + h / 2f); JvmAwt.closePath(p)
                }
                ShapeKind.HOME_PLATE -> {
                    val tip = w * 0.2f
                    JvmAwt.moveTo(p, x, y); JvmAwt.lineTo(p, x + w - tip, y); JvmAwt.lineTo(p, x + w, y + h / 2f); JvmAwt.lineTo(p, x + w - tip, y + h); JvmAwt.lineTo(p, x, y + h); JvmAwt.closePath(p)
                }
                ShapeKind.PENTAGON -> polygonPath(p, x, y, w, h, 5)
                ShapeKind.HEXAGON -> polygonPath(p, x, y, w, h, 6)
                ShapeKind.STAR_5 -> starPath(p, x, y, w, h, 5)
                ShapeKind.ARROW_RIGHT -> {
                    JvmAwt.moveTo(p, x, y + h * 0.25f); JvmAwt.lineTo(p, x + w * 0.65f, y + h * 0.25f); JvmAwt.lineTo(p, x + w * 0.65f, y)
                    JvmAwt.lineTo(p, x + w, y + h / 2f); JvmAwt.lineTo(p, x + w * 0.65f, y + h); JvmAwt.lineTo(p, x + w * 0.65f, y + h * 0.75f); JvmAwt.lineTo(p, x, y + h * 0.75f); JvmAwt.closePath(p)
                }
                ShapeKind.ARROW_LEFT -> {
                    JvmAwt.moveTo(p, x + w, y + h * 0.25f); JvmAwt.lineTo(p, x + w * 0.35f, y + h * 0.25f); JvmAwt.lineTo(p, x + w * 0.35f, y)
                    JvmAwt.lineTo(p, x, y + h / 2f); JvmAwt.lineTo(p, x + w * 0.35f, y + h); JvmAwt.lineTo(p, x + w * 0.35f, y + h * 0.75f); JvmAwt.lineTo(p, x + w, y + h * 0.75f); JvmAwt.closePath(p)
                }
                ShapeKind.UP_ARROW -> {
                    JvmAwt.moveTo(p, x + w / 2f, y); JvmAwt.lineTo(p, x + w, y + h * 0.35f); JvmAwt.lineTo(p, x + w * 0.75f, y + h * 0.35f)
                    JvmAwt.lineTo(p, x + w * 0.75f, y + h); JvmAwt.lineTo(p, x + w * 0.25f, y + h); JvmAwt.lineTo(p, x + w * 0.25f, y + h * 0.35f); JvmAwt.lineTo(p, x, y + h * 0.35f); JvmAwt.closePath(p)
                }
                ShapeKind.DOWN_ARROW -> {
                    JvmAwt.moveTo(p, x + w * 0.25f, y); JvmAwt.lineTo(p, x + w * 0.75f, y); JvmAwt.lineTo(p, x + w * 0.75f, y + h * 0.65f)
                    JvmAwt.lineTo(p, x + w, y + h * 0.65f); JvmAwt.lineTo(p, x + w / 2f, y + h); JvmAwt.lineTo(p, x, y + h * 0.65f); JvmAwt.lineTo(p, x + w * 0.25f, y + h * 0.65f); JvmAwt.closePath(p)
                }
                ShapeKind.LINE, ShapeKind.STRAIGHT_CONNECTOR -> {
                    when {
                        h > w * 2.5f -> { JvmAwt.moveTo(p, x + w / 2f, y); JvmAwt.lineTo(p, x + w / 2f, y + h) }
                        w > h * 2.5f -> { JvmAwt.moveTo(p, x, y + h / 2f); JvmAwt.lineTo(p, x + w, y + h / 2f) }
                        else -> {
                            JvmAwt.moveTo(p, if (flipH) x + w else x, if (flipV) y + h else y)
                            JvmAwt.lineTo(p, if (flipH) x else x + w, if (flipV) y else y + h)
                        }
                    }
                }
            }
            return p
        }

        private fun polygonPath(p: Any, x: Float, y: Float, w: Float, h: Float, sides: Int) {
            val cx = x + w / 2f; val cy = y + h / 2f; val rx = w / 2f; val ry = h / 2f
            for (i in 0 until sides) {
                val ang = Math.toRadians(-90.0 + (360.0 / sides) * i)
                val px = cx + (rx * cos(ang)).toFloat(); val py = cy + (ry * sin(ang)).toFloat()
                if (i == 0) JvmAwt.moveTo(p, px, py) else JvmAwt.lineTo(p, px, py)
            }
            JvmAwt.closePath(p)
        }

        private fun starPath(p: Any, x: Float, y: Float, w: Float, h: Float, points: Int) {
            val cx = x + w / 2f; val cy = y + h / 2f; val rxO = w / 2f; val ryO = h / 2f
            for (i in 0 until points * 2) {
                val ang = Math.toRadians(-90.0 + (180.0 / points) * i)
                val mult = if (i % 2 == 0) 1f else 0.42f
                val px = cx + (rxO * mult * cos(ang)).toFloat(); val py = cy + (ryO * mult * sin(ang)).toFloat()
                if (i == 0) JvmAwt.moveTo(p, px, py) else JvmAwt.lineTo(p, px, py)
            }
            JvmAwt.closePath(p)
        }

        private data class WSpan(val text: String, val run: TextRunSpec, val width: Float)
        private data class WLine(
            val spans: List<WSpan>,
            val totalWidth: Float,
            val heightPt: Float,
            val ascentPt: Float,
            val alignment: TextAlignMode,
            val leftIndentPt: Float = 0f,
            val bulletText: String? = null,
            val bulletRun: TextRunSpec? = null,
            val bulletXOffPt: Float = 0f,
            val spaceBeforePt: Float = 0f,
            val spaceAfterPt: Float = 0f
        )

        private fun drawJvmChart(g: Any, chart: ChartSpec, x: Float, y: Float, w: Float, h: Float) {
            val oldClip = JvmAwt.getClip(g)
            JvmAwt.clip(g, JvmAwt.rect(x, y, w, h))
            if (chart.backgroundFillArgb != null) {
                JvmAwt.setColor(g, JvmAwt.color(chart.backgroundFillArgb))
                JvmAwt.fill(g, JvmAwt.rect(x, y, w, h))
            }
            val groups = chart.plotGroups.filter { grp -> grp.series.any { it.values.isNotEmpty() } }
            if (groups.isEmpty()) {
                JvmAwt.setClip(g, oldClip)
                return
            }
            var cLeft = x + 4f
            var cTop = y + 4f
            val cRight = x + w - 4f
            var cBottom = y + h - 4f

            if (!chart.title.isNullOrBlank()) {
                val tf = JvmAwt.font("SansSerif", chart.titleBold, false, false, chart.titleFontSizePt)
                JvmAwt.setFont(g, tf)
                val fm = JvmAwt.fontMetrics(g, tf)
                val tw = JvmAwt.stringWidth(fm, chart.title)
                JvmAwt.setColor(g, JvmAwt.color(chart.titleColorArgb))
                JvmAwt.drawString(g, chart.title, (cLeft + cRight - tw) * 0.5f, cTop + chart.titleFontSizePt)
                cTop += chart.titleFontSizePt * 1.35f
            }

            val first = groups.first()
            if (chart.legendPos == ChartLegendPos.TOP || chart.legendPos == ChartLegendPos.BOTTOM) {
                val entries = first.series.map { (it.name.ifBlank { "Series" }) to it.fillColorArgb }
                val lf = JvmAwt.font("SansSerif", false, false, false, chart.legendFontSizePt)
                JvmAwt.setFont(g, lf)
                val lfm = JvmAwt.fontMetrics(g, lf)
                val sw = chart.legendFontSizePt * 0.68f
                val gap = 13f
                val totalW = entries.sumOf { (sw + 4.5f + JvmAwt.stringWidth(lfm, it.first)).toDouble() }.toFloat() + gap * (entries.size - 1).coerceAtLeast(0)
                var lx = cLeft + ((cRight - cLeft - totalW).coerceAtLeast(0f)) * 0.5f
                val ly = if (chart.legendPos == ChartLegendPos.TOP) cTop + chart.legendFontSizePt else cBottom - 3f
                for ((lbl, clr) in entries) {
                    JvmAwt.setColor(g, JvmAwt.color(clr))
                    JvmAwt.fill(g, JvmAwt.rect(lx, ly - sw * 0.88f, sw, sw))
                    JvmAwt.setColor(g, JvmAwt.color(chart.legendColorArgb))
                    JvmAwt.drawString(g, lbl, lx + sw + 4.5f, ly)
                    lx += sw + 4.5f + JvmAwt.stringWidth(lfm, lbl) + gap
                }
                if (chart.legendPos == ChartLegendPos.TOP) cTop += chart.legendFontSizePt * 1.45f + 4f
                else cBottom -= chart.legendFontSizePt * 1.45f + 4f
            }

            when (first.kind) {
                ChartPlotKind.BAR_HORIZONTAL -> {
                    val serList = first.series
                    val catCount = serList.maxOf { max(it.values.size, it.categories.size) }
                    if (catCount > 0) {
                        val cats = List(catCount) { idx -> serList.firstNotNullOfOrNull { it.categories.getOrNull(idx)?.takeIf { s -> s.isNotBlank() } } ?: "${idx + 1}" }
                        val ordered = if (chart.catAxis.reversed) (0 until catCount).toList() else (catCount - 1 downTo 0).toList()
                        val cf = JvmAwt.font("SansSerif", chart.catAxis.labelBold, false, false, chart.catAxis.labelFontSizePt)
                        JvmAwt.setFont(g, cf)
                        val cfm = JvmAwt.fontMetrics(g, cf)
                        val widestCat = cats.maxOfOrNull { JvmAwt.stringWidth(cfm, it) } ?: 0f
                        val catColW = if (chart.catAxis.visible) (widestCat + 6f).coerceIn(24f, (cRight - cLeft) * 0.45f) else 0f
                        val pLeft = cLeft + catColW + (if (chart.catAxis.majorTickOut) 4.5f else 2f)
                        val pTop = cTop + 3f
                        val pBottom = cBottom - 3f
                        val pH = (pBottom - pTop).coerceAtLeast(16f)
                        val isStack = first.grouping == ChartGrouping.STACKED || first.grouping == ChartGrouping.PERCENT_STACKED
                        var dMax = 0.0
                        for (ci in 0 until catCount) {
                            val s = if (isStack) serList.sumOf { max(0.0, it.values.getOrNull(ci) ?: 0.0) } else serList.maxOf { it.values.getOrNull(ci) ?: 0.0 }
                            dMax = max(dMax, s)
                        }
                        val axMax = (chart.valAxis.maxVal ?: dMax).coerceAtLeast(1.0)
                        val rightPad = if (!isStack && chart.valAxis.maxVal == null) 26f else 12f
                        val pRight = (cRight - rightPad).coerceAtLeast(pLeft + 24f)
                        val pW = pRight - pLeft
                        val slotH = pH / catCount
                        val barH = (slotH / (1f + (first.gapWidthPct / 100f).coerceIn(0.15f, 4f))).coerceIn(3f, slotH * 0.86f)

                        ordered.forEachIndexed { slot, ci ->
                            val cy = pTop + (slot + 0.5f) * slotH
                            if (chart.catAxis.visible) {
                                JvmAwt.setFont(g, cf)
                                JvmAwt.setColor(g, JvmAwt.color(chart.catAxis.labelColorArgb))
                                val cw = JvmAwt.stringWidth(cfm, cats[ci])
                                JvmAwt.drawString(g, cats[ci], pLeft - 5f - cw, cy + chart.catAxis.labelFontSizePt * 0.34f)
                            }
                            if (isStack) {
                                var acc = 0.0
                                for (s in serList) {
                                    val rv = s.values.getOrNull(ci) ?: 0.0
                                    val x0 = pLeft + ((acc / axMax).toFloat().coerceIn(0f, 1f)) * pW
                                    acc += max(0.0, rv)
                                    val x1 = pLeft + ((acc / axMax).toFloat().coerceIn(0f, 1f)) * pW
                                    val clr = s.pointFillOverrides[ci] ?: s.fillColorArgb
                                    if (x1 - x0 >= 0.4f) {
                                        JvmAwt.setColor(g, JvmAwt.color(clr))
                                        JvmAwt.fill(g, JvmAwt.rect(x0, cy - barH * 0.5f, x1 - x0, barH))
                                    }
                                    val dl = s.pointDataLabels[ci] ?: s.defaultDataLabels ?: first.groupDataLabels
                                    if (dl != null && dl.hasVisibleContent) {
                                        val txt = OoxmlChartParser.formatChartNumber(rv, dl.numFmt)
                                        if (txt.isNotEmpty()) {
                                            val sz = (dl.fontSizePt ?: 10f).coerceIn(6.5f, 13f)
                                            val df = JvmAwt.font("SansSerif", dl.bold ?: false, false, false, sz)
                                            val dfm = JvmAwt.fontMetrics(g, df)
                                            val tw = JvmAwt.stringWidth(dfm, txt)
                                            if (x1 - x0 >= tw * 0.7f) {
                                                JvmAwt.setFont(g, df)
                                                JvmAwt.setColor(g, JvmAwt.color(dl.colorArgb ?: 0xFFFFFFFF.toInt()))
                                                JvmAwt.drawString(g, txt, (x0 + x1 - tw) * 0.5f, cy + sz * 0.35f)
                                            }
                                        }
                                    }
                                }
                            } else {
                                val singleH = barH / serList.size.coerceAtLeast(1)
                                serList.forEachIndexed { si, s ->
                                    val rv = s.values.getOrNull(ci) ?: 0.0
                                    val bTop = cy - barH * 0.5f + si * singleH
                                    val x1 = pLeft + ((rv / axMax).toFloat().coerceIn(0f, 1f)) * pW
                                    val clr = s.pointFillOverrides[ci] ?: s.fillColorArgb
                                    if (x1 - pLeft >= 0.5f) {
                                        JvmAwt.setColor(g, JvmAwt.color(clr))
                                        JvmAwt.fill(g, JvmAwt.rect(pLeft, bTop, x1 - pLeft, singleH))
                                    }
                                    val dl = s.pointDataLabels[ci] ?: s.defaultDataLabels ?: first.groupDataLabels
                                    if (dl != null && dl.hasVisibleContent) {
                                        val txt = OoxmlChartParser.formatChartNumber(rv, dl.numFmt)
                                        if (txt.isNotEmpty()) {
                                            val sz = (dl.fontSizePt ?: 10.5f).coerceIn(6.5f, 13f)
                                            val df = JvmAwt.font("SansSerif", dl.bold ?: false, false, false, sz)
                                            JvmAwt.setFont(g, df)
                                            JvmAwt.setColor(g, JvmAwt.color(dl.colorArgb ?: chart.catAxis.labelColorArgb))
                                            JvmAwt.drawString(g, txt, x1 + 4.5f, bTop + singleH * 0.5f + sz * 0.35f)
                                        }
                                    }
                                }
                            }
                        }
                        if (chart.catAxis.visible && chart.catAxis.lineColorArgb != null) {
                            JvmAwt.setColor(g, JvmAwt.color(chart.catAxis.lineColorArgb))
                            JvmAwt.setStroke(g, chart.catAxis.lineWidthPt.coerceAtLeast(0.75f))
                            val sp = JvmAwt.newPath()
                            JvmAwt.moveTo(sp, pLeft, pTop); JvmAwt.lineTo(sp, pLeft, pBottom)
                            if (chart.catAxis.majorTickOut) {
                                for (i in 0..catCount) {
                                    val ty = pTop + i * slotH
                                    JvmAwt.moveTo(sp, pLeft - 3.5f, ty); JvmAwt.lineTo(sp, pLeft, ty)
                                }
                            }
                            JvmAwt.draw(g, sp)
                        }
                    }
                }
                ChartPlotKind.PIE, ChartPlotKind.DOUGHNUT -> {
                    val ser = first.series.firstOrNull()
                    val tot = ser?.values?.sumOf { abs(it) } ?: 0.0
                    if (ser != null && tot > 0.0) {
                        val r = min(cRight - cLeft, cBottom - cTop) * 0.38f
                        val cx = (cLeft + cRight) * 0.5f
                        val cy = (cTop + cBottom) * 0.5f
                        var awtStart = 90f - first.firstSliceAngleDeg
                        for (i in ser.values.indices) {
                            val sweep = ((abs(ser.values[i]) / tot) * 360.0).toFloat()
                            val clr = ser.pointFillOverrides[i] ?: first.paletteColors.getOrElse(i % first.paletteColors.size.coerceAtLeast(1)) { ser.fillColorArgb }
                            JvmAwt.setColor(g, JvmAwt.color(clr))
                            JvmAwt.fill(g, JvmAwt.pieArc(cx - r, cy - r, r * 2f, r * 2f, awtStart, -sweep))
                            awtStart -= sweep
                        }
                        if (first.kind == ChartPlotKind.DOUGHNUT) {
                            val hr = r * (first.holeSizePct / 100f).coerceIn(0.2f, 0.85f)
                            JvmAwt.setColor(g, JvmAwt.white())
                            JvmAwt.fill(g, JvmAwt.ellipse(cx - hr, cy - hr, hr * 2f, hr * 2f))
                        }
                    }
                }
                else -> {
                    val serList = first.series
                    val catCount = serList.maxOfOrNull { it.values.size } ?: 0
                    if (catCount > 0) {
                        val pLeft = cLeft + 24f
                        val pRight = cRight - 6f
                        val pTop = cTop + 8f
                        val pBottom = cBottom - 20f
                        val pW = (pRight - pLeft).coerceAtLeast(16f)
                        val pH = (pBottom - pTop).coerceAtLeast(16f)
                        val dMax = serList.flatMap { it.values }.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
                        val slotW = pW / catCount
                        val clusterW = (slotW * 0.62f).coerceAtLeast(3f)
                        for (ci in 0 until catCount) {
                            val sw = clusterW / serList.size.coerceAtLeast(1)
                            val cl = pLeft + (ci + 0.5f) * slotW - clusterW * 0.5f
                            serList.forEachIndexed { si, s ->
                                val rv = s.values.getOrNull(ci) ?: 0.0
                                val bh = ((rv / dMax).toFloat().coerceIn(0f, 1f)) * pH
                                JvmAwt.setColor(g, JvmAwt.color(s.pointFillOverrides[ci] ?: s.fillColorArgb))
                                JvmAwt.fill(g, JvmAwt.rect(cl + si * sw, pBottom - bh, sw, bh))
                            }
                        }
                    }
                }
            }
            JvmAwt.setClip(g, oldClip)
        }

        private fun awtFont(run: TextRunSpec, scale: Float): Any {
            val family = when {
                run.fontFamily.contains("Times", true) || run.fontFamily.contains("Georgia", true) -> "Serif"
                run.fontFamily.contains("Courier", true) -> "Monospaced"
                else -> "SansSerif"
            }
            val size = (run.fontSizePt * scale).coerceAtLeast(6f)
            return JvmAwt.font(family, run.bold, run.italic, run.underline, size)
        }

        private fun drawShapeText(
            g: Any,
            canvasImg: Any,
            canvasScale: Float,
            el: SlideElement.ShapeElement,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            setup: PageSetupSpec,
            contrastAudits: MutableList<RenderedContrast>
        ) {
            if (el.paragraphs.isEmpty()) return
            val availW = (w - el.insetLeftPt - el.insetRightPt).coerceAtLeast(16f)
            val availH = (h - el.insetTopPt - el.insetBottomPt).coerceAtLeast(12f)

            fun layout(scale: Float): List<WLine> {
                val lines = mutableListOf<WLine>()
                val lastIdx = el.paragraphs.lastIndex
                el.paragraphs.forEachIndexed { pIdx, p ->
                    val spBef = if (pIdx > 0) p.spaceBeforePt * scale else 0f
                    val spAft = if (pIdx < lastIdx) p.spaceAfterPt * scale else 0f
                    if (p.isSpacerOnly) {
                        val spSz = (p.runs.firstOrNull()?.fontSizePt ?: 14f) * scale
                        lines.add(WLine(emptyList(), 0f, spSz * 0.9f, spSz * 0.7f, p.alignment, spaceBeforePt = spBef, spaceAfterPt = spAft))
                        return@forEachIndexed
                    }
                    val firstRun = p.runs.firstOrNull() ?: TextRunSpec("")
                    val bulletRun = if (p.bulleted) firstRun.copy(
                        text = p.bulletChar,
                        fontSizePt = firstRun.fontSizePt * p.bulletSizePct,
                        colorArgb = p.bulletColorArgb ?: firstRun.colorArgb
                    ) else null
                    val bulletAdv = if (bulletRun != null) {
                        val bfm = JvmAwt.fontMetrics(g, awtFont(bulletRun, scale))
                        JvmAwt.stringWidth(bfm, "${p.bulletChar} ")
                    } else 0f
                    val rawMarL = (p.marginLeftPt * scale).coerceIn(0f, availW * 0.45f)
                    val rawFirst = (p.marginLeftPt + p.firstLineIndentPt) * scale
                    val bOff = if (p.bulleted) rawFirst.coerceAtLeast(0f) else 0f
                    val firstIndent = if (p.bulleted) max(rawMarL, bOff + bulletAdv) else rawFirst.coerceAtLeast(0f)
                    val contIndent = if (p.bulleted) max(rawMarL, bOff + bulletAdv) else rawMarL

                    val pLines = mutableListOf<WLine>()
                    val cur = mutableListOf<WSpan>()
                    var curW = 0f

                    fun curIndent(): Float = if (pLines.isEmpty()) firstIndent else contIndent
                    fun curAvail(): Float = (availW - curIndent()).coerceAtLeast(12f)

                    fun flush() {
                        val maxH = cur.maxOfOrNull { it.run.fontSizePt * scale * 1.18f } ?: 14f * scale
                        val maxAsc = cur.maxOfOrNull { it.run.fontSizePt * scale * 0.88f } ?: 11f * scale
                        val isFirst = pLines.isEmpty()
                        pLines.add(
                            WLine(
                                spans = cur.toList(),
                                totalWidth = curW,
                                heightPt = maxH,
                                ascentPt = maxAsc,
                                alignment = p.alignment,
                                leftIndentPt = if (isFirst) firstIndent else contIndent,
                                bulletText = if (isFirst && p.bulleted) p.bulletChar else null,
                                bulletRun = if (isFirst) bulletRun else null,
                                bulletXOffPt = bOff,
                                spaceBeforePt = if (isFirst) spBef else 0f
                            )
                        )
                        cur.clear()
                        curW = 0f
                    }

                    for (run in p.runs) {
                        val fm = JvmAwt.fontMetrics(g, awtFont(run, scale))
                        run.text.split('\n').forEachIndexed { li, sub ->
                            if (li > 0) flush()
                            if (el.noTextWrap) {
                                val pw = JvmAwt.stringWidth(fm, sub)
                                cur.add(WSpan(sub, run, pw))
                                curW += pw
                            } else {
                                for (part in sub.split(Regex("(?<= )"))) {
                                    if (part.isEmpty()) continue
                                    val pw = JvmAwt.stringWidth(fm, part)
                                    if (cur.isNotEmpty() && curW + pw > curAvail() && part.trim().isNotEmpty()) flush()
                                    if (pw > curAvail() && part.trim().length > 1) {
                                        var off = 0
                                        while (off < part.length) {
                                            var end = off + 1
                                            while (end <= part.length && JvmAwt.stringWidth(fm, part.substring(off, end)) <= curAvail()) end++
                                            val fitEnd = (end - 1).coerceAtLeast(off + 1)
                                            val slice = part.substring(off, fitEnd)
                                            val sw = JvmAwt.stringWidth(fm, slice)
                                            if (cur.isNotEmpty() && curW + sw > curAvail()) flush()
                                            cur.add(WSpan(slice, run, sw))
                                            curW += sw
                                            off = fitEnd
                                        }
                                    } else {
                                        cur.add(WSpan(part, run, pw))
                                        curW += pw
                                    }
                                }
                            }
                        }
                    }
                    flush()
                    if (pLines.isNotEmpty() && spAft > 0f) {
                        pLines[pLines.lastIndex] = pLines.last().copy(spaceAfterPt = spAft)
                    }
                    lines.addAll(pLines)
                }
                return lines
            }

            fun totalBlockH(ls: List<WLine>): Float = ls.sumOf { (it.spaceBeforePt + it.heightPt + it.spaceAfterPt).toDouble() }.toFloat()

            var scale = el.fontScalePct.coerceIn(0.4f, 1.0f)
            var wrapped = layout(scale)
            var totalH = totalBlockH(wrapped)
            val maxBaseFontPt = el.paragraphs.flatMap { it.runs }.maxOfOrNull { it.fontSizePt } ?: 14f
            if (!el.expandShapeToFitText && availH >= maxBaseFontPt * 1.05f && wrapped.size >= 2 && totalH > availH * 1.04f) {
                for (cand in floatArrayOf(0.94f, 0.90f, 0.86f, 0.82f, 0.78f)) {
                    val trial = layout(el.fontScalePct.coerceIn(0.4f, 1.0f) * cand)
                    val trialH = totalBlockH(trial)
                    if (trialH <= availH * 1.03f) {
                        scale = el.fontScalePct.coerceIn(0.4f, 1.0f) * cand
                        wrapped = trial
                        totalH = trialH
                        break
                    }
                }
            }
            val allowShrink = !el.expandShapeToFitText && !el.isTextBox && (el.autoFitFont || totalH > availH * 1.15f)
            if (allowShrink && totalH > availH) {
                var attempts = 0
                while (totalH > availH && scale > 0.5f && attempts < 5) {
                    scale = (scale * (availH / totalH).coerceIn(0.7f, 0.95f)).coerceAtLeast(0.5f)
                    wrapped = layout(scale)
                    totalH = totalBlockH(wrapped)
                    attempts++
                }
            }

            var curY = when (el.verticalAnchor) {
                TextVerticalAnchor.TOP -> y + el.insetTopPt
                TextVerticalAnchor.MIDDLE -> y + el.insetTopPt + ((availH - totalH).coerceAtLeast(0f)) / 2f
                TextVerticalAnchor.BOTTOM -> y + h - el.insetBottomPt - totalH
            }

            // Sample canvas luminance behind the text region before drawing glyphs (non-rotated)
            val firstSpan = wrapped.firstOrNull { it.spans.isNotEmpty() }?.spans?.firstOrNull()
            if (firstSpan != null && el.rotationDeg == 0f && ((firstSpan.run.colorArgb ushr 24) and 0xFF) >= 180) {
                val sampleLine = wrapped.first { it.spans.isNotEmpty() }
                val sxPt = when (sampleLine.alignment) {
                    TextAlignMode.LEFT, TextAlignMode.JUSTIFY -> x + el.insetLeftPt
                    TextAlignMode.CENTER -> x + el.insetLeftPt + ((availW - sampleLine.totalWidth).coerceAtLeast(0f)) / 2f
                    TextAlignMode.RIGHT -> x + w - el.insetRightPt - sampleLine.totalWidth
                }
                val syPt = curY + sampleLine.heightPt * 0.5f
                val imgW = JvmAwt.imgWidth(canvasImg)
                val imgH = JvmAwt.imgHeight(canvasImg)
                val pxX = (sxPt * canvasScale).roundToInt().coerceIn(0, imgW - 1)
                val pxY = (syPt * canvasScale).roundToInt().coerceIn(0, imgH - 1)
                val pxW = (sampleLine.totalWidth * canvasScale).roundToInt().coerceIn(1, imgW - pxX)
                var sumL = 0.0
                var cnt = 0
                var midRgb = JvmAwt.getRGB(canvasImg, pxX, pxY)
                for (k in 0..4) {
                    val xx = (pxX + (pxW * k) / 5).coerceIn(0, imgW - 1)
                    val rgb = JvmAwt.getRGB(canvasImg, xx, pxY)
                    if (k == 2) midRgb = rgb
                    sumL += luminance(rgb)
                    cnt++
                }
                val bgLum = sumL / cnt.coerceAtLeast(1)
                val txtLum = luminance(firstSpan.run.colorArgb)
                val ratio = (max(bgLum, txtLum) + 0.05) / (min(bgLum, txtLum) + 0.05)
                val snippet = el.fullText().trim().replace('\n', ' ').take(48)
                if (snippet.isNotEmpty()) {
                    contrastAudits.add(RenderedContrast(snippet, ratio, firstSpan.run.colorArgb, midRgb))
                }
            }

            val oldClip = JvmAwt.getClip(g)
            val clipRect = if (el.expandShapeToFitText || el.isTextBox) {
                JvmAwt.rect(-8f, -8f, setup.widthPt.toFloat() + 16f, setup.heightPt.toFloat() + 16f)
            } else {
                JvmAwt.rect(x - 2f, y - 2f, w + 4f, h + 4f)
            }
            JvmAwt.clip(g, clipRect)

            for (line in wrapped) {
                curY += line.spaceBeforePt
                val baseY = curY + line.ascentPt
                if (line.bulletText != null && line.bulletRun != null) {
                    JvmAwt.setColor(g, JvmAwt.color(line.bulletRun.colorArgb))
                    JvmAwt.setFont(g, awtFont(line.bulletRun, scale))
                    JvmAwt.drawString(g, line.bulletText, x + el.insetLeftPt + line.bulletXOffPt, baseY)
                }
                val lineAvail = (availW - line.leftIndentPt).coerceAtLeast(8f)
                var curX = when (line.alignment) {
                    TextAlignMode.LEFT, TextAlignMode.JUSTIFY -> x + el.insetLeftPt + line.leftIndentPt
                    TextAlignMode.CENTER -> x + el.insetLeftPt + line.leftIndentPt + ((lineAvail - line.totalWidth).coerceAtLeast(0f)) / 2f
                    TextAlignMode.RIGHT -> x + w - el.insetRightPt - line.totalWidth
                }
                for (span in line.spans) {
                    JvmAwt.setColor(g, JvmAwt.color(span.run.colorArgb))
                    JvmAwt.setFont(g, awtFont(span.run, scale))
                    JvmAwt.drawString(g, span.text, curX, baseY)
                    curX += span.width
                }
                curY += line.heightPt + line.spaceAfterPt
            }
            JvmAwt.setClip(g, oldClip)
        }

        private fun luminance(argb: Int): Double {
            fun chan(v: Int): Double {
                val c = (v and 0xFF) / 255.0
                return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * chan(argb shr 16) + 0.7152 * chan(argb shr 8) + 0.0722 * chan(argb)
        }
    }
}
