package com.niro.chat.data.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import com.niro.chat.data.attachment.AttachmentTypes
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Samples still frames out of a video with `MediaMetadataRetriever`.
 *
 * Every frame is scaled to at most [MediaSizing.MAX_EDGE_PX] on its long edge before encoding, so a
 * 4K video does not produce a 4K PNG per frame. The sample timestamps come from [VideoFramePlan]; this
 * class only executes them and always releases the retriever.
 */
class VideoFrameExtractor(private val maxEdge: Int = MediaSizing.MAX_EDGE_PX) {

    fun durationUs(file: File): Result<Long> {
        validate(file).getOrElse { return Result.failure(it) }
        return runCatching {
            withRetriever(file) { retriever ->
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.times(1_000L)
                    ?: error("this video has no readable duration")
            }
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(IllegalArgumentException(it.message ?: "this video could not be read")) },
        )
    }

    fun slice(file: File, requestedFrames: Int): Result<List<PreparedMedia>> {
        validate(file).getOrElse { return Result.failure(it) }
        return runCatching {
            withRetriever(file) { retriever ->
                val durationUs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.times(1_000L)
                    ?: error("this video has no readable duration")
                val times = VideoFramePlan.frameTimesUs(durationUs, requestedFrames)
                if (times.isEmpty()) error("this video has no readable duration")
                val (targetWidth, targetHeight) = targetSize(retriever)
                val base = AttachmentTypes.sanitizeFileName(file.nameWithoutExtension).trim('-', '.')
                    .ifBlank { "video" }

                times.mapIndexedNotNull { index, timeUs ->
                    val bitmap = frameAt(retriever, timeUs, targetWidth, targetHeight) ?: return@mapIndexedNotNull null
                    try {
                        PreparedMedia(
                            bytes = bitmap.toPng(),
                            mimeType = "image/png",
                            displayName = "$base-frame-${index + 1}.png",
                        )
                    } finally {
                        bitmap.recycle()
                    }
                }.ifEmpty { error("no frame could be decoded from this video") }
            }
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(IllegalArgumentException(it.message ?: "this video could not be read")) },
        )
    }

    private fun targetSize(retriever: MediaMetadataRetriever): Pair<Int, Int> {
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val upright = rotation == 90 || rotation == 270
        return MediaSizing.fitLongEdge(
            if (upright) height else width,
            if (upright) width else height,
            maxEdge,
        )
    }

    private fun frameAt(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                targetWidth,
                targetHeight,
            )?.let { return it }
        }
        val full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        if (full.width == targetWidth && full.height == targetHeight) return full
        val scaled = Bitmap.createScaledBitmap(full, targetWidth, targetHeight, true)
        if (scaled !== full) full.recycle()
        return scaled
    }

    private fun validate(file: File): Result<Unit> {
        if (!file.isFile) return Result.failure(IllegalArgumentException("the video is no longer available"))
        if (file.extension.lowercase() !in VIDEO_EXTENSIONS) {
            return Result.failure(IllegalArgumentException("not a video file"))
        }
        if (file.length() > MAX_BYTES) {
            return Result.failure(IllegalArgumentException("the video is larger than ${MAX_BYTES / (1024 * 1024)} MB"))
        }
        return Result.success(Unit)
    }

    private inline fun <T> withRetriever(file: File, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            return block(retriever)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun Bitmap.toPng(): ByteArray {
        val output = ByteArrayOutputStream()
        check(compress(Bitmap.CompressFormat.PNG, 100, output)) { "frame could not be encoded" }
        return output.toByteArray()
    }

    private companion object {
        const val MAX_BYTES: Long = 256L * 1024 * 1024

        val VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "m4v", "mkv", "webm", "3gp", "mov", "avi")
    }
}
