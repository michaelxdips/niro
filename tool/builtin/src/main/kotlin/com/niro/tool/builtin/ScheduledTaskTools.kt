package com.niro.tool.builtin

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What a task looks like outside the database, so the toolset never depends on Room. */
data class ScheduledTaskView(
    val id: String,
    val name: String,
    val prompt: String,
    val cron: String,
    val timezone: String,
    val state: String,
    val nextRunAtEpochMs: Long?,
    val lastRunAtEpochMs: Long?,
    val lastOutcome: String?,
    val consecutiveFailures: Int,
)

/** Arguments for one new task. The store computes the next fire time, so clock logic has one owner. */
data class ScheduledTaskInput(
    val name: String,
    val prompt: String,
    val cron: String,
    val timezone: String,
    val conversationId: String?,
)

/**
 * Persistence and arming for scheduled tasks, owned by the app.
 *
 * The tools live in this module and must not open a Room database, so every write travels through
 * this port. A missing implementation means "scheduled tasks are not wired in this build" and both
 * tools say exactly that, instead of returning a plausible id for a task that was never stored.
 */
interface ScheduledTaskPort {
    /** Stores the task and arms it. The failure message is shown to the model verbatim. */
    suspend fun create(input: ScheduledTaskInput): Result<ScheduledTaskView>

    suspend fun list(): List<ScheduledTaskView>

    suspend fun find(id: String): ScheduledTaskView?

    /** False when the task does not exist or is not in a state that allows the change. */
    suspend fun pause(id: String): Boolean

    suspend fun resume(id: String): Boolean

    suspend fun delete(id: String): Boolean

    /** Claims the task and runs it once now, without waiting for its schedule. */
    suspend fun runNow(id: String): Boolean
}

/**
 * Creates a standing task. Confirm tier: the call spends nothing now but will spend tokens on a
 * clock, so the user approves it while they are looking at it.
 */
class TaskCreateTool(
    private val port: ScheduledTaskPort?,
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    override val name: String = BuiltinTools.TASK_CREATE

    override val description: String =
        "Create a scheduled task: a prompt that runs on a cron schedule, unattended, with read-only " +
            "tools and no confirmation prompts. Returns the task id and its next run time."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "prompt":{"type":"string","description":"What the task should do or report each time it runs."},
          "cron":{"type":"string","description":"5 fields: minute hour day-of-month month day-of-week. Example: 0 7 * * 1-5."},
          "name":{"type":"string","description":"Short label for the Tasks screen. Defaults to the first line of the prompt."},
          "timezone":{"type":"string","description":"IANA zone id such as Asia/Jakarta. Defaults to the device zone."},
          "conversationId":{"type":"string","description":"Conversation the runs append to, if one is already chosen."}
        },"required":["prompt","cron"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val prompt = args.text("prompt")?.trim().orEmpty()
        if (prompt.isEmpty()) return ToolResult.Failure("missing required argument: prompt")
        if (prompt.length > MAX_PROMPT_CHARS) {
            return ToolResult.Failure("prompt is longer than $MAX_PROMPT_CHARS characters")
        }
        val cron = args.text("cron")?.trim().orEmpty()
        if (cron.isEmpty()) return ToolResult.Failure("missing required argument: cron")
        CronExpression.parse(cron).exceptionOrNull()?.let { error ->
            return ToolResult.Failure("invalid cron: ${error.message}")
        }
        val requestedZone = args.text("timezone")?.trim().orEmpty()
        if (requestedZone.isNotEmpty()) {
            runCatching { ZoneId.of(requestedZone) }.exceptionOrNull()?.let {
                return ToolResult.Failure("unknown time zone: $requestedZone")
            }
        }
        val store = port
            ?: return ToolResult.Failure("scheduled tasks are unavailable: no task store is wired in this build")
        val name = args.text("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: prompt.lineSequence().first().trim().take(NAME_CHARS)
        val input = ScheduledTaskInput(
            name = name,
            prompt = prompt,
            cron = cron,
            timezone = requestedZone,
            conversationId = args.text("conversationId")?.trim()?.takeIf { it.isNotEmpty() },
        )
        return store.create(input).fold(
            onSuccess = { task ->
                ToolResult.Success(
                    clampUtf8("created task ${task.id} (${task.name}), next run ${describeNext(task)}", limits.maxBytes),
                )
            },
            onFailure = { ToolResult.Failure(it.message ?: "the task could not be stored") },
        )
    }

    private fun describeNext(task: ScheduledTaskView): String {
        val next = task.nextRunAtEpochMs ?: return "not scheduled"
        val zone = runCatching { ZoneId.of(task.timezone) }.getOrDefault(ZoneId.systemDefault())
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(next).atZone(zone))
    }

    private companion object {
        const val MAX_PROMPT_CHARS = 8_000
        const val NAME_CHARS = 60
    }
}

/**
 * Lists and controls tasks. Confirm tier: pause, resume, run-now and delete all change what the
 * clock will do on the user's behalf.
 */
class TaskControlTool(
    private val port: ScheduledTaskPort?,
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    override val name: String = BuiltinTools.TASK_CONTROL

    override val description: String =
        "List scheduled tasks, show one, or pause, resume, run once now, or delete one by id."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "action":{"type":"string","enum":["list","show","pause","resume","run_now","delete"],"description":"What to do."},
          "id":{"type":"string","description":"Task id. Required for every action except list."}
        },"required":["action"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val action = args.text("action")?.trim().orEmpty()
        if (action.isEmpty()) return ToolResult.Failure("missing required argument: action")
        val store = port
            ?: return ToolResult.Failure("scheduled tasks are unavailable: no task store is wired in this build")

        if (action == "list") {
            val tasks = store.list()
            if (tasks.isEmpty()) return ToolResult.Success("(no scheduled tasks)")
            return ToolResult.Success(clampUtf8(tasks.joinToString("\n", transform = ::line), limits.maxBytes))
        }
        // The action is validated before any lookup so an unknown verb reports itself rather than
        // whatever the id happened to be.
        if (action !in ACTIONS) {
            return ToolResult.Failure(
                "unknown action: $action (expected list, show, pause, resume, run_now or delete)",
            )
        }

        val id = args.text("id")?.trim().orEmpty()
        if (id.isEmpty()) return ToolResult.Failure("action $action needs an id")
        val existing = store.find(id) ?: return ToolResult.Failure("no task with id $id")
        return when (action) {
            "show" -> ToolResult.Success(clampUtf8(describe(existing), limits.maxBytes))
            "pause" -> if (store.pause(id)) {
                ToolResult.Success("task $id is paused and will not run until it is resumed")
            } else {
                ToolResult.Failure("task $id is already paused")
            }
            "resume" -> if (store.resume(id)) {
                ToolResult.Success("task $id is active again")
            } else {
                ToolResult.Failure("task $id is not paused, so there is nothing to resume")
            }
            "run_now" -> if (store.runNow(id)) {
                ToolResult.Success("task $id was queued to run now")
            } else {
                ToolResult.Failure("task $id could not be started; a paused task must be resumed first")
            }
            "delete" -> if (store.delete(id)) {
                ToolResult.Success("task $id was deleted")
            } else {
                ToolResult.Failure("task $id could not be deleted")
            }
            else -> ToolResult.Failure("unknown action: $action")
        }
    }

    private companion object {
        val ACTIONS: Set<String> = setOf("list", "show", "pause", "resume", "run_now", "delete")
    }

    private fun line(task: ScheduledTaskView): String =
        "- ${task.id} [${task.state}] ${task.name} | ${task.cron} | next ${task.nextRunAtEpochMs ?: "none"}"

    private fun describe(task: ScheduledTaskView): String = buildString {
        append("id: ${task.id}\n")
        append("name: ${task.name}\n")
        append("state: ${task.state}\n")
        append("cron: ${task.cron}\n")
        append("timezone: ${task.timezone.ifEmpty { "device default" }}\n")
        append("next run: ${task.nextRunAtEpochMs ?: "not scheduled"}\n")
        append("last run: ${task.lastRunAtEpochMs ?: "never"}\n")
        append("last outcome: ${task.lastOutcome ?: "none"}\n")
        append("consecutive failures: ${task.consecutiveFailures}\n")
        append("prompt: ${task.prompt}")
    }
}
