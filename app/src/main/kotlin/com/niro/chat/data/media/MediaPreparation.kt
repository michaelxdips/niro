package com.niro.chat.data.media

import com.niro.chat.data.attachment.AttachmentStager
import com.niro.chat.data.attachment.AttachmentTypes
import com.niro.chat.data.attachment.StagedAttachment

/**
 * Bytes produced by a picker that the existing attachment stager can accept unchanged.
 *
 * The staging store is the integrator's; this type only carries what
 * [AttachmentStager.stage] already takes (bytes, display name, declared MIME type), so a PDF page or
 * a video frame enters the same pipeline as a picked photo instead of a second one. Not a data class:
 * two picks with identical bytes are still two chips and byte-array equality would lie about that.
 */
class PreparedMedia(
    val bytes: ByteArray,
    val mimeType: String,
    val displayName: String,
)

/** Fits an image inside a square ceiling without upscaling or breaking the aspect ratio. */
object MediaSizing {

    /** Vision models accept far more pixels than they can use; the attachment path uses the same cap. */
    const val MAX_EDGE_PX: Int = AttachmentTypes.MAX_IMAGE_EDGE_PX

    fun fitLongEdge(width: Int, height: Int, maxEdge: Int = MAX_EDGE_PX): Pair<Int, Int> {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(maxEdge > 0) { "maxEdge must be positive" }
        val longEdge = maxOf(width, height)
        if (longEdge <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / longEdge
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }
}

/**
 * Hands prepared bytes to the attachment pipeline. Rendering a PDF page or slicing a video frame is
 * only useful if it can become a chip and a stored file, so this is the one call a picker makes.
 */
fun PreparedMedia.stageWith(stager: AttachmentStager): Result<StagedAttachment> =
    stager.stage(bytes, displayName, mimeType)
