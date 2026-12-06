package com.niro.chat.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.data.artifact.Artifact
import com.niro.chat.ui.artifact.ArtifactStrip
import com.niro.chat.ui.chat.ChatRole
import com.niro.chat.ui.chat.ChatTurn
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion
import kotlinx.coroutines.delay

/**
 * One message block.
 *
 * Structural rules (design/CHAT_UI_REDESIGN.md §4):
 * - **User**, compact, end-aligned, `primaryContainer`, the only tinted block in the transcript. The
 *   bubble carries text and nothing else; identity/time/actions sit on a quiet meta line above it, so
 *   the reading object is the sentence, not the chrome. Corner cut only at the end of a run, so a run
 *   of consecutive user turns reads as one column of speech.
 * - **Assistant**, no card. The answer is text on the canvas, contained only where containment means
 *   something (reasoning, code, tables, errors). Identity is one quiet line: author, model, time.
 * - No drop shadows anywhere; grouping comes from alignment, tint and spacing.
 */
@Composable
fun MessageBlock(
    turn: ChatTurn,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
    modelLabel: String? = null,
    /** Resolved by the list container; a lazy item must not run its own subcomposing layout. */
    userBubbleMaxWidth: androidx.compose.ui.unit.Dp = NiroSpacing.userBubbleMaxWidthFallback,
    onRegenerate: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /** Present only for a user message the branch service is allowed to rewrite (the newest one). */
    onEdit: (() -> Unit)? = null,
    /** Present when this turn may be copied into a new conversation, chain and all. */
    onFork: (() -> Unit)? = null,
    /** Present when everything after this turn may be dropped; the caller confirms first. */
    onRewind: (() -> Unit)? = null,
    /** Present when this turn has sibling rewrites; stepping selects the branch to render. */
    onSelectBranch: ((String) -> Unit)? = null,
    onCopyCode: ((String) -> Unit)? = null,
    onSelectVersion: ((String) -> Unit)? = null,
    /**
     * Files this turn produced, already projected from its persisted `tool_calls` rows. Empty by
     * default so a caller that has not wired artifacts renders exactly the turn it rendered before.
     */
    artifacts: List<Artifact> = emptyList(),
    onArtifactOpen: (Artifact) -> Unit = {},
    onArtifactSave: (Artifact) -> Unit = {},
    onArtifactShare: (Artifact) -> Unit = {},
    onArtifactOpenExternally: (Artifact) -> Unit = {},
) {
    if (turn.role == ChatRole.USER) {
        UserTurnBlock(
            turn = turn,
            onCopy = onCopy,
            onDelete = onDelete,
            onEdit = onEdit,
            onFork = onFork,
            onRewind = onRewind,
            onSelectBranch = onSelectBranch,
            bubbleMaxWidth = userBubbleMaxWidth,
            modifier = modifier,
        )
    } else {
        AssistantTurnBlock(
            turn = turn,
            onCopy = onCopy,
            modelLabel = modelLabel,
            onRegenerate = onRegenerate,
            onDelete = onDelete,
            onFork = onFork,
            onRewind = onRewind,
            onCopyCode = onCopyCode,
            onSelectVersion = onSelectVersion,
            artifacts = artifacts,
            onArtifactOpen = onArtifactOpen,
            onArtifactSave = onArtifactSave,
            onArtifactShare = onArtifactShare,
            onArtifactOpenExternally = onArtifactOpenExternally,
            modifier = modifier,
        )
    }
}

/* --------------------------------------------------------------------------------------------- */
/* user                                                                                           */
/* --------------------------------------------------------------------------------------------- */

@Composable
private fun UserTurnBlock(
    turn: ChatTurn,
    onCopy: () -> Unit,
    onDelete: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    onSelectBranch: ((String) -> Unit)?,
    bubbleMaxWidth: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val time = turn.timestampEpochMs?.let { localizedRelativeTime(it) }
    val shape = NiroShapeTokens.message(isUser = true, cutCorner = turn.endsAuthorRun)
    val description = if (time != null) {
        stringResource(R.string.niro_chat_your_message_dated, time)
    } else {
        stringResource(R.string.niro_chat_your_message)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.message.${turn.id}"),
        horizontalAlignment = Alignment.End,
    ) {
        TurnChrome(
            turn = turn,
            identity = if (turn.startsAuthorRun) {
                if (time != null) {
                    stringResource(R.string.niro_chat_you_dated, time)
                } else {
                    stringResource(R.string.niro_chat_you)
                }
            } else {
                null
            },
            onCopy = onCopy,
            onRegenerate = null,
            onDelete = onDelete,
            onEdit = onEdit,
            onFork = onFork,
            onRewind = onRewind,
            onSelectVersion = null,
            onSelectBranch = onSelectBranch,
        )

        Box(
            modifier = Modifier
                .widthIn(max = bubbleMaxWidth)
                .clip(shape)
                .background(MaterialTheme.colorScheme.primaryContainer, shape)
                .niroControlBorder(
                    shape = shape,
                    fill = MaterialTheme.colorScheme.primaryContainer,
                    adjacentFill = MaterialTheme.colorScheme.background,
                )
                .padding(horizontal = NiroSpacing.messagePaddingH, vertical = NiroSpacing.messagePaddingV)
                .semantics { contentDescription = description },
        ) {
            MarkdownText(
                text = turn.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

/**
 * The only per-turn chrome: one quiet line carrying author, time, version position and the actions.
 *
 * Collapsed it is a single 19dp text line; author, model, time and "Actions" all stay readable. Touch
 * or keyboard focus expands it to the full 48dp row with the version navigator and the action menu, so
 * nothing was removed, only deferred until asked for. The expansion is a state change, not a colour
 * change: the line also announces "collapsed"/"expanded" to TalkBack.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurnChrome(
    turn: ChatTurn,
    identity: String?,
    onCopy: () -> Unit,
    onRegenerate: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    onSelectVersion: ((String) -> Unit)?,
    onSelectBranch: ((String) -> Unit)?,
) {
    var pinned by remember(turn.id) { mutableStateOf(false) }
    var focused by remember(turn.id) { mutableStateOf(false) }
    val expanded = pinned || focused
    val showsVersions = turn.hasVersionNavigation && onSelectVersion != null
    val showsBranches = turn.role == ChatRole.USER && turn.hasBranchNavigation && onSelectBranch != null
    val fallbackMessageLabel = stringResource(R.string.niro_chat_message_fallback)
    val label = buildString {
        append(identity ?: fallbackMessageLabel)
        if (showsVersions) append(" · ${turn.activeVersionIndex + 1}/${turn.versionCount}")
        if (showsBranches) append(" · ${turn.branchIndex + 1}/${turn.branchCount}")
    }
    val hideActionsDesc = stringResource(R.string.niro_chat_hide_actions, label)
    val showActionsDesc = stringResource(R.string.niro_chat_show_actions, label)
    val expandedState = stringResource(R.string.niro_nav_expanded)
    val collapsedState = stringResource(R.string.niro_nav_collapsed)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .padding(top = NiroSpacing.xs)
            .animateContentSize(animationSpec = NiroMotion.sizeSpring())
            .clip(NiroShapeTokens.field)
            .niroFocusRing(NiroShapeTokens.field)
            // Observes the focus target that clickable installs; placed before it on purpose.
            .onFocusChanged { focused = it.hasFocus }
            .clickable(role = Role.Button) { pinned = !pinned }
            .semantics {
                contentDescription = if (expanded) hideActionsDesc else showActionsDesc
                stateDescription = if (expanded) expandedState else collapsedState
            }
            .testTag("chat.chrome.${turn.id}"),
        verticalArrangement = Arrangement.Center,
    ) {
        if (expanded) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = NiroSpacing.sm),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showsVersions && onSelectVersion != null) {
                        VersionNavigator(turn = turn, onSelectVersion = onSelectVersion)
                    }
                    if (showsBranches && onSelectBranch != null) {
                        BranchNavigator(turn = turn, onSelectBranch = onSelectBranch)
                    }
                    TurnActions(
                        turn = turn,
                        onCopy = onCopy,
                        onRegenerate = onRegenerate,
                        onDelete = onDelete,
                        onEdit = onEdit,
                        onFork = onFork,
                        onRewind = onRewind,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.niro_chat_actions),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/* --------------------------------------------------------------------------------------------- */
/* assistant                                                                                      */
/* --------------------------------------------------------------------------------------------- */

@Composable
private fun AssistantTurnBlock(
    turn: ChatTurn,
    onCopy: () -> Unit,
    modelLabel: String?,
    onRegenerate: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
    onSelectVersion: ((String) -> Unit)?,
    artifacts: List<Artifact>,
    onArtifactOpen: (Artifact) -> Unit,
    onArtifactSave: (Artifact) -> Unit,
    onArtifactShare: (Artifact) -> Unit,
    onArtifactOpenExternally: (Artifact) -> Unit,
    modifier: Modifier = Modifier,
) {
    val time = turn.timestampEpochMs?.let { localizedRelativeTime(it) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat.message.${turn.id}"),
    ) {
        // One crossfade keyed on the *message id* rather than on the text: switching answer versions
        // fades, while streaming deltas append into a stable layout (no per-token animation, no
        // re-measure storm). See design/CHAT_MOTION_SPEC.md.
        androidx.compose.runtime.key(turn.id) {
            Column(modifier = Modifier.fillMaxWidth()) {
                val reasoning = turn.reasoning
                if (reasoning != null) {
                    ThinkingBlock(
                        reasoning = reasoning,
                        streaming = turn.streaming,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = NiroSpacing.xs, bottom = NiroSpacing.sm)
                            .testTag("chat.thinking.${turn.id}"),
                    )
                }

                when {
                    turn.isEmptyAnswer -> EmptyAnswerNotice(onRetry = onRegenerate)
                    turn.role == ChatRole.TOOL -> Text(
                        text = turn.text.ifEmpty { stringResource(R.string.niro_tool_card_no_output) },
                        style = NiroTypography.toolOutput,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> MarkdownText(
                        text = turn.text,
                        style = NiroTypography.message,
                        color = MaterialTheme.colorScheme.onSurface,
                        onCopyCode = onCopyCode,
                    )
                }

                if (turn.streaming) {
                    StreamingFooter(hasText = turn.text.isNotBlank())
                }
            }
        }

        if (!turn.streaming && artifacts.isNotEmpty()) {
            ArtifactStrip(
                artifacts = artifacts,
                onOpen = onArtifactOpen,
                onSave = onArtifactSave,
                onShare = onArtifactShare,
                onOpenExternally = onArtifactOpenExternally,
                modifier = Modifier.padding(top = NiroSpacing.sm),
            )
        }

        if (!turn.streaming) {
            // Failed/stopped must read as words plus an icon, never as a colour cue (or silence).
            TurnOutcomeNotice(outcome = turn.outcome)
            val authorName = turn.role.displayNameOf()
            AssistantInlineActionBar(
                turn = turn,
                identity = buildString {
                    append(authorName)
                    if (!modelLabel.isNullOrBlank()) append(" · ").append(modelLabel)
                    if (time != null) append(" · ").append(time)
                },
                onCopy = onCopy,
                onRegenerate = if (turn.isEmptyAnswer) null else onRegenerate,
                onDelete = onDelete,
                onFork = onFork,
                onRewind = onRewind,
                onSelectVersion = onSelectVersion,
            )
        }
    }
}

@Composable
private fun ChatRole.displayNameOf(): String = when (this) {
    ChatRole.USER -> stringResource(R.string.niro_chat_you)
    ChatRole.ASSISTANT -> stringResource(R.string.niro_chat_niro)
    ChatRole.TOOL -> stringResource(R.string.niro_chat_tool)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantInlineActionBar(
    turn: ChatTurn,
    identity: String,
    onCopy: () -> Unit,
    onRegenerate: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    onSelectVersion: ((String) -> Unit)?,
) {
    val haptic = rememberNiroHaptics()
    var copied by remember(turn.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(NiroMotion.copyFeedbackMs)
            copied = false
        }
    }
    val showsVersions = turn.hasVersionNavigation && onSelectVersion != null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NiroSpacing.xs)
            .testTag("chat.chrome.${turn.id}"),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = identity,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = NiroSpacing.sm),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showsVersions && onSelectVersion != null) {
                    VersionNavigator(turn = turn, onSelectVersion = onSelectVersion)
                }
                val copyDesc = stringResource(if (copied) R.string.niro_chat_copied_inline else R.string.niro_common_copy)
                IconButton(
                    onClick = {
                        haptic(NiroHapticKind.CONFIRM)
                        copied = true
                        onCopy()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = NiroSpacing.minTouchTarget, minHeight = NiroSpacing.minTouchTarget)
                        .niroPressScale()
                        .niroFocusRing(CircleShape)
                        .then(if (copied) Modifier.niroLiveRegion() else Modifier)
                        .semantics { contentDescription = copyDesc }
                        .testTag("chat.copy.${turn.id}"),
                ) {
                    AnimatedContent(
                        targetState = copied,
                        transitionSpec = {
                            (fadeIn(NiroMotion.effectsQuick()) + scaleIn(animationSpec = NiroMotion.spatialFast())) togetherWith
                                (fadeOut(NiroMotion.effectsQuick()) + scaleOut(animationSpec = NiroMotion.spatialFast()))
                        },
                        label = "answerCopyIcon",
                    ) { isCopied ->
                        Icon(
                            imageVector = if (isCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = if (isCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                        )
                    }
                }
                if (onRegenerate != null) {
                    NiroIconButton(
                        icon = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.niro_chat_regenerate),
                        onClick = {
                            haptic(NiroHapticKind.MODE_SWITCH)
                            onRegenerate()
                        },
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = NiroSpacing.inlineActionSize,
                        modifier = Modifier.testTag("chat.regenerate.${turn.id}"),
                    )
                }
                TurnActions(
                    turn = turn,
                    onCopy = null,
                    onRegenerate = null,
                    onDelete = onDelete,
                    onEdit = null,
                    onFork = onFork,
                    onRewind = onRewind,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun TurnActions(
    turn: ChatTurn,
    onCopy: (() -> Unit)?,
    onRegenerate: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    tint: Color,
) {
    if (onCopy == null && onEdit == null && onRegenerate == null && onFork == null && onRewind == null && onDelete == null) {
        return
    }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        NiroIconButton(
            icon = Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.niro_chat_message_actions),
            onClick = { menuOpen = true },
            contentColor = tint,
            size = NiroSpacing.inlineActionSize,
            modifier = Modifier.testTag("chat.actions.${turn.id}"),
        )
        NiroDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            onCopy?.let { action ->
                NiroMenuItem(
                    text = stringResource(R.string.niro_common_copy),
                    onClick = { menuOpen = false; action() },
                    leadingIcon = Icons.Filled.ContentCopy,
                )
            }
            onEdit?.let { action ->
                NiroMenuItem(
                    text = stringResource(R.string.niro_common_edit),
                    onClick = { menuOpen = false; action() },
                    leadingIcon = Icons.Filled.Edit,
                )
            }
            onRegenerate?.let { action ->
                NiroMenuItem(
                    text = stringResource(R.string.niro_chat_regenerate),
                    onClick = { menuOpen = false; action() },
                    leadingIcon = Icons.Filled.Refresh,
                )
            }
            onFork?.let { action ->
                NiroMenuItem(
                    text = stringResource(R.string.niro_chat_fork_here),
                    onClick = { menuOpen = false; action() },
                    leadingIcon = Icons.Filled.CallSplit,
                    supporting = stringResource(R.string.niro_chat_fork_supporting),
                    modifier = Modifier.testTag("chat.fork.${turn.id}"),
                )
            }
            onRewind?.let { action ->
                NiroMenuItem(
                    text = stringResource(R.string.niro_chat_rewind_here),
                    onClick = { menuOpen = false; action() },
                    leadingIcon = Icons.Filled.Undo,
                    supporting = stringResource(R.string.niro_chat_rewind_supporting),
                    destructive = true,
                    modifier = Modifier.testTag("chat.rewind.${turn.id}"),
                )
            }
            onDelete?.let { action ->
                NiroMenuItem(
                    text = stringResource(R.string.niro_chat_delete),
                    onClick = { menuOpen = false; action() },
                    leadingIcon = Icons.Filled.Delete,
                    destructive = true,
                )
            }
        }
    }
}

/** Streaming activity: dots + label. Text is appended, never faded in (that would fight reading). */
@Composable
private fun StreamingFooter(hasText: Boolean) {
    Box(modifier = Modifier.padding(top = if (hasText) NiroSpacing.sm else NiroSpacing.none)) {
        Row(
            modifier = Modifier
                .clip(NiroShapeTokens.pill)
                .background(MaterialTheme.colorScheme.surfaceContainerLow, NiroShapeTokens.pill)
                .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
                .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NiroStreamingIndicator(label = stringResource(R.string.niro_chat_generating_reply))
            Spacer(Modifier.width(NiroSpacing.sm))
            Text(
                text = stringResource(R.string.niro_chat_generating),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/**
 * "‹ 2 / 3 ›", the answer-version control, attached to the turn it governs.
 *
 * Chrome-free on purpose: the navigator is a footnote of the answer, not a floating capsule, so it
 * inherits the answer's left edge and the quiet secondary text colour and carries no container. The
 * count itself is the picker; the chevrons are the fast path between neighbours.
 *
 * Sibling answers stay in the database and are *readable* here, but the transcript renders exactly one
 * of them, a regenerated turn must never stack bubbles (FIX_REPORT_CHAT_DUPLICATION rule 2/7).
 */
@Composable
private fun VersionNavigator(
    turn: ChatTurn,
    onSelectVersion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickerOpen by remember { mutableStateOf(false) }
    val index = turn.activeVersionIndex
    val count = turn.versionCount
    val atOldest = index <= 0
    val atNewest = index >= count - 1
    val position = stringResource(if (atNewest) R.string.niro_chat_version_latest else R.string.niro_chat_version_earlier)
    val versionDesc = stringResource(R.string.niro_chat_version_desc, index + 1, count, position)

    Row(
        modifier = modifier.testTag("chat.versions.${turn.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NiroIconButton(
            icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = stringResource(R.string.niro_chat_version_prev),
            onClick = { turn.versionIds.getOrNull(index - 1)?.let(onSelectVersion) },
            enabled = !atOldest,
            container = false,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            size = NiroSpacing.inlineActionSize,
        )
        Text(
            text = "${index + 1} / $count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(NiroShapeTokens.chip)
                .niroFocusRing(NiroShapeTokens.chip)
                .clickable(role = Role.Button) { pickerOpen = true }
                .defaultMinSize(minWidth = NiroSpacing.minTouchTarget, minHeight = NiroSpacing.minTouchTarget)
                .wrapContentSize(Alignment.Center)
                .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs)
                .testTag("chat.versions.picker.${turn.id}")
                .semantics {
                    contentDescription = versionDesc
                },
        )
        NiroIconButton(
            icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = stringResource(R.string.niro_chat_version_next),
            onClick = { turn.versionIds.getOrNull(index + 1)?.let(onSelectVersion) },
            enabled = !atNewest,
            container = false,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            size = NiroSpacing.inlineActionSize,
        )
        NiroDropdownMenu(expanded = pickerOpen, onDismissRequest = { pickerOpen = false }) {
            turn.answerVersions.forEachIndexed { versionIndex, version ->
                val preview = remember(version.id, version.text) { versionPreview(version.text) }
                val title = if (versionIndex == count - 1) {
                    stringResource(R.string.niro_chat_version_item_latest, versionIndex + 1)
                } else {
                    stringResource(R.string.niro_chat_version_item, versionIndex + 1)
                }
                NiroMenuItem(
                    text = title,
                    supporting = preview.ifEmpty { null },
                    leadingIcon = if (versionIndex == index) Icons.Filled.Check else null,
                    onClick = {
                        pickerOpen = false
                        onSelectVersion(version.id)
                    },
                )
            }
        }
    }
}

/**
 * "‹ 1 / 2 ›" for a question the user rewrote.
 *
 * A branch has no cheaper preview than its own text, and the transcript already shows the active
 * one, so this is the fast path between neighbouring rewrites instead of a picker listing ids.
 */
@Composable
private fun BranchNavigator(
    turn: ChatTurn,
    onSelectBranch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val index = turn.branchIndex
    val count = turn.branchCount
    val branchDesc = stringResource(R.string.niro_chat_branch_desc, index + 1, count)
    Row(
        modifier = modifier.testTag("chat.branches.${turn.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NiroIconButton(
            icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = stringResource(R.string.niro_chat_branch_prev),
            onClick = { turn.branchIds.getOrNull(index - 1)?.let(onSelectBranch) },
            enabled = index > 0,
            container = false,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            size = NiroSpacing.inlineActionSize,
        )
        Text(
            text = "${index + 1} / $count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .defaultMinSize(minWidth = NiroSpacing.minTouchTarget, minHeight = NiroSpacing.minTouchTarget)
                .wrapContentSize(Alignment.Center)
                .testTag("chat.branches.label.${turn.id}")
                .semantics { contentDescription = branchDesc },
        )
        NiroIconButton(
            icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = stringResource(R.string.niro_chat_branch_next),
            onClick = { turn.branchIds.getOrNull(index + 1)?.let(onSelectBranch) },
            enabled = index < count - 1,
            container = false,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            size = NiroSpacing.inlineActionSize,
        )
    }
}

internal fun versionPreview(text: String, limit: Int = 60): String {    val line = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
    return if (line.length <= limit) line else line.take(limit - 1).trimEnd() + "…"
}

/* --------------------------------------------------------------------------------------------- */
/* reasoning, tools, errors                                                                        */
/* --------------------------------------------------------------------------------------------- */

/**
 * Editorial reasoning/thinking disclosure accordion. Expanded with live elapsed timer + gentle
 * shimmer while actively thinking, smoothly collapsing once the answer arrives.
 */
@Composable
fun ThinkingBlock(
    reasoning: String,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
    durationMillis: Long? = null,
    initiallyExpanded: Boolean? = null,
) {
    var manuallyExpanded by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(streaming) {
        if (streaming) {
            elapsedSeconds = 0
            while (true) {
                delay(1000L)
                elapsedSeconds++
            }
        }
    }
    val expanded = manuallyExpanded ?: initiallyExpanded ?: streaming
    val targetRotation = if (expanded) 180f else 0f
    val rotation by animateFloatAsState(
        targetValue = targetRotation,
        animationSpec = NiroMotion.spatialFast(),
        label = "thinkingChevron",
    )
    val effectiveRotation = if (NiroMotion.reduceMotion) targetRotation else rotation
    val shape = NiroShapeTokens.field
    val thinkingHeader = when {
        streaming && elapsedSeconds > 0 -> stringResource(R.string.niro_chat_thinking_elapsed, elapsedSeconds)
        streaming -> stringResource(R.string.niro_chat_thinking)
        durationMillis != null -> "${stringResource(R.string.niro_chat_thought_process)} · ${localizedDuration(durationMillis)}"
        elapsedSeconds > 0 -> stringResource(R.string.niro_chat_thought_elapsed, elapsedSeconds)
        else -> stringResource(R.string.niro_chat_thought_process)
    }
    val expandedState = stringResource(R.string.niro_nav_expanded)
    val collapsedState = stringResource(R.string.niro_nav_collapsed)

    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .animateContentSize(animationSpec = NiroMotion.sizeSpring()),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = FlagshipSpacing.thinkingHeaderMinHeight)
                .niroTonalShimmer(active = streaming, shape = shape)
                .niroFocusRing(shape)
                .clickable(role = Role.Button) { manuallyExpanded = !expanded }
                .semantics { stateDescription = if (expanded) expandedState else collapsedState }
                .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Filled.Lightbulb,
                contentDescription = null,
                tint = if (streaming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(NiroSpacing.lg),
            )
            Spacer(Modifier.width(NiroSpacing.sm))
            Text(
                text = thinkingHeader,
                style = MaterialTheme.typography.labelMedium,
                color = if (streaming) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Filled.ExpandMore,
                contentDescription = stringResource(
                    if (expanded) R.string.niro_chat_collapse_reasoning else R.string.niro_chat_expand_reasoning,
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(NiroSpacing.supportingGlyph)
                    .graphicsLayer { rotationZ = effectiveRotation },
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(NiroMotion.effectsQuick()),
            exit = fadeOut(NiroMotion.effectsQuick()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(
                        start = NiroSpacing.md,
                        end = NiroSpacing.md,
                        bottom = NiroSpacing.md,
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .width(FlagshipSpacing.thinkingAccentBarWidth)
                        .fillMaxHeight()
                        .clip(NiroShapeTokens.pill)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = FlagshipAlpha.thinkingRail)),
                )
                Spacer(Modifier.width(NiroSpacing.sm))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(max = FlagshipSpacing.thinkingMaxHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            text = reasoning,
                            style = NiroTypography.thinking,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

enum class ToolCallState { REQUESTED, RUNNING, COMPLETED, FAILED }

/**
 * Tool-call presentation. Only reachable when tool data actually exists, the app has none today, so
 * this never fabricates activity; it exists so the shape is agreed before the data arrives.
 */
@Composable
fun ToolCallBlock(
    toolName: String,
    argumentsJson: String,
    modifier: Modifier = Modifier,
    state: ToolCallState = ToolCallState.REQUESTED,
    result: String? = null,
) {
    val shape = NiroShapeTokens.field
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(NiroSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = toolName,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            NiroBadge(
                text = stringResource(
                    when (state) {
                        ToolCallState.REQUESTED -> R.string.niro_chat_tool_requested
                        ToolCallState.RUNNING -> R.string.niro_chat_tool_running
                        ToolCallState.COMPLETED -> R.string.niro_chat_tool_done
                        ToolCallState.FAILED -> R.string.niro_chat_tool_failed
                    },
                ),
                containerColor = if (state == ToolCallState.FAILED) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                contentColor = if (state == ToolCallState.FAILED) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
            )
        }
        Spacer(Modifier.height(NiroSpacing.sm))
        Text(
            text = argumentsJson,
            style = NiroTypography.toolOutput,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (result != null) {
            Spacer(Modifier.height(NiroSpacing.sm))
            Text(
                text = result,
                style = NiroTypography.toolOutput,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Shown instead of a blank assistant block: a silent blank is indistinguishable from a bug. */
@Composable
fun EmptyAnswerNotice(modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .niroLiveRegion()
            .clip(NiroShapeTokens.field)
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(start = NiroSpacing.md, end = NiroSpacing.xs, top = NiroSpacing.sm, bottom = NiroSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(NiroSpacing.supportingGlyph),
        )
        Text(
            text = stringResource(R.string.niro_chat_empty_answer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
        )
        // Inline retry: an empty answer is a recoverable state, not a dead end.
        onRetry?.let { action ->
            NiroTextButton(
                text = stringResource(R.string.niro_common_retry),
                onClick = action,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.testTag("chat.retry"),
            )
        }
    }
}

/**
 * Says how a Run ended.
 *
 * A cancelled Run deliberately keeps its partial answer, and a failed one may have streamed text
 * before it died. Without this line the transcript presents both as a finished answer, which is the
 * single most dishonest thing a chat UI can do.
 */
@Composable
private fun TurnOutcomeNotice(outcome: com.niro.chat.ui.chat.TurnOutcome, modifier: Modifier = Modifier) {
    val failed = outcome == com.niro.chat.ui.chat.TurnOutcome.FAILED
    val stopped = outcome == com.niro.chat.ui.chat.TurnOutcome.STOPPED
    if (!failed && !stopped) return
    val tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val outcomeDesc = stringResource(
        if (failed) R.string.niro_chat_outcome_failed_desc else R.string.niro_chat_outcome_stopped_desc,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = NiroSpacing.xs)
            .niroLiveRegion()
            .semantics(mergeDescendants = true) { contentDescription = outcomeDesc },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (failed) Icons.Filled.ReportProblem else Icons.Filled.StopCircle,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(NiroSpacing.lg),
        )
        Text(
            text = stringResource(if (failed) R.string.niro_chat_outcome_failed else R.string.niro_chat_outcome_stopped),
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            modifier = Modifier.padding(start = NiroSpacing.xs),
        )
    }
}