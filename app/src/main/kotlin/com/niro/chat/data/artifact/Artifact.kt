package com.niro.chat.data.artifact

/**
 * What a produced file *is*, decided from its extension, never from its content.
 *
 * The viewer dispatches on this value, so an unknown extension must land on [OTHER] rather than
 * guessed at: guessing "text" for a binary file renders mojibake, guessing an image decodes garbage.
 */
enum class ArtifactKind { PDF, IMAGE, HTML, SVG, MARKDOWN, CSV, CODE, ARCHIVE, OTHER }

/**
 * Where an artifact's bytes live.
 *
 * A produced file lives in the sandbox and is reached by path; a fenced `html`/`svg`/`mermaid` block
 * in the assistant's answer has no file at all, so it carries its body and is never resolved as one.
 * The two are separate cases rather than an empty path: a card that says "share this file" must be
 * able to tell whether there is a file to share.
 */
sealed interface ArtifactContent {
    data class File(val absolutePath: String) : ArtifactContent
    data class Inline(val body: String, val language: String) : ArtifactContent
}

/**
 * One deliverable the agent produced during a turn.
 *
 * Pure data, no Android types: the projection that builds it is JVM-testable, and the UI can be
 * previewed without a device. [path] is the sandbox-relative path in `/` form (what the model saw and
 * what the user can recognise) or a synthetic `inline/…` token for a fenced block; [content] is the
 * real source of the bytes, and [absolutePath] is non-null only for a file-backed artifact. A file's
 * path and content are produced together by [projectArtifacts] from a canonicalised filesystem lookup,
 * so a hand-made instance can never smuggle a path outside the sandbox into the UI by accident, but
 * the delivery layer re-validates anyway ([ArtifactSandbox.file]).
 */
data class Artifact(
    val kind: ArtifactKind,
    val path: String,
    val displayName: String,
    val byteSize: Long,
    val mimeType: String,
    val content: ArtifactContent,
    val toolName: String,
    val sourceMessageId: String? = null,
) {
    val sizeLabel: String get() = formatArtifactSize(byteSize)

    /** Resolved sandbox location; null for an inline block, which has no file on disk. */
    val absolutePath: String? get() = (content as? ArtifactContent.File)?.absolutePath

    val isInline: Boolean get() = content is ArtifactContent.Inline

    /** Longest text file the viewer will show; a bigger file is refused with a size notice. */
    val isTextFirst: Boolean
        get() = kind == ArtifactKind.MARKDOWN || kind == ArtifactKind.CSV ||
            kind == ArtifactKind.CODE || kind == ArtifactKind.OTHER
}

/** "812 B" / "1.2 kB" / "3.4 MB", short enough for a card subtitle. */
fun formatArtifactSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("kB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val rounded = Math.round(value * 10) / 10.0
    val text = if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    return "$text ${units[unit]}"
}

/** Extension → kind. Lower-case, dot-free input; anything unrecognised is [ArtifactKind.OTHER]. */
fun artifactKindOf(extension: String): ArtifactKind = when (extension.lowercase()) {
    "pdf" -> ArtifactKind.PDF
    "png", "jpg", "jpeg", "webp", "gif", "bmp" -> ArtifactKind.IMAGE
    "html", "htm" -> ArtifactKind.HTML
    "svg" -> ArtifactKind.SVG
    "md", "markdown" -> ArtifactKind.MARKDOWN
    "csv", "tsv" -> ArtifactKind.CSV
    "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx", "json", "xml", "yaml", "yml",
    "sh", "bat", "ps1", "toml", "ini", "properties", "gradle", "sql", "c", "h", "cpp", "hpp",
    "rs", "go", "rb", "php", "swift", "css", "txt", "log", "mmd",
    -> ArtifactKind.CODE
    "zip", "jar", "tar", "gz", "tgz", "7z", "rar" -> ArtifactKind.ARCHIVE
    else -> ArtifactKind.OTHER
}

/** MIME type for the intent and the WebView, from the extension; `application/octet-stream` otherwise. */
fun artifactMimeType(extension: String): String = when (extension.lowercase()) {
    "pdf" -> "application/pdf"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "bmp" -> "image/bmp"
    "html", "htm" -> "text/html"
    "svg" -> "image/svg+xml"
    "md", "markdown" -> "text/markdown"
    "csv" -> "text/csv"
    "tsv" -> "text/tab-separated-values"
    "txt", "log", "mmd" -> "text/plain"
    "json" -> "application/json"
    "xml" -> "application/xml"
    "zip" -> "application/zip"
    else -> "application/octet-stream"
}
