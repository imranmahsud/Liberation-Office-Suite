package com.liberation.office.core

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

data class PdfGlyph(
    val text: String,
    val xPt: Float,
    val widthPt: Float
)

data class PdfTextLine(
    val index: Int,
    val glyphs: List<PdfGlyph>,
    val yTopPt: Float,
    val heightPt: Float,
    val fontSizePt: Float
) {
    val text: String = glyphs.joinToString("") { it.text }
    val startXPt: Float = glyphs.minOfOrNull { it.xPt } ?: 0f
    val endXPt: Float = glyphs.maxOfOrNull { it.xPt + it.widthPt } ?: startXPt

    fun charX(charIdx: Int): Float {
        if (glyphs.isEmpty()) return startXPt
        if (charIdx <= 0) return glyphs.first().xPt
        var acc = 0
        for (g in glyphs) {
            val len = g.text.length
            if (charIdx <= acc + len) {
                if (len <= 0) return g.xPt
                val ratio = ((charIdx - acc).toFloat() / len).coerceIn(0f, 1f)
                return g.xPt + g.widthPt * ratio
            }
            acc += len
        }
        return endXPt
    }

    fun charAtX(x: Float): Int {
        if (glyphs.isEmpty()) return 0
        var acc = 0
        for (g in glyphs) {
            val len = g.text.length
            val gEnd = g.xPt + g.widthPt
            if (x <= gEnd || g === glyphs.last()) {
                val ratio = if (g.widthPt > 0.01f) ((x - g.xPt) / g.widthPt).coerceIn(0f, 1f) else 0f
                return acc + (ratio * len).toInt().coerceIn(0, len)
            }
            acc += len
        }
        return text.length
    }
}

data class PdfPageText(
    val widthPt: Float,
    val heightPt: Float,
    val lines: List<PdfTextLine>
)

data class PdfTextSelection(
    val anchorLine: Int,
    val anchorChar: Int,
    val focusLine: Int,
    val focusChar: Int
) {
    fun ordered(): PdfTextSelection {
        val anchorFirst = anchorLine < focusLine ||
            (anchorLine == focusLine && anchorChar <= focusChar)
        return if (anchorFirst) this else PdfTextSelection(focusLine, focusChar, anchorLine, anchorChar)
    }

    fun isEmpty(): Boolean = anchorLine == focusLine && anchorChar == focusChar
}

fun pdfSelectionText(pageText: PdfPageText, selection: PdfTextSelection): String {
    val os = selection.ordered()
    val sb = StringBuilder()
    for (li in os.anchorLine..os.focusLine) {
        val line = pageText.lines.getOrNull(li) ?: continue
        val txt = line.text
        val s = (if (li == os.anchorLine) os.anchorChar else 0).coerceIn(0, txt.length)
        val e = (if (li == os.focusLine) os.focusChar else txt.length).coerceIn(s, txt.length)
        if (li > os.anchorLine) sb.append('\n')
        if (e > s) sb.append(txt.substring(s, e))
    }
    return sb.toString()
}

/**
 * Pure-Kotlin PDF text-layer extractor for the read-only PDF viewer.
 * Reads classic objects and compressed object streams, inflates FlateDecode content
 * streams, follows font ToUnicode CMaps / widths, and turns text operators (Tj, TJ,
 * ', ") into positioned glyph lines in top-left page points.
 */
object PdfTextExtractor {

    private data class PdfObj(
        val num: Int,
        val body: String,
        val dict: String,
        val streamBytes: ByteArray?
    )

    private class Mat(
        val a: Float = 1f,
        val b: Float = 0f,
        val c: Float = 0f,
        val d: Float = 1f,
        val e: Float = 0f,
        val f: Float = 0f
    ) {
        fun copyMat() = Mat(a, b, c, d, e, f)
    }

    private data class GState(
        val ctm: Mat,
        val tm: Mat,
        val tlm: Mat,
        val font: PdfFont?,
        val fontSize: Float,
        val charSpacing: Float,
        val wordSpacing: Float,
        val horizScale: Float,
        val leading: Float,
        val rise: Float
    )

    private class PdfFont(
        val toUnicode: Map<Int, String>,
        val twoByte: Boolean,
        val widths: Map<Int, Float>,
        val defaultWidth: Float
    ) {
        fun codes(bytes: ByteArray): List<Int> {
            val out = ArrayList<Int>()
            if (twoByte) {
                var i = 0
                while (i + 1 < bytes.size) {
                    val code = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                    out.add(code)
                    i += 2
                }
            } else {
                for (b in bytes) out.add(b.toInt() and 0xFF)
            }
            return out
        }

        fun width(code: Int): Float = widths[code] ?: defaultWidth

        fun text(code: Int): String {
            toUnicode[code]?.let { return cleanGlyphText(it) }
            if (twoByte) return ""
            return winAnsiChar(code)
        }
    }

    private data class RawGlyph(
        val text: String,
        val x: Float,
        val baselineY: Float,
        val width: Float,
        val fontSize: Float
    )

    fun extract(bytes: ByteArray): List<PdfPageText> {
        val objects = parseObjects(bytes)
        if (objects.isEmpty()) return emptyList()
        val catalog = objects.values.firstOrNull { Regex("/Type\\s*/Catalog").containsMatchIn(it.body) }
        val pageEntries = ArrayList<Pair<Int, String>>()
        val visited = HashSet<Int>()

        fun collect(num: Int) {
            if (!visited.add(num)) return
            val obj = objects[num] ?: return
            val body = obj.body
            if (Regex("/Type\\s*/Pages\\b").containsMatchIn(body) || body.contains("/Kids")) {
                val kids = valueAfterKey(body, "Kids").orEmpty()
                Regex("(\\d+)\\s+\\d+\\s+R").findAll(kids).forEach { collect(it.groupValues[1].toInt()) }
            } else if (Regex("/Type\\s*/Page\\b").containsMatchIn(body)) {
                pageEntries.add(num to body)
            }
        }

        val pagesRef = catalog?.let {
            Regex("/Pages\\s+(\\d+)\\s+\\d+\\s+R").find(it.body)?.groupValues?.get(1)?.toIntOrNull()
        }
        if (pagesRef != null) collect(pagesRef)
        if (pageEntries.isEmpty()) {
            objects.values
                .filter { Regex("/Type\\s*/Page\\b").containsMatchIn(it.body) }
                .sortedBy { it.num }
                .forEach { pageEntries.add(it.num to it.body) }
        }
        val fontCache = HashMap<Int, PdfFont>()
        return pageEntries.mapNotNull { (num, body) ->
            runCatching { extractPage(num, body, objects, fontCache) }.getOrNull()
        }
    }

    // ---------- Object parsing ----------

    private fun parseObjects(bytes: ByteArray): Map<Int, PdfObj> {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val objects = LinkedHashMap<Int, PdfObj>()
        var searchFrom = 0
        val headerRegex = Regex("(\\d+)\\s+(\\d+)\\s+obj\\b")
        while (searchFrom < raw.length) {
            val m = headerRegex.find(raw, searchFrom) ?: break
            val num = m.groupValues[1].toIntOrNull() ?: 0
            val bodyStart = m.range.last + 1
            val streamIdx = raw.indexOf("stream", bodyStart)
            val endobjIdx = raw.indexOf("endobj", bodyStart)
            val hasStream = streamIdx >= 0 && (endobjIdx < 0 || streamIdx < endobjIdx)
            val bodyEnd: Int
            if (hasStream) {
                val afterKw = streamIdx + 6
                val endstreamIdx = raw.indexOf("endstream", afterKw)
                val endObjAfter = raw.indexOf("endobj", if (endstreamIdx >= 0) endstreamIdx else afterKw)
                bodyEnd = if (endObjAfter >= 0) endObjAfter else raw.length
                searchFrom = if (endObjAfter >= 0) endObjAfter + 6 else raw.length
            } else {
                bodyEnd = if (endobjIdx >= 0) endobjIdx else raw.length
                searchFrom = if (endobjIdx >= 0) endobjIdx + 6 else raw.length
            }
            if (bodyEnd <= bodyStart) continue
            val body = raw.substring(bodyStart, bodyEnd)
            val sIdx = body.indexOf("stream")
            if (sIdx >= 0) {
                var dataStart = sIdx + 6
                if (body.startsWith("\r\n", dataStart)) dataStart += 2
                else if (body.getOrNull(dataStart) == '\r') dataStart += 1
                else if (body.getOrNull(dataStart) == '\n') dataStart += 1
                val endStream = body.lastIndexOf("endstream")
                val dataEnd = if (endStream >= dataStart) endStream else body.length
                val streamBytes = if (dataEnd > dataStart) {
                    body.substring(dataStart, dataEnd).toByteArray(Charsets.ISO_8859_1)
                } else ByteArray(0)
                val dict = body.substring(0, sIdx)
                objects[num] = PdfObj(num, dict, dict, streamBytes)
            } else {
                objects[num] = PdfObj(num, body, body, null)
            }
        }
        // Expand PDF 1.5 compressed object streams
        val embedded = ArrayList<PdfObj>()
        for (obj in objects.values) {
            if (!Regex("/Type\\s*/ObjStm\\b").containsMatchIn(obj.dict)) continue
            val decoded = obj.streamBytes?.let { inflate(it) } ?: continue
            val text = String(decoded, Charsets.ISO_8859_1)
            val n = Regex("/N\\s+(\\d+)").find(obj.dict)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val first = Regex("/First\\s+(\\d+)").find(obj.dict)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (first > text.length || first < 0) continue
            val header = text.substring(0, first).trim().split(Regex("\\s+"))
            if (header.size < n * 2) continue
            for (i in 0 until n) {
                val subNum = header[i * 2].toIntOrNull() ?: continue
                val off = header[i * 2 + 1].toIntOrNull() ?: continue
                val nextOff = if (i + 1 < n) header[(i + 1) * 2 + 1].toIntOrNull() ?: text.length - first else text.length - first
                val start = (first + off).coerceIn(0, text.length)
                val end = (first + nextOff).coerceIn(start, text.length)
                val subBody = text.substring(start, end)
                embedded.add(PdfObj(subNum, subBody, subBody, null))
            }
        }
        for (e in embedded) objects[e.num] = e
        return objects
    }

    private fun inflate(data: ByteArray): ByteArray? = inflateWith(data, false) ?: inflateWith(data, true)

    private fun inflateWith(data: ByteArray, nowrap: Boolean): ByteArray? {
        try {
            val inf = Inflater(nowrap)
            inf.setInput(data)
            val out = ByteArrayOutputStream(data.size.coerceAtLeast(64))
            val buf = ByteArray(8192)
            var guard = 0
            while (!inf.finished() && guard < 100_000) {
                val n = inf.inflate(buf)
                if (n > 0) out.write(buf, 0, n)
                else if (inf.needsInput() || inf.needsDictionary()) break
                guard++
            }
            inf.end()
            return if (out.size() > 0) out.toByteArray() else null
        } catch (_: Throwable) {
            return null
        }
    }

    private fun streamText(obj: PdfObj?): String? {
        if (obj == null) return null
        val data = obj.streamBytes ?: return null
        val isFlate = Regex("/FlateDecode").containsMatchIn(obj.dict) ||
            (data.size > 1 && data[0].toInt() == 0x78 && ((data[0].toInt() and 0xFF) * 256 + (data[1].toInt() and 0xFF)) % 31 == 0)
        val bytes = if (isFlate) (inflate(data) ?: data) else data
        return String(bytes, Charsets.ISO_8859_1)
    }

    // ---------- PDF dictionary helpers ----------

    private fun valueAfterKey(body: String, key: String): String? {
        val m = Regex("/$key\\b").find(body) ?: return null
        var i = m.range.last + 1
        while (i < body.length && body[i].isWhitespace()) i++
        if (i >= body.length) return null
        val refM = Regex("^(\\d+)\\s+(\\d+)\\s+R\\b").find(body.substring(i))
        if (refM != null) return "REF:" + refM.groupValues[1]
        if (body.startsWith("<<", i)) {
            var depth = 0
            var j = i
            while (j < body.length - 1) {
                if (body.startsWith("<<", j)) { depth++; j += 2; continue }
                if (body.startsWith(">>", j)) {
                    depth--; j += 2
                    if (depth == 0) return body.substring(i, j)
                    continue
                }
                j++
            }
            return body.substring(i)
        }
        if (body[i] == '[') {
            var depth = 0
            var j = i
            while (j < body.length) {
                if (body[j] == '[') depth++
                else if (body[j] == ']') {
                    depth--
                    if (depth == 0) return body.substring(i, j + 1)
                }
                j++
            }
            return body.substring(i)
        }
        var end = i
        while (end < body.length && !body[end].isWhitespace() && body[end] != '/' && body[end] != '>' && body[end] != ']') end++
        return body.substring(i, end)
    }

    private fun resolveDict(value: String?, objects: Map<Int, PdfObj>): String? {
        if (value == null) return null
        return if (value.startsWith("REF:")) {
            val n = value.removePrefix("REF:").toIntOrNull() ?: return null
            objects[n]?.body
        } else value
    }

    // ---------- Page extraction ----------

    private fun extractPage(
        pageNum: Int,
        pageBody: String,
        objects: Map<Int, PdfObj>,
        fontCache: MutableMap<Int, PdfFont>
    ): PdfPageText {
        var resourcesDict: String? = null
        var mediaBox: FloatArray? = null
        var curBody = pageBody
        var guard = 0
        while (guard < 32 && (resourcesDict == null || mediaBox == null)) {
            if (resourcesDict == null) {
                resourcesDict = resolveDict(valueAfterKey(curBody, "Resources"), objects)
            }
            if (mediaBox == null) {
                val mb = valueAfterKey(curBody, "MediaBox")
                val mbStr = if (mb != null && mb.startsWith("REF:")) {
                    mb.removePrefix("REF:").toIntOrNull()?.let { objects[it]?.body }
                } else mb
                if (mbStr != null) {
                    val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(mbStr).mapNotNull { it.value.toFloatOrNull() }.toList()
                    if (nums.size >= 4) mediaBox = floatArrayOf(nums[0], nums[1], nums[2], nums[3])
                }
            }
            val parentNum = Regex("/Parent\\s+(\\d+)\\s+\\d+\\s+R").find(curBody)?.groupValues?.get(1)?.toIntOrNull() ?: break
            curBody = objects[parentNum]?.body ?: break
            guard++
        }
        val mb = mediaBox ?: floatArrayOf(0f, 0f, 595f, 842f)
        val mbX0 = mb[0]
        val mbY0 = mb[1]
        val pageW = (mb[2] - mb[0]).coerceAtLeast(36f)
        val pageH = (mb[3] - mb[1]).coerceAtLeast(36f)

        val fonts = HashMap<String, PdfFont>()
        val fontDict = resolveDict(valueAfterKey(resourcesDict ?: "", "Font"), objects)
        if (fontDict != null) {
            for (fm in Regex("/([^\\s/<>\\[\\]()]+)\\s+(\\d+)\\s+\\d+\\s+R").findAll(fontDict)) {
                val name = fm.groupValues[1]
                val num = fm.groupValues[2].toIntOrNull() ?: continue
                val font = fontCache.getOrPut(num) { parseFont(num, objects) }
                fonts[name] = font
            }
        }

        val contentsVal = valueAfterKey(pageBody, "Contents")
        val contentBuilder = StringBuilder()
        if (contentsVal != null) {
            val contentNums = ArrayList<Int>()
            if (contentsVal.startsWith("REF:")) {
                contentsVal.removePrefix("REF:").toIntOrNull()?.let { contentNums.add(it) }
            } else {
                Regex("(\\d+)\\s+\\d+\\s+R").findAll(contentsVal).forEach { cm ->
                    cm.groupValues[1].toIntOrNull()?.let { contentNums.add(it) }
                }
            }
            for (objNum in contentNums) {
                streamText(objects[objNum])?.let { contentBuilder.append(it).append('\n') }
            }
        }
        val glyphs = extractGlyphs(contentBuilder.toString(), fonts)
        val lines = buildLines(glyphs, pageH, mbX0, mbY0)
        return PdfPageText(pageW, pageH, lines)
    }

    // ---------- Fonts ----------

    private fun parseFont(fontNum: Int, objects: Map<Int, PdfObj>): PdfFont {
        val obj = objects[fontNum] ?: return PdfFont(emptyMap(), false, emptyMap(), 500f)
        val dict = obj.body
        val isType0 = Regex("/Subtype\\s*/Type0\\b").containsMatchIn(dict)
        var toUnicode = emptyMap<Int, String>()
        var twoByte = isType0
        val tuRef = Regex("/ToUnicode\\s+(\\d+)\\s+\\d+\\s+R").find(dict)?.groupValues?.get(1)?.toIntOrNull()
        if (tuRef != null) {
            streamText(objects[tuRef])?.let { cmap ->
                val (map, cmapTwoByte) = parseCMap(cmap)
                toUnicode = map
                if (cmapTwoByte) twoByte = true
            }
        }
        val widths = HashMap<Int, Float>()
        val firstChar = Regex("/FirstChar\\s+(-?\\d+)").find(dict)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val widthsArr = valueAfterKey(dict, "Widths")
        if (widthsArr != null && widthsArr.startsWith("[")) {
            val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(widthsArr).mapNotNull { it.value.toFloatOrNull() }.toList()
            nums.forEachIndexed { i, w -> widths[firstChar + i] = w }
        }
        var defaultWidth = if (isType0) 1000f else 500f
        if (isType0) {
            val descRef = Regex("/DescendantFonts\\s*\\[\\s*(\\d+)\\s+\\d+\\s+R").find(dict)?.groupValues?.get(1)?.toIntOrNull()
            val desc = descRef?.let { objects[it]?.body }
            if (desc != null) {
                Regex("/DW\\s+(-?\\d+(?:\\.\\d+)?)").find(desc)?.groupValues?.get(1)?.toFloatOrNull()?.let { defaultWidth = it }
                val wVal = valueAfterKey(desc, "W")
                if (wVal != null && wVal.startsWith("[")) parseWArray(wVal, widths)
            }
        }
        return PdfFont(toUnicode, twoByte, widths, defaultWidth)
    }

    private fun parseWArray(s: String, widths: MutableMap<Int, Float>) {
        val toks = Regex("\\[|\\]|-?\\d+(?:\\.\\d+)?").findAll(s).map { it.value }.toList()
        var p = 0
        while (p < toks.size) {
            val c = toks[p].toIntOrNull() ?: break
            p++
            if (p < toks.size && toks[p] == "[") {
                p++
                var code = c
                while (p < toks.size && toks[p] != "]") {
                    toks[p].toFloatOrNull()?.let { widths[code] = it }
                    code++
                    p++
                }
                if (p < toks.size && toks[p] == "]") p++
            } else if (p + 1 < toks.size) {
                val cLast = toks[p].toIntOrNull() ?: break
                val w = toks[p + 1].toFloatOrNull() ?: 0f
                p += 2
                if (cLast in c..(c + 65535)) {
                    for (code in c..cLast) widths[code] = w
                }
            } else break
        }
    }

    private fun parseCMap(cmap: String): Pair<Map<Int, String>, Boolean> {
        val map = HashMap<Int, String>()
        var twoByte = false

        fun hexToInt(h: String): Int = h.toLongOrNull(16)?.toInt() ?: 0
        fun hexToStr(h: String): String {
            val clean = h.filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
            val n = clean.length / 2
            val bytes = ByteArray(n) { i ->
                clean.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
            }
            return String(bytes, Charsets.UTF_16BE)
        }

        Regex("beginbfchar(.*?)endbfchar", RegexOption.DOT_MATCHES_ALL).findAll(cmap).forEach { m ->
            Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>").findAll(m.groupValues[1]).forEach { p ->
                val src = p.groupValues[1]
                if (src.length >= 4) twoByte = true
                map[hexToInt(src)] = hexToStr(p.groupValues[2])
            }
        }
        Regex("beginbfrange(.*?)endbfrange", RegexOption.DOT_MATCHES_ALL).findAll(cmap).forEach { m ->
            val body = m.groupValues[1]
            val entryRegex = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*(?:<([0-9A-Fa-f]+)>|\\[([^\\]]*)\\])")
            for (p in entryRegex.findAll(body)) {
                val loHex = p.groupValues[1]
                val hiHex = p.groupValues[2]
                val lo = hexToInt(loHex)
                val hi = hexToInt(hiHex)
                if (loHex.length >= 4) twoByte = true
                if (hi < lo || hi - lo > 4096) continue
                val dstHex = p.groupValues[3]
                val listBody = p.groupValues[4]
                if (dstHex.isNotEmpty()) {
                    val base = hexToStr(dstHex)
                    if (base.isNotEmpty()) {
                        val chars = base.toCharArray()
                        val lastIdx = chars.lastIndex
                        for (k in 0..(hi - lo)) {
                            val arr = chars.copyOf()
                            arr[lastIdx] = (arr[lastIdx].code + k).toChar()
                            map[lo + k] = String(arr)
                        }
                    }
                } else if (listBody.isNotEmpty()) {
                    val items = Regex("<([0-9A-Fa-f]+)>").findAll(listBody).map { it.groupValues[1] }.toList()
                    items.forEachIndexed { idx, h ->
                        if (idx <= hi - lo) map[lo + idx] = hexToStr(h)
                    }
                }
            }
        }
        return map to twoByte
    }

    // ---------- Content tokenizer ----------

    private sealed class Tok {
        data class Num(val v: Float) : Tok()
        data class Str(val bytes: ByteArray) : Tok()
        data class Name(val v: String) : Tok()
        data class Arr(val items: List<Tok>) : Tok()
        data class Op(val v: String) : Tok()
    }

    private class ContentTokenizer(private val s: String) {
        private var i = 0
        private val len = s.length

        private fun skipWsAndComments() {
            while (i < len) {
                val c = s[i]
                if (c.isWhitespace() || c == '\u0000') {
                    i++
                } else if (c == '%') {
                    while (i < len && s[i] != '\n' && s[i] != '\r') i++
                } else break
            }
        }

        fun next(): Tok? {
            skipWsAndComments()
            if (i >= len) return null
            val c = s[i]
            return when {
                c == '(' -> Tok.Str(readLiteral())
                c == '<' && i + 1 < len && s[i + 1] == '<' -> {
                    i += 2
                    var depth = 1
                    while (i < len && depth > 0) {
                        if (s.startsWith("<<", i)) { depth++; i += 2 }
                        else if (s.startsWith(">>", i)) { depth--; i += 2 }
                        else i++
                    }
                    Tok.Op("")
                }
                c == '<' -> Tok.Str(readHex())
                c == '[' -> {
                    i++
                    val items = ArrayList<Tok>()
                    while (true) {
                        skipWsAndComments()
                        if (i >= len) break
                        if (s[i] == ']') { i++; break }
                        val t = next() ?: break
                        if (t is Tok.Op && t.v == "]") break
                        if (!(t is Tok.Op && t.v.isEmpty())) items.add(t)
                    }
                    Tok.Arr(items)
                }
                c == ']' -> { i++; Tok.Op("]") }
                c == '/' -> {
                    i++
                    val sb = StringBuilder()
                    while (i < len && !s[i].isWhitespace() && s[i] !in "/<>[](){}%") {
                        sb.append(s[i]); i++
                    }
                    Tok.Name(sb.toString())
                }
                c.isDigit() || c == '+' || c == '-' || c == '.' -> {
                    val start = i
                    i++
                    while (i < len && (s[i].isDigit() || s[i] == '.')) i++
                    val txt = s.substring(start, i)
                    txt.toFloatOrNull()?.let { Tok.Num(it) } ?: Tok.Op(txt)
                }
                else -> {
                    val start = i
                    while (i < len && !s[i].isWhitespace() && s[i] !in "/<>[]()%") i++
                    if (i == start) { i++; return Tok.Op("") }
                    Tok.Op(s.substring(start, i))
                }
            }
        }

        private fun readLiteral(): ByteArray {
            val out = ByteArrayOutputStream()
            i++ // skip '('
            var depth = 0
            while (i < len) {
                val c = s[i++]
                when (c) {
                    '(' -> { depth++; out.write('('.code) }
                    ')' -> {
                        if (depth == 0) break
                        depth--
                        out.write(')'.code)
                    }
                    '\\' -> {
                        if (i >= len) break
                        val n = s[i++]
                        when (n) {
                            'n' -> out.write('\n'.code)
                            'r' -> out.write('\r'.code)
                            't' -> out.write('\t'.code)
                            'b' -> out.write('\b'.code)
                            'f' -> out.write(12)
                            '(' -> out.write('('.code)
                            ')' -> out.write(')'.code)
                            '\\' -> out.write('\\'.code)
                            '\r' -> { if (i < len && s[i] == '\n') i++ }
                            '\n' -> {}
                            in '0'..'7' -> {
                                var v = n - '0'
                                var cnt = 1
                                while (cnt < 3 && i < len && s[i] in '0'..'7') {
                                    v = v * 8 + (s[i++] - '0')
                                    cnt++
                                }
                                out.write(v and 0xFF)
                            }
                            else -> out.write(n.code and 0xFF)
                        }
                    }
                    else -> out.write(c.code and 0xFF)
                }
            }
            return out.toByteArray()
        }

        private fun readHex(): ByteArray {
            i++ // skip '<'
            val sb = StringBuilder()
            while (i < len && s[i] != '>') {
                val c = s[i++]
                if (c.isDigit() || c.lowercaseChar() in 'a'..'f') sb.append(c)
            }
            if (i < len && s[i] == '>') i++
            if (sb.length % 2 == 1) sb.append('0')
            val n = sb.length / 2
            return ByteArray(n) { k ->
                sb.substring(k * 2, k * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
            }
        }
    }

    // ---------- Matrix helpers ----------

    /** Applies first, then second. */
    private fun compose(first: Mat, second: Mat): Mat = Mat(
        a = second.a * first.a + second.c * first.b,
        b = second.b * first.a + second.d * first.b,
        c = second.a * first.c + second.c * first.d,
        d = second.b * first.c + second.d * first.d,
        e = second.a * first.e + second.c * first.f + second.e,
        f = second.b * first.e + second.d * first.f + second.f
    )

    // ---------- Content stream interpretation ----------

    private fun extractGlyphs(content: String, fonts: Map<String, PdfFont>): List<RawGlyph> {
        val glyphs = ArrayList<RawGlyph>()
        var ctm = Mat()
        var tm = Mat()
        var tlm = Mat()
        var font: PdfFont? = null
        var fontSize = 0f
        var charSpacing = 0f
        var wordSpacing = 0f
        var horizScale = 1f
        var leading = 0f
        var rise = 0f
        val stack = ArrayDeque<GState>()
        val operands = ArrayList<Tok>()
        var inInlineImage = false

        fun nums(): List<Float> = operands.mapNotNull { (it as? Tok.Num)?.v }

        fun showBytes(bytes: ByteArray) {
            val f = font ?: return
            for (code in f.codes(bytes)) {
                val glyphText = f.text(code)
                val w0 = f.width(code) / 1000f
                val advance = (w0 * fontSize + charSpacing + (if (code == 32 && !f.twoByte) wordSpacing else 0f)) * horizScale
                if (glyphText.isNotEmpty()) {
                    val combined = compose(tm, ctm)
                    val gx = combined.a * 0f + combined.c * rise + combined.e
                    val gy = combined.b * 0f + combined.d * rise + combined.f
                    val scaleX = hypot(combined.a, combined.b)
                    val scaleY = hypot(combined.c, combined.d)
                    glyphs.add(
                        RawGlyph(
                            text = glyphText,
                            x = gx,
                            baselineY = gy,
                            width = advance * scaleX,
                            fontSize = (fontSize * scaleY).coerceAtLeast(1f)
                        )
                    )
                }
                tm = compose(Mat(e = advance), tm)
            }
        }

        val tokenizer = ContentTokenizer(content)
        while (true) {
            val tok = tokenizer.next() ?: break
            if (tok !is Tok.Op) {
                operands.add(tok)
                continue
            }
            val op = tok.v
            if (op.isEmpty()) continue
            if (inInlineImage) {
                if (op == "EI") inInlineImage = false
                operands.clear()
                continue
            }
            try {
                when (op) {
                    "q" -> stack.addLast(GState(ctm.copyMat(), tm.copyMat(), tlm.copyMat(), font, fontSize, charSpacing, wordSpacing, horizScale, leading, rise))
                    "Q" -> stack.removeLastOrNull()?.let { st ->
                        ctm = st.ctm; tm = st.tm; tlm = st.tlm; font = st.font; fontSize = st.fontSize
                        charSpacing = st.charSpacing; wordSpacing = st.wordSpacing; horizScale = st.horizScale
                        leading = st.leading; rise = st.rise
                    }
                    "cm" -> {
                        val n = nums()
                        if (n.size >= 6) ctm = compose(Mat(n[0], n[1], n[2], n[3], n[4], n[5]), ctm)
                    }
                    "BT" -> { tm = Mat(); tlm = Mat() }
                    "Tf" -> {
                        val nameTok = operands.getOrNull(0) as? Tok.Name
                        val sizeTok = operands.getOrNull(1) as? Tok.Num
                        if (nameTok != null) font = fonts[nameTok.v]
                        if (sizeTok != null) fontSize = sizeTok.v
                    }
                    "Td" -> {
                        val n = nums()
                        if (n.size >= 2) {
                            tlm = compose(Mat(e = n[0], f = n[1]), tlm)
                            tm = tlm.copyMat()
                        }
                    }
                    "TD" -> {
                        val n = nums()
                        if (n.size >= 2) {
                            leading = -n[1]
                            tlm = compose(Mat(e = n[0], f = n[1]), tlm)
                            tm = tlm.copyMat()
                        }
                    }
                    "Tm" -> {
                        val n = nums()
                        if (n.size >= 6) {
                            tlm = Mat(n[0], n[1], n[2], n[3], n[4], n[5])
                            tm = tlm.copyMat()
                        }
                    }
                    "T*" -> {
                        tlm = compose(Mat(f = -leading), tlm)
                        tm = tlm.copyMat()
                    }
                    "TL" -> nums().firstOrNull()?.let { leading = it }
                    "Tc" -> nums().firstOrNull()?.let { charSpacing = it }
                    "Tw" -> nums().firstOrNull()?.let { wordSpacing = it }
                    "Tz" -> nums().firstOrNull()?.let { horizScale = it / 100f }
                    "Ts" -> nums().firstOrNull()?.let { rise = it }
                    "Tj" -> (operands.lastOrNull() as? Tok.Str)?.let { showBytes(it.bytes) }
                    "TJ" -> {
                        val arr = operands.lastOrNull() as? Tok.Arr
                        if (arr != null) {
                            for (item in arr.items) {
                                when (item) {
                                    is Tok.Str -> showBytes(item.bytes)
                                    is Tok.Num -> {
                                        val adj = -(item.v / 1000f) * fontSize * horizScale
                                        tm = compose(Mat(e = adj), tm)
                                    }
                                    else -> {}
                                }
                            }
                        }
                    }
                    "'" -> {
                        tlm = compose(Mat(f = -leading), tlm)
                        tm = tlm.copyMat()
                        (operands.lastOrNull() as? Tok.Str)?.let { showBytes(it.bytes) }
                    }
                    "\"" -> {
                        val n = nums()
                        if (n.size >= 2) { wordSpacing = n[0]; charSpacing = n[1] }
                        tlm = compose(Mat(f = -leading), tlm)
                        tm = tlm.copyMat()
                        (operands.lastOrNull() as? Tok.Str)?.let { showBytes(it.bytes) }
                    }
                    "BI" -> inInlineImage = true
                    "Do" -> {}
                    else -> {}
                }
            } catch (_: Throwable) {
                // Ignore malformed operator and continue extracting
            }
            operands.clear()
        }
        return glyphs
    }

    // ---------- Glyph -> line assembly ----------

    private fun buildLines(glyphs: List<RawGlyph>, pageHeight: Float, mbX0: Float, mbY0: Float): List<PdfTextLine> {
        data class G(val text: String, val x: Float, val yTop: Float, val w: Float, val fs: Float)

        val gs = ArrayList<G>()
        for (g in glyphs) {
            val clean = cleanGlyphText(g.text)
            if (clean.isEmpty()) continue
            val x = g.x - mbX0
            val yPdf = g.baselineY - mbY0
            val yTop = pageHeight - yPdf
            if (yTop < -pageHeight || yTop > pageHeight * 2) continue
            gs.add(G(clean, x, yTop, g.width, g.fontSize))
        }
        if (gs.isEmpty()) return emptyList()

        val sorted = gs.sortedWith(compareBy({ it.yTop }, { it.x }))
        val rawLines = ArrayList<MutableList<G>>()
        var current: MutableList<G>? = null
        var currentY = 0f
        var currentFs = 10f
        for (g in sorted) {
            val tol = max(1.6f, minOf(g.fs, currentFs) * 0.45f)
            if (current == null || abs(g.yTop - currentY) > tol) {
                current = ArrayList()
                rawLines.add(current)
                currentY = g.yTop
                currentFs = g.fs
            }
            current!!.add(g)
        }

        val lines = ArrayList<PdfTextLine>()
        for (group in rawLines) {
            val sortedX = group.sortedBy { it.x }
            val fs = sortedX.maxOf { it.fs }.coerceAtLeast(4f)
            val out = ArrayList<PdfGlyph>()
            var prevEnd: Float? = null
            var prevText = ""
            for (g in sortedX) {
                val pe = prevEnd
                if (pe != null && g.x - pe > max(fs * 0.22f, 1.0f) && !prevText.endsWith(" ") && g.text != " " && !g.text.startsWith(" ")) {
                    out.add(PdfGlyph(" ", pe, (g.x - pe).coerceAtLeast(0.5f)))
                }
                out.add(PdfGlyph(g.text, g.x, g.w.coerceAtLeast(0f)))
                prevEnd = if (pe == null) g.x + g.w else max(pe, g.x + g.w)
                prevText = g.text
            }
            val text = out.joinToString("") { it.text }
            if (text.isBlank()) continue
            val baselineTop = sortedX.first().yTop
            val yTop = baselineTop - fs * 0.82f
            val height = fs * 1.08f
            lines.add(PdfTextLine(lines.size, out, yTop, height, fs))
        }
        return lines.sortedWith(compareBy({ it.yTopPt }, { it.startXPt }))
            .mapIndexed { idx, line -> line.copy(index = idx) }
    }

    // ---------- Encoding helpers ----------

    private fun cleanGlyphText(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '\u0000' -> {}
                ch == '\t' || ch == '\n' || ch == '\r' -> sb.append(' ')
                ch.code < 0x20 -> {}
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun winAnsiChar(code: Int): String {
        if (code in 32..126) return code.toChar().toString()
        return when (code) {
            0x85 -> "…"
            0x91 -> "‘"
            0x92 -> "’"
            0x93 -> "“"
            0x94 -> "”"
            0x95 -> "•"
            0x96 -> "–"
            0x97 -> "—"
            0xA0 -> " "
            0xA3 -> "£"
            0xA9 -> "©"
            0xAE -> "®"
            0xB0 -> "°"
            0xB1 -> "±"
            0xB7 -> "·"
            0xBD -> "½"
            0x2013 -> "–"
            else -> ""
        }
    }
}
