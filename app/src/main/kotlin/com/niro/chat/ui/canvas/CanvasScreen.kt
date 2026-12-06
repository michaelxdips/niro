package com.niro.chat.ui.canvas

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.niro.chat.R
import com.niro.chat.data.canvas.CanvasAskResult
import com.niro.chat.data.canvas.CanvasDiff
import com.niro.chat.data.canvas.CanvasDiffKind
import com.niro.chat.data.canvas.CanvasEditorState
import com.niro.chat.ui.components.NiroBadge
import com.niro.chat.ui.components.NiroCard
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroHSpace
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroSegmentedSelector
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.NiroVSpace
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.chat.viewmodel.CanvasDraftTransition
import com.niro.chat.viewmodel.CanvasViewModel

/**
 * Route for the canvas editor. The navigation graph lives in the composition root, so the shared
 * thing is this string plus [DOCUMENT_ARG]; the helper exists so a call site cannot build a path with
 * the wrong shape.
 */
object NiroCanvasRoutes {
    const val ROOT = "canvas"
    const val CANVAS = "canvas/{documentId}"
    const val DOCUMENT_ARG = "documentId"

    fun canvas(documentId: String): String = if (documentId.isBlank()) ROOT else "canvas/$documentId"
}

/**
 * Every control the canvas uses. [changeDraft] and [changeSelection] come from the same edit event,
 * while [saveVersion] reads the editor state directly from its owner.
 */
class CanvasActions(
    val selectVersion: (Int) -> Unit = {},
    val compareWith: (Int?) -> Unit = {},
    val showView: (CanvasView) -> Unit = {},
    val changeDraft: (String) -> Unit = {},
    val changeSelection: (Int, Int) -> Unit = { _, _ -> },
    val saveVersion: () -> Unit = {},
    val changeQuestion: (String) -> Unit = {},
    val reviseSelection: () -> Unit = {},
    val onBack: () -> Unit = {},
    val saveAndContinue: () -> Unit = {},
    val discardAndContinue: () -> Unit = {},
    val cancelTransition: () -> Unit = {},
)

/**
 * Interactive canvas: one document, its saved versions, a document/diff switch, and a targeted
 * revision request about a text selection.
 *
 * The body is a real editable text field, which is what makes versions reachable: Save appends
 * `v(next)` through [com.niro.chat.data.canvas.CanvasStore], it never overwrites. While the draft is
 * dirty, revise is disabled and the reason is shown, because there is no saved version to quote yet.
 */
@Composable
fun CanvasScreen(
    state: CanvasDocumentState,
    view: CanvasView,
    revision: CanvasRevisionState,
    notice: String?,
    actions: CanvasActions,
    modifier: Modifier = Modifier,
    pendingTransition: CanvasDraftTransition? = null,
    saving: Boolean = false,
    embeddedInPanel: Boolean = false,
) {
    val editor = canvasEditor(state)
    val canSave = !saving && revision !is CanvasRevisionState.Running
    BackHandler(enabled = !embeddedInPanel || pendingTransition != null, onBack = actions.onBack)

    if (pendingTransition != null) {
        DraftTransitionDialog(pendingTransition, saving, canSave, actions)
    }

    val contentBody: @Composable (Modifier) -> Unit = { hostModifier ->
        Column(
            modifier = hostModifier
                .fillMaxSize()
                .padding(NiroSpacing.screenMarginSettings)
                .testTag("canvas.screen"),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (embeddedInPanel || !LocalNiroHasNavigationRail.current) {
                    NiroIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.niro_back),
                        onClick = actions.onBack,
                    )
                    NiroHSpace(NiroSpacing.sm)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.documentId,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = localizedDocumentStatusLine(state),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.niroLiveRegion(),
                    )
                }
                if (editor != null && editor.isDirty) {
                    NiroTonalButton(
                        text = if (saving) stringResource(R.string.niro_canvas_draft_saving)
                        else stringResource(R.string.niro_canvas_save_version, editor.nextVersion),
                        onClick = actions.saveVersion,
                        enabled = canSave,
                        modifier = Modifier.testTag("canvas.save"),
                    )
                }
            }

            if (notice != null) {
                NiroVSpace(NiroSpacing.sm)
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.niroLiveRegion(),
                )
            }

            when (state) {
                is CanvasDocumentState.Loading -> NiroLoading(label = stringResource(R.string.niro_canvas_loading))
                is CanvasDocumentState.Missing -> NiroEmptyState(
                    title = stringResource(R.string.niro_canvas_missing_title),
                    description = stringResource(R.string.niro_canvas_missing_desc),
                )
                is CanvasDocumentState.Ready -> CanvasBody(
                    editor = state.editor,
                    view = view,
                    revision = revision,
                    saving = saving,
                    actions = actions,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (embeddedInPanel) {
        contentBody(modifier)
    } else {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                contentBody(
                    Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = NiroSpacing.contentMaxWidth),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DraftTransitionDialog(
    transition: CanvasDraftTransition,
    saving: Boolean,
    canSave: Boolean,
    actions: CanvasActions,
) {
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    AlertDialog(
        onDismissRequest = actions.cancelTransition,
        modifier = Modifier
            .niroControlBorder(
                shape = NiroShapeTokens.card,
                fill = container,
                adjacentFill = MaterialTheme.colorScheme.background,
            )
            .testTag("canvas.draft_dialog"),
        shape = NiroShapeTokens.card,
        containerColor = container,
        title = {
            Text(
                text = stringResource(R.string.niro_canvas_draft_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Text(
                text = when {
                    saving -> stringResource(R.string.niro_canvas_draft_saving)
                    transition is CanvasDraftTransition.OpenVersion ->
                        stringResource(R.string.niro_canvas_draft_switch, transition.version)
                    else -> stringResource(R.string.niro_canvas_draft_leave)
                },
                modifier = Modifier.niroLiveRegion(),
            )
        },
        confirmButton = {
            NiroTextButton(
                text = stringResource(R.string.niro_canvas_draft_save),
                onClick = actions.saveAndContinue,
                enabled = canSave,
                modifier = Modifier.testTag("canvas.draft.save"),
            )
        },
        dismissButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                NiroTextButton(
                    text = stringResource(R.string.niro_canvas_draft_discard),
                    onClick = actions.discardAndContinue,
                    enabled = !saving,
                    contentColor = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("canvas.draft.discard"),
                )
                NiroTextButton(
                    text = stringResource(R.string.niro_canvas_draft_cancel),
                    onClick = actions.cancelTransition,
                    enabled = !saving,
                    modifier = Modifier.testTag("canvas.draft.cancel"),
                )
            }
        },
    )
}

@Composable
private fun CanvasBody(
    editor: CanvasEditorState,
    view: CanvasView,
    revision: CanvasRevisionState,
    saving: Boolean,
    actions: CanvasActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        NiroVSpace(NiroSpacing.sm)
        VersionRow(editor = editor, view = view, actions = actions, saving = saving)

        when (view) {
            CanvasView.DOCUMENT -> DocumentPane(
                editor = editor,
                actions = actions,
                modifier = Modifier.weight(1f),
                readOnly = saving,
            )
            CanvasView.DIFF -> DiffPane(
                editor = editor,
                actions = actions,
                modifier = Modifier.weight(1f),
            )
        }

        NiroVSpace(NiroSpacing.sm)
        NiroTextField(
            value = editor.question,
            onValueChange = actions.changeQuestion,
            label = stringResource(R.string.niro_canvas_question_label),
            placeholder = stringResource(R.string.niro_canvas_question_placeholder),
            modifier = Modifier.testTag("canvas.question"),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = localizedAskHint(editor, revision),
                style = MaterialTheme.typography.labelSmall,
                color = when (revision) {
                    is CanvasRevisionState.Failed -> MaterialTheme.colorScheme.error
                    is CanvasRevisionState.Appended -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .weight(1f)
                    .niroLiveRegion(),
            )
            NiroPrimaryButton(
                text = stringResource(R.string.niro_canvas_revise_button),
                onClick = actions.reviseSelection,
                enabled = editor.canAsk && !saving && revision !is CanvasRevisionState.Running,
                modifier = Modifier.testTag("canvas.revise"),
            )
        }
    }
}

@Composable
private fun VersionRow(
    editor: CanvasEditorState,
    view: CanvasView,
    actions: CanvasActions,
    saving: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("canvas.versions"),
        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        editor.document.versions.forEach { version ->
            FilterChip(
                selected = version.version == editor.selectedVersion,
                onClick = { actions.selectVersion(version.version) },
                enabled = !saving && editor.canSelectVersion(version.version),
                label = { Text("v${version.version}") },
                modifier = Modifier.testTag("canvas.version.${version.version}"),
            )
        }
    }
    if (!canCompare(editor)) return

    NiroVSpace(NiroSpacing.xs)
    NiroSegmentedSelector(
        options = CanvasView.entries,
        selected = view,
        label = { candidate -> candidate.localizedLabel() },
        onSelect = actions.showView,
        modifier = Modifier.testTag("canvas.views"),
        itemTestTag = { candidate -> "canvas.view.${candidate.name.lowercase()}" },
    )
    if (view == CanvasView.DIFF) {
        NiroVSpace(NiroSpacing.xs)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = editor.comparisonVersion == null,
                onClick = { actions.compareWith(null) },
                label = { Text(stringResource(R.string.niro_canvas_no_baseline)) },
                modifier = Modifier.testTag("canvas.diff.off"),
            )
            editor.document.versions
                .filter { it.version != editor.selectedVersion }
                .forEach { version ->
                    FilterChip(
                        selected = editor.comparisonVersion == version.version,
                        onClick = { actions.compareWith(version.version) },
                        label = { Text(stringResource(R.string.niro_canvas_against_version, version.version)) },
                        modifier = Modifier.testTag("canvas.diff.${version.version}"),
                    )
                }
        }
    }
}

@Composable
private fun DocumentPane(
    editor: CanvasEditorState,
    actions: CanvasActions,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
) {
    NiroVSpace(NiroSpacing.sm)
    NiroCard(modifier = modifier.fillMaxWidth()) {
        BasicTextField(
            value = TextFieldValue(
                text = editor.body,
                selection = TextRange(editor.selectionStart, editor.selectionEnd),
            ),
            onValueChange = { updated ->
                actions.changeDraft(updated.text)
                actions.changeSelection(updated.selection.start, updated.selection.end)
            },
            readOnly = readOnly,
            textStyle = NiroTypography.message.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .niroFocusRing(NiroShapeTokens.field)
                .testTag("canvas.body"),
        )
    }
}

@Composable
private fun DiffPane(
    editor: CanvasEditorState,
    actions: CanvasActions,
    modifier: Modifier = Modifier,
) {
    NiroVSpace(NiroSpacing.sm)
    val diff = editor.diff
    if (diff == null) {
        NiroEmptyState(
            title = stringResource(R.string.niro_canvas_pick_baseline_title),
            description = stringResource(R.string.niro_canvas_pick_baseline_desc),
            modifier = modifier,
        )
        return
    }
    DiffCard(diff = diff, modifier = modifier)
}

@Composable
private fun DiffCard(diff: CanvasDiff, modifier: Modifier = Modifier) {
    NiroCard(modifier = modifier.fillMaxWidth().testTag("canvas.diff")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.niro_canvas_changes, diff.summary),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (diff.truncated) {
                NiroBadge(text = stringResource(R.string.niro_canvas_coarse))
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            diff.lines.forEach { line ->
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        text = gutter(line.oldLine),
                        style = NiroTypography.code,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = gutter(line.newLine),
                        style = NiroTypography.code,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = marker(line.kind),
                        style = NiroTypography.code,
                        color = diffColor(line.kind),
                    )
                    Text(
                        text = line.text,
                        style = NiroTypography.code,
                        color = if (line.kind == CanvasDiffKind.UNCHANGED) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun diffColor(kind: CanvasDiffKind): Color = when (kind) {
    CanvasDiffKind.ADDED -> MaterialTheme.colorScheme.primary
    CanvasDiffKind.REMOVED -> MaterialTheme.colorScheme.error
    CanvasDiffKind.UNCHANGED -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Line number or a gap, width-aligned with spaces so the marker column stays straight. */
private fun gutter(number: Int?): String = (number?.toString() ?: "").padStart(GUTTER_WIDTH)

private fun marker(kind: CanvasDiffKind): String = when (kind) {
    CanvasDiffKind.ADDED -> "+ "
    CanvasDiffKind.REMOVED -> "- "
    CanvasDiffKind.UNCHANGED -> "  "
}

private const val GUTTER_WIDTH = 5

/**
 * Route body: the one composable the navigation graph registers at "canvas/{documentId}". It
 * collects the view model the composition root built for this id and maps every control onto it.
 */
@Composable
fun CanvasRoute(
    viewModel: CanvasViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInPanel: Boolean = false,
) {
    val document by viewModel.document.collectAsState()
    val view by viewModel.view.collectAsState()
    val revision by viewModel.revision.collectAsState()
    val notice by viewModel.notice.collectAsState()
    val pendingTransition by viewModel.pendingTransition.collectAsState()
    val saving by viewModel.saving.collectAsState()
    CanvasScreen(
        state = document,
        view = view,
        revision = revision,
        notice = notice,
        actions = CanvasActions(
            selectVersion = viewModel::selectVersion,
            compareWith = viewModel::compareWith,
            showView = viewModel::showView,
            changeDraft = viewModel::changeDraft,
            changeSelection = viewModel::changeSelection,
            saveVersion = viewModel::saveVersion,
            changeQuestion = viewModel::changeQuestion,
            reviseSelection = viewModel::askToRevise,
            onBack = { viewModel.requestLeave(onBack) },
            saveAndContinue = { viewModel.saveAndContinue(onBack) },
            discardAndContinue = { viewModel.discardAndContinue(onBack) },
            cancelTransition = viewModel::cancelTransition,
        ),
        modifier = modifier,
        pendingTransition = pendingTransition,
        saving = saving,
        embeddedInPanel = embeddedInPanel,
    )
}

@Composable
private fun CanvasView.localizedLabel(): String = when (this) {
    CanvasView.DOCUMENT -> stringResource(R.string.niro_canvas_view_document)
    CanvasView.DIFF -> stringResource(R.string.niro_canvas_view_diff)
}

@Composable
private fun localizedDocumentStatusLine(state: CanvasDocumentState): String = when (state) {
    is CanvasDocumentState.Loading -> stringResource(R.string.niro_canvas_status_loading, state.documentId)
    is CanvasDocumentState.Missing -> stringResource(R.string.niro_canvas_status_missing, state.documentId)
    is CanvasDocumentState.Ready -> {
        val latest = state.editor.document.latestVersion
        if (state.editor.isDirty) {
            stringResource(R.string.niro_canvas_status_version_dirty, state.editor.selectedVersion, latest)
        } else {
            stringResource(R.string.niro_canvas_status_version, state.editor.selectedVersion, latest)
        }
    }
}

@Composable
private fun localizedAskHint(editor: CanvasEditorState, revision: CanvasRevisionState): String = when (revision) {
    is CanvasRevisionState.Running -> stringResource(R.string.niro_canvas_hint_running)
    is CanvasRevisionState.Failed -> revision.reason
    is CanvasRevisionState.Appended -> stringResource(R.string.niro_canvas_hint_appended, revision.version)
    is CanvasRevisionState.Idle -> {
        val selection = editor.selection
        when {
            selection == null -> stringResource(R.string.niro_canvas_hint_select)
            editor.isDirty -> stringResource(R.string.niro_canvas_hint_save_first)
            editor.ask is CanvasAskResult.Refused -> (editor.ask as CanvasAskResult.Refused).reason
            else -> stringResource(R.string.niro_canvas_hint_selected_chars, selection.length)
        }
    }
}
