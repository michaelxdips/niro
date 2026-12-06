package com.niro.chat.localmodels

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID

data class LocalModelRecord(
    val id: String,
    val displayName: String,
    val byteSize: Long,
    val architecture: String?,
    val contextLength: Int,
)

data class LocalModelsSettings(
    val enabled: Boolean = false,
    val models: List<LocalModelRecord> = emptyList(),
)

/** Stores only model metadata and the opt-in flag, never document URIs or credentials. */
class LocalModelsSettingsStore(private val file: File) {
    @Synchronized
    fun load(): LocalModelsSettings {
        if (!file.exists()) return LocalModelsSettings()
        val properties = Properties()
        file.inputStream().use { properties.load(it) }
        val enabled = when (properties.getProperty("enabled")) {
            "true" -> true
            "false" -> false
            else -> throw IOException("Invalid local model settings")
        }
        val count = properties.getProperty("model.count")?.toIntOrNull()
            ?.takeIf { it in 0..MAX_MODELS } ?: throw IOException("Invalid local model count")
        val models = (0 until count).map { index ->
            val prefix = "model.$index."
            val id = properties.getProperty(prefix + "id") ?: throw IOException("Missing model id")
            val name = properties.getProperty(prefix + "name") ?: throw IOException("Missing model name")
            val size = properties.getProperty(prefix + "bytes")?.toLongOrNull() ?: throw IOException("Invalid model size")
            val context = properties.getProperty(prefix + "context")?.toIntOrNull() ?: throw IOException("Invalid model context")
            val architecture = properties.getProperty(prefix + "architecture")?.takeIf { it.isNotEmpty() }
            val model = LocalModelRecord(id, name, size, architecture, context)
            if (!isValidModel(model)) throw IOException("Invalid model metadata")
            model
        }
        if (models.map { it.id }.distinct().size != models.size) throw IOException("Duplicate model id")
        return LocalModelsSettings(enabled, models)
    }

    @Synchronized
    fun save(settings: LocalModelsSettings): Boolean {
        if (settings.models.size > MAX_MODELS || settings.models.any { !isValidModel(it) } ||
            settings.models.map { it.id }.distinct().size != settings.models.size
        ) return false
        val properties = Properties().apply {
            setProperty("enabled", settings.enabled.toString())
            setProperty("model.count", settings.models.size.toString())
            settings.models.forEachIndexed { index, model ->
                val prefix = "model.$index."
                setProperty(prefix + "id", model.id)
                setProperty(prefix + "name", model.displayName)
                setProperty(prefix + "bytes", model.byteSize.toString())
                setProperty(prefix + "context", model.contextLength.toString())
                model.architecture?.let { setProperty(prefix + "architecture", it) }
            }
        }
        val parent = file.absoluteFile.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val part = File(parent, ".${file.name}.${UUID.randomUUID()}.part")
        return try {
            FileOutputStream(part).use { output ->
                properties.store(output, null)
                output.fd.sync()
            }
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            if (part.exists()) part.delete()
        }
    }
}

internal fun validModelId(id: String): Boolean = try {
    UUID.fromString(id).toString() == id
} catch (_: IllegalArgumentException) {
    false
}

internal fun safeModelText(value: String?, fallback: String = "Imported model.gguf"): String {
    val text = value.orEmpty().asSequence()
        .filter { it != '/' && it != '\\' && !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt() }
        .take(80).joinToString("").trim()
    return text.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: fallback
}

private fun isValidModel(model: LocalModelRecord): Boolean =
    validModelId(model.id) && model.displayName == safeModelText(model.displayName) &&
        model.byteSize > 0 && model.contextLength > 0 &&
        (model.architecture == null || model.architecture == safeModelText(model.architecture, ""))

private const val MAX_MODELS = 4096
