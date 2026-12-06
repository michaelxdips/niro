package com.niro.chat.data.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.niro.chat.data.attachment.AttachmentTypes
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Turns chosen PDF pages into PNG attachments.
 *
 * A PDF page is a vector page, not an image: it becomes attachable only by rendering it. Rendering at
 * [MediaSizing.MAX_EDGE_PX] keeps the page legible for a vision model while staying under the same
 * ceiling a picked photo is scaled to. The renderer is opened from a file descriptor and always
 * released, because `PdfRenderer` holds an exclusive lock on that descriptor.
 */
class PdfPageExporter(private val maxEdge: Int = MediaSizing.MAX_EDGE_PX) {

    fun pageCount(file: File): Result<Int> {
        validate(file).getOrElse { return Result.failure(it) }
        val count = runCatching {
            withRenderer(file) { it.pageCount }
        }.getOrElse { return Result.failure(unreadable(it)) }
        if (count <= 0) return Result.failure(IllegalArgumentException("this PDF has no pages"))
        return Result.success(count)
    }

    fun render(file: File, pages: List<Int>): Result<List<PreparedMedia>> {
        validate(file).getOrElse { return Result.failure(it) }
        if (pages.isEmpty()) return Result.failure(IllegalArgumentException("no pages were selected"))
        if (pages.size > PdfPageSelection.MAX_PAGES) {
            return Result.failure(IllegalArgumentException("select at most ${PdfPageSelection.MAX_PAGES} pages"))
        }
        return runCatching {
            withRenderer(file) { renderer ->
                val base = AttachmentTypes.sanitizeFileName(file.nameWithoutExtension).trim('-', '.')
                    .ifBlank { "page" }
                pages.distinct().sorted().map { pageNumber ->
                    if (pageNumber !in 1..renderer.pageCount) {
                        error("page $pageNumber is outside 1..${renderer.pageCount}")
                    }
                    renderer.openPage(pageNumber - 1).use { page ->
                        val (width, height) = MediaSizing.fitLongEdge(page.width, page.height, maxEdge)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            PreparedMedia(
                                bytes = bitmap.toPng(),
                                mimeType = "image/png",
                                displayName = "$base-p$pageNumber.png",
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(unreadable(it)) },
        )
    }

    private fun validate(file: File): Result<Unit> {
        if (!file.isFile) return Result.failure(IllegalArgumentException("the PDF is no longer available"))
        if (file.extension.lowercase() != "pdf") {
            return Result.failure(IllegalArgumentException("not a PDF file"))
        }
        if (file.length() > MAX_BYTES) {
            return Result.failure(IllegalArgumentException("the PDF is larger than ${MAX_BYTES / (1024 * 1024)} MB"))
        }
        return Result.success(Unit)
    }

    private fun unreadable(error: Throwable): IllegalArgumentException =
        IllegalArgumentException(error.message?.takeIf { it.isNotBlank() } ?: "this PDF is locked or damaged")

    /** Opens and always releases both the renderer and the descriptor. */
    private inline fun <T> withRenderer(file: File, block: (PdfRenderer) -> T): T {
        var descriptor: ParcelFileDescriptor? = null
        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(descriptor)
            try {
                return block(renderer)
            } finally {
                runCatching { renderer.close() }
            }
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: Exception) {
            throw IllegalArgumentException("this PDF is locked or damaged", error)
        } finally {
            runCatching { descriptor?.close() }
        }
    }

    private fun Bitmap.toPng(): ByteArray {
        val output = ByteArrayOutputStream()
        check(compress(Bitmap.CompressFormat.PNG, 100, output)) { "page could not be encoded" }
        return output.toByteArray()
    }

    private companion object {
        const val MAX_BYTES: Long = 64L * 1024 * 1024
    }
}
