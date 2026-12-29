package com.liberation.office.core

/**
 * Single source of truth for the document formats the suite can open.
 * File pickers use these lists so unsupported files are hidden.
 */
object SupportedFormats {
    val worderExtensions = setOf(
        "docx", "docm", "dotx", "dotm", "doc", "rtf", "odt", "txt", "html", "htm", "md", "markdown"
    )

    val tabulatorExtensions = setOf(
        "xlsx", "xlsm", "xltx", "xltm", "xls", "csv", "tsv", "ods"
    )

    val presenterExtensions = setOf(
        "pptx", "pptxx", "pptm", "ppsx", "ppsm", "potx", "potm", "ppt", "pps", "odp"
    )

    const val PDF_EXTENSION = "pdf"

    // Formats that can be saved back in their own container. Other formats are converted on save.
    val worderNativeWrite = setOf("docx", "doc", "rtf")
    val tabulatorNativeWrite = setOf("xlsx", "xls", "xlsm", "csv", "tsv")
    val presenterNativeWrite = setOf("pptx", "pptxx", "ppsx", "ppt", "pps")

    private val mimeByExt: Map<String, List<String>> = mapOf(
        "docx" to listOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        "docm" to listOf("application/vnd.ms-word.document.macroEnabled.12"),
        "dotx" to listOf("application/vnd.openxmlformats-officedocument.wordprocessingml.template"),
        "dotm" to listOf("application/vnd.ms-word.template.macroEnabled.12"),
        "doc" to listOf("application/msword"),
        "rtf" to listOf("application/rtf", "text/rtf"),
        "odt" to listOf("application/vnd.oasis.opendocument.text"),
        "txt" to listOf("text/plain"),
        "html" to listOf("text/html"),
        "htm" to listOf("text/html"),
        "md" to listOf("text/markdown", "text/x-markdown"),
        "markdown" to listOf("text/markdown", "text/x-markdown"),
        "xlsx" to listOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        "xlsm" to listOf("application/vnd.ms-excel.sheet.macroEnabled.12"),
        "xltx" to listOf("application/vnd.openxmlformats-officedocument.spreadsheetml.template"),
        "xltm" to listOf("application/vnd.ms-excel.template.macroEnabled.12"),
        "xls" to listOf("application/vnd.ms-excel"),
        "csv" to listOf("text/csv", "text/comma-separated-values"),
        "tsv" to listOf("text/tab-separated-values"),
        "ods" to listOf("application/vnd.oasis.opendocument.spreadsheet"),
        "pptx" to listOf("application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        "pptxx" to listOf(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.ms-powerpoint"
        ),
        "pptm" to listOf("application/vnd.ms-powerpoint.presentation.macroEnabled.12"),
        "ppsx" to listOf("application/vnd.openxmlformats-officedocument.presentationml.slideshow"),
        "ppsm" to listOf("application/vnd.ms-powerpoint.slideshow.macroEnabled.12"),
        "potx" to listOf("application/vnd.openxmlformats-officedocument.presentationml.template"),
        "potm" to listOf("application/vnd.ms-powerpoint.template.macroEnabled.12"),
        "ppt" to listOf("application/vnd.ms-powerpoint"),
        "pps" to listOf("application/vnd.ms-powerpoint"),
        "odp" to listOf("application/vnd.oasis.opendocument.presentation"),
        PDF_EXTENSION to listOf("application/pdf")
    )

    private fun mimesFor(extensions: Set<String>): Array<String> =
        extensions.flatMap { mimeByExt[it].orEmpty() }.distinct().toTypedArray()

    val worderPickerMimes: Array<String> = mimesFor(worderExtensions)
    val tabulatorPickerMimes: Array<String> = mimesFor(tabulatorExtensions)
    val presenterPickerMimes: Array<String> = mimesFor(presenterExtensions)
    val allPickerMimes: Array<String> =
        mimesFor(worderExtensions + tabulatorExtensions + presenterExtensions + PDF_EXTENSION)
}
