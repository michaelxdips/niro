package com.niro.chat.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.niro.chat.data.compare.CompareDestinationUnavailable
import com.niro.chat.data.compare.CompareLane
import com.niro.chat.data.compare.CompareSession
import com.niro.chat.data.compare.CompareState
import com.niro.chat.data.compare.CompareWinner
import com.niro.chat.data.compare.MultiModelCompare
import com.niro.core.contracts.GenerationRequest
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One pickable model: the provider it belongs to and the model id that provider knows. */
data class CompareChoice(
    val providerId: String,
    val modelId: String,
    val displayName: String,
) {
    val id: String get() = "$providerId::$modelId"

    /** Shown in the pickers and under the lane title; provider included, model names repeat. */
    val label: String get() = "$displayName ($providerId)"
}

/**
 * What the comparison arena holds: the configured models, the two picks, the prompt, and the live
 * lanes. [message] is the honest sentence when the screen cannot do what it offers, for example
 * fewer than two models, or a chosen provider that cannot send.
 */
data class CompareUiState(
    val choices: List<CompareChoice> = emptyList(),
    val laneA: String? = null,
    val laneB: String? = null,
    val prompt: String = "",
    val comparison: CompareState = CompareState(emptyList()),
    val message: String? = null,
    /** True when [message] reports a failure; false for availability and success sentences. */
    val messageIsError: Boolean = false,
    val loading: Boolean = true,
    val choicesLoadFailed: Boolean = false,
    val starting: Boolean = false,
    val winnerError: CompareWinnerError? = null,
) {
    val isStreaming: Boolean get() = comparison.lanes.isNotEmpty() && !comparison.isFinished
    val winner: CompareWinner? get() = comparison.winner

    val canStart: Boolean
        get() = !loading && !choicesLoadFailed && !starting &&
            laneA != null &&
            laneB != null &&
            laneA != laneB &&
            prompt.isNotBlank() &&
            !isStreaming && comparison.committingLaneId == null

    fun choiceFor(id: String?): CompareChoice? = choices.firstOrNull { it.id == id }
}

enum class CompareWinnerError { DESTINATION_UNAVAILABLE, WRITE_FAILED }

/**
 * A comparison needs two distinct models. The sentence is the whole point of the check: it names
 * what is missing instead of rendering two empty pickers and a disabled button.
 */
fun modelAvailabilityMessage(choices: List<CompareChoice>): String? {
    val distinct = choices.map { it.providerId to it.modelId }.distinct()
    return when {
        distinct.isEmpty() -> "No models are configured yet. Add a provider and at least one model in Settings, then come back."
        distinct.size == 1 -> {
            val only = choices.first()
            "Only one model is configured (${only.label}). A comparison needs two: add another model in Settings."
        }
        else -> null
    }
}

/**
 * Runs the arena: two lanes from the configured providers and models, streamed side by side, and a
 * winner that is handed to [onWinner] so the composition root can append it to the active chat.
 *
 * The view model never invents a lane. A choice whose provider is missing or whose stored key could
 * not be read makes [buildLane] return `null`, which ends the start with a message and zero lanes.
 */
class CompareViewModel(
    private val loadChoices: suspend () -> List<CompareChoice>,
    private val buildLane: suspend (id: String, label: String, choice: CompareChoice) -> CompareLane?,
    private val onWinner: suspend (CompareWinner) -> Unit,
) : ViewModel() {

    private val arena = MultiModelCompare(viewModelScope)

    private val _state = MutableStateFlow(CompareUiState())
    val state: StateFlow<CompareUiState> = _state.asStateFlow()

    private var session: CompareSession? = null
    private var sessionJob: Job? = null
    private var choicesJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        choicesJob?.cancel()
        _state.update { it.copy(loading = true, choicesLoadFailed = false) }
        choicesJob = viewModelScope.launch {
            val choices = try {
                loadChoices()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, choicesLoadFailed = true) }
                return@launch
            }
            _state.update { current ->
                val ids = choices.map { it.id }.toSet()
                val preservedA = current.laneA?.takeIf { it in ids }
                val preservedB = current.laneB?.takeIf { it in ids && it != preservedA }
                current.copy(
                    choices = choices,
                    laneA = preservedA ?: choices.getOrNull(0)?.id,
                    laneB = preservedB ?: choices.getOrNull(1)?.id,
                    loading = false,
                    message = modelAvailabilityMessage(choices),
                    messageIsError = false,
                )
            }
        }
    }

    fun selectLaneA(id: String?) {
        _state.update { it.copy(laneA = id, message = null, messageIsError = false) }
    }

    fun selectLaneB(id: String?) {
        _state.update { it.copy(laneB = id, message = null, messageIsError = false) }
    }

    fun changePrompt(text: String) {
        _state.update { it.copy(prompt = text) }
    }

    fun start() {
        val current = _state.value
        if (!current.canStart) return
        val choiceA = current.choiceFor(current.laneA) ?: return
        val choiceB = current.choiceFor(current.laneB) ?: return
        sessionJob?.cancel()
        session?.cancel()
        session = null
        _state.update {
            it.copy(
                starting = true,
                comparison = CompareState(emptyList()),
                message = null,
                messageIsError = false,
                winnerError = null,
            )
        }
        sessionJob = viewModelScope.launch {
            val lanes = try {
                listOfNotNull(
                    buildLane("a", "Model A", choiceA),
                    buildLane("b", "Model B", choiceB),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (lanes.size < 2) {
                _state.update {
                    it.copy(
                        starting = false,
                        message = "Both models need a provider that can send requests. Check the provider keys in Settings.",
                        messageIsError = true,
                    )
                }
                return@launch
            }
            val request = GenerationRequest(
                modelId = ModelId(choiceA.modelId),
                messages = listOf(promptMessage(current.prompt)),
                systemPrompt = null,
                temperature = null,
                maxOutputTokens = null,
            )
            val started = arena.compare(lanes, request)
            session = started
            _state.update { it.copy(starting = false, comparison = started.state.value) }
            started.state.collect {
                _state.update { it.copy(comparison = started.state.value) }
            }
        }
    }

    fun stop() {
        session?.cancel()
    }

    fun pickWinner(laneId: String) {
        val started = session ?: return
        val winner = started.beginWinnerCommit(laneId) ?: return
        _state.update { it.copy(comparison = started.state.value, winnerError = null) }
        viewModelScope.launch {
            var saved = false
            var failure: CompareWinnerError? = null
            try {
                onWinner(winner)
                saved = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: CompareDestinationUnavailable) {
                failure = CompareWinnerError.DESTINATION_UNAVAILABLE
            } catch (_: Exception) {
                failure = CompareWinnerError.WRITE_FAILED
            } finally {
                started.finishWinnerCommit(winner, saved)
                _state.update { it.copy(comparison = started.state.value, winnerError = failure) }
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null, messageIsError = false) }
    }

    private fun promptMessage(prompt: String) = Message(
        id = MessageId("compare-" + UUID.randomUUID()),
        conversationId = ConversationId("compare"),
        parentMessageId = null,
        branchId = BranchId("main"),
        role = MessageRole.USER,
        content = prompt,
        createdAtEpochMs = System.currentTimeMillis(),
    )

    override fun onCleared() {
        session?.cancel()
        super.onCleared()
    }
}
