package com.niro.chat.agent

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SkillVersionRecord(
    val skillId: String,
    val version: Int,
    val scopeProjectId: String?,
    val permissions: List<String>,
    val instructions: String,
)

@Serializable
data class DeclarativePluginRecord(
    val pluginId: String,
    val displayName: String,
    val requiredContractVersion: String,
    val capabilities: List<String>,
    val permissions: List<String>,
    val enabled: Boolean = true,
)

@Serializable
private data class ExtensionsSnapshot(
    val skills: Map<String, List<SkillVersionRecord>> = emptyMap(),
    val activeSkillVersions: Map<String, Int> = emptyMap(),
    val plugins: List<DeclarativePluginRecord> = emptyList(),
)

sealed interface PluginInstallResult {
    data class Installed(val plugin: DeclarativePluginRecord) : PluginInstallResult
    data class IncompatibleContract(val required: String, val hostVersion: String) : PluginInstallResult
}

/**
 * Versioned skill package manager with rollback and declarative plugin contract verification
 * (`GAP-061`, `GAP-062`).
 */
class SkillAndPluginRegistry(
    private val file: File,
    private val hostContractVersion: String = "1.0",
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private var snapshot: ExtensionsSnapshot = load()

    fun installSkillVersion(
        skillId: String,
        version: Int,
        scopeProjectId: String?,
        permissions: List<String>,
        instructions: String,
    ): SkillVersionRecord = synchronized(lock) {
        val record = SkillVersionRecord(skillId, version, scopeProjectId, permissions, instructions)
        val existing = snapshot.skills[skillId].orEmpty().filterNot { it.version == version } + record
        val sorted = existing.sortedBy { it.version }
        snapshot = snapshot.copy(
            skills = snapshot.skills + (skillId to sorted),
            activeSkillVersions = snapshot.activeSkillVersions + (skillId to version),
        )
        save()
        record
    }

    fun activeSkill(skillId: String): SkillVersionRecord? = synchronized(lock) {
        val activeVer = snapshot.activeSkillVersions[skillId] ?: return@synchronized null
        snapshot.skills[skillId]?.firstOrNull { it.version == activeVer }
    }

    fun rollbackSkill(skillId: String): SkillVersionRecord? = synchronized(lock) {
        val versions = snapshot.skills[skillId].orEmpty().sortedBy { it.version }
        val activeVer = snapshot.activeSkillVersions[skillId] ?: return@synchronized null
        val prev = versions.lastOrNull { it.version < activeVer } ?: return@synchronized null
        snapshot = snapshot.copy(
            activeSkillVersions = snapshot.activeSkillVersions + (skillId to prev.version),
        )
        save()
        prev
    }

    fun installPlugin(
        pluginId: String,
        displayName: String,
        requiredContractVersion: String,
        capabilities: List<String>,
        permissions: List<String>,
    ): PluginInstallResult = synchronized(lock) {
        if (requiredContractVersion.trim() != hostContractVersion) {
            return@synchronized PluginInstallResult.IncompatibleContract(requiredContractVersion, hostContractVersion)
        }
        val plugin = DeclarativePluginRecord(
            pluginId = pluginId.trim(),
            displayName = displayName.trim(),
            requiredContractVersion = requiredContractVersion.trim(),
            capabilities = capabilities,
            permissions = permissions,
            enabled = true,
        )
        snapshot = snapshot.copy(
            plugins = snapshot.plugins.filterNot { it.pluginId == plugin.pluginId } + plugin,
        )
        save()
        PluginInstallResult.Installed(plugin)
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean) = synchronized(lock) {
        snapshot = snapshot.copy(
            plugins = snapshot.plugins.map { if (it.pluginId == pluginId) it.copy(enabled = enabled) else it },
        )
        save()
    }

    fun enabledCapabilities(): Set<String> = synchronized(lock) {
        snapshot.plugins.filter { it.enabled }.flatMap { it.capabilities }.toSet()
    }

    private fun load(): ExtensionsSnapshot {
        if (!file.exists()) return ExtensionsSnapshot()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return ExtensionsSnapshot()
        return runCatching { json.decodeFromString(ExtensionsSnapshot.serializer(), raw) }
            .getOrDefault(ExtensionsSnapshot())
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ExtensionsSnapshot.serializer(), snapshot), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }
}
