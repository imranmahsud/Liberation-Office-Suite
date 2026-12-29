package com.liberation.office.presenter

import com.liberation.office.core.OoxmlPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Strictly read-only audit of ALL compatible .ppt / .pptx / .pptxx / .pps / .ppsx files
 * in D:\WhatsappDataSynced\WhatsApp Documents and subfolders.
 * Never opens any corpus file for writing; asserts length and lastModified remain identical.
 */
class PresenterFullCorpusReadOnlyAuditTest {

    @Test
    fun auditAllCompatiblePresentationsReadOnly() {
        val root = File("""D:\WhatsappDataSynced\WhatsApp Documents""")
        Assume.assumeTrue("Corpus folder not present", root.exists())

        val exts = setOf("ppt", "pptx", "pptxx", "pps", "ppsx")
        val files = root.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in exts }
            .sortedBy { it.name.lowercase() }
            .toList()

        assertTrue("Expected compatible presentation files", files.isNotEmpty())
        println("=== Auditing ${files.size} presentation files in ${root.absolutePath} ===")

        val failures = mutableListOf<String>()
        var totalSlides = 0
        var totalShapes = 0
        var totalImages = 0
        var totalTables = 0
        var totalCharts = 0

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
                    failures.add("${file.name}: 0 slides parsed")
                    continue
                }

                var shapes = 0
                var images = 0
                var tables = 0
                var charts = 0
                for (s in deck.slides) {
                    for (el in s.elements) {
                        assertTrue("${file.name}: NaN coordinate", !el.xPt.isNaN() && !el.yPt.isNaN() && !el.widthPt.isNaN() && !el.heightPt.isNaN())
                        when (el) {
                            is SlideElement.ShapeElement -> shapes++
                            is SlideElement.ImageElement -> images++
                            is SlideElement.TableElement -> tables++
                            is SlideElement.ChartElement -> charts++
                        }
                    }
                }
                val totalEl = shapes + images + tables + charts
                totalSlides += deck.slides.size
                totalShapes += shapes
                totalImages += images
                totalTables += tables
                totalCharts += charts

                if (totalEl == 0) {
                    failures.add("${file.name}: ${deck.slides.size} slides but 0 elements")
                } else {
                    println("  [OK ${file.extension.lowercase()}] ${file.name}: ${deck.slides.size} slides | S=$shapes I=$images T=$tables C=$charts | ${deck.slideSetup.widthPt.toInt()}x${deck.slideSetup.heightPt.toInt()}pt")
                }
            } catch (t: Throwable) {
                failures.add("${file.name}: ${t::class.java.simpleName}: ${t.message}")
            } finally {
                assertEquals("File length modified: ${file.name}", origLen, file.length())
                assertEquals("File mtime modified: ${file.name}", origMtime, file.lastModified())
            }
        }

        println("=== Summary: ${files.size} files | $totalSlides slides | S=$totalShapes I=$totalImages T=$totalTables C=$totalCharts | Failures=${failures.size} ===")
        if (failures.isNotEmpty()) {
            println("FAILURES:\n" + failures.joinToString("\n"))
        }
        assertTrue("Corpus audit had ${failures.size} failure(s):\n${failures.joinToString("\n")}", failures.isEmpty())
    }
}
