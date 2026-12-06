package com.niro.core.presentation

import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole

/**
 * Context projection for one provider request.
 *
 * Estimator contract: [CHARS_PER_TOKEN_ESTIMATE] is a deliberate approximation, one token per four
 * characters, rounded up. It is NOT a tokenizer and must not be presented as exact. Real BPE
 * vocabularies belong to provider adapters; the budget here only decides what is worth sending.
 */
const val CHARS_PER_TOKEN_ESTIMATE = 4

/** Compaction is proposed at 80% of the configured window unless the caller overrides it. */
const val DEFAULT_COMPACTION_THRESHOLD = 0.8

data class ContextPolicy(
    val contextWindowTokens: Int = DEFAULT_CONTEXT_WINDOW_TOKENS,
    val reserveOutputTokens: Int = 0,
    val compactionThreshold: Double = DEFAULT_COMPACTION_THRESHOLD,
)

/** Matches the user-facing default context budget; no model catalogue feeds this value. */
const val DEFAULT_CONTEXT_WINDOW_TOKENS = 262_144

data class ProjectedContext(
    val systemPrompt: String?,
    val messages: List<Message>,
    val droppedMessageCount: Int,
    val estimatedTokens: Int,
    val contextWindowTokens: Int,
    val shouldCompact: Boolean,
)

fun estimateTextTokens(text: String): Int = (text.length + CHARS_PER_TOKEN_ESTIMATE - 1) / CHARS_PER_TOKEN_ESTIMATE

fun estimateMessageTokens(message: Message): Int =
    estimateTextTokens(message.content) + (message.reasoning?.let(::estimateTextTokens) ?: 0)

/**
 * Walks parent links from the newest message and returns only that chain, oldest first. Sibling
 * branches that are durable but not selected are therefore excluded without trusting list order.
 */
fun linearHistory(messages: List<Message>): List<Message> {
    if (messages.isEmpty()) return emptyList()
    val byId = LinkedHashMap<MessageId, Message>()
    messages.forEach { byId.putIfAbsent(it.id, it) }
    val chain = ArrayList<Message>()
    val seen = HashSet<MessageId>()
    var current: Message? = messages.last()
    while (current != null && seen.add(current.id)) {
        chain += current
        current = current.parentMessageId?.let(byId::get)
    }
    return chain.asReversed()
}

/**
 * The branch the user is actually reading, oldest first. Sibling answers to one user turn are all
 * durable; [selection] (`userMessageId -> assistantMessageId`) picks which of them continues the
 * chain, and an absent choice means the newest answer wins. Walking children instead of trusting
 * the list order is what keeps a switch to an older version from leaking the newer branch into the
 * next provider request.
 */
fun selectedBranch(messages: List<Message>, selection: Map<String, String> = emptyMap()): List<Message> {
    if (messages.isEmpty()) return emptyList()
    val children = LinkedHashMap<MessageId?, MutableList<Message>>()
    messages.forEach { message -> children.getOrPut(message.parentMessageId) { mutableListOf() } += message }
    var current = children[null]?.lastOrNull() ?: return emptyList()
    val path = ArrayList<Message>()
    val seen = HashSet<MessageId>()
    while (seen.add(current.id)) {
        path += current
        val options = children[current.id].orEmpty().filter { it.id !in seen }
        if (options.isEmpty()) break
        val chosen = selection[current.id.value]?.let { chosenId -> options.firstOrNull { it.id.value == chosenId } }
        // A failed attempt leaves a blank assistant sibling; it must never displace the answer the
        // user is actually reading merely because it is newer.
        val newestAnswer = options.lastOrNull {
            it.role == MessageRole.ASSISTANT && (it.content.isNotBlank() || !it.reasoning.isNullOrBlank())
        }
        current = chosen ?: newestAnswer ?: options.last()
    }
    return path
}

/**
 * What the provider may see for the active branch: the selected chain with blank assistant rows
 * removed (an empty or failed answer must not be replayed as if the model had said nothing). The
 * caller appends the new user turn itself, so a request built from this ends with that user turn.
 */
fun providerHistory(messages: List<Message>, selection: Map<String, String> = emptyMap()): List<Message> =
    selectedBranch(messages, selection)
        .filterNot { it.role == MessageRole.ASSISTANT && it.content.isBlank() && it.reasoning.isNullOrBlank() }

/**
 * History for regenerating the answer to [userMessageId]: the selected chain up to and including
 * that user turn. Without the cut the request would end with the previous assistant answer ,
 * providers read a trailing assistant message as a continuation/prefill, and every later turn
 * would leak in as context. The sibling answer being replaced is deliberately absent.
 */
fun regenerateHistory(
    messages: List<Message>,
    userMessageId: MessageId,
    selection: Map<String, String> = emptyMap(),
): List<Message> {
    val chain = providerHistory(messages, selection)
    val index = chain.indexOfFirst { it.id == userMessageId }
    return if (index < 0) chain else chain.take(index + 1)
}


/**
 * Builds the request context: system prompt (never trimmed) plus the newest contiguous tail of the
 * linear branch history that fits the budget. The newest message is always kept, even when it alone
 * exceeds the budget, dropping the turn the user just sent would be worse than over-budgeting.
 * Trimming only shapes a request; durable messages are never deleted here.
 */
fun projectContext(
    systemPrompt: String?,
    messages: List<Message>,
    policy: ContextPolicy,
): ProjectedContext {
    val linear = linearHistory(messages)
    val systemTokens = systemPrompt?.takeIf { it.isNotBlank() }?.let(::estimateTextTokens) ?: 0
    val budget = if (policy.contextWindowTokens <= 0) Int.MAX_VALUE
    else (policy.contextWindowTokens - policy.reserveOutputTokens).coerceAtLeast(1)

    val tokens = linear.map(::estimateMessageTokens)
    var used = systemTokens + tokens.sum()
    var firstKept = 0
    while (firstKept < linear.lastIndex && used > budget) {
        used -= tokens[firstKept]
        firstKept++
    }
    // Never let a trimmed request start on an assistant answer: providers read a leading assistant
    // turn as a prefill continuation. Dropping to the next user turn keeps the request role-correct.
    while (firstKept in 1 until linear.lastIndex && linear[firstKept].role != MessageRole.USER) {
        used -= tokens[firstKept]
        firstKept++
    }
    val kept = if (firstKept == 0) linear else linear.subList(firstKept, linear.size)
    val fraction = if (policy.contextWindowTokens <= 0) 0.0
    else used.toDouble() / policy.contextWindowTokens
    return ProjectedContext(
        systemPrompt = systemPrompt,
        messages = kept,
        droppedMessageCount = firstKept,
        estimatedTokens = used,
        contextWindowTokens = policy.contextWindowTokens,
        shouldCompact = policy.contextWindowTokens > 0 && fraction >= policy.compactionThreshold,
    )
}

/** Convenience overload for callers that only know the window and optional output reserve. */
fun projectContext(
    systemPrompt: String?,
    messages: List<Message>,
    contextWindowTokens: Int,
    reserveOutputTokens: Int = 0,
): ProjectedContext = projectContext(
    systemPrompt,
    messages,
    ContextPolicy(contextWindowTokens = contextWindowTokens, reserveOutputTokens = reserveOutputTokens),
)
