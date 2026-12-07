package com.niro.tool.builtin

import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.presentation.ContextPolicy
import com.niro.core.presentation.DEFAULT_CONTEXT_WINDOW_TOKENS
import com.niro.core.presentation.estimateMessageTokens
import com.niro.core.presentation.estimateTextTokens
import com.niro.core.presentation.linearHistory
import com.niro.core.presentation.projectContext
import com.niro.core.tools.clampUtf8
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** The summary that replaces pruned turns. Its id is the digest of its own text. */
data class CompactCapsule(
    val id: String,
    val text: String,
    val prunedMessageCount: Int,
    val prunedToolOutputs: Int,
    val prunedChars: Int,
    val coveredMessageIds: List<String>,
    val createdAtEpochMs: Long,
)

/** What compaction produced, including the numbers the UI needs to show before and after. */
data class CompactOutcome(
    val capsule: CompactCapsule?,
    val messages: List<Message>,
    val keptVerbatim: Int,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int,
    val contextWindowTokens: Int,
    val projectionProposedCompaction: Boolean,
    /** Why a capsule was skipped even though the history was long enough to prune. */
    val note: String? = null,
) {
    val prunedMessages: Int get() = capsule?.prunedMessageCount ?: 0
}

/** The live conversation a host can offer to `context_compact`. */
data class ContextSnapshot(val systemPrompt: String?, val messages: List<Message>)

fun interface ContextSupplier {
    suspend fun snapshot(): ContextSnapshot
}

/**
 * Builds the compact capsule and the message list that replaces the old turns.
 *
 * Fences from the specification: the first [keepFirst] messages and the last [keepLast] messages stay
 * verbatim. Only the middle is summarised, and old tool outputs lose their bulk first. Token numbers
 * come from [com.niro.core.presentation.estimateMessageTokens] on the exact list this class returns,
 * so the estimate cannot drift from what a provider would receive.
 */
class ContextCompactor(
    private val keepFirst: Int = DEFAULT_KEEP_FIRST,
    private val keepLast: Int = DEFAULT_KEEP_LAST,
) {

    init {
        require(keepFirst >= 0) { "keepFirst must not be negative" }
        require(keepLast >= 1) { "keepLast must keep at least one message" }
    }

    fun compact(
        systemPrompt: String?,
        messages: List<Message>,
        policy: ContextPolicy,
        now: Long = System.currentTimeMillis(),
    ): CompactOutcome {
        val linear = linearHistory(messages)
        val projected = projectContext(systemPrompt, linear, policy)
        val before = estimateContextTokens(systemPrompt, linear)
        if (linear.size <= keepFirst + keepLast) {
            return CompactOutcome(
                capsule = null,
                messages = linear,
                keptVerbatim = linear.size,
                estimatedTokensBefore = before,
                estimatedTokensAfter = before,
                contextWindowTokens = policy.contextWindowTokens,
                projectionProposedCompaction = projected.shouldCompact,
            )
        }

        val head = linear.take(keepFirst)
        val tail = linear.takeLast(keepLast)
        val middle = linear.subList(keepFirst, linear.size - keepLast)
        val capsule = capsuleOf(middle, now)
        val capsuleMessage = Message(
            id = MessageId("compact-${capsule.id}"),
            conversationId = linear.first().conversationId,
            parentMessageId = head.lastOrNull()?.id,
            branchId = linear.first().branchId,
            role = MessageRole.SYSTEM,
            content = capsule.text,
            createdAtEpochMs = now,
            finalizedAtEpochMs = now,
        )
        val compacted = ArrayList<Message>(head.size + tail.size + 1)
        compacted += head
        compacted += capsuleMessage
        compacted += tail.first().copy(parentMessageId = capsuleMessage.id)
        compacted += tail.drop(1)

        val after = estimateContextTokens(systemPrompt, compacted)
        // A capsule that costs more than the turns it replaces is not compaction. For a middle made
        // of very short turns the honest answer is "nothing worth pruning", not a bigger request.
        if (after >= before) {
            return CompactOutcome(
                capsule = null,
                messages = linear,
                keptVerbatim = linear.size,
                estimatedTokensBefore = before,
                estimatedTokensAfter = before,
                contextWindowTokens = policy.contextWindowTokens,
                projectionProposedCompaction = projected.shouldCompact,
                note = "a capsule would not reduce the token count",
            )
        }

        return CompactOutcome(
            capsule = capsule,
            messages = compacted,
            keptVerbatim = head.size + tail.size,
            estimatedTokensBefore = before,
            estimatedTokensAfter = after,
            contextWindowTokens = policy.contextWindowTokens,
            projectionProposedCompaction = projected.shouldCompact,
        )
    }

    /** Returns an outcome only when the projection itself says the context is over its threshold. */
    fun autoCompact(
        systemPrompt: String?,
        messages: List<Message>,
        policy: ContextPolicy,
        now: Long = System.currentTimeMillis(),
    ): CompactOutcome? {
        val needed = projectContext(systemPrompt, linearHistory(messages), policy).shouldCompact
        if (!needed) return null
        return compact(systemPrompt, messages, policy, now).takeIf { it.capsule != null }
    }

    private fun capsuleOf(middle: List<Message>, now: Long): CompactCapsule {
        var toolOutputs = 0
        var chars = 0
        val detailed = ArrayList<Message>()
        middle.forEach { message ->
            chars += message.content.length
            if (message.role == MessageRole.TOOL) toolOutputs++
            if (message.content.length >= DETAIL_MIN_CHARS && detailed.size < DETAIL_MAX_LINES) {
                detailed += message
            }
        }
        val text = buildString {
            append("Compact capsule: ").append(middle.size).append(" earlier message(s) pruned (")
            append(toolOutputs).append(" tool output(s), ").append(chars).append(" bytes).")
            append(" The first ").append(keepFirst).append(" and the last ").append(keepLast)
            append(" messages remain verbatim.")
            detailed.forEach { message ->
                append("\n[")
                append(message.role.name.lowercase())
                if (message.role == MessageRole.TOOL) {
                    append(" output ").append(message.content.length).append(" bytes")
                }
                append("] ")
                append(excerpt(message.content))
            }
            val omitted = middle.size - detailed.size
            if (omitted > 0) append("\n").append(omitted).append(" shorter message(s) omitted.")
        }
        val id = sha256Hex((text + middle.joinToString("|") { it.id.value }).toByteArray(Charsets.UTF_8))
        return CompactCapsule(
            id = id,
            text = text,
            prunedMessageCount = middle.size,
            prunedToolOutputs = toolOutputs,
            prunedChars = chars,
            coveredMessageIds = middle.map { it.id.value },
            createdAtEpochMs = now,
        )
    }

    private fun excerpt(content: String): String {
        val flat = content.replace('\n', ' ').replace('\r', ' ').trim()
        return if (flat.length <= EXCERPT_CHARS) flat else flat.take(EXCERPT_CHARS) + "..."
    }

    companion object {
        const val DEFAULT_KEEP_FIRST: Int = 3
        const val DEFAULT_KEEP_LAST: Int = 20

        /** Only messages at least this long are worth one capsule line; short turns are counted. */
        const val DETAIL_MIN_CHARS: Int = 200
        const val DETAIL_MAX_LINES: Int = 24
        const val EXCERPT_CHARS: Int = 120
    }
}

/**
 * Token count of a request exactly as [projectContext] measures it: system prompt plus every message,
 * using the shared estimator. Kept next to compaction so the two cannot diverge silently.
 */
fun estimateContextTokens(systemPrompt: String?, messages: List<Message>): Int =
    (systemPrompt?.takeIf { it.isNotBlank() }?.let(::estimateTextTokens) ?: 0) +
        messages.sumOf(::estimateMessageTokens)

/**
 * Explicit compaction the model can request, plus the accounting that proves what changed.
 *
 * The tool does not delete anything: durable rows stay in the database, and the capsule is returned
 * as text for the transcript and the next request. That is why its tier can stay read-only.
 */
class ContextCompactTool(
    private val supplier: ContextSupplier? = null,
    private val compactor: ContextCompactor = ContextCompactor(),
    private val limits: OutputLimits = OutputLimits(),
) : ToolProvider {

    override val name: String = "context_compact"
    override val effect: com.niro.core.contracts.ToolEffect = com.niro.core.contracts.ToolEffect.READ_ONLY

    override val description: String =
        "Prune old tool outputs and early turns into a compact capsule. The first 3 and the last 20 " +
            "messages stay verbatim. Reports token accounting before and after."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "messages":{"type":"array","description":"History override. Omit to use the live conversation.",
            "items":{"type":"object","properties":{
              "role":{"type":"string","enum":["system","user","assistant","tool"]},
              "content":{"type":"string"}
            },"required":["role","content"]}},
          "system_prompt":{"type":"string","description":"Optional system prompt to account for."},
          "context_window":{"type":"integer","description":"Context window in tokens."},
          "reserve_output":{"type":"integer","description":"Output tokens reserved from the window."}
        },"required":[]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val snapshot = when {
            args["messages"] != null -> {
                val messages = parseMessages(args["messages"] as? JsonArray)
                    ?: return ToolResult.Failure("messages must be an array of {role,content} objects")
                ContextSnapshot(args.text("system_prompt"), messages)
            }
            supplier != null -> supplier.snapshot()
            else -> return ToolResult.Failure(
                "context_compact needs a messages array or a conversation supplier",
            )
        }
        val window = args.int("context_window") ?: DEFAULT_CONTEXT_WINDOW_TOKENS
        if (window < 0) return ToolResult.Failure("context_window must not be negative")
        val policy = ContextPolicy(
            contextWindowTokens = window,
            reserveOutputTokens = args.int("reserve_output") ?: 0,
        )
        val outcome = compactor.compact(snapshot.systemPrompt, snapshot.messages, policy)
        val capsule = outcome.capsule
            ?: return ToolResult.Success(
                "nothing to compact: ${outcome.messages.size} message(s), " +
                    "${outcome.estimatedTokensBefore} estimated tokens; the first ${
                        ContextCompactor.DEFAULT_KEEP_FIRST} and last ${
                        ContextCompactor.DEFAULT_KEEP_LAST} messages already cover the history" +
                    (outcome.note?.let { " ($it)" } ?: ""),
            )
        val percentBefore = if (window <= 0) 0 else outcome.estimatedTokensBefore * 100 / window
        val percentAfter = if (window <= 0) 0 else outcome.estimatedTokensAfter * 100 / window
        val body = buildString {
            appendLine("compacted: pruned ${capsule.prunedMessageCount} message(s)")
            appendLine("kept verbatim: ${outcome.keptVerbatim}")
            appendLine("pruned tool outputs: ${capsule.prunedToolOutputs}")
            appendLine("tokens: ${outcome.estimatedTokensBefore} -> ${outcome.estimatedTokensAfter} ($percentBefore% -> $percentAfter% of $window)")
            appendLine("projection proposed compaction: ${outcome.projectionProposedCompaction}")
            appendLine("capsule id: ${capsule.id}")
            appendLine()
            append(capsule.text)
        }
        return ToolResult.Success(clampUtf8(body, limits.maxBytes))
    }

    private fun parseMessages(array: JsonArray?): List<Message>? {
        if (array == null || array.size > MAX_MESSAGES) return null
        val messages = ArrayList<Message>(array.size)
        for ((index, element) in array.withIndex()) {
            val row = element as? JsonObject ?: return null
            val role = when (row.text("role")?.lowercase()) {
                "system" -> MessageRole.SYSTEM
                "user" -> MessageRole.USER
                "assistant" -> MessageRole.ASSISTANT
                "tool" -> MessageRole.TOOL
                else -> return null
            }
            val content = row.text("content") ?: return null
            messages += Message(
                id = MessageId("input-$index"),
                conversationId = ConversationId(SYNTHETIC_CONVERSATION),
                parentMessageId = messages.lastOrNull()?.id,
                branchId = BranchId(SYNTHETIC_BRANCH),
                role = role,
                content = content,
                createdAtEpochMs = index.toLong(),
            )
        }
        return messages
    }

    private companion object {
        const val MAX_MESSAGES: Int = 2_000
        const val SYNTHETIC_CONVERSATION: String = "context-tool"
        const val SYNTHETIC_BRANCH: String = "context-tool"
    }
}
