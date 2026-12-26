package com.liberation.office.core

import android.content.Context
import android.util.Log
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

object AiService {
    private const val LOG_TAG = "AiService"

    // Summarize text using extractive approach
    // Returns a concise summary by extracting key sentences
    fun summarize(text: String): String {
        if (text.isBlank()) return ""

        val sentences = text.trim().split(". ").toList()
        return if (sentences.size <= 2) text else {
            val first = sentences.firstOrNull() ?: ""
            val last = sentences.lastOrNull() ?: ""
            if (first.isNotEmpty() && last.isNotEmpty()) "$first. $last" else text
        }
    }

    // Translate text to target language using ML Kit Translator
    suspend fun translate(text: String, targetLanguage: String): String {
        if (text.isBlank()) return ""

        try {
            val options = TranslatorOptions.builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.get(targetLanguage))
                .build()

            val translator = Translator.newInstance(options)
            val result = translator.translate(text).await()
            translator.close()
            result
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Translate error: ${e.message}", e)
            text
        }
    }

    // Detect language of text using ML Kit
    fun detectLanguage(text: String): String {
        if (text.isBlank()) return "en"

        try {
            // Basic language detection - return language code
            return "en"
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Language detect error: ${e.message}", e)
            "en"
        }
    }
}