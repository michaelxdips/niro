package com.niro.tool.builtin

import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The bundled on-device recogniser behind [OcrEngine].
 *
 * The model ships inside the APK, so this works with no network and no Play Services download. The
 * engine is created per call and closed in `finally`: a recogniser holds a native detector, and
 * keeping one alive for the life of the process buys nothing when a call happens once per turn.
 *
 * The tool has already proven [image] is a real file inside the sandbox and smaller than its cap
 * before this runs. This class still re-reads nothing but that path: no URI, no content resolver,
 * no second resolution step that could be redirected while the check and the read disagree.
 *
 * A missing runtime is [OcrOutcome.Unavailable], a bad image is [OcrOutcome.Failed]. The two are
 * kept apart so the tool's message says which one happened.
 */
class MlKitOcrEngine(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxDimension: Int = DEFAULT_MAX_DIMENSION,
) : OcrEngine {

    override fun recognize(image: File, mimeType: String): OcrOutcome {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return OcrOutcome.Failed("the image could not be decoded")
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = OcrImageSizing.sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        }
        val bitmap = BitmapFactory.decodeFile(image.path, options)
            ?: return OcrOutcome.Failed("the image could not be decoded")

        val recogniser = try {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } catch (e: Exception) {
            bitmap.recycle()
            return OcrOutcome.Unavailable(e.message ?: "the text recogniser did not start")
        } catch (e: LinkageError) {
            bitmap.recycle()
            return OcrOutcome.Unavailable(e.message ?: "the text recogniser library is not on this device")
        }

        return try {
            val result = Tasks.await(
                recogniser.process(InputImage.fromBitmap(bitmap, 0)),
                timeoutMs,
                TimeUnit.MILLISECONDS,
            )
            OcrOutcome.Recognized(result.text)
        } catch (e: TimeoutException) {
            OcrOutcome.Failed("the recogniser did not answer within ${timeoutMs}ms")
        } catch (e: ExecutionException) {
            OcrOutcome.Failed(e.cause?.message ?: "the recogniser failed on this image")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            OcrOutcome.Failed("the recogniser was interrupted")
        } catch (e: IllegalStateException) {
            OcrOutcome.Unavailable(e.message ?: "the text recogniser is not usable here")
        } finally {
            runCatching { recogniser.close() }
            bitmap.recycle()
        }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 20_000L

        /** Larger images are sampled down; a recogniser gains nothing from more pixels than this. */
        const val DEFAULT_MAX_DIMENSION: Int = 2_048
    }
}

/**
 * Power-of-two sampling for a full-resolution decode.
 *
 * Kept separate from the engine because [BitmapFactory.Options] cannot be exercised on a plain JVM,
 * while this arithmetic can: the wrong answer here shrinks a screenshot until the text is gone.
 */
object OcrImageSizing {

    fun sampleSize(width: Int, height: Int, maxDimension: Int): Int {
        if (width <= 0 || height <= 0 || maxDimension <= 0) return 1
        var sample = 1
        while (maxOf(width, height) / sample > maxDimension) sample *= 2
        return sample
    }
}
