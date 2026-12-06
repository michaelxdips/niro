package com.niro.chat.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.niro.chat.R
import com.niro.chat.data.usage.ModelPricing
import com.niro.chat.data.usage.UsageSnapshot
import com.niro.chat.ui.components.AttachmentSheet
import com.niro.chat.ui.components.NiroMonogramIcon
import com.niro.chat.ui.components.toDisplayModel
import com.niro.chat.ui.components.ComposerBar
import com.niro.chat.ui.components.FloatingToolbar
import com.niro.chat.ui.components.MessageBlock
import com.niro.chat.ui.components.NiroBottomSheet
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroHapticKind
import com.niro.chat.ui.components.NiroPill
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroStatusDot
import com.niro.chat.ui.components.niroEdgeScrim
import com.niro.chat.ui.components.niroPressScale
import com.niro.chat.ui.components.niroTonalShimmer
import com.niro.chat.ui.components.rememberNiroHaptics
import com.niro.chat.ui.modes.ThinkingEffortSheet
import com.niro.chat.ui.modes.localizedLabel
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.shell.LocalNiroRailOffersSettings
import com.niro.chat.ui.preview.Wave8Preview
import com.niro.chat.ui.preview.Wave8PreviewTheme
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroHairline
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Premium chat presentation. Wired by the composition root; it owns no data source, every datum and
 * every action arrives as a parameter (design/INTEGRATION_REQUESTS.md #1).
 *
 * **Layout ownership** (the part that used to be wrong):
 * - `Scaffold(bottomBar = ComposerBar)` is the *single* owner of the bottom insets on this route. The
 *   bar applies `navigationBars ∪ ime` once (union = the larger of the two, never the sum), so the
 *   keyboard reaches the composer exactly once, and the Scaffold reports the resulting chrome height
 *   back to the content lambda as `innerPadding`.
 * - The transcript viewport reserves that reported height and the measured header height. It clips
 *   at the chrome boundaries instead of painting text through toolbar/status-bar controls. Content
 *   padding contains reading rhythm only; system/IME padding has one owner.
 * - Content is bottom-anchored (`Arrangement.spacedBy(gap, Alignment.Bottom)`): a short conversation
 *   rests on the composer instead of floating in the middle of the screen above a void.
 * - Transcript, floating toolbar and composer share one reading column ([NiroSpacing.contentMaxWidth]),
 *   so wide windows get one grid instead of three stretched ones (`skills/adaptive`).
 */
@Composable
fun ChatSurface(
    messages: List<com.niro.data.database.MessageEntity>,
    overlay: com.niro.core.presentation.StreamingOverlay?,
    activeModelLabel: String,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onNewChat: () -> Unit,
    onSend: (String, List<com.niro.chat.data.attachment.StagedAttachment>) -> Unit,
    onStop: () -> Unit,
    onRegenerate: (String) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onOpenModelSelector: () -> Unit,
    errorText: String? = null,
    onErrorShown: () -> Unit = {},
    /**
     * Answer-version state (design/CHAT_UI_REDESIGN.md §5). `versionSelection[parentMessageId]` is the
     * assistant message id the user chose to read; when absent the newest answer is active. Owned by
     * the caller (domain half); the presentation only reads it and reports choices back.
     */
    versionSelection: Map<String, String> = emptyMap(),
    onSelectVersion: (parentMessageId: String, messageId: String) -> Unit = { _, _ -> },
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    sendState: com.niro.core.presentation.SendState = com.niro.core.presentation.SendState(),
    /** Non-null while a tool round is executing, for example "Running file_read". */
    toolActivity: String? = null,
    /** Changes only when the engine admitted a submission and the composer may clear its draft. */
    draftClearToken: Long? = null,
    /** Persisted tool calls of this conversation, keyed by the assistant message id they belong to. */
    toolCallsByMessage: Map<String, List<com.niro.data.database.ToolCallEntity>> = emptyMap(),
    /** Deliverables per assistant message, projected by the caller; empty turns render nothing. */
    artifactsByMessage: Map<String, List<com.niro.chat.data.artifact.Artifact>> = emptyMap(),
    /** Sources an answer cited, per assistant message. Empty when the turn did not search. */
    citationsByMessage: Map<String, List<com.niro.core.model.Citation>> = emptyMap(),
    onOpenArtifact: (com.niro.chat.data.artifact.Artifact) -> Unit = {},
    onSaveArtifact: (com.niro.chat.data.artifact.Artifact) -> Unit = {},
    onShareArtifact: (com.niro.chat.data.artifact.Artifact) -> Unit = {},
    onOpenArtifactExternally: (com.niro.chat.data.artifact.Artifact) -> Unit = {},
    onOpenCitation: (com.niro.core.model.Citation) -> Unit = {},
    /** Continue a turn parked by a spent iteration budget; the only way it resumes. */
    onContinue: () -> Unit = {},
    /** The question the clarify tool is parked on, if any. */
    clarification: com.niro.core.contracts.PendingClarification? = null,
    onClarificationAnswer: (com.niro.core.contracts.ClarificationAnswer) -> Unit = {},
    onClarificationDismiss: () -> Unit = {},
    /** Fast / Thinking / Research / Agent plus the thinking effort. */
    modeSelection: com.niro.chat.data.modes.ModeSelection = com.niro.chat.data.modes.ModeSelection(),
    onModeChange: (com.niro.chat.data.modes.ComposerMode) -> Unit = {},
    onEffortChange: (com.niro.chat.data.modes.ThinkingEffort) -> Unit = {},
    /** Token counts as the provider reported them; null until a run has reported usage. */
    usage: com.niro.chat.data.usage.UsageSnapshot? = null,
    pricing: com.niro.chat.data.usage.ModelPricing? = null,
    /** Compaction that shaped the last request; null when the context fit its window. */
    compactCapsule: com.niro.tool.builtin.CompactCapsule? = null,
    /** A retrieval downgrade to state in words, or null when the retrieval was hybrid or absent. */
    contextNote: String? = null,
    /** Why the last turn used the model it used; null when routing kept the selection. */
    routingReason: String? = null,
    /** Depth-1 subagent runs of this conversation, oldest first. */
    subagentCards: List<com.niro.tool.builtin.SubagentCard> = emptyList(),
    /** The branch the transcript resolves; null means "show every row". */
    selectedBranchId: String? = null,
    /** The only user message the canonical edit may rewrite. */
    latestUserMessageId: String? = null,
    /**
     * Branch actions arrive as nullable callbacks on purpose: a control whose action is not wired is
     * not rendered at all, so the transcript can never offer an Edit, Fork or Rewind that does
     * nothing.
     */
    onEditMessage: ((messageId: String, newText: String) -> Unit)? = null,
    onSelectBranch: ((messageId: String) -> Unit)? = null,
    onForkFromMessage: ((messageId: String) -> Unit)? = null,
    onRewindToMessage: ((messageId: String) -> Unit)? = null,
    /** Latest assistant text, so the hands-free voice mode can read the answer aloud. */
    latestAnswer: String? = null,
    /** Null hides the matching slash command row instead of showing an action nobody can perform. */
    onOpenPromptTemplates: (() -> Unit)? = null,
    onOpenPersonas: (() -> Unit)? = null,
    /** Compare two models side by side. Null hides the toolbar entry. */
    onOpenCompare: (() -> Unit)? = null,
    onOpenCanvas: (() -> Unit)? = null,
    onOpenThemeStudio: (() -> Unit)? = null,
    isExpandedShell: Boolean = false,
    draftText: String? = null,
    onDraftTextChange: ((String) -> Unit)? = null,
    stagedAttachments: List<com.niro.chat.data.attachment.StagedAttachment>? = null,
    draftPromptAdditions: List<com.niro.chat.data.attachment.StagedAttachment>? = null,
    onAddStagedAttachments: ((attachments: List<com.niro.chat.data.attachment.StagedAttachment>) -> Unit)? = null,
    onRemoveStagedAttachment: ((attachment: com.niro.chat.data.attachment.StagedAttachment) -> Unit)? = null,
    onConsumeDraftPromptAdditions: (() -> Unit)? = null,
    draftOwnerKey: String? = null,
    onAddStagedAttachmentsForOwner: ((ownerKey: String?, attachments: List<com.niro.chat.data.attachment.StagedAttachment>) -> Unit)? = null,
    onApplyDraftPromptAdditions: ((ownerKey: String) -> Unit)? = null,
    attachmentsOwner: androidx.lifecycle.ViewModelStoreOwner? = null,
) {
    val timeline = remember(messages, overlay, versionSelection, selectedBranchId) {
        buildChatTimeline(messages, overlay, versionSelection, selectedBranchId)
    }
    val streaming = com.niro.chat.ui.components.composerBusy(sendState, overlay != null)
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Resolved once here and passed down: lazy items must not query CompositionLocals or run
    // subcomposing layout (skills/jetpack-compose-performance: lazy-layouts §6, layouts §2).
    val configuration = LocalConfiguration.current
    val layoutDirection = LocalLayoutDirection.current
    val reduceMotion = NiroMotion.reduceMotion
    val insets = WindowInsets.safeDrawing
    val safeTop = insets.only(WindowInsetsSides.Top).asPaddingValues().calculateTopPadding()
    val safeSides = insets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    // One reading column: the transcript, the floating toolbar and the composer all sit on it.
    val columnWidth = minOf(configuration.screenWidthDp.dp, NiroSpacing.contentMaxWidth)
    val userBubbleMaxWidth =
        (columnWidth - NiroSpacing.screenMarginChat * 2) * NiroSpacing.userBubbleMaxWidthFraction

    var localTextDraft by rememberSaveable(stateSaver = ComposerTextDraft.Saver) { mutableStateOf(ComposerTextDraft()) }
    LaunchedEffect(draftClearToken) {
        if (draftText == null) {
            localTextDraft = localTextDraft.acknowledge(draftClearToken)
        }
    }
    val draft = draftText ?: localTextDraft.text
    val updateDraft: (String) -> Unit = onDraftTextChange ?: { localTextDraft = localTextDraft.copy(text = it) }
    val density = LocalDensity.current
    val imeOpen = WindowInsets.ime.getBottom(density) > 0
    val hasRail = LocalNiroHasNavigationRail.current
    val railOffersSettings = LocalNiroRailOffersSettings.current
    var headerHeight by remember { mutableStateOf(NiroSpacing.transcriptTopPad + safeTop) }
    var compactChrome by remember { mutableStateOf(false) }
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var showAttachments by remember { mutableStateOf(false) }
    var quickModelSheetOpen by rememberSaveable { mutableStateOf(false) }
    var effortSheetOpen by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ChatTurn?>(null) }
    // The editor and the rewind confirmation are surfaces of this screen; the store call happens in
    // the caller, and only after the user has seen what the action will change.
    var pendingEdit by rememberSaveable(stateSaver = MessageEditDraft.Saver) { mutableStateOf<MessageEditDraft?>(null) }
    var pendingRewind by remember { mutableStateOf<ChatTurn?>(null) }
    var flash by remember { mutableStateOf<String?>(null) }
    val noModelLabel = stringResource(R.string.niro_error_no_model)
    val hasActiveModel = activeModelLabel.isNotBlank() && activeModelLabel != noModelLabel
    val haptics = rememberNiroHaptics()

    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    /**
     * The user's intent, not the momentary scroll position. Growth of the content, the composer and the
     * keyboard all make the list scrollable again, and "scrollable" must not be read as "the reader left
     * the end", that was how a streaming answer used to stop following and leave a message hidden.
     */
    var followBottom by remember { mutableStateOf(true) }
    // Read live layout, not a stale timeline captured when an effect first launched.
    suspend fun settleToEnd(animated: Boolean) {
        val last = listState.layoutInfo.totalItemsCount - 1
        if (last < 0) return
        if (animated && !reduceMotion) {
            listState.animateScrollToItem(last, scrollOffset = Int.MAX_VALUE)
        } else {
            listState.scrollToItem(last, scrollOffset = Int.MAX_VALUE)
        }
    }

    LaunchedEffect(isDragged) {
        if (isDragged) followBottom = false
    }
    LaunchedEffect(listState) {
        snapshotFlow { !listState.isScrollInProgress && !listState.canScrollForward }
            .collect { if (it) followBottom = true }
    }
    // Coalesce content/IME/composer measurement into one frame; never restart an animation per token.
    LaunchedEffect(listState) {
        snapshotFlow {
            val layout = listState.layoutInfo
            listOf(layout.totalItemsCount, layout.visibleItemsInfo.lastOrNull()?.size ?: 0,
                layout.afterContentPadding, layout.viewportSize.height)
        }.collect {
            withFrameNanos { }
            if (followBottom && !isDragged && !listState.isScrollInProgress) settleToEnd(animated = false)
        }
    }

    // Send/save failures from the chat engine surface as the same transient banner as copy feedback,
    // so an error can never be silently swallowed by the UI.
    LaunchedEffect(errorText) {
        if (errorText != null) {
            flash = errorText
            onErrorShown()
        }
    }

    LaunchedEffect(flash) {
        if (flash != null) {
            delay(1600)
            flash = null
        }
    }
    /** The one error state this surface can derive is rendered *inline* by the turn itself
     *  (`EmptyAnswerNotice` with its own Retry), a second floating banner for the same fact was
     *  removed: two surfaces saying one thing is noise, and the inline notice is where the eye is. */

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        // The composer bar owns every bottom inset and the transcript owns its own top/side padding, so
        // the Scaffold must add none of its own: two owners would apply every inset twice.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .niroEdgeScrim(
                        canvasColor = MaterialTheme.colorScheme.background,
                        topToBottom = false,
                    ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = NiroSpacing.contentMaxWidth)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ToolActivityChip(toolActivity)
                    com.niro.chat.ui.modes.TokenCostHud(
                        snapshot = usage,
                        pricing = pricing,
                        modifier = Modifier.padding(
                            horizontal = NiroSpacing.screenMarginChat,
                            vertical = NiroSpacing.xs,
                        ),
                    )
                    if (!compactChrome) {
                        com.niro.chat.ui.modes.ModeBar(
                            selection = modeSelection,
                            onModeChange = onModeChange,
                            onEffortChange = onEffortChange,
                            modifier = Modifier.padding(horizontal = NiroSpacing.screenMarginChat),
                        )
                    }
                    ComposerBar(
                        draft = draft,
                        onDraftChange = updateDraft,
                        streaming = streaming,
                        modelLabel = activeModelLabel,
                        onSend = { staged ->
                            if (draft.isNotBlank()) {
                                // The draft is not cleared here: the engine acknowledges the submission and
                                // `draftClearToken` clears it. A rejected send must keep the user's text.
                                // The chips ride along for the same reason: they are the user's, not ours.
                                onSend(draft, staged)
                            }
                        },
                        onStop = onStop,
                        onOpenModelSelector = onOpenModelSelector,
                        latestAnswer = latestAnswer,
                        onOpenPromptTemplates = onOpenPromptTemplates,
                        onOpenPersonas = onOpenPersonas,
                        onOpenAttachments = { showAttachments = true },
                        queuedCount = sendState.queuedCount,
                        onContinue = onContinue.takeIf { sendState.awaitingContinue },
                        draftClearToken = draftClearToken,
                        reservedTop = if (compactChrome) safeTop else headerHeight,
                        onCompactChange = { compactChrome = it },
                        showModelChipInComposer = false,
                        thinkingEffort = modeSelection.thinkingEffort,
                        onOpenEffortSheet = { effortSheetOpen = true },
                        stagedAttachments = stagedAttachments,
                        draftPromptAdditions = draftPromptAdditions,
                        onAddStagedAttachments = onAddStagedAttachments,
                        onRemoveStagedAttachment = onRemoveStagedAttachment,
                        onConsumeDraftPromptAdditions = onConsumeDraftPromptAdditions,
                        draftOwnerKey = draftOwnerKey,
                        onAddStagedAttachmentsForOwner = onAddStagedAttachmentsForOwner,
                        onApplyDraftPromptAdditions = onApplyDraftPromptAdditions,
                        attachmentsOwner = attachmentsOwner,
                        compactNavigation = {
                            if (!hasRail) {
                                com.niro.chat.ui.components.NiroIconButton(
                                    icon = Icons.Filled.Menu,
                                    contentDescription = stringResource(R.string.niro_nav_open_drawer),
                                    onClick = onOpenDrawer,
                                )
                            }
                            com.niro.chat.ui.components.NiroIconButton(
                                icon = Icons.Filled.Tune,
                                contentDescription = stringResource(R.string.niro_nav_change_model),
                                onClick = { quickModelSheetOpen = true },
                            )
                            com.niro.chat.ui.components.NiroIconButton(
                                icon = Icons.Filled.Psychology,
                                contentDescription = stringResource(
                                    R.string.niro_effort_pill_desc,
                                    modeSelection.thinkingEffort.localizedLabel(),
                                ),
                                onClick = { effortSheetOpen = true },
                            )
                        },
                    )
                }
            }
        },
    ) { innerPadding ->
        // The real chrome height, measured by the Scaffold, never a guess at the composer's size.
        val chromeHeight = innerPadding.calculateBottomPadding()
        // Geometry changes (the keyboard opening, the composer growing) must not slide the end of the
        // conversation under the chrome. A jump, not an animation: the layout is already moving and an
        // animation here would fight the IME's own transition frame by frame.
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = NiroSpacing.contentMaxWidth)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(top = if (compactChrome) safeTop else headerHeight, bottom = chromeHeight)
                    .consumeWindowInsets(innerPadding)
                    .testTag("chat.transcript"),
                contentPadding = PaddingValues(
                    start = NiroSpacing.screenMarginChat + safeSides.calculateStartPadding(layoutDirection),
                    end = NiroSpacing.screenMarginChat + safeSides.calculateEndPadding(layoutDirection),
                    top = if (compactChrome) NiroSpacing.xs else NiroSpacing.sm,
                    // Bottom of the list = top of the composer, so the last message always clears the
                    // chrome instead of disappearing under it when the keyboard opens.
                    bottom = if (compactChrome) NiroSpacing.xs else NiroSpacing.transcriptBottomPad,
                ),
                // Bottom-anchored: a conversation shorter than the viewport rests on the composer.
                verticalArrangement = Arrangement.spacedBy(
                    space = NiroSpacing.messageGapSameAuthor,
                    alignment = Alignment.Bottom,
                ),
            ) {
                // What shaped the request, what it retrieved, and which model it chose. Each row
                // exists only when it has something true to say, and each is tappable to read more.
                if (compactCapsule != null) {
                    item(key = "context.capsule") {
                        com.niro.chat.ui.components.CompactCapsuleRow(capsule = compactCapsule)
                    }
                }
                if (contextNote != null) {
                    item(key = "context.ragNote") {
                        com.niro.chat.ui.components.ContextNoteRow(note = contextNote)
                    }
                }
                if (routingReason != null) {
                    item(key = "context.routing") {
                        com.niro.chat.ui.components.RoutingReasonRow(reason = routingReason)
                    }
                }
                items(
                    items = timeline,
                    key = { it.id },
                    contentType = { turn -> turn.role },
                ) { turn ->
                    androidx.compose.foundation.layout.Column {
                    MessageBlock(
                        turn = turn,
                        modelLabel = activeModelLabel.takeIf { it.isNotBlank() },
                        userBubbleMaxWidth = userBubbleMaxWidth,
                        onCopy = {
                            clipboard.setText(AnnotatedString(turn.text))
                            flash = context.getString(R.string.niro_chat_copied)
                        },
                        onRegenerate = if (turn.canRegenerate) {
                            { onRegenerate(turn.id) }
                        } else {
                            null
                        },
                        onDelete = if (turn.canDelete) {
                            { pendingDelete = turn }
                        } else {
                            null
                        },
                        // Only the newest question can be rewritten, and only when the editor is
                        // wired: the service refuses everything else, so offering it would be a lie.
                        onEdit = if (
                            turn.role == ChatRole.USER &&
                            turn.id == latestUserMessageId &&
                            onEditMessage != null
                        ) {
                            { pendingEdit = MessageEditDraft(turn.id, turn.text) }
                        } else {
                            null
                        },
                        onFork = onForkFromMessage?.let { fork -> { fork(turn.id) } },
                        onRewind = onRewindToMessage?.let { _ -> { pendingRewind = turn } },
                        onSelectBranch = onSelectBranch,
                        onCopyCode = { flash = context.getString(R.string.niro_chat_code_copied) },
                        onSelectVersion = turn.parentId?.let { parent ->
                            { messageId: String -> onSelectVersion(parent, messageId) }
                        },
                        modifier = Modifier
                            // Entrance/placement animate once per message id, a stable key is why a
                            // streaming answer grows without replaying the animation per token.
                            .animateItem(
                                fadeInSpec = if (reduceMotion) null else tween(NiroMotion.quickMs),
                                placementSpec = if (reduceMotion) {
                                    null
                                } else {
                                    spring(stiffness = Spring.StiffnessMediumLow)
                                },
                                fadeOutSpec = if (reduceMotion) null else tween(NiroMotion.instantMs),
                            )
                            .padding(
                                top = if (turn.startsAuthorRun) {
                                    NiroSpacing.messageGapNewAuthor - NiroSpacing.messageGapSameAuthor
                                } else {
                                    NiroSpacing.none
                                },
                            ),
                    )
                    ToolCallCardsFor(
                        calls = toolCallsByMessage[turn.id].orEmpty(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            start = NiroSpacing.screenMarginChat,
                            end = NiroSpacing.screenMarginChat,
                        ),
                    )
                    // What the turn produced, then where it read it from: a card the user can open,
                    // and a source list they can check. Both render nothing when absent, so a plain
                    // answer is exactly as tall as it was before either existed.
                    com.niro.chat.ui.artifact.ArtifactStrip(
                        artifacts = artifactsByMessage[turn.id].orEmpty(),
                        onOpen = onOpenArtifact,
                        onSave = onSaveArtifact,
                        onShare = onShareArtifact,
                        onOpenExternally = onOpenArtifactExternally,
                        modifier = Modifier.padding(horizontal = NiroSpacing.screenMarginChat),
                    )
                    val citations = citationsByMessage[turn.id].orEmpty()
                    if (citations.isNotEmpty()) {
                        var sourcesOpen by remember(turn.id) { mutableStateOf(false) }
                        com.niro.chat.ui.components.CitationBar(
                            citations = citations,
                            expanded = sourcesOpen,
                            onExpandedChange = { sourcesOpen = it },
                            onCitationClick = onOpenCitation,
                            modifier = Modifier.padding(horizontal = NiroSpacing.screenMarginChat),
                        )
                    }
                    }
                }
                // A subagent belongs to the turn that delegated, so its card sits at the end of the
                // transcript with the evidence behind the summary it returned.
                items(count = subagentCards.size, key = { index -> "subagent:$index" }) { index ->
                    com.niro.chat.ui.components.SubagentCardView(card = subagentCards[index])
                }
            }

            // The empty state is a state of the *surface*, not a message: as a list item it would be
            // bottom-anchored with the transcript and sit on the composer.
            if (timeline.isEmpty() && !streaming && maxHeight - chromeHeight - headerHeight > NiroSpacing.emptyStateMinHeight) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(max = NiroSpacing.contentMaxWidth)
                        .fillMaxWidth()
                        .padding(
                            start = NiroSpacing.screenMarginChat + safeSides.calculateStartPadding(layoutDirection),
                            end = NiroSpacing.screenMarginChat + safeSides.calculateEndPadding(layoutDirection),
                            top = if (compactChrome) safeTop else headerHeight + NiroSpacing.sm,
                            bottom = chromeHeight + NiroSpacing.sm,
                        )
                        .testTag("chat.empty"),
                    contentAlignment = Alignment.Center,
                ) {
                    FlagshipEmptyCanvas(
                        onPickPrompt = { starterPrompt ->
                            haptics(NiroHapticKind.TICK)
                            updateDraft("$starterPrompt ")
                        },
                        showStarterCards = !imeOpen &&
                            (
                                this@BoxWithConstraints.maxWidth >= FlagshipSpacing.starterGridBreakpoint ||
                                    (this@BoxWithConstraints.maxHeight - chromeHeight - headerHeight) > NiroSpacing.emptyStateMinHeight
                                ),
                        useTwoColumns = LocalConfiguration.current.fontScale < 1.5f &&
                            this@BoxWithConstraints.maxWidth >= FlagshipSpacing.starterGridBreakpoint,
                    )
                }
            }

            // The clarify tool is parked until the user answers; the sheet is the only way forward.
            clarification?.let { request ->
                com.niro.chat.ui.components.ClarificationSheet(
                    request = request,
                    onAnswer = onClarificationAnswer,
                    onDismiss = onClarificationDismiss,
                )
            }

            if (!compactChrome) Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .niroEdgeScrim(
                        canvasColor = MaterialTheme.colorScheme.background,
                        topToBottom = true,
                    )
                    .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                FloatingToolbar(
                    onOpenDrawer = onOpenDrawer,
                    onNewChat = onNewChat,
                    onOpenSettings = onOpenSettings,
                    onOpenModelSelector = onOpenModelSelector,
                    onOpenCompare = onOpenCompare,
                    onOpenCanvas = onOpenCanvas,
                    modelLabel = activeModelLabel,
                    hasActiveModel = hasActiveModel,
                    scrolled = listState.canScrollBackward,
                    showDrawerButton = !isExpandedShell && !hasRail,
                    showNewChatButton = !isExpandedShell && !hasRail,
                    showSettingsInMenu = !hasRail || !railOffersSettings,
                    onOpenThemeStudio = if (hasRail && !railOffersSettings) onOpenThemeStudio else null,
                    onOpenQuickModelSheet = { quickModelSheetOpen = true },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = NiroSpacing.contentMaxWidth)
                        .fillMaxWidth()
                        .padding(horizontal = NiroSpacing.screenMarginChat, vertical = NiroSpacing.sm),
                )
            }

            // Transient chat chrome (copy feedback, jump-to-latest) floats just above the composer.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = NiroSpacing.contentMaxWidth)
                    .fillMaxWidth()
                    .padding(
                        start = safeSides.calculateStartPadding(layoutDirection),
                        end = safeSides.calculateEndPadding(layoutDirection),
                        bottom = chromeHeight + NiroSpacing.sm,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AnimatedVisibility(
                    visible = flash != null,
                    enter = fadeIn(NiroMotion.effectsQuick()) + scaleIn(
                        initialScale = FlagshipAlpha.navScalePop,
                        animationSpec = NiroMotion.spatialFast(),
                    ),
                    exit = fadeOut(NiroMotion.effectsQuick()) + scaleOut(
                        targetScale = FlagshipAlpha.navScalePop,
                        animationSpec = NiroMotion.spatialFast(),
                    ),
                ) {
                    NiroPill(
                        modifier = Modifier.padding(bottom = NiroSpacing.sm),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        border = false,
                    ) {
                        Text(
                            text = flash.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs),
                        )
                    }
                }

                AnimatedVisibility(
                    visible = !atBottom,
                    enter = fadeIn(NiroMotion.effectsQuick()) + scaleIn(
                        initialScale = FlagshipAlpha.navScalePop,
                        animationSpec = NiroMotion.spatialExpressive(),
                    ),
                    exit = fadeOut(NiroMotion.effectsQuick()) + scaleOut(
                        targetScale = FlagshipAlpha.navScalePop,
                        animationSpec = NiroMotion.spatialFast(),
                    ),
                ) {
                    val jumpDesc = stringResource(R.string.niro_chat_jump_latest_description)
                    NiroPill(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        border = false,
                        modifier = Modifier
                            .niroPressScale()
                            .niroControlBorder(
                                shape = NiroShapeTokens.pill,
                                fill = MaterialTheme.colorScheme.primaryContainer,
                                adjacentFill = MaterialTheme.colorScheme.background,
                            )
                            .clickable(role = Role.Button) {
                                haptics(NiroHapticKind.TICK)
                                followBottom = true
                                scope.launch { settleToEnd(animated = true) }
                            }
                            .heightIn(min = NiroSpacing.minTouchTarget)
                            .testTag("chat.jumpToLatest")
                            .semantics { contentDescription = jumpDesc },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ArrowDownward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(NiroSpacing.lg),
                        )
                        Spacer(Modifier.width(NiroSpacing.xs))
                        Text(
                            text = stringResource(R.string.niro_chat_jump_latest),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }

    if (quickModelSheetOpen) {
        QuickModelRunSheet(
            modelLabel = activeModelLabel,
            hasActiveModel = hasActiveModel,
            usage = usage,
            pricing = pricing,
            onManageModels = {
                quickModelSheetOpen = false
                onOpenModelSelector()
            },
            onDismissRequest = { quickModelSheetOpen = false },
        )
    }

    if (effortSheetOpen) {
        ThinkingEffortSheet(
            effort = modeSelection.thinkingEffort,
            onSelectEffort = onEffortChange,
            onDismissRequest = { effortSheetOpen = false },
        )
    }

    if (showAttachments) {
        AttachmentSheet(onDismissRequest = { showAttachments = false })
    }

    pendingDelete?.let { turn ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_chat_delete_title),
            text = stringResource(R.string.niro_chat_delete_description),
            confirmLabel = stringResource(R.string.niro_chat_delete),
            onConfirm = {
                onDeleteMessage(turn.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    pendingEdit?.target(timeline, latestUserMessageId)?.let { turn ->
        UserMessageEditSheet(
            initialText = turn.text,
            text = checkNotNull(pendingEdit).text,
            onDraftChange = { value -> pendingEdit = pendingEdit?.copy(text = value) },
            onSave = { newText ->
                onEditMessage?.invoke(turn.id, newText)
                pendingEdit = null
            },
            onDismiss = { pendingEdit = null },
        )
    }

    pendingRewind?.let { turn ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_chat_rewind_title),
            text = stringResource(R.string.niro_chat_rewind_description),
            confirmLabel = stringResource(R.string.niro_chat_rewind),
            onConfirm = {
                onRewindToMessage?.invoke(turn.id)
                pendingRewind = null
            },
            onDismiss = { pendingRewind = null },
        )
    }
}

@Wave8Preview
@Composable
private fun ChatSurfacePreview() = Wave8PreviewTheme {
    ChatSurface(
        messages = listOf(
            com.niro.data.database.MessageEntity(
                id = "preview-message",
                conversationId = "preview-chat",
                parentMessageId = null,
                branchId = "preview-branch",
                role = "USER",
                content = "Help me organize the notes from my field trip.",
                reasoning = null,
                finalizedAtEpochMs = null,
                createdAtEpochMs = 0L,
                runId = null,
            ),
        ),
        overlay = null,
        activeModelLabel = "Preview model",
        onOpenDrawer = {},
        onOpenSettings = {},
        onNewChat = {},
        onSend = { _, _ -> },
        onStop = {},
        onRegenerate = {},
        onDeleteMessage = {},
        onOpenModelSelector = {},
        sendState = com.niro.core.presentation.SendState(
            phase = com.niro.core.presentation.SendPhase.AWAITING_CONTINUE,
            queued = listOf(com.niro.core.presentation.QueuedTurn(1, "Group the notes by location.")),
        ),
    )
}

/**
 * Floating pill announcing live tool execution above the composer with gentle tonal shimmer.
 */
@Composable
private fun ToolActivityChip(text: String?) {
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(NiroMotion.effectsQuick()) + expandVertically(NiroMotion.spatialFast()),
        exit = fadeOut(NiroMotion.effectsQuick()) + shrinkVertically(NiroMotion.spatialFast()),
    ) {
        if (text != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NiroSpacing.screenMarginChat, vertical = NiroSpacing.xs),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                    modifier = Modifier
                        .clip(NiroShapeTokens.pill)
                        .background(MaterialTheme.colorScheme.secondaryContainer, NiroShapeTokens.pill)
                        .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
                        .niroTonalShimmer(active = true, shape = NiroShapeTokens.pill)
                        .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs)
                        .testTag("tool_activity"),
                ) {
                    NiroStatusDot(size = Wave8ComponentSpacing.statusDotSize, color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private data class StarterPromptItem(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val prompt: String,
    val testTag: String,
)

@Composable
private fun rememberStaggeredEntranceModifier(
    index: Int,
    reduceMotion: Boolean,
): Modifier {
    if (reduceMotion) return Modifier
    val density = LocalDensity.current
    val initialOffsetPx = with(density) { FlagshipSpacing.emptyEnterOffsetY.toPx() }
    val alphaAnim = remember(index) { Animatable(FlagshipAlpha.transparent) }
    val offsetAnim = remember(index) { Animatable(initialOffsetPx) }
    LaunchedEffect(index, reduceMotion) {
        delay(index * 45L)
        launch { alphaAnim.animateTo(FlagshipAlpha.opaque, animationSpec = NiroMotion.effectsStandard()) }
        launch { offsetAnim.animateTo(0f, animationSpec = NiroMotion.spatialStandard()) }
    }
    return Modifier.graphicsLayer {
        alpha = alphaAnim.value
        translationY = offsetAnim.value
    }
}

@Composable
private fun FlagshipEmptyCanvas(
    onPickPrompt: (String) -> Unit,
    showStarterCards: Boolean,
    useTwoColumns: Boolean,
) {
    val reduceMotion = NiroMotion.reduceMotion
    val starters = listOf(
        StarterPromptItem(
            icon = Icons.Filled.Description,
            title = stringResource(R.string.niro_starter_analyze_title),
            subtitle = stringResource(R.string.niro_starter_analyze_subtitle),
            prompt = stringResource(R.string.niro_starter_analyze_prompt),
            testTag = "chat.starter.analyze",
        ),
        StarterPromptItem(
            icon = Icons.Filled.Code,
            title = stringResource(R.string.niro_starter_code_title),
            subtitle = stringResource(R.string.niro_starter_code_subtitle),
            prompt = stringResource(R.string.niro_starter_code_prompt),
            testTag = "chat.starter.code",
        ),
        StarterPromptItem(
            icon = Icons.Filled.TravelExplore,
            title = stringResource(R.string.niro_starter_research_title),
            subtitle = stringResource(R.string.niro_starter_research_subtitle),
            prompt = stringResource(R.string.niro_starter_research_prompt),
            testTag = "chat.starter.research",
        ),
        StarterPromptItem(
            icon = Icons.Filled.Checklist,
            title = stringResource(R.string.niro_starter_notes_title),
            subtitle = stringResource(R.string.niro_starter_notes_subtitle),
            prompt = stringResource(R.string.niro_starter_notes_prompt),
            testTag = "chat.starter.notes",
        ),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
    ) {
        Box(
            modifier = rememberStaggeredEntranceModifier(index = 0, reduceMotion = reduceMotion)
                .size(FlagshipSpacing.monogramBadgeSize)
                .clip(NiroShapeTokens.pill)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle),
            contentAlignment = Alignment.Center,
        ) {
            NiroMonogramIcon(
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(FlagshipSpacing.monogramInnerGlyphSize),
            )
        }

        Text(
            text = stringResource(R.string.niro_chat_empty_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = rememberStaggeredEntranceModifier(index = 1, reduceMotion = reduceMotion),
        )

        AnimatedVisibility(
            visible = showStarterCards,
            enter = fadeIn(NiroMotion.effectsQuick()) + expandVertically(NiroMotion.spatialFast()),
            exit = fadeOut(NiroMotion.effectsQuick()) + shrinkVertically(NiroMotion.spatialFast()),
        ) {
            Column(
                modifier = rememberStaggeredEntranceModifier(index = 2, reduceMotion = reduceMotion)
                    .fillMaxWidth()
                    .padding(top = NiroSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                if (useTwoColumns) {
                    starters.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                        ) {
                            pair.forEach { starter ->
                                StarterPromptCard(
                                    item = starter,
                                    onClick = { onPickPrompt(starter.prompt) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                } else {
                    starters.forEach { starter ->
                        StarterPromptCard(
                            item = starter,
                            onClick = { onPickPrompt(starter.prompt) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StarterPromptCard(
    item: StarterPromptItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = NiroShapeTokens.field
    Column(
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        modifier = modifier
            .defaultMinSize(minHeight = FlagshipSpacing.starterCardMinHeight)
            .niroPressScale()
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, cardShape)
            .niroHairline(cardShape, alpha = FlagshipAlpha.borderSubtle)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(NiroSpacing.md)
            .testTag(item.testTag),
    ) {
        Box(
            modifier = Modifier
                .size(FlagshipSpacing.starterIconContainerSize)
                .clip(NiroShapeTokens.pill)
                .background(MaterialTheme.colorScheme.secondaryContainer, NiroShapeTokens.pill)
                .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(NiroSpacing.supportingGlyph),
            )
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = item.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun QuickModelRunSheet(
    modelLabel: String,
    hasActiveModel: Boolean,
    usage: UsageSnapshot?,
    pricing: ModelPricing?,
    onManageModels: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    NiroBottomSheet(
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.niro_quick_sheet_title),
        subtitle = stringResource(R.string.niro_quick_sheet_subtitle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(NiroShapeTokens.field)
                    .background(MaterialTheme.colorScheme.surfaceContainer, NiroShapeTokens.field)
                    .niroHairline(NiroShapeTokens.field, alpha = FlagshipAlpha.borderSubtle)
                    .padding(NiroSpacing.md),
            ) {
                NiroStatusDot(
                    color = if (hasActiveModel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modelLabel.ifBlank { stringResource(R.string.niro_error_no_model) },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            NiroPrimaryButton(
                text = stringResource(R.string.niro_quick_sheet_manage_models),
                onClick = onManageModels,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat.composer.model"),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(NiroShapeTokens.field)
                    .background(MaterialTheme.colorScheme.surfaceContainer, NiroShapeTokens.field)
                    .padding(NiroSpacing.md),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.niro_quick_sheet_usage_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                com.niro.chat.ui.modes.TokenCostHud(
                    snapshot = usage,
                    pricing = pricing,
                    showEmptyState = true,
                )
            }
        }
    }
}
/**
 * Tool calls belonging to one turn, rendered under it.
 *
 * Expand state is remembered per call id, so scrolling a long transcript, or a streaming update above,
 * does not collapse a card the user opened. An empty list renders nothing at all.
 */
@Composable
private fun ToolCallCardsFor(
    calls: List<com.niro.data.database.ToolCallEntity>,
    contentPadding: androidx.compose.foundation.layout.PaddingValues,
) {
    if (calls.isEmpty()) return
    androidx.compose.foundation.layout.Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(contentPadding)
            .padding(top = NiroSpacing.messageGapSameAuthor),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(
            NiroSpacing.messageGapSameAuthor,
        ),
    ) {
        calls.forEach { entity ->
            var expanded by rememberSaveable(entity.callId) { mutableStateOf(false) }
            com.niro.chat.ui.components.ToolCallCard(
                call = com.niro.chat.ui.components.ToolCallInput(
                    toolName = entity.toolName,
                    argumentsJson = entity.arguments,
                    output = entity.output,
                    isError = entity.isError,
                    startedAtEpochMs = entity.startedAtEpochMs,
                    endedAtEpochMs = entity.endedAtEpochMs,
                ).toDisplayModel(),
                expanded = expanded,
                onToggleExpanded = { expanded = !expanded },
            )
        }
    }
}
