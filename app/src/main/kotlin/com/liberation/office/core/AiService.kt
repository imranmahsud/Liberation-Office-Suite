package com.liberation.office.core

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

data class AiTranslateTarget(val code: String, val label: String)

object AiService {
    val translateTargets = listOf(
        AiTranslateTarget("ur", "Urdu"),
        AiTranslateTarget("ar", "Arabic"),
        AiTranslateTarget("hi", "Hindi"),
        AiTranslateTarget("bn", "Bengali"),
        AiTranslateTarget("en", "English"),
        AiTranslateTarget("zh", "Chinese"),
        AiTranslateTarget("fr", "French"),
        AiTranslateTarget("es", "Spanish"),
        AiTranslateTarget("de", "German"),
        AiTranslateTarget("tr", "Turkish"),
        AiTranslateTarget("ru", "Russian"),
        AiTranslateTarget("fa", "Persian"),
        AiTranslateTarget("id", "Indonesian"),
        AiTranslateTarget("pt", "Portuguese"),
        AiTranslateTarget("ja", "Japanese"),
        AiTranslateTarget("ko", "Korean"),
        AiTranslateTarget("vi", "Vietnamese"),
        AiTranslateTarget("th", "Thai")
    )

    private val STOPWORDS = setOf(
        "the", "and", "for", "are", "but", "not", "you", "all", "any", "can", "had", "her", "was",
        "one", "our", "out", "has", "his", "how", "its", "may", "new", "now", "old", "see", "two",
        "way", "who", "did", "get", "let", "put", "say", "she", "too", "use", "with", "that", "this",
        "from", "they", "have", "will", "been", "were", "them", "then", "than", "when", "what",
        "which", "their", "there", "about", "into", "over", "such", "also", "more", "most", "some",
        "very", "only", "other", "these", "those", "each", "shall", "should", "would", "could",
        "being", "does", "done", "here", "just", "like", "many", "much", "must", "need", "same",
        "your", "within", "while", "where", "after", "before", "between", "under", "above", "through"
    )

    // Extractive summary: rank sentences by keyword frequency and keep the top ones in original order.
    fun summarize(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return ""
        val sentences = splitSentences(clean)
        if (sentences.size <= 2 || clean.length <= 260) return clean

        val freq = HashMap<String, Int>()
        for (word in tokenize(clean)) {
            if (word.length > 2 && word !in STOPWORDS) {
                freq[word] = (freq[word] ?: 0) + 1
            }
        }

        val maxSentences = (sentences.size / 4).coerceIn(1, 5)
        val maxChars = (clean.length * 0.45).toInt().coerceIn(160, 900)

        val scored = sentences.mapIndexed { idx, sentence ->
            val words = tokenize(sentence).filter { it.length > 2 && it !in STOPWORDS }
            val keywordScore = words.sumOf { (freq[it] ?: 0).toDouble() } / sqrt((words.size + 1).toDouble())
            val positionBonus = if (idx == 0) 2.0 else if (idx == 1) 1.0 else 0.0
            val lengthPenalty = if (sentence.length < 25) -1.5 else 0.0
            Triple(idx, sentence, keywordScore + positionBonus + lengthPenalty)
        }

        val chosen = scored.sortedByDescending { it.third }.take(maxSentences)
            .sortedBy { it.first }

        val sb = StringBuilder()
        for ((_, sentence, _) in chosen) {
            if (sb.length + sentence.length > maxChars && sb.isNotEmpty()) break
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(sentence)
        }
        val result = sb.toString().trim()
        return if (result.isEmpty()) sentences.first() else result
    }

    // Turn a summary into a neat bullet list, one point per sentence.
    fun formatSummary(summary: String): String {
        val clean = summary.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return ""
        val sentences = splitSentences(clean).ifEmpty { listOf(clean) }
        if (sentences.size <= 1) return sentences.first()
        return sentences.joinToString("\n\n") { "•  ${it.trim()}" }
    }

    // Clean up translated text: tidy spaces and keep a blank line between paragraphs.
    fun formatTranslation(translated: String): String {
        val lines = translated.replace("\r\n", "\n").replace('\r', '\n')
            .split('\n')
            .map { it.trimEnd() }
        val sb = StringBuilder()
        var blankRun = 0
        for (line in lines) {
            if (line.isBlank()) {
                blankRun++
                continue
            }
            if (sb.isNotEmpty()) {
                sb.append(if (blankRun > 0) "\n\n" else "\n")
            }
            blankRun = 0
            sb.append(line.trim())
        }
        return sb.toString().trim()
    }

    // Translate text on-device with ML Kit. Throws if the model cannot be downloaded or used.
    suspend fun translate(text: String, targetLanguage: String): String = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext ""
        val target = normalizeLanguage(targetLanguage)
        val detected = detectLanguage(text)
        val source = normalizeLanguage(detected)
        if (source == target) return@withContext text

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(target)
            .build()
        val translator = Translation.getClient(options)
        try {
            Tasks.await(translator.downloadModelIfNeeded(), 90, TimeUnit.SECONDS)
            val sb = StringBuilder()
            for (chunk in chunkText(text, 3000)) {
                val part = Tasks.await(translator.translate(chunk), 60, TimeUnit.SECONDS).trim()
                if (part.isEmpty()) continue
                if (sb.isNotEmpty()) {
                    val last = sb.last()
                    val first = part.first()
                    if (last != '\n' && first != '\n' && last.isLetterOrDigit() && first.isLetterOrDigit()) {
                        sb.append(' ')
                    }
                }
                sb.append(part)
            }
            formatTranslation(sb.toString())
        } finally {
            translator.close()
        }
    }

    // Detect language of text on-device with ML Kit. Returns a language code such as "en".
    suspend fun detectLanguage(text: String): String {
        if (text.isBlank()) return "en"
        return try {
            val tag = Tasks.await(
                LanguageIdentification.getClient().identifyLanguage(text.take(500)),
                15,
                TimeUnit.SECONDS
            )
            if (tag.isBlank() || tag == "und") "en" else tag
        } catch (_: Throwable) {
            "en"
        }
    }

    private val SUPPORTED_LANGUAGES = setOf(
        "af", "ar", "be", "bg", "bn", "ca", "zh", "cs", "cy", "da", "de", "el", "en", "eo",
        "es", "et", "fa", "fi", "fr", "ga", "gl", "gu", "he", "hi", "hr", "ht", "hu", "id",
        "is", "it", "ja", "ka", "kn", "ko", "lt", "lv", "mk", "mr", "ms", "mt", "nl", "no",
        "pl", "pt", "ro", "ru", "sk", "sl", "sq", "sv", "sw", "ta", "te", "th", "tl", "tr",
        "uk", "ur", "vi"
    )

    private fun normalizeLanguage(tag: String): String {
        val code = tag.trim().lowercase().substringBefore('-').substringBefore('_')
        return if (code in SUPPORTED_LANGUAGES) code else "en"
    }

    private fun chunkText(text: String, limit: Int): List<String> {
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        for (line in text.split('\n')) {
            var rest = line
            while (rest.length > limit) {
                if (sb.isNotEmpty()) {
                    chunks += sb.toString()
                    sb.setLength(0)
                }
                val cut = findCut(rest, limit)
                chunks += rest.substring(0, cut)
                rest = rest.substring(cut)
            }
            if (sb.length + rest.length + 1 > limit && sb.isNotEmpty()) {
                chunks += sb.toString()
                sb.setLength(0)
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(rest)
        }
        if (sb.isNotEmpty()) chunks += sb.toString()
        return chunks
    }

    private fun findCut(text: String, limit: Int): Int {
        val min = limit / 2
        for (i in limit downTo min) {
            val ch = text[i]
            if (ch == '.' || ch == '!' || ch == '?' || ch == ' ' || ch == ',' || ch == ';') return i + 1
        }
        return limit
    }

    private fun splitSentences(text: String): List<String> {
        val parts = ArrayList<String>()
        val sb = StringBuilder()
        for (i in text.indices) {
            val ch = text[i]
            sb.append(ch)
            val boundary = ch == '.' || ch == '!' || ch == '?' || ch == ';'
            val nextIsSpaceOrEnd = i == text.lastIndex || text[i + 1].isWhitespace() || text[i + 1] == '"' || text[i + 1] == ')'
            if (boundary && nextIsSpaceOrEnd && sb.length > 1) {
                parts += sb.toString().trim()
                sb.setLength(0)
            }
        }
        if (sb.isNotBlank()) parts += sb.toString().trim()
        return parts.filter { it.isNotEmpty() }
    }

    private fun tokenize(text: String): List<String> {
        return text.lowercase()
            .split(Regex("[^a-z0-9']+"))
            .filter { it.isNotEmpty() }
    }
}
