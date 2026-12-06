package com.niro.chat.data.attachment

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * Image downscale for attachments: decode with an `inSampleSize` close to the target, then scale the
 * long edge to [AttachmentTypes.MAX_IMAGE_EDGE_PX]. The wire cost of a 12MP JPEG is otherwise paid on
 * every single round trip.
 *
 * PNG stays PNG (transparency), everything else becomes JPEG at quality 85.
 */
object ImageDownscaler {

    data class Result(val bytes: ByteArray, val mimeType: String)

    /** Pure sizing rule: never upscale, keep the aspect ratio. */
    fun scaledSize(width: Int, height: Int, maxEdge: Int = AttachmentTypes.MAX_IMAGE_EDGE_PX): Pair<Int, Int> {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(maxEdge > 0) { "maxEdge must be positive" }
        val longEdge = maxOf(width, height)
        if (longEdge <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / longEdge
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    fun downscale(bytes: ByteArray, mimeType: String): kotlin.Result<Result> = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "image could not be decoded" }

        var sample = 1
        val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
        while (longEdge / (sample * 2) >= AttachmentTypes.MAX_IMAGE_EDGE_PX) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: error("image could not be decoded")

        val (width, height) = scaledSize(decoded.width, decoded.height)
        val scaled = if (width == decoded.width && height == decoded.height) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, width, height, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
        val png = mimeType.equals("image/png", ignoreCase = true) || scaled.hasAlpha()
        val output = ByteArrayOutputStream()
        val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        scaled.compress(format, if (png) 100 else 85, output)
        scaled.recycle()
        val encoded = output.toByteArray()
        require(encoded.isNotEmpty()) { "image could not be re-encoded" }
        Result(encoded, if (png) "image/png" else "image/jpeg")
    }
}
