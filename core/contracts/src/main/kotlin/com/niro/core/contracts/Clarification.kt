package com.niro.core.contracts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How many options one clarification question accepts. */
enum class ClarificationSelection { SINGLE, MULTI }

data class ClarificationOption(
    val id: String,
    val label: String,
    val detail: String? = null,
)

/**
 * One structured question the model may ask.
 *
 * [id] is the answer key. It is supplied by the model but validated by the tool, so a duplicate id
 * or an id that collides with an option id is refused before the sheet is ever shown.
 */
data class ClarificationQuestion(
    val id: String,
    val question: String,
    val options: List<ClarificationOption>,
    val selection: ClarificationSelection = ClarificationSelection.SINGLE,
    /** Free text is allowed in addition to the options; it never replaces a required choice. */
    val allowText: Boolean = false,
)

/** The question round waiting for the user. One per tool call; the UI renders it in a bottom sheet. */
data class PendingClarification(
    val id: String,
    val toolCallId: String?,
    val questions: List<ClarificationQuestion>,
    val createdAtEpochMs: Long,
)

/** The user's answer, keyed by question id. Absent keys stay unanswered on purpose. */
data class ClarificationAnswer(
    val selected: Map<String, List<String>> = emptyMap(),
    val text: Map<String, String> = emptyMap(),
) {
    fun selectedFor(questionId: String): List<String> = selected[questionId].orEmpty()

    fun textFor(questionId: String): String? = text[questionId]?.takeIf { it.isNotBlank() }
}

/** Null when the answer satisfies the question, otherwise the reason it does not. */
fun ClarificationQuestion.validate(answer: ClarificationAnswer): String? {
    val chosen = answer.selectedFor(id)
    val unknown = chosen.firstOrNull { candidate -> options.none { it.id == candidate } }
    if (unknown != null) return "question $id has no option $unknown"
    if (selection == ClarificationSelection.SINGLE && chosen.size > 1) {
        return "question $id accepts one option, got ${chosen.size}"
    }
    if (chosen.isEmpty() && answer.textFor(id) == null) return "question $id is unanswered"
    if (chosen.isEmpty() && !allowText) return "question $id requires one of its options"
    return null
}

sealed interface ClarificationOutcome {
    data class Answered(val answer: ClarificationAnswer) : ClarificationOutcome

    /** The user dismissed the sheet or the turn was cancelled. Never treated as an answer. */
    data object Cancelled : ClarificationOutcome
}

/**
 * The answer channel a tool suspends on.
 *
 * Contract: [awaitClarification] must not invent an answer, must not time out into a guess, and must
 * only resume when a human answered or the work was cancelled. Callers treat
 * [ClarificationOutcome.Cancelled] as a refusal.
 */
interface ClarificationGateway {
    suspend fun awaitClarification(request: PendingClarification): ClarificationOutcome
}

/**
 * In-memory channel between a suspended `clarify` tool and the Compose sheet.
 *
 * Requests are serialised with a mutex, so two tool calls in one round cannot overwrite each other:
 * the second waits until the first is answered and stays invisible until then.
 */
class ClarificationChannel(
    private val now: () -> Long = System::currentTimeMillis,
) : ClarificationGateway {

    private val mutex = Mutex()
    private val current = MutableStateFlow<PendingClarification?>(null)
    private var waiter: CompletableDeferred<ClarificationOutcome>? = null
    private var sequence = 0

    /** The question round the UI should display, or null when nothing is pending. */
    val pending: StateFlow<PendingClarification?> = current.asStateFlow()

    override suspend fun awaitClarification(request: PendingClarification): ClarificationOutcome {
        val identified = if (request.id.isBlank()) request.copy(id = "clarify-${++sequence}") else request
        return mutex.withLock {
            val slot = CompletableDeferred<ClarificationOutcome>()
            waiter = slot
            current.value = identified
            try {
                slot.await()
            } finally {
                waiter = null
                current.value = null
            }
        }
    }

    /**
     * Records the user's answer. Returns false when nothing is pending or the answer does not satisfy
     * every question, so the sheet can keep the button disabled instead of submitting a half answer.
     */
    fun submit(answer: ClarificationAnswer): Boolean {
        val request = current.value ?: return false
        if (request.questions.firstNotNullOfOrNull { it.validate(answer) } != null) return false
        return waiter?.complete(ClarificationOutcome.Answered(answer)) == true
    }

    /** Dismissing the sheet resolves the tool call as cancelled. There is no default answer. */
    fun cancel(): Boolean = waiter?.complete(ClarificationOutcome.Cancelled) == true
}
