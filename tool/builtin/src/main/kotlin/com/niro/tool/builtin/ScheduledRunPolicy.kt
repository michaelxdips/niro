package com.niro.tool.builtin

import com.niro.core.tools.ArgumentAwareAuthorization
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.ToolTier

/**
 * The tool policy a scheduled run executes under, as a value rather than an assumption.
 *
 * A scheduled run has nobody to ask: there is no chat surface behind it, and the confirm gate would
 * block for two minutes and then refuse anyway. So a scheduled run never sees [ToolTier.CONFIRM].
 * The only two answers are "this tool is pre-approved for unattended runs" and "no", and the second
 * one is a refusal at decision time, not a prompt nobody will answer.
 *
 * The allowlist is read-only by construction. A run's answer is persisted as a message, so a task
 * does not need to write a file to deliver its result; and a task that could write would be a
 * mutation triggered by a clock, which the user never confirmed at that moment. Two more tools are
 * excluded for reasons that are not about safety:
 *
 * - `clarify` blocks until a human answers, which is exactly the hang this policy exists to prevent.
 * - `delegate_task` starts a second model conversation on the user's credit; a standing schedule
 *   multiplies that cost with nobody watching the budget.
 * - `task_create` / `task_control` would let a schedule rewrite the schedule, including its own,
 *   with no confirmation step anywhere.
 *
 * The deny floor is applied first and is not configurable here: [DenyFirstAuthorization] refuses
 * sensitive paths and the user's own deny globs before this class looks at its allowlist, so an
 * allowlisted `file_read` still cannot touch a key file.
 */
class ScopedRunAuthorization(
    private val approved: Set<String> = ScheduledRunPolicy.APPROVED_TOOLS,
    private val floor: ArgumentAwareAuthorization = DenyFirstAuthorization(),
) : ArgumentAwareAuthorization {

    override fun tierFor(toolName: String): ToolTier = decide(toolName, "")

    /**
     * Returns [ToolTier.READ_ONLY] for an approved tool that clears the floor, and [ToolTier.DENIED]
     * for everything else. It never returns [ToolTier.CONFIRM]: a tier that means "ask" cannot be
     * honoured when nobody is there to read the question.
     */
    override fun decide(toolName: String, argumentsJson: String): ToolTier =
        if (floor.decide(toolName, argumentsJson) == ToolTier.DENIED) {
            ToolTier.DENIED
        } else if (toolName in approved) {
            ToolTier.READ_ONLY
        } else {
            ToolTier.DENIED
        }
}

/** The pre-approved set, plus the text a refusal reports so a transcript explains itself. */
object ScheduledRunPolicy {

    /** Reported to the model when it calls anything outside the allowlist during a scheduled run. */
    const val REFUSAL: String =
        "this tool is not available in a scheduled run; scheduled runs can only use read-only tools " +
            "that were approved when the task was created"

    /**
     * Read-only tools only. Names, not references, so this module keeps working when a tool is added
     * without someone remembering to review this list: an unknown name is simply not approved.
     */
    val APPROVED_TOOLS: Set<String> = setOf(
        BuiltinTools.READ_FILE,
        BuiltinTools.LIST_FILES,
        BuiltinTools.GLOB_FILES,
        BuiltinTools.GREP_FILES,
        BuiltinTools.FILE_INFO,
        BuiltinTools.WEB_FETCH,
        BuiltinTools.WEB_SEARCH,
        BuiltinTools.CSV_READ,
        BuiltinTools.PDF_EXTRACT,
        BuiltinTools.DOCX_READ,
        BuiltinTools.XLSX_READ,
        BuiltinTools.MEMORY_SEARCH,
        BuiltinTools.TODO_LIST,
        BuiltinTools.SESSION_SEARCH,
        BuiltinTools.DEVICE_INFO,
        BuiltinTools.CONTEXT_COMPACT,
    )

    /** Named so a test can assert that every write and every blocking tool is outside the allowlist. */
    val EXCLUDED_TOOLS: Set<String> = setOf(
        BuiltinTools.WRITE_FILE,
        BuiltinTools.EDIT_FILE,
        BuiltinTools.MULTI_EDIT_FILE,
        BuiltinTools.DELETE_FILE,
        BuiltinTools.MOVE_FILE,
        BuiltinTools.FILE_SNAPSHOT,
        BuiltinTools.ZIP,
        BuiltinTools.UNZIP,
        BuiltinTools.PDF_CREATE,
        BuiltinTools.MEMORY_WRITE,
        BuiltinTools.TODO_UPDATE,
        BuiltinTools.FILE_COPY,
        BuiltinTools.CLARIFY,
        BuiltinTools.DELEGATE_TASK,
        BuiltinTools.TASK_CREATE,
        BuiltinTools.TASK_CONTROL,
    )

    fun authorization(): ScopedRunAuthorization = ScopedRunAuthorization()
}
