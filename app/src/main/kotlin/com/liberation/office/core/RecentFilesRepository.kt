package com.liberation.office.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class SuiteDocumentType {
    TABULATOR,
    WORDER,
    PRESENTER
}

data class RecentDocumentEntry(
    val uriString: String,
    val displayName: String,
    val type: SuiteDocumentType,
    val extension: String,
    val pageSummary: String,
    val lastOpenedEpochMs: Long
)

object RecentFilesRepository {
    private const val PREFS = "liberation_recent_files"
    private const val KEY_LIST = "entries_json"
    private const val MAX_ENTRIES = 24

    fun list(context: Context): List<RecentDocumentEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LIST, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val typeStr = obj.optString("type", SuiteDocumentType.WORDER.name)
                val type = runCatching { SuiteDocumentType.valueOf(typeStr) }
                    .getOrDefault(SuiteDocumentType.WORDER)
                RecentDocumentEntry(
                    uriString = obj.optString("uri"),
                    displayName = obj.optString("name"),
                    type = type,
                    extension = obj.optString("ext"),
                    pageSummary = obj.optString("pageSummary", "A4"),
                    lastOpenedEpochMs = obj.optLong("ts", 0L)
                )
            }.sortedByDescending { it.lastOpenedEpochMs }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LIST)
            .apply()
    }

    fun record(context: Context, entry: RecentDocumentEntry) {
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
                    put("pageSummary", item.pageSummary)
                    put("ts", item.lastOpenedEpochMs)
                }
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
    }
}