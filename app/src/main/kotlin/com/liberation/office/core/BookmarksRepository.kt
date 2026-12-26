package com.liberation.office.core

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

enum class SuiteDocumentType {
    TABULATOR,
    WORDER,
    PRESENTER
}

data class BookmarkEntry(
    val uriString: String,
    val displayName: String,
    val type: SuiteDocumentType,
    val extension: String,
    val note: String = ""
)

object BookmarksRepository {
    private const val PREFS = "liberation_bookmarks"
    private const val KEY_LIST = "entries_json"
    private const val MAX_ENTRIES = 50

    fun list(context: Context): List<BookmarkEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LIST, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val typeStr = obj.optString("type", SuiteDocumentType.WORDER.name)
                val type = runCatching {
                    SuiteDocumentType.valueOf(typeStr)
                }.getOrDefault(SuiteDocumentType.WORDER)
                BookmarkEntry(
                    uriString = obj.optString("uri"),
                    displayName = obj.optString("name"),
                    type = type,
                    extension = obj.optString("ext"),
                    note = obj.optString("note", "")
                )
            }.sortedBy { it.displayName }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun add(context: Context, entry: BookmarkEntry) {
        val current = list(context).filterNot { it.uriString == entry.uriString }.toMutableList()
        current.add(0, entry)
        val trimmed = current.take(MAX_ENTRIES)
        val arr = JSONArray()
        for (item in trimmed) {
            arr.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.displayName)
                    put("type", item.type.name)
                    put("ext", item.extension)
                    put("note", item.note)
                }
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
    }

    fun remove(context: Context, uriString: String) {
        val current = list(context).filter { it.uriString != uriString }.toMutableList()
        val arr = JSONArray()
        for (item in current) {
            arr.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.displayName)
                    put("type", item.type.name)
                    put("ext", item.extension)
                    put("note", item.note)
                }
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
    }
}