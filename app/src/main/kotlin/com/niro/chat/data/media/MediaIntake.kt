package com.niro.chat.data.media

import com.niro.chat.data.attachment.AttachmentStager
import com.niro.chat.data.attachment.StagedAttachment

/**
 * What happens to a picked file before it becomes a chip.
 *
 * A PDF and a video are not attachable as they are: the model reads pages (PNG) and stills (PNG), so
 * the picker has to run first and the original file never enters the attachment store.
 */
enum class MediaIntakeRoute {
    PDF_PAGES,
    VIDEO_FRAMES,
    DIRECT,
}

/**
 * Decides the route from the same two facts the picker gives: a display name and a declared MIME
 * type. The extension wins because providers hand out `application/octet-stream` for anything they do
 * not recognise (`AttachmentTypes.classify` uses the same rule for the direct path).
 */
object MediaIntake {

    /** Extensions `MediaMetadataRetriever` can sample: the container formats Android decodes. */
    private val VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "3gp", "3g2", "avi", "wmv", "flv", "mpg", "mpeg", "ts",
    )

    fun routeFor(fileName: String?, declaredMime: String?): MediaIntakeRoute {
        val extension = fileName.orEmpty().substringAfterLast('.', missingDelimiterValue = "").lowercase()
        val mime = declaredMime.orEmpty().substringBefore(';').trim().lowercase()
        return when {
            extension == "pdf" || mime == "application/pdf" -> MediaIntakeRoute.PDF_PAGES
            extension in VIDEO_EXTENSIONS || mime.startsWith("video/") -> MediaIntakeRoute.VIDEO_FRAMES
            else -> MediaIntakeRoute.DIRECT
        }
    }

    /** Extensions the document picker must offer so a video can reach the slicer at all. */
    val PICKER_EXTRA_MIME_TYPES: Array<String> = arrayOf("application/octet-stream", "video/*")
}

/** Outcome of staging rendered pages or frames: what became chips, and why the rest did not. */
data class PreparedStaging(
    val staged: List<StagedAttachment>,
    val failure: String?,
) {
    val added: Int get() = staged.size
}

/**
 * Runs a picker's output through the existing [AttachmentStager], one entry at a time.
 *
 * A single refused page must not discard the pages that worked, so the first failure becomes a
 * message and the rest keep going. Nothing here invents a second storage path: rendered pages and
 * sliced frames are stored exactly like a picked photo.
 */
fun stagePreparedMedia(stager: AttachmentStager, prepared: List<PreparedMedia>): PreparedStaging {
    val staged = mutableListOf<StagedAttachment>()
    var failure: String? = null
    prepared.forEach { media ->
        stager.stage(media.bytes, media.displayName, media.mimeType).fold(
            onSuccess = { staged += it },
            onFailure = { error -> if (failure == null) failure = error.message },
        )
    }
    return PreparedStaging(staged = staged, failure = failure)
}
