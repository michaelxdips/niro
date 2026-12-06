package com.niro.chat.localmodels

import com.niro.provider.local.LocalModel
import com.niro.provider.local.ModelImportException
import com.niro.provider.local.ModelImporter
import com.niro.provider.local.ModelSource
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.UUID

sealed interface LocalModelImportResult {
    data object Cancelled : LocalModelImportResult
    data class Imported(val model: LocalModelRecord) : LocalModelImportResult
    data class Failed(val reason: String) : LocalModelImportResult
}

/** The caller runs these blocking operations on an IO dispatcher. */
class LocalModelsRepository(
    private val modelsDir: File,
    private val store: LocalModelsSettingsStore,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    @Synchronized
    fun settings(): LocalModelsSettings = store.load()

    @Synchronized
    fun setEnabled(enabled: Boolean): Boolean = store.save(store.load().copy(enabled = enabled))

    @Synchronized
    fun import(uri: String?, displayName: String?, source: ModelSource): LocalModelImportResult {
        if (uri == null) return LocalModelImportResult.Cancelled
        val parsed = runCatching { URI(uri) }.getOrNull()
        if (parsed?.scheme != "content" || parsed.authority.isNullOrBlank()) {
            return LocalModelImportResult.Failed("Choose a document from the system file picker.")
        }
        var target: File? = null
        var committed = false
        return try {
            val settings = store.load()
            if (!modelsDir.isDirectory && !modelsDir.mkdirs()) {
                return LocalModelImportResult.Failed("Cannot open app model storage.")
            }
            repeat(MAX_ID_ATTEMPTS) {
                if (target == null) {
                    val id = newId()
                    val candidate = modelFile(id)
                    if (candidate != null && settings.models.none { it.id == id } &&
                        !File(candidate.path + ".part").exists() && candidate.createNewFile()
                    ) target = candidate
                }
            }
            val reserved = target ?: return LocalModelImportResult.Failed("Could not reserve a model file. Try again.")
            val imported = ModelImporter.import(source, uri, reserved)
            val id = reserved.name.removeSuffix(".gguf")
            val architecture = imported.header.architecture?.let { safeModelText(it, "") }?.takeIf { it.isNotBlank() }
            val record = LocalModelRecord(
                id = id,
                displayName = safeModelText(displayName),
                byteSize = imported.sizeBytes,
                architecture = architecture,
                contextLength = imported.header.contextLength ?: DEFAULT_CONTEXT_LENGTH,
            )
            if (!store.save(settings.copy(models = settings.models + record))) {
                return LocalModelImportResult.Failed("The model list could not be saved. Try importing again.")
            }
            committed = true
            LocalModelImportResult.Imported(record)
        } catch (e: ModelImportException) {
            LocalModelImportResult.Failed(importError(e))
        } catch (_: Exception) {
            LocalModelImportResult.Failed("Could not import the selected document. Check access and free space, then try again.")
        } finally {
            if (!committed) target?.delete()
        }
    }

    @Synchronized
    fun removeModel(id: String): Boolean {
        val settings = store.load()
        if (settings.models.none { it.id == id }) return false
        val file = modelFile(id) ?: return false
        if (Files.isSymbolicLink(file.toPath())) return false
        if (file.exists() && (!file.isFile || !file.delete())) return false
        return store.save(settings.copy(models = settings.models.filterNot { it.id == id }))
    }

    /** Reconstruct paths from verified ids, not from persisted file paths or provider filenames. */
    @Synchronized
    fun providerModels(settings: LocalModelsSettings): List<LocalModel> = settings.models.mapNotNull { record ->
        val file = modelFile(record.id)
        if (file == null || Files.isSymbolicLink(file.toPath()) || !file.isFile) null else LocalModel(
            id = record.id,
            displayName = record.displayName,
            path = file.absolutePath,
            contextLength = record.contextLength,
            architecture = record.architecture,
        )
    }

    private fun modelFile(id: String): File? {
        if (!validModelId(id)) return null
        val candidate = File(modelsDir, "$id.gguf")
        return if (candidate.canonicalFile.parentFile == modelsDir.canonicalFile) candidate else null
    }
}

private fun importError(error: ModelImportException): String {
    val message = error.message.orEmpty()
    return if (listOf("not a GGUF", "truncated GGUF", "unsupported GGUF", "GGUF ", "model file exceeds")
            .any { message.startsWith(it) }
    ) message.asSequence()
        .filter { !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt() }
        .take(200).joinToString("")
    else "Could not read the selected document. Pick it again and check access."
}

private const val DEFAULT_CONTEXT_LENGTH = 2048
private const val MAX_ID_ATTEMPTS = 16
