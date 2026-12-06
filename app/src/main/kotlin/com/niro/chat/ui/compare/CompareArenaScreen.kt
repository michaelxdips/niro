package com.niro.chat.ui.compare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.niro.chat.AppContainer
import com.niro.chat.R
import com.niro.chat.ui.components.NiroDropdownMenu
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroHSpace
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroMenuItem
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.NiroVSpace
import com.niro.chat.ui.preview.Wave8Preview
import com.niro.chat.ui.preview.Wave8PreviewTheme
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.chat.viewmodel.CompareChoice
import com.niro.chat.viewmodel.CompareUiState
import com.niro.chat.viewmodel.CompareViewModel
import com.niro.chat.viewmodel.CompareWinnerError

/** Everything the arena can do. Each control maps to one method on the view model. */
class CompareArenaActions(
    val selectLaneA: (String?) -> Unit = {},
    val selectLaneB: (String?) -> Unit = {},
    val changePrompt: (String) -> Unit = {},
    val start: () -> Unit = {},
    val stop: () -> Unit = {},
    val pickWinner: (String) -> Unit = {},
    val retryChoices: (() -> Unit)? = null,
)

/**
 * The comparison arena: two model pickers from the configured providers and models, one prompt, and
 * the side by side lanes below.
 *
 * Fewer than two models is a sentence, not two empty pickers with a disabled button: there is
 * nothing honest to choose, so the pickers are not rendered at all. The lanes keep the layout rule
 * from [CompareScreen]: two panes when the width can hold them, tabs on a phone.
 */
@Composable
fun CompareArenaScreen(
    state: CompareUiState,
    actions: CompareArenaActions,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val wide = maxWidth >= NiroSpacing.contentMaxWidth * 0.8f
        val scrollModifier = if (wide) Modifier.fillMaxSize() else Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        Column(scrollModifier) {
            val choiceCount = compareChoiceCount(state)
            val choicesReady = !state.loading && !state.choicesLoadFailed && choiceCount >= 2
            when {
                state.loading -> NiroLoading(
                    label = stringResource(R.string.niro_compare_loading_choices),
                    modifier = Modifier.testTag("compare.choices.loading"),
                )
                state.choicesLoadFailed -> NiroErrorBanner(
                    message = stringResource(R.string.niro_compare_choices_error),
                    onRetry = actions.retryChoices,
                    modifier = Modifier.niroLiveRegion(),
                )
                !choicesReady -> Text(
                    text = if (choiceCount == 0) {
                        stringResource(R.string.niro_compare_no_choices)
                    } else {
                        stringResource(R.string.niro_compare_one_choice, state.choices.first().label)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = NiroSpacing.md).niroLiveRegion(),
                )
            }
            if (choicesReady) {
                ModelPickers(state = state, actions = actions, wide = wide)
                NiroVSpace(NiroSpacing.sm)
                NiroTextField(
                    value = state.prompt,
                    onValueChange = actions.changePrompt,
                    label = stringResource(R.string.niro_compare_prompt_label),
                    placeholder = stringResource(R.string.niro_compare_prompt_placeholder),
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.testTag("compare.prompt"),
                )
                NiroVSpace(NiroSpacing.sm)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = localizedStartHint(state),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_compare_button),
                        onClick = actions.start,
                        enabled = state.canStart,
                        modifier = Modifier.testTag("compare.start"),
                    )
                }
            }
            val winnerError = when (state.winnerError) {
                CompareWinnerError.DESTINATION_UNAVAILABLE ->
                    stringResource(R.string.niro_compare_winner_destination_unavailable)
                CompareWinnerError.WRITE_FAILED -> stringResource(R.string.niro_compare_winner_save_failed)
                null -> null
            }
            val message = winnerError ?: state.message
            val messageIsError = winnerError != null || state.messageIsError
            if (message != null && (choicesReady || messageIsError)) {
                NiroVSpace(NiroSpacing.sm)
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (messageIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("compare.message")
                        .niroLiveRegion(),
                )
            }
            if (choicesReady || state.comparison.lanes.isNotEmpty()) {
                NiroVSpace(NiroSpacing.sm)
                Box(
                    modifier = if (wide) {
                        Modifier.fillMaxWidth().weight(1f)
                    } else {
                        Modifier.fillMaxWidth()
                    },
                ) {
                    CompareScreen(
                        state = state.comparison,
                        actions = CompareActions(
                            pickWinner = actions.pickWinner,
                            cancel = actions.stop,
                        ),
                        embeddedInScroll = !wide,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPickers(
    state: CompareUiState,
    actions: CompareArenaActions,
    wide: Boolean,
) {
    val choices = state.choices
    val modelALabel = stringResource(R.string.niro_compare_model_a)
    val modelBLabel = stringResource(R.string.niro_compare_model_b)
    if (wide) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
        ) {
            PickerCell(
                slot = "a",
                title = modelALabel,
                choices = choices,
                selectedId = state.laneA,
                onSelect = actions.selectLaneA,
                modifier = Modifier.weight(1f),
            )
            PickerCell(
                slot = "b",
                title = modelBLabel,
                choices = choices,
                selectedId = state.laneB,
                onSelect = actions.selectLaneB,
                modifier = Modifier.weight(1f),
            )
        }
    } else {
        Column(Modifier.fillMaxWidth()) {
            PickerCell(
                slot = "a",
                title = modelALabel,
                choices = choices,
                selectedId = state.laneA,
                onSelect = actions.selectLaneA,
                modifier = Modifier.fillMaxWidth(),
            )
            NiroVSpace(NiroSpacing.sm)
            PickerCell(
                slot = "b",
                title = modelBLabel,
                choices = choices,
                selectedId = state.laneB,
                onSelect = actions.selectLaneB,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PickerCell(
    slot: String,
    title: String,
    choices: List<CompareChoice>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val selected = choices.firstOrNull { it.id == selectedId }
    Box(modifier = modifier) {
        NiroTonalButton(
            text = if (selected == null) {
                stringResource(R.string.niro_compare_choose, title)
            } else {
                "$title: ${selected.label}"
            },
            onClick = { open = true },
            leadingIcon = Icons.Filled.ArrowDropDown,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("compare.model.$slot"),
        )
        NiroDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                NiroMenuItem(
                    text = choice.label,
                    onClick = {
                        open = false
                        onSelect(choice.id)
                    },
                    supporting = choice.modelId,
                )
            }
        }
    }
}

/** Pure: how many distinct models the pickers can actually offer. */
fun compareChoiceCount(state: CompareUiState): Int =
    state.choices.map { it.providerId to it.modelId }.distinct().size

/** The one sentence under the prompt that says why Compare is or is not live. */
fun startHint(state: CompareUiState): String = when {
    state.isStreaming -> "Both answers are streaming. Stop both to end the comparison."
    state.laneA == state.laneB -> "Pick two different models."
    state.prompt.isBlank() -> "Write a prompt both models will answer."
    else -> "Both models answer at once; nothing is stored until you continue with one."
}

@Composable
private fun localizedStartHint(state: CompareUiState): String = when {
    state.starting -> stringResource(R.string.niro_compare_waiting_start)
    state.isStreaming -> stringResource(R.string.niro_compare_hint_streaming)
    state.laneA == state.laneB -> stringResource(R.string.niro_compare_hint_same)
    state.prompt.isBlank() -> stringResource(R.string.niro_compare_hint_prompt)
    else -> stringResource(R.string.niro_compare_hint_ready)
}

/** Both Compare entry points share the session for their bound conversation. */
@Composable
internal fun compareSessionViewModel(
    container: AppContainer,
    conversationId: String?,
    viewModelStoreOwner: ViewModelStoreOwner,
): CompareViewModel = viewModel(
    viewModelStoreOwner = viewModelStoreOwner,
    key = if (conversationId == null) "compare:new" else "compare:conversation:$conversationId",
    factory = viewModelFactory { initializer { container.buildCompareViewModel(conversationId) } },
)

/** Route body: the composable the navigation graph registers at [NiroCompareRoutes.COMPARE]. */
@Composable
fun CompareRoute(
    viewModel: CompareViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInPanel: Boolean = false,
) {
    val state by viewModel.state.collectAsState()
    val showBack = !embeddedInPanel && !LocalNiroHasNavigationRail.current
    val body: @Composable (Modifier) -> Unit = { hostModifier ->
        Column(
            modifier = hostModifier
                .fillMaxSize()
                .padding(NiroSpacing.screenMarginSettings),
        ) {
            if (!embeddedInPanel) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (showBack) {
                        NiroIconButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.niro_back),
                            onClick = onBack,
                        )
                        NiroHSpace(NiroSpacing.sm)
                    }
                    Text(
                        text = stringResource(R.string.niro_panel_compare),
                        style = if (showBack) MaterialTheme.typography.labelLarge else MaterialTheme.typography.headlineMedium,
                        color = if (showBack) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                }
                NiroVSpace(NiroSpacing.sm)
            }
            CompareArenaScreen(
                state = state,
                actions = CompareArenaActions(
                    selectLaneA = viewModel::selectLaneA,
                    selectLaneB = viewModel::selectLaneB,
                    changePrompt = viewModel::changePrompt,
                    start = viewModel::start,
                    stop = viewModel::stop,
                    pickWinner = viewModel::pickWinner,
                    retryChoices = viewModel::refresh,
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (embeddedInPanel) {
        body(modifier)
    } else {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                body(
                    Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = NiroSpacing.contentMaxWidth),
                )
            }
        }
    }
}

@Wave8Preview
@Composable
private fun CompareArenaPreview() {
    val choices = listOf(
        CompareChoice("Preview", "model-a", "Model A"),
        CompareChoice("Preview", "model-b", "Model B"),
    )
    Wave8PreviewTheme {
        CompareArenaScreen(
            state = CompareUiState(
                choices = choices,
                laneA = choices[0].id,
                laneB = choices[1].id,
                loading = false,
            ),
            actions = CompareArenaActions(),
            modifier = Modifier.padding(NiroSpacing.screenMarginSettings),
        )
    }
}
