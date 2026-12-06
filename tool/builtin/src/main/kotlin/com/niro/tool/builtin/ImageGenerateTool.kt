package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.io.File
import java.util.UUID

/** Parameters passed to a host image generator backend. */
data class ImageGenerationRequest(
    val prompt: String,
    val size: String = DEFAULT_SIZE,
    val quality: String? = null,
    val model: String? = null,
) {
    companion object {
        const val DEFAULT_SIZE: String = "1024x1024"
    }
}

/** Result returned by an [ImageGenerator] backend. */
sealed interface ImageGenerationOutcome {
    data class Generated(
        val bytes: ByteArray,
        val mimeType: String = "image/png",
        val revisedPrompt: String? = null,
    ) : ImageGenerationOutcome

    data class Unavailable(val reason: String) : ImageGenerationOutcome

    data class Failed(val message: String) : ImageGenerationOutcome
}

/**
 * Host port for cloud BYOK image generation.
 *
 * Null in [BuiltinHosts] omits the tool from registration rather than advertising a dead tool.
 */
fun interface ImageGenerator {
    suspend fun generate(request: ImageGenerationRequest): ImageGenerationOutcome
}

/**
 * Generates an image via the configured BYOK image backend and saves it inside the Niro sandbox.
 *
 * Saving into `tool-sandbox/` ensures `ArtifactProjection` automatically surfaces the generated
 * image in `ArtifactStrip`, where the user can inspect, zoom, save, or share it.
 */
class ImageGenerateTool(
    sandbox: Sandbox,
    private val generator: ImageGenerator?,
    private val limits: OutputLimits = OutputLimits(),
    private val now: () -> Long = { System.currentTimeMillis() },
) : SandboxedTool(sandbox) {

    override val name: String = BuiltinTools.IMAGE_GENERATE

    override val description: String =
        "Generate an image from a text prompt using the configured BYOK provider and save it inside the Niro sandbox."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "prompt":{"type":"string","description":"Text description of the image to generate."},
          "path":{"type":"string","description":"Optional relative sandbox output path (.png, .jpg, .jpeg, or .webp). Defaults to generated/image-<timestamp>.<ext>."},
          "size":{"type":"string","description":"Optional image dimensions such as 1024x1024, 1536x1024, 1024x1536, or auto."},
          "quality":{"type":"string","enum":["standard","hd","low","medium","high","auto"],"description":"Optional generation quality."},
          "model":{"type":"string","description":"Optional image model override for the active provider."}
        },"required":["prompt"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val backend = generator
            ?: return ToolResult.Failure("image_generate is unavailable: no image generation provider configured")
        val args = parseObject(argumentsJson)
            ?: return ToolResult.Failure("arguments are not a JSON object")
        val prompt = args.text("prompt")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ToolResult.Failure("missing required argument: prompt")
        if (prompt.length > MAX_PROMPT_CHARS) {
            return ToolResult.Failure("prompt is longer than $MAX_PROMPT_CHARS characters")
        }

        val size = args.text("size")?.trim()?.takeIf { it.isNotEmpty() } ?: ImageGenerationRequest.DEFAULT_SIZE
        if (size != "auto" && !SIZE_PATTERN.matches(size)) {
            return ToolResult.Failure("invalid size \"$size\": expected WxH (e.g. 1024x1024) or auto")
        }

        val quality = args.text("quality")?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        if (quality != null && quality !in ALLOWED_QUALITIES) {
            return ToolResult.Failure("invalid quality \"$quality\"")
        }

        val model = args.text("model")?.trim()?.takeIf { it.isNotEmpty() }

        val requestedPath = args.text("path")?.trim()?.takeIf { it.isNotEmpty() }
        val preResolvedFile = if (requestedPath != null) {
            if (requestedPath.startsWith('/') || requestedPath.startsWith('\\')) {
                return ToolResult.Failure("absolute paths are not allowed: $requestedPath")
            }
            val ext = File(requestedPath).extension.lowercase()
            if (ext !in ALLOWED_EXTENSIONS) {
                return ToolResult.Failure("path must end in .png, .jpg, .jpeg, or .webp")
            }
            when (val resolution = sandbox.resolve(requestedPath)) {
                is SandboxResolution.Refused -> return ToolResult.Failure(resolution.reason)
                is SandboxResolution.Allowed -> resolution.file
            }
        } else {
            null
        }

        return when (val outcome = backend.generate(ImageGenerationRequest(prompt, size, quality, model))) {
            is ImageGenerationOutcome.Unavailable ->
                ToolResult.Failure("image_generate is unavailable: ${outcome.reason}")
            is ImageGenerationOutcome.Failed ->
                ToolResult.Failure("image_generate failed: ${outcome.message}")
            is ImageGenerationOutcome.Generated -> {
                val bytes = outcome.bytes
                if (bytes.isEmpty()) {
                    return ToolResult.Failure("image_generate failed: provider returned empty image data")
                }
                if (bytes.size > MAX_IMAGE_BYTES) {
                    return ToolResult.Failure("image_generate failed: image exceeds $MAX_IMAGE_BYTES bytes")
                }
                val detected = detectImageFormat(bytes)
                    ?: return ToolResult.Failure("image_generate failed: response bytes are not a supported PNG, JPEG, WEBP, or GIF image")
                val targetFile = preResolvedFile ?: run {
                    val suffix = UUID.randomUUID().toString().take(6)
                    val defaultRelative = "generated/image-${now()}-$suffix.${detected.extension}"
                    when (val resolution = sandbox.resolve(defaultRelative)) {
                        is SandboxResolution.Refused -> return ToolResult.Failure(resolution.reason)
                        is SandboxResolution.Allowed -> resolution.file
                    }
                }
                targetFile.parentFile?.mkdirs()
                targetFile.writeBytes(bytes)
                val displayPath = sandbox.displayName(targetFile).replace('\\', '/')
                val body = buildString {
                    append("Generated image saved to ").append(displayPath)
                    append(" (").append(bytes.size).append(" bytes, ").append(detected.mimeType).append(").")
                    outcome.revisedPrompt?.trim()?.takeIf { it.isNotEmpty() }?.let { revised ->
                        append("\nRevised prompt: ").append(revised)
                    }
                }
                ToolResult.Success(clampUtf8(body, limits.maxBytes))
            }
        }
    }

    private data class DetectedFormat(val extension: String, val mimeType: String)

    private fun detectImageFormat(bytes: ByteArray): DetectedFormat? = when {
        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() -> DetectedFormat("png", "image/png")
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> DetectedFormat("jpg", "image/jpeg")
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte() -> DetectedFormat("webp", "image/webp")
        bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() -> DetectedFormat("gif", "image/gif")
        else -> null
    }

    private companion object {
        const val MAX_PROMPT_CHARS: Int = 4_000
        const val MAX_IMAGE_BYTES: Int = 20 * 1024 * 1024
        val SIZE_PATTERN = Regex("""^\d{2,4}x\d{2,4}$""")
        val ALLOWED_QUALITIES = setOf("standard", "hd", "low", "medium", "high", "auto")
        val ALLOWED_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")
    }
}
