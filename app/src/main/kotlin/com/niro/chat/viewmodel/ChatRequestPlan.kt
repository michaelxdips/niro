package com.niro.chat.viewmodel

import com.niro.chat.data.routing.ModelRoute
import com.niro.chat.data.routing.ModelRouter
import com.niro.chat.data.routing.RoutingPolicy
import com.niro.chat.data.title.deriveAutoTitle
import com.niro.chat.data.title.shouldApplyAutoTitle
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.presentation.ContextPolicy
import com.niro.core.presentation.projectContext
import com.niro.tool.builtin.CompactCapsule
import com.niro.tool.builtin.ContextCompactor
import com.niro.tool.builtin.estimateContextTokens

/** What one provider request carries, plus the capsule the transcript has to show for it. */
data class PlannedRequestContext(
    val messages: List<Message>,
    val capsule: CompactCapsule?,
)

/** The model a turn was sent to, and the sentence that explains why that model was chosen. */
data class RouteChoice(
    val route: ModelRoute,
    val reason: String?,
    /** False when no rule applied and the model the user already picked stays in force. */
    val applied: Boolean,
)

/**
 * Decisions taken while assembling one request, kept out of the ViewModel so each rule is a pure
 * function with a test instead of a coroutine that can only be observed on a device.
 */
object ChatRequestPlan {

    /**
     * Compacts before the request is assembled, not after it is rejected.
     *
     * [ContextCompactor.autoCompact] returns null below the policy threshold and also when a capsule
     * would not shrink the request; in both cases the previous projection is used unchanged, so a
     * short conversation is exactly as cheap as it was before compaction existed.
     */
    fun context(
        systemPrompt: String?,
        messages: List<Message>,
        policy: ContextPolicy,
        compactor: ContextCompactor = ContextCompactor(),
    ): PlannedRequestContext {
        val compacted = compactor.autoCompact(systemPrompt, messages, policy)
            ?: return PlannedRequestContext(projectContext(systemPrompt, messages, policy).messages, null)
        val capsule = compacted.capsule
            ?: return PlannedRequestContext(compacted.messages, null)
        val budget = if (policy.contextWindowTokens <= 0) Int.MAX_VALUE
        else (policy.contextWindowTokens - policy.reserveOutputTokens).coerceAtLeast(1)
        if (estimateContextTokens(systemPrompt, compacted.messages) <= budget) {
            return PlannedRequestContext(compacted.messages, capsule)
        }
        return fitCompactedToBudget(systemPrompt, compacted.messages, capsule, budget)
    }

    /**
     * Trims a compacted request so the actual tokens (system prompt + capsule + kept verbatim
     * turns) fit within [budget], dropping head verbatim turns, old tool outputs, remaining older
     * turns before the last user turn, trailing turns after it, and finally the capsule itself
     * while always preserving the latest user turn as a floor.
     */
    private fun fitCompactedToBudget(
        systemPrompt: String?,
        compactedMessages: List<Message>,
        capsule: CompactCapsule,
        budget: Int,
    ): PlannedRequestContext {
        if (compactedMessages.isEmpty()) return PlannedRequestContext(emptyList(), null)
        val kept = compactedMessages.toMutableList()
        val capsuleMsgId = MessageId("compact-${capsule.id}")
        val floorId = kept.lastOrNull { it.role == MessageRole.USER }?.id ?: kept.last().id

        while (estimateContextTokens(systemPrompt, kept) > budget) {
            val capsuleIdx = kept.indexOfFirst { it.id == capsuleMsgId }
            val floorIdx = kept.indexOfFirst { it.id == floorId }

            val headIdx = if (capsuleIdx > 0) {
                (0 until capsuleIdx).firstOrNull { kept[it].id != floorId }
            } else {
                null
            }
            if (headIdx != null) {
                kept.removeAt(headIdx)
                continue
            }

            val tailStart = if (capsuleIdx >= 0) capsuleIdx + 1 else 0
            val toolIdx = (tailStart until floorIdx).firstOrNull { kept[it].role == MessageRole.TOOL }
            if (toolIdx != null) {
                kept.removeAt(toolIdx)
                continue
            }

            val tailIdx = (tailStart until floorIdx).firstOrNull { kept[it].id != capsuleMsgId }
            if (tailIdx != null) {
                kept.removeAt(tailIdx)
                continue
            }

            val afterIdx = ((floorIdx + 1) until kept.size).firstOrNull { kept[it].id != capsuleMsgId }
            if (afterIdx != null) {
                kept.removeAt(afterIdx)
                continue
            }

            if (capsuleIdx >= 0 && kept.size > 1) {
                kept.removeAt(capsuleIdx)
                continue
            }
            break
        }

        if (kept.size < compactedMessages.size) {
            val capsuleIdx = kept.indexOfFirst { it.id == capsuleMsgId }
            if (capsuleIdx >= 0) {
                while (
                    capsuleIdx + 1 < kept.indexOfFirst { it.id == floorId } &&
                    kept[capsuleIdx + 1].role != MessageRole.USER
                ) {
                    kept.removeAt(capsuleIdx + 1)
                }
            } else {
                while (kept.indexOfFirst { it.id == floorId } > 0 && kept[0].role != MessageRole.USER) {
                    kept.removeAt(0)
                }
            }
        }

        val relinked = kept.mapIndexed { index, message ->
            message.copy(parentMessageId = if (index == 0) null else kept[index - 1].id)
        }
        val survivingCapsule = if (relinked.any { it.id == capsuleMsgId }) capsule else null
        return PlannedRequestContext(relinked, survivingCapsule)
    }

    /**
     * The title the automation may write after the first answer, or null when the row is not the
     * automation's to change. A conversation named by the user keeps that name forever.
     */
    fun autoTitle(currentTitle: String?, firstUserMessage: String, maxChars: Int = 48): String? =
        if (shouldApplyAutoTitle(currentTitle, previousAutoTitle = null)) {
            deriveAutoTitle(firstUserMessage, maxChars)
        } else {
            null
        }

    /**
     * Routing for one send.
     *
     * A null decision is not a failure: it means no rule matched and no default route exists, so the
     * model the user selected is used and nothing is announced. A rule that names a provider this
     * build cannot reach is refused loudly and the current model is kept, because sending to a
     * provider that does not exist would fail the whole turn.
     */
    fun route(
        current: ModelRoute,
        policy: RoutingPolicy,
        prompt: String,
        available: (ModelRoute) -> Boolean,
    ): RouteChoice {
        val decision = ModelRouter.decide(prompt, policy)
            ?: return RouteChoice(current, reason = null, applied = false)
        if (!available(decision.route)) {
            return RouteChoice(
                route = current,
                reason = "${decision.reason}, but ${decision.route.label} is not configured in this " +
                    "build - kept ${current.label}",
                applied = false,
            )
        }
        return RouteChoice(decision.route, decision.reason, applied = true)
    }
}
