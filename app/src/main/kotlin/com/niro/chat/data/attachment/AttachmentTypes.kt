package com.niro.chat.data.attachment

/** What a picked file is allowed to become: wire payload or staged tool input. */
enum class AttachmentKind { IMAGE, DOCUMENT }

/** Validated type plus the only decision that matters downstream. */
data class AttachmentType(val mimeType: String, val kind: AttachmentKind) {
    val isImage: Boolean get() = kind == AttachmentKind.IMAGE
}

/**
 * Extension-first classification, with the content resolver's MIME type as a fallback.
 *
 * Picker providers disagree about types (`application/octet-stream` for a `.kt` file is normal), so
 * the extension is trusted first and the declared type only fills the gaps. An unknown pair is
 * rejected with a reason instead of being stored under a guessed type.
 */
object AttachmentTypes {

    /** Vision models accept far larger images than they can use; 1568px is the practical ceiling. */
    const val MAX_IMAGE_EDGE_PX: Int = 1568

    private const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    private val BY_EXTENSION: Map<String, AttachmentType> = buildMap {
        fun put(mime: String, kind: AttachmentKind, vararg extensions: String) {
            extensions.forEach { extension -> this[extension] = AttachmentType(mime, kind) }
        }
        put("image/png", AttachmentKind.IMAGE, "png")
        put("image/jpeg", AttachmentKind.IMAGE, "jpg", "jpeg")
        put("image/webp", AttachmentKind.IMAGE, "webp")
        put("image/gif", AttachmentKind.IMAGE, "gif")
        put("application/pdf", AttachmentKind.DOCUMENT, "pdf")
        put(DOCX, AttachmentKind.DOCUMENT, "docx")
        put(XLSX, AttachmentKind.DOCUMENT, "xlsx")
        put("text/csv", AttachmentKind.DOCUMENT, "csv")
        put("text/markdown", AttachmentKind.DOCUMENT, "md", "markdown")
        put("application/json", AttachmentKind.DOCUMENT, "json")
        put("application/zip", AttachmentKind.DOCUMENT, "zip")
        // Code and plain-text formats a model reads directly once the path is in the prompt.
        put(
            "text/plain",
            AttachmentKind.DOCUMENT,
            "txt", "log", "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx", "html", "htm",
            "xml", "yaml", "yml", "toml", "ini", "properties", "conf", "gradle", "sql", "sh", "bash",
            "rs", "go", "c", "h", "cpp", "hpp", "swift", "rb", "php", "lua", "css", "scss", "diff",
        )
    }

    private val BY_MIME: Map<String, AttachmentType> = BY_EXTENSION.values.associateBy { it.mimeType }

    /** Types offered to the document picker; the filter is broad because providers mislabel files. */
    val PICKER_MIME_TYPES: Array<String> = BY_MIME.keys.sorted().toTypedArray()

    fun classify(fileName: String?, declaredMime: String?): AttachmentType? {
        val extension = fileName.orEmpty().substringAfterLast('.', missingDelimiterValue = "").lowercase()
        BY_EXTENSION[extension]?.let { return it }
        val normalized = declaredMime.orEmpty().substringBefore(';').trim().lowercase()
        return BY_MIME[normalized]
    }

    /** A short, storage-safe name. The original is kept as the chip label only. */
    fun sanitizeFileName(fileName: String?): String {
        val base = fileName.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.').take(80)
        return cleaned.ifBlank { "attachment" }
    }

    /** Which tool the model should call for a staged document. */
    fun toolHint(mimeType: String): String = when (mimeType.lowercase()) {
        "application/pdf" -> "pdf_extract_text"
        DOCX -> "docx_read"
        XLSX -> "xlsx_read"
        "text/csv" -> "csv_read"
        "application/zip" -> "archive_unzip"
        else -> "file_read"
    }

    /** The one prompt line that makes a staged document addressable without resending its bytes. */
    fun promptLine(sandboxPath: String, mimeType: String): String =
        "Attachment: $sandboxPath (use ${toolHint(mimeType)} on this path)"
}
