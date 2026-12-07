package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File

/**
 * OCR is an engine port, not an implementation.
 *
 * The Android platform has no text-recognition API, and this module deliberately has no ML Kit or
 * Tesseract dependency: a recognizer ships megabytes of model data and needs a matching ABI, so it is
 * the host's decision, not a transitive one. A host that has an engine wires it through
 * [BuiltinHosts.ocr]; without one the tool is never registered.
 */
fun interface OcrEngine {
    /** [image] is an existing, already-validated file. Implementations must not follow new paths. */
    fun recognize(image: File, mimeType: String): OcrOutcome
}

/** What an engine can report. "No text" is a success, a broken engine is not. */
sealed interface OcrOutcome {
    data class Recognized(val text: String) : OcrOutcome

    /** The engine itself is missing or not usable on this device. */
    data class Unavailable(val reason: String) : OcrOutcome

    /** The engine ran and failed on this specific image. */
    data class Failed(val message: String) : OcrOutcome
}

/**
 * Extracts text from an image inside the sandbox.
 *
 * Constructed with a null engine it refuses with an explicit message instead of pretending. The
 * registry path in [BuiltinTools.register] skips it entirely in that case, so a model never sees a
 * tool that cannot work.
 */
class ImageOcrTool(
    sandbox: Sandbox,
    private val engine: OcrEngine?,
    private val limits: OutputLimits = OutputLimits(),
) : SandboxedTool(sandbox) {

    override val name: String = BuiltinTools.IMAGE_OCR
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String =
        "Extract text from an image inside the Niro sandbox. Returns the recognised text, not the image."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path to a PNG, JPEG, WEBP or GIF image."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val recognizer = engine
            ?: return ToolResult.Failure("image_ocr is unavailable: no OCR engine configured")
        val file = when (val target = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(target.message)
            is Target.Ok -> target.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        val mimeType = MIME_BY_EXTENSION[file.extension.lowercase()]
            ?: return ToolResult.Failure("not an image file: ${sandbox.displayName(file)}")
        if (file.length() == 0L) return ToolResult.Failure("image is empty: ${sandbox.displayName(file)}")
        if (file.length() > MAX_BYTES) return ToolResult.Failure("image is larger than $MAX_BYTES bytes")

        return when (val outcome = recognizer.recognize(file, mimeType)) {
            is OcrOutcome.Recognized ->
                ToolResult.Success(clampUtf8(outcome.text.ifBlank { "No text was recognised in this image." }, limits.maxBytes))
            is OcrOutcome.Unavailable -> ToolResult.Failure("image_ocr is unavailable: ${outcome.reason}")
            is OcrOutcome.Failed -> ToolResult.Failure("image_ocr failed: ${outcome.message}")
        }
    }

    private companion object {
        const val MAX_BYTES: Long = 20L * 1024 * 1024

        val MIME_BY_EXTENSION: Map<String, String> = mapOf(
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "webp" to "image/webp",
            "gif" to "image/gif",
        )
    }
}
