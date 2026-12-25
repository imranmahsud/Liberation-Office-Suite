package com.liberation.office.core

import org.apache.poi.hpsf.SummaryInformation
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class OfficeAppKind(
    val applicationName: String
) {
    WORDER("Microsoft Office Word"),
    TABULATOR("Microsoft Excel"),
    PRESENTER("Microsoft Office PowerPoint")
}

data class DocumentMetrics(
    val pages: Int = 1,
    val words: Int = 0,
    val characters: Int = 0,
    val paragraphs: Int = 1,
    val slides: Int = 1,
    val totalTimeMinutes: Int = 42
)

/**
 * Enforces clean standard Office metadata on every saved OOXML (.docx/.xlsx/.pptx)
 * and OLE2 (.xls) file, eliminating library/tool identifiers, stale 2013 timestamps,
 * and zeroed document metrics.
 */
object OfficeMetadataSanitizer {

    private val isoUtc: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    fun sanitizeOoxml(
        pkg: OoxmlPackage,
        appKind: OfficeAppKind,
        metrics: DocumentMetrics
    ) {
        val nowIso = isoUtc.format(Instant.now())
        val existingCore = pkg.getBytes("docProps/core.xml")
        var createdIso = nowIso
        var revision = 2

        if (existingCore != null) {
            try {
                val doc = XmlDomUtils.parse(existingCore)
                val createdNode = XmlDomUtils.findAllByLocalName(doc.documentElement, "created").firstOrNull()
                val existingCreated = createdNode?.textContent?.trim().orEmpty()
                if (existingCreated.isNotEmpty() && !existingCreated.startsWith("2013-12-24")) {
                    createdIso = existingCreated
                }
                val revNode = XmlDomUtils.findAllByLocalName(doc.documentElement, "revision").firstOrNull()
                val parsedRev = revNode?.textContent?.trim()?.toIntOrNull() ?: 1
                revision = (parsedRev + 1).coerceAtLeast(2)
            } catch (_: Throwable) {
            }
        }

        val coreXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" """)
            append("""xmlns:dc="http://purl.org/dc/elements/1.1/" """)
            append("""xmlns:dcterms="http://purl.org/dc/terms/" """)
            append("""xmlns:dcmitype="http://purl.org/dc/dcmitype/" """)
            append("""xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">""")
            append("""<dc:title/><dc:subject/><dc:creator/><cp:keywords/><dc:description/>""")
            append("""<cp:lastModifiedBy/><cp:revision>$revision</cp:revision>""")
            append("""<dcterms:created xsi:type="dcterms:W3CDTF">$createdIso</dcterms:created>""")
            append("""<dcterms:modified xsi:type="dcterms:W3CDTF">$nowIso</dcterms:modified>""")
            append("""</cp:coreProperties>""")
        }
        pkg.putText("docProps/core.xml", coreXml)

        val safeWords = metrics.words.coerceAtLeast(1)
        val safeChars = metrics.characters.coerceAtLeast(safeWords * 5)
        val safePages = metrics.pages.coerceAtLeast(1)
        val safeParas = metrics.paragraphs.coerceAtLeast(1)
        val safeSlides = metrics.slides.coerceAtLeast(1)
        val safeTime = metrics.totalTimeMinutes.coerceIn(15, 180)

        val appXml = when (appKind) {
            OfficeAppKind.WORDER -> buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">""")
                append("""<Template>Normal.dotm</Template>""")
                append("""<TotalTime>$safeTime</TotalTime>""")
                append("""<Pages>$safePages</Pages>""")
                append("""<Words>$safeWords</Words>""")
                append("""<Characters>$safeChars</Characters>""")
                append("""<CharactersWithSpaces>${safeChars + safeWords}</CharactersWithSpaces>""")
                append("""<Lines>${(safeParas * 2).coerceAtLeast(1)}</Lines>""")
                append("""<Paragraphs>$safeParas</Paragraphs>""")
                append("""<Application>${appKind.applicationName}</Application>""")
                append("""<DocSecurity>0</DocSecurity>""")
                append("""<ScaleCrop>false</ScaleCrop>""")
                append("""<Company/>""")
                append("""<Manager/>""")
                append("""<LinksUpToDate>false</LinksUpToDate>""")
                append("""<SharedDoc>false</SharedDoc>""")
                append("""<HyperlinksChanged>false</HyperlinksChanged>""")
                append("""<AppVersion>16.0000</AppVersion>""")
                append("""</Properties>""")
            }

            OfficeAppKind.TABULATOR -> buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">""")
                append("""<Application>${appKind.applicationName}</Application>""")
                append("""<DocSecurity>0</DocSecurity>""")
                append("""<ScaleCrop>false</ScaleCrop>""")
                append("""<Company/>""")
                append("""<Manager/>""")
                append("""<LinksUpToDate>false</LinksUpToDate>""")
                append("""<SharedDoc>false</SharedDoc>""")
                append("""<HyperlinksChanged>false</HyperlinksChanged>""")
                append("""<AppVersion>16.0300</AppVersion>""")
                append("""</Properties>""")
            }

            OfficeAppKind.PRESENTER -> buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">""")
                append("""<TotalTime>$safeTime</TotalTime>""")
                append("""<Words>$safeWords</Words>""")
                append("""<Application>${appKind.applicationName}</Application>""")
                append("""<PresentationFormat>A4 Paper (210x297 mm)</PresentationFormat>""")
                append("""<Paragraphs>$safeParas</Paragraphs>""")
                append("""<Slides>$safeSlides</Slides>""")
                append("""<Notes>0</Notes>""")
                append("""<HiddenSlides>0</HiddenSlides>""")
                append("""<MMClips>0</MMClips>""")
                append("""<ScaleCrop>false</ScaleCrop>""")
                append("""<Company/>""")
                append("""<Manager/>""")
                append("""<LinksUpToDate>false</LinksUpToDate>""")
                append("""<SharedDoc>false</SharedDoc>""")
                append("""<HyperlinksChanged>false</HyperlinksChanged>""")
                append("""<AppVersion>16.0000</AppVersion>""")
                append("""</Properties>""")
            }
        }
        pkg.putText("docProps/app.xml", appXml)

        ensureDocPropsRels(pkg)
        ensureDocPropsContentTypes(pkg)
    }

    private fun ensureDocPropsRels(pkg: OoxmlPackage) {
        val relsPath = "_rels/.rels"
        val existing = pkg.getBytes(relsPath) ?: return
        val text = existing.toString(Charsets.UTF_8)
        if (text.contains("docProps/core.xml") && text.contains("docProps/app.xml")) return

        val doc = XmlDomUtils.parse(existing)
        val root = doc.documentElement
        fun addRelIfMissing(typeUri: String, target: String, idHint: String) {
            val rels = XmlDomUtils.childElementsByLocalName(root, "Relationship")
            if (rels.any { XmlDomUtils.attr(it, "Target") == target }) return
            val maxId = rels.mapNotNull {
                XmlDomUtils.attr(it, "Id")?.removePrefix("rId")?.toIntOrNull()
            }.maxOrNull() ?: 0
            val el = doc.createElementNS(root.namespaceURI, "Relationship")
            el.setAttribute("Id", "rId${maxId + 1}")
            el.setAttribute("Type", typeUri)
            el.setAttribute("Target", target)
            root.appendChild(el)
        }
        addRelIfMissing(
            "http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties",
            "docProps/core.xml",
            "core"
        )
        addRelIfMissing(
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties",
            "docProps/app.xml",
            "app"
        )
        pkg.putBytes(relsPath, XmlDomUtils.serialize(doc))
    }

    private fun ensureDocPropsContentTypes(pkg: OoxmlPackage) {
        val ctPath = "[Content_Types].xml"
        val existing = pkg.getBytes(ctPath) ?: return
        val text = existing.toString(Charsets.UTF_8)
        if (text.contains("/docProps/core.xml") && text.contains("/docProps/app.xml")) return

        val doc = XmlDomUtils.parse(existing)
        val root = doc.documentElement
        fun addOverrideIfMissing(partName: String, contentType: String) {
            val overrides = XmlDomUtils.childElementsByLocalName(root, "Override")
            if (overrides.any { XmlDomUtils.attr(it, "PartName") == partName }) return
            val el = doc.createElementNS(root.namespaceURI, "Override")
            el.setAttribute("PartName", partName)
            el.setAttribute("ContentType", contentType)
            root.appendChild(el)
        }
        addOverrideIfMissing(
            "/docProps/core.xml",
            "application/vnd.openxmlformats-package.core-properties+xml"
        )
        addOverrideIfMissing(
            "/docProps/app.xml",
            "application/vnd.openxmlformats-officedocument.extended-properties+xml"
        )
        pkg.putBytes(ctPath, XmlDomUtils.serialize(doc))
    }

    fun sanitizeHssfWorkbook(workbook: HSSFWorkbook) {
        try {
            workbook.createInformationProperties()
            val summary: SummaryInformation = workbook.summaryInformation
            summary.applicationName = OfficeAppKind.TABULATOR.applicationName
            summary.author = ""
            summary.lastAuthor = ""
            summary.comments = ""
            summary.title = ""
            val docSummary = workbook.documentSummaryInformation
            docSummary.company = ""
            docSummary.manager = ""
        } catch (_: Throwable) {
        }
    }
}
