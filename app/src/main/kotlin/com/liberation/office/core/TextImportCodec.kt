package com.liberation.office.core

import com.liberation.office.worder.BlockElement
import com.liberation.office.worder.ListKind
import com.liberation.office.worder.ParagraphStyleId
import com.liberation.office.worder.TextRunSpec
import com.liberation.office.worder.WordDocumentModel

/**
 * Pure-Kotlin importers that turn Markdown and HTML files into an editable word document model.
 */
object TextImportCodec {

    fun readMarkdown(text: String, fileName: String): WordDocumentModel {
        val blocks = mutableListOf<BlockElement>()
        var inCode = false
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = raw.trimEnd()
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                inCode = !inCode
                continue
            }
            if (inCode) {
                blocks += BlockElement.ParagraphBlock(
                    runs = listOf(TextRunSpec(line, fontFamily = "Consolas", fontSizePt = 10f))
                )
                continue
            }
            if (trimmed.isEmpty()) continue
            if (Regex("^(?:-{3,}|\\*{3,}|_{3,})$").matches(trimmed)) {
                blocks += BlockElement.HorizontalRuleBlock()
                continue
            }
            val heading = Regex("^(#{1,6})\\s+(.*)$").find(trimmed)
            if (heading != null) {
                val level = heading.groupValues[1].length
                val content = stripInlineMarkdown(heading.groupValues[2]).trim()
                if (content.isNotEmpty()) {
                    val style = when (level) {
                        1 -> ParagraphStyleId.HEADING_1
                        2 -> ParagraphStyleId.HEADING_2
                        else -> ParagraphStyleId.HEADING_3
                    }
                    blocks += BlockElement.ParagraphBlock(
                        runs = listOf(TextRunSpec(content)),
                        styleId = style
                    )
                }
                continue
            }
            val quote = Regex("^>\\s?(.*)$").find(trimmed)
            if (quote != null) {
                val content = stripInlineMarkdown(quote.groupValues[1]).trim()
                if (content.isNotEmpty()) {
                    blocks += BlockElement.ParagraphBlock(
                        runs = listOf(TextRunSpec(content)),
                        styleId = ParagraphStyleId.QUOTE
                    )
                }
                continue
            }
            val bullet = Regex("^[-*+]\\s+(.*)$").find(trimmed)
            if (bullet != null) {
                val content = stripInlineMarkdown(bullet.groupValues[1]).trim()
                if (content.isNotEmpty()) {
                    blocks += BlockElement.ParagraphBlock(
                        runs = listOf(TextRunSpec(content)),
                        listKind = ListKind.BULLET
                    )
                }
                continue
            }
            val numbered = Regex("^\\d+[.)]\\s+(.*)$").find(trimmed)
            if (numbered != null) {
                val content = stripInlineMarkdown(numbered.groupValues[1]).trim()
                if (content.isNotEmpty()) {
                    blocks += BlockElement.ParagraphBlock(
                        runs = listOf(TextRunSpec(content)),
                        listKind = ListKind.DECIMAL
                    )
                }
                continue
            }
            val content = stripInlineMarkdown(trimmed).trim()
            if (content.isNotEmpty()) {
                blocks += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec(content)))
            }
        }
        return buildDoc(fileName, blocks)
    }

    fun readHtml(html: String, fileName: String): WordDocumentModel {
        var src = html.replace(Regex("<!--.*?-->", setOf(RegexOption.DOT_MATCHES_ALL)), " ")
        src = src.replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " ")
        val blocks = mutableListOf<BlockElement>()
        val buffer = StringBuilder()
        var style = ParagraphStyleId.NORMAL
        var listKind = ListKind.NONE

        fun flush() {
            val text = buffer.toString().trim()
            buffer.setLength(0)
            if (text.isNotEmpty()) {
                blocks += BlockElement.ParagraphBlock(
                    runs = listOf(TextRunSpec(text)),
                    styleId = style,
                    listKind = listKind
                )
            }
            style = ParagraphStyleId.NORMAL
            listKind = ListKind.NONE
        }

        val token = Regex("(?s)<[^>]+>|[^<]+")
        for (match in token.findAll(src)) {
            val piece = match.value
            if (piece.startsWith("<")) {
                val closing = piece.startsWith("</")
                val name = piece.trimStart('<', '/', '!').substringBefore('>').substringBefore(' ').substringBefore('/').lowercase()
                when (name) {
                    "h1" -> { if (closing) flush() else { flush(); style = ParagraphStyleId.HEADING_1 } }
                    "h2" -> { if (closing) flush() else { flush(); style = ParagraphStyleId.HEADING_2 } }
                    "h3", "h4", "h5", "h6" -> { if (closing) flush() else { flush(); style = ParagraphStyleId.HEADING_3 } }
                    "li" -> { if (closing) flush() else { flush(); listKind = ListKind.BULLET } }
                    "br", "hr" -> flush()
                    "td", "th" -> if (!closing) buffer.append("  ")
                    "p", "div", "blockquote", "tr", "table", "section", "article", "header", "footer", "dt", "dd", "pre" ->
                        if (closing) flush()
                }
            } else {
                val decoded = decodeHtmlEntities(piece)
                if (buffer.isNotEmpty() || decoded.isNotBlank()) buffer.append(decoded)
            }
        }
        flush()
        return buildDoc(fileName, blocks)
    }

    private fun buildDoc(fileName: String, blocks: MutableList<BlockElement>): WordDocumentModel {
        if (blocks.isEmpty()) {
            blocks += BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("")))
        }
        return WordDocumentModel(
            title = fileName,
            pageSetup = PageSetupSpec.A4_PORTRAIT_WORD,
            blocks = blocks
        )
    }

    private fun stripInlineMarkdown(text: String): String {
        var s = text
        s = s.replace(Regex("!\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        s = s.replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        s = s.replace(Regex("`([^`]*)`"), "$1")
        s = s.replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
        s = s.replace(Regex("__([^_]+)__"), "$1")
        s = s.replace(Regex("(?<![\\w*])\\*([^*]+)\\*(?![\\w*])"), "$1")
        s = s.replace(Regex("(?<![\\w_])_([^_]+)_(?![\\w_])"), "$1")
        return s
    }

    private fun decodeHtmlEntities(text: String): String {
        if (!text.contains('&')) return text
        var s = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        s = Regex("&#x([0-9a-fA-F]+);").replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null) String(Character.toChars(code)) else m.value
        }
        s = Regex("&#(\\d+);").replace(s) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null) String(Character.toChars(code)) else m.value
        }
        return s
    }
}
