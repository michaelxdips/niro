package com.niro.core.tools

import com.niro.core.contracts.ToolExecutionScope

/**
 * How much Niro may do before it asks the user.
 *
 * The mode only ever *lowers* the number of questions asked about operations that stay inside the
 * workspace. It can never raise what a deny rule allows: see [DenyFirstAuthorization].
 */
enum class AutonomyMode(val id: String, val label: String) {
    /** Every write asks. Only the tools listed as safe run unattended. */
    ASK("ask", "Ask every time"),

    /** Writes whose arguments stay inside the workspace run unattended. */
    SMART("smart", "Smart"),

    /** Anything not touching a sensitive path runs unattended. */
    TRUST_WORKSPACE("trust_workspace", "Trust the workspace"),
    ;

    companion object {
        val default: AutonomyMode = ASK

        fun fromId(id: String?): AutonomyMode = entries.firstOrNull { it.id == id } ?: default
    }
}

/** One stored approval, with the scope the user chose when they granted it. */
data class ToolGrant(
    val tool: String,
    val scope: PermissionScope,
    /** Set for [PermissionScope.CONVERSATION] only. */
    val conversationId: String? = null,
) {
    fun appliesTo(conversation: String?): Boolean = when (scope) {
        PermissionScope.ONCE -> true
        PermissionScope.ALWAYS -> true
        PermissionScope.CONVERSATION -> conversationId != null && conversationId == conversation
    }
}

/**
 * The authorization Niro actually ships: a deny floor, then the user's deny list, then stored
 * approvals, then the autonomy mode.
 *
 * The order is the invariant, not a detail. A deny rule is evaluated before any allow rule and
 * before any stored grant, so approving a tool last week can never unlock a path the user has
 * forbidden, and a `TRUST_WORKSPACE` setting can never reach a key file. Sensitive globs are not
 * configurable at runtime and are checked first of all; there is no code path that skips them.
 */
class DenyFirstAuthorization(
    denyGlobs: List<String> = emptyList(),
    private val grants: () -> List<ToolGrant> = { emptyList() },
    private val mode: () -> AutonomyMode = { AutonomyMode.default },
    private val conversationId: () -> String? = { null },
    /** Tools whose own tier is already READ_ONLY. Everything else asks in [AutonomyMode.ASK]. */
    private val unattended: Set<String> = emptySet(),
    /** Tools that write, and only inside the sandbox. These are what [AutonomyMode.SMART] relaxes. */
    private val workspaceTools: Set<String> = DEFAULT_WORKSPACE_TOOLS,
    /** Tools that always require explicit user confirmation unless denied by a higher-priority rule. */
    private val alwaysConfirmTools: Set<String> = DEFAULT_ALWAYS_CONFIRM_TOOLS,
    sensitiveGlobs: List<String> = SENSITIVE_GLOBS,
) : ArgumentAwareAuthorization {

    private val sensitiveRules: List<PermissionRule> =
        sensitiveGlobs.map { PermissionRule(it, PermissionEffect.DENY) }

    private val userDenyRules: List<PermissionRule> =
        denyGlobs.filter { it.isNotBlank() }.map { PermissionRule(it, PermissionEffect.DENY) }

    override fun decide(toolName: String, argumentsJson: String): ToolTier =
        decide(scope = null, toolName = toolName, argumentsJson = argumentsJson)

    override fun decide(scope: ToolExecutionScope?, toolName: String, argumentsJson: String): ToolTier {
        val targetConversationId = scope?.conversationId ?: conversationId()
        // 1. The floor. Not configurable, not reachable past, not overridable by a grant.
        if (sensitiveRules.any { it.matches(toolName, argumentsJson) }) return ToolTier.DENIED
        // 2. The user's own deny list.
        if (userDenyRules.any { it.matches(toolName, argumentsJson) }) return ToolTier.DENIED
        // 3. Tools that leave the sandbox / execute external commands always confirm first.
        if (toolName in alwaysConfirmTools) return ToolTier.CONFIRM
        // 4. Approvals the user already gave, scoped as they gave them. Reached only after both
        //    deny layers, so a grant can add permission and never remove a refusal.
        if (grants().any { it.tool == toolName && it.appliesTo(targetConversationId) }) return ToolTier.READ_ONLY
        // 5. Baseline: a tool declared safe needs no prompt; everything else does.
        if (toolName in unattended) return ToolTier.READ_ONLY
        return when (mode()) {
            AutonomyMode.ASK -> ToolTier.CONFIRM
            AutonomyMode.SMART ->
                if (toolName in workspaceTools && workspaceScoped(argumentsJson)) ToolTier.READ_ONLY else ToolTier.CONFIRM
            AutonomyMode.TRUST_WORKSPACE ->
                if (workspaceScoped(argumentsJson)) ToolTier.READ_ONLY else ToolTier.CONFIRM
        }
    }

    /** Rules that produced a refusal, so the UI can explain it instead of only denying. */
    fun refusalReason(toolName: String, argumentsJson: String): String? = when {
        sensitiveRules.firstOrNull { it.matches(toolName, argumentsJson) } != null ->
            "a sensitive path or secret is never reachable, whatever the mode or the grants"
        userDenyRules.firstOrNull { it.matches(toolName, argumentsJson) } != null ->
            "blocked by your deny list"
        else -> null
    }

    private companion object {
        /**
         * Argument shapes that leave the workspace. Anything matching one of these is never granted
         * by an autonomy mode; it falls back to asking. Deliberately conservative: a false positive
         * costs one confirmation dialog, a false negative costs the sandbox.
         */
        val ESCAPES_WORKSPACE = listOf(
            Regex("""\b[A-Za-z]:[\\/]"""),
            Regex("""(^|[\s"',=])/(?!/)"""),
            Regex("""\.\."""),
            Regex("""[a-z][a-z0-9+.-]*://"""),
            Regex("""~/"""),
        )

        /** No arguments means no evidence the call stays inside the sandbox, so it is not trusted. */
        fun workspaceScoped(argumentsJson: String): Boolean =
            argumentsJson.isNotBlank() && ESCAPES_WORKSPACE.none { it.containsMatchIn(argumentsJson) }

        /** Builtin tools that write, and only through the sandbox resolver. Names, not references:
         *  this module must not depend on the toolset that registers them. */
        val DEFAULT_WORKSPACE_TOOLS = setOf(
            "file_write",
            "file_move",
            "file_delete",
            "file_copy",
            "archive_zip",
            "archive_unzip",
            "pdf_create",
            "memory_write",
            "todo_update",
        )

        val DEFAULT_ALWAYS_CONFIRM_TOOLS = setOf(
            "termux_exec",
            "ssh_exec",
            "runner_start_session",
            "runner_run_tests",
            "connector_draft_intent",
        )

        /** Paths and names that no mode and no grant may ever open. */
        val SENSITIVE_GLOBS = listOf(
            "*id_rsa*",
            "*id_ed25519*",
            "*.ssh*",
            "*keystore*",
            "*.p12*",
            "*.jks*",
            "*credential*",
            "*secret*",
            "*api_key*",
            "*apikey*",
            "*password*",
            "*passwd*",
            "*token*",
            "*.env*",
            "*niro.db*",
        )
    }
}
