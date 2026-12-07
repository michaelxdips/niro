package com.niro.chat.connectors

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

class ConnectorToolSync(
    private val registry: ToolRegistry,
    private val catalog: ConnectorCatalogStore,
    private val intentLauncher: (IntentDraftSpec) -> Result<String>,
    private val driveConnector: DriveFileConnector? = null,
    private val githubConnector: GitHubDeviceFlowConnector? = null,
) {

    fun sync() {
        ensureRegistered(DraftIntentTool())
        val state = catalog.read()
        if (driveConnector != null && state.driveGrants.isNotEmpty()) {
            ensureRegistered(DriveReadTool(driveConnector))
        } else {
            registry.unregister(TOOL_DRIVE_READ)
        }
        if (githubConnector != null && githubConnector.isConnected()) {
            ensureRegistered(GitHubReadTool(githubConnector))
        } else {
            registry.unregister(TOOL_GITHUB_READ)
        }
    }

    private fun ensureRegistered(tool: ToolProvider) {
        if (registry.get(tool.name) == null) {
            registry.register(tool)
        }
    }

    private inner class DraftIntentTool : ToolProvider {
        override val name: String = TOOL_INTENT_DRAFT
        override val effect: ToolEffect = ToolEffect.EXTERNAL

        override val description: String =
            "Prepare an Android Calendar, Email, or Maps draft in the user's owner app (requires user confirmation)."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "kind":{"type":"string","enum":["calendar","email","map"]},
              "title":{"type":"string"},
              "start_epoch_ms":{"type":"integer"},
              "end_epoch_ms":{"type":"integer"},
              "to":{"type":"string"},
              "subject":{"type":"string"},
              "body":{"type":"string"},
              "query":{"type":"string"}
            },"required":["kind"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            val kind = obj.str("kind")?.lowercase() ?: return ToolResult.Failure("missing required argument: kind")
            val spec = when (kind) {
                "calendar" -> IntentDraftSpec.CalendarEvent(
                    title = obj.str("title").orEmpty(),
                    startEpochMs = obj.longVal("start_epoch_ms") ?: 0L,
                    endEpochMs = obj.longVal("end_epoch_ms") ?: 0L,
                    description = obj.str("body").orEmpty(),
                )
                "email" -> IntentDraftSpec.EmailDraft(
                    to = obj.str("to").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    subject = obj.str("subject").orEmpty(),
                    body = obj.str("body").orEmpty(),
                )
                "map" -> IntentDraftSpec.MapLocation(query = obj.str("query").orEmpty())
                else -> return ToolResult.Failure("unsupported intent kind: $kind")
            }
            return intentLauncher(spec).fold(
                onSuccess = { ToolResult.Success(it) },
                onFailure = { ToolResult.Failure(it.message ?: "intent draft failed") },
            )
        }
    }

    private inner class DriveReadTool(private val drive: DriveFileConnector) : ToolProvider {
        override val name: String = TOOL_DRIVE_READ
        override val effect: ToolEffect = ToolEffect.READ_ONLY

        override val description: String =
            "Read a user-selected Google Drive file within explicitly granted drive.file scope."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{"file_id":{"type":"string"}},"required":["file_id"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            val fileId = obj.str("file_id")?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("missing required argument: file_id")
            return drive.read(fileId).fold(
                onSuccess = { ToolResult.Success(it) },
                onFailure = { ToolResult.Failure(it.message ?: "drive read failed") },
            )
        }
    }

    private inner class GitHubReadTool(private val github: GitHubDeviceFlowConnector) : ToolProvider {
        override val name: String = TOOL_GITHUB_READ
        override val effect: ToolEffect = ToolEffect.READ_ONLY

        override val description: String =
            "Read a file from a granted owner/repo via GitHub connector."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "repo":{"type":"string"},
              "path":{"type":"string"}
            },"required":["repo","path"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
            val repo = obj.str("repo")?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("missing required argument: repo")
            val path = obj.str("path")?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure("missing required argument: path")
            return github.readRepoFile(repo, path).fold(
                onSuccess = { ToolResult.Success(it) },
                onFailure = { ToolResult.Failure(it.message ?: "github read failed") },
            )
        }
    }

    private fun parseObj(jsonText: String): JsonObject? =
        runCatching { Json.parseToJsonElement(jsonText).jsonObject }.getOrNull()

    private fun JsonObject.str(key: String): String? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        return (el as? JsonPrimitive)?.contentOrNull
    }

    private fun JsonObject.longVal(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    companion object {
        const val TOOL_INTENT_DRAFT = "connector_draft_intent"
        const val TOOL_DRIVE_READ = "connector_drive_read"
        const val TOOL_GITHUB_READ = "connector_github_read"
    }
}
