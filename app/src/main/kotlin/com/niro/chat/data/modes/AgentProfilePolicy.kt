package com.niro.chat.data.modes

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolExecutionScope
import com.niro.core.tools.ArgumentAwareAuthorization
import com.niro.core.tools.ToolTier
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Execution safety profiles separating read-only planning (`PLAN`), citation-focused research
 * (`RESEARCH`), and mutating execution (`BUILD`) (`GAP-008`).
 */
enum class AgentExecutionProfile(val id: String, val label: String) {
    PLAN("plan", "Plan (Read-only)"),
    RESEARCH("research", "Research"),
    BUILD("build", "Build"),
    ;

    companion object {
        fun fromId(id: String?): AgentExecutionProfile =
            entries.firstOrNull { it.id == id?.lowercase() } ?: BUILD
    }
}

@Serializable
private data class PersistedAgentProfile(
    val profile: String = AgentExecutionProfile.BUILD.id,
)

class AgentProfileStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AgentExecutionProfile> = _state.asStateFlow()

    fun setProfile(profile: AgentExecutionProfile) = synchronized(lock) {
        _state.value = profile
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(
                json.encodeToString(PersistedAgentProfile.serializer(), PersistedAgentProfile(profile.id)),
                Charsets.UTF_8,
            )
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    fun canTransition(from: AgentExecutionProfile, to: AgentExecutionProfile): Boolean = from != to

    private fun read(): AgentExecutionProfile {
        if (!file.exists()) return AgentExecutionProfile.BUILD
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return AgentExecutionProfile.BUILD
        val decoded = runCatching { json.decodeFromString(PersistedAgentProfile.serializer(), raw) }.getOrNull()
        return AgentExecutionProfile.fromId(decoded?.profile)
    }
}

/**
 * Profile gate layered above [ArgumentAwareAuthorization]:
 * - [AgentExecutionProfile.PLAN]: unbypassable read-only enforcement; any tool whose [ToolEffect] is not
 *   [ToolEffect.READ_ONLY] (or unknown) is immediately [ToolTier.DENIED].
 * - [AgentExecutionProfile.RESEARCH]: denies local/remote mutating tools ([ToolEffect.MUTATING]).
 * - [AgentExecutionProfile.BUILD]: delegates to underlying deny-first authorization.
 */
class AgentProfileAuthorization(
    private val delegate: ArgumentAwareAuthorization,
    private val activeProfile: () -> AgentExecutionProfile,
    private val effectLookup: (String) -> ToolEffect?,
) : ArgumentAwareAuthorization {

    override fun decide(toolName: String, argumentsJson: String): ToolTier =
        decide(scope = null, toolName = toolName, argumentsJson = argumentsJson)

    override fun decide(
        scope: ToolExecutionScope?,
        toolName: String,
        argumentsJson: String,
    ): ToolTier {
        val profile = activeProfile()
        val effect = effectLookup(toolName)
        return when (profile) {
            AgentExecutionProfile.PLAN -> {
                if (effect != ToolEffect.READ_ONLY) ToolTier.DENIED
                else delegate.decide(scope, toolName, argumentsJson)
            }
            AgentExecutionProfile.RESEARCH -> {
                if (effect == null || effect == ToolEffect.MUTATING) ToolTier.DENIED
                else delegate.decide(scope, toolName, argumentsJson)
            }
            AgentExecutionProfile.BUILD -> delegate.decide(scope, toolName, argumentsJson)
        }
    }
}
