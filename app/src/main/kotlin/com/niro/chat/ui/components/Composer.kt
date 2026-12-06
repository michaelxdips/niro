package com.niro.chat.ui.components

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.niro.chat.R
import com.niro.chat.data.attachment.AttachmentKind
import com.niro.chat.data.attachment.AttachmentPrompt
import com.niro.chat.data.attachment.StagedAttachment
import com.niro.chat.data.media.MediaIntakeRoute
import com.niro.chat.data.modes.ThinkingEffort
import com.niro.chat.ui.media.FullscreenMediaFileViewer
import com.niro.chat.ui.media.PdfPageRangePicker
import com.niro.chat.ui.media.VideoFrameSlicerPicker
import com.niro.chat.ui.modes.SlashAction
import com.niro.chat.ui.modes.SlashCommand
import com.niro.chat.ui.modes.SlashCommandPopup
import com.niro.chat.ui.modes.SlashState
import com.niro.chat.ui.modes.localizedLabel
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.chat.voice.ComposerVoiceHost
import com.niro.chat.voice.ComposerVoiceSession
import com.niro.chat.voice.VoiceMicButton
import com.niro.chat.voice.rememberComposerVoiceSession
import java.io.File

/** Single bottom-inset owner. Reports compact mode from actual post-inset constraints. */
@Composable
fun ComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    streaming: Boolean,
    modelLabel: String,
    /** Fired with the chips the user staged; never a message id, the engine mints that. */
    onSend: (List<StagedAttachment>) -> Unit,
    onStop: () -> Unit,
    onOpenModelSelector: () -> Unit,
    /**
     * Legacy entry point: the composer owns its attachment sheet and pickers now, so the host no
     * longer needs to render one. Kept in the signature so existing call sites stay source-compatible.
     */
    onOpenAttachments: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    disabledReason: String? = null,
    maxContentWidth: Dp = NiroSpacing.contentMaxWidth,
    queuedCount: Int = 0,
    reservedTop: Dp = NiroSpacing.none,
    /** Same signal that clears the draft: chips go only when the engine admitted the turn. */
    draftClearToken: Long? = null,
    attachmentsEnabled: Boolean = true,
    onCompactChange: (Boolean) -> Unit = {},
    compactNavigation: @Composable () -> Unit = {},
    /** Newest assistant answer; read aloud when a hands-free voice turn finishes. */
    latestAnswer: String? = null,
    /** Non-null puts a working quick link to the Prompt Templates screen in the slash popup. */
    onOpenPromptTemplates: (() -> Unit)? = null,
    /** Non-null puts a working quick link to the Personas screen in the slash popup. */
    onOpenPersonas: (() -> Unit)? = null,
    /**
     * Actions this composer cannot perform itself (`/new`, `/fork`, `/rewind`, `/settings`). When null
     * those rows are simply absent: a row that taps into nothing is worse than no row.
     */
    onSlashAction: ((SlashAction) -> Unit)? = null,
    /** Name of the active project, substituted for `{{project}}` in a prompt template. */
    projectName: String? = null,
    onContinue: (() -> Unit)? = null,
    showModelChipInComposer: Boolean = false,
    thinkingEffort: ThinkingEffort = ThinkingEffort.MEDIUM,
    onOpenEffortSheet: (() -> Unit)? = null,
    stagedAttachments: List<StagedAttachment>? = null,
    draftPromptAdditions: List<StagedAttachment>? = null,
    onAddStagedAttachments: ((List<StagedAttachment>) -> Unit)? = null,
    onRemoveStagedAttachment: ((StagedAttachment) -> Unit)? = null,
    onConsumeDraftPromptAdditions: (() -> Unit)? = null,
    draftOwnerKey: String? = null,
    onAddStagedAttachmentsForOwner: ((ownerKey: String?, List<StagedAttachment>) -> Unit)? = null,
    onApplyDraftPromptAdditions: ((ownerKey: String) -> Unit)? = null,
    attachmentsOwner: androidx.lifecycle.ViewModelStoreOwner? = null,
) {
    val direction = LocalLayoutDirection.current
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val preview = LocalInspectionMode.current
    val attachments = if (preview) null else rememberComposerAttachmentActions(
        onStaged = onAddStagedAttachments,
        draftOwnerKey = draftOwnerKey,
        onStagedForOwner = onAddStagedAttachmentsForOwner,
        attachmentsOwner = attachmentsOwner ?: checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current),
    )
    val clipboard = LocalClipboardManager.current
    val voice = if (preview) null else rememberComposerVoiceSession()
    val latestDraft by rememberUpdatedState(draft)
    val latestOnDraftChange by rememberUpdatedState(onDraftChange)
    val latestConsumeAdditions by rememberUpdatedState(onConsumeDraftPromptAdditions)
    val latestApplyAdditions by rememberUpdatedState(onApplyDraftPromptAdditions)
    val latestDraftOwnerKey by rememberUpdatedState(draftOwnerKey)
    val hasExternalDraftOwner = onAddStagedAttachmentsForOwner != null || onAddStagedAttachments != null
    // Chips outlive the press: a rejected send keeps them, exactly like the draft text.
    LaunchedEffect(draftClearToken) {
        if (!hasExternalDraftOwner) {
            attachments?.state?.acknowledge(draftClearToken)
        } else if (draftClearToken != null) {
            attachments?.state?.dismissErrorFor(latestDraftOwnerKey)
        }
    }
    val additions = draftPromptAdditions ?: attachments?.state?.promptAdditions.orEmpty()
    LaunchedEffect(draftOwnerKey, additions) {
        if (additions.isNotEmpty()) {
            val owner = latestDraftOwnerKey
            val applyToOwner = latestApplyAdditions
            if (applyToOwner != null && owner != null) {
                applyToOwner(owner)
            } else {
                val appended = AttachmentPrompt.append(latestDraft, additions)
                if (appended != latestDraft) latestOnDraftChange(appended)
                val consume = latestConsumeAdditions
                if (consume != null) consume() else attachments?.state?.consumePromptAdditions()
            }
        }
    }
    // A share that arrived in onCreate or onNewIntent lands here, exactly once.
    val sharedIntake = SharedIntake.pending
    LaunchedEffect(sharedIntake) {
        val intake = SharedIntake.consume() ?: return@LaunchedEffect
        val ownerAtIntake = latestDraftOwnerKey
        intake.text?.let { text ->
            latestOnDraftChange(mergeSharedText(latestDraft, text, intake.replaceDraft))
        }
        attachments?.state?.let { state ->
            intake.uris.forEach { value ->
                runCatching { Uri.parse(value) }.getOrNull()?.let { uri -> state.addUri(uri, ownerAtIntake) }
            }
            intake.notices.firstOrNull()?.let { msg -> state.reportFor(ownerAtIntake, msg) }
        }
    }

    val canAttach = attachments != null && attachmentsEnabled && !streaming && onContinue == null
    val supportedSlashActions = remember(onOpenPromptTemplates, onOpenPersonas, onSlashAction, canAttach) {
        buildSet {
            add(SlashAction.CLEAR_DRAFT)
            add(SlashAction.OPEN_MODEL_PICKER)
            if (canAttach) add(SlashAction.ATTACH_FILE)
            if (onOpenPromptTemplates != null) add(SlashAction.OPEN_TEMPLATES)
            if (onOpenPersonas != null) add(SlashAction.OPEN_PERSONAS)
            if (onSlashAction != null) {
                add(SlashAction.NEW_CHAT)
                add(SlashAction.REWIND_LAST)
                add(SlashAction.FORK_CONVERSATION)
                add(SlashAction.OPEN_SETTINGS)
            }
        }
    }
    val slashCommands = rememberComposerSlashCommands(supportedActions = supportedSlashActions)
    var slashState by remember { mutableStateOf(SlashState.INACTIVE) }
    // Only a draft that opens with the token can match, and the popup re-reads the library on open.
    LaunchedEffect(draft, slashCommands) {
        slashState = if (draft.startsWith("/") || slashState.active) {
            slashCommands.stateFor(draft)
        } else {
            SlashState.INACTIVE
        }
    }

    fun handleSlash(command: SlashCommand) {
        val application = slashCommands.apply(
            draft = draft,
            state = slashState,
            project = projectName,
            clipboard = clipboard.getText()?.text,
            model = modelLabel,
            command = command,
        ) ?: return
        slashState = SlashState.INACTIVE
        val action = application.command.action
        onDraftChange(if (action == SlashAction.CLEAR_DRAFT) "" else application.text)
        when (action) {
            null, SlashAction.CLEAR_DRAFT -> Unit
            SlashAction.OPEN_MODEL_PICKER -> onOpenModelSelector()
            SlashAction.ATTACH_FILE -> if (canAttach) attachments?.pickDocument()
            SlashAction.OPEN_TEMPLATES -> onOpenPromptTemplates?.invoke()
            SlashAction.OPEN_PERSONAS -> onOpenPersonas?.invoke()
            else -> onSlashAction?.invoke(action)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SlashCommandPopup(
            state = slashState,
            onSelect = ::handleSlash,
            modifier = Modifier
                .widthIn(max = maxContentWidth)
                .fillMaxWidth()
                .padding(
                    start = NiroSpacing.screenMarginChat + sides.calculateStartPadding(direction),
                    end = NiroSpacing.screenMarginChat + sides.calculateEndPadding(direction),
                ),
        )
        BoxWithConstraints(Modifier.widthIn(max = maxContentWidth).fillMaxWidth()) {
            val compact = useCompactComposer(maxHeight.value)
            val top = if (compact) NiroSpacing.none else NiroSpacing.sm
            val bottom = if (compact) NiroSpacing.none else NiroSpacing.md
            LaunchedEffect(compact) { onCompactChange(compact) }
            ComposerCard(
                draft = draft, onDraftChange = onDraftChange, streaming = streaming,
                modelLabel = modelLabel, onSend = onSend, onStop = onStop,
                onOpenModelSelector = onOpenModelSelector, onOpenAttachments = onOpenAttachments,
                enabled = enabled, disabledReason = disabledReason,
                availableHeight = (maxHeight - top - bottom - reservedTop).coerceAtLeast(NiroSpacing.none),
                queuedCount = queuedCount, compact = compact, compactNavigation = compactNavigation,
                onContinue = onContinue,
                attachments = attachments,
                stagedOverride = stagedAttachments,
                draftOwnerKey = draftOwnerKey,
                attachmentsEnabled = attachmentsEnabled && !preview,
                showModelChipInComposer = showModelChipInComposer,
                thinkingEffort = thinkingEffort,
                onOpenEffortSheet = onOpenEffortSheet,
                onOpenPromptTemplates = onOpenPromptTemplates,
                onOpenPersonas = onOpenPersonas,
                onRemoveAttachment = { attachment ->
                    AttachmentPrompt.line(attachment)?.let { line ->
                        onDraftChange(AttachmentPrompt.removeLine(draft, line))
                    }
                    if (onRemoveStagedAttachment != null) {
                        onRemoveStagedAttachment(attachment)
                    } else {
                        attachments?.state?.remove(attachment)
                    }
                },
                voice = voice,
                modifier = Modifier.padding(
                    start = NiroSpacing.screenMarginChat + sides.calculateStartPadding(direction),
                    end = NiroSpacing.screenMarginChat + sides.calculateEndPadding(direction),
                    top = top, bottom = bottom,
                ),
            )
        }
    }

    // Hands-free: the spoken text becomes the draft first, then the normal send path runs, so a
    // rejected send keeps the words exactly like a typed message does.
    if (voice != null) {
        ComposerVoiceHost(
            session = voice,
            draft = draft,
            onDraftChange = onDraftChange,
            onSend = { text ->
                onDraftChange(text)
                if (onContinue == null) onSend(emptyList())
            },
            latestAnswer = latestAnswer,
        )
    }
}

/** One input implementation and one action family, composed into roomy or compact-height layouts. */
@Composable
fun ComposerCard(
    draft: String,
    onDraftChange: (String) -> Unit,
    streaming: Boolean,
    modelLabel: String,
    onSend: (List<StagedAttachment>) -> Unit,
    onStop: () -> Unit,
    onOpenModelSelector: () -> Unit,
    onOpenAttachments: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    disabledReason: String? = null,
    maxLinesCollapsed: Int = 5,
    maxLinesExpanded: Int = 14,
    availableHeight: Dp = Dp.Infinity,
    queuedCount: Int = 0,
    compact: Boolean = false,
    attachments: ComposerAttachmentActions? = null,
    attachmentsEnabled: Boolean = true,
    onRemoveAttachment: (StagedAttachment) -> Unit = {},
    compactNavigation: @Composable () -> Unit = {},
    voice: ComposerVoiceSession? = null,
    onContinue: (() -> Unit)? = null,
    showModelChipInComposer: Boolean = false,
    thinkingEffort: ThinkingEffort = ThinkingEffort.MEDIUM,
    onOpenEffortSheet: (() -> Unit)? = null,
    onOpenPromptTemplates: (() -> Unit)? = null,
    onOpenPersonas: (() -> Unit)? = null,
    stagedOverride: List<StagedAttachment>? = null,
    draftOwnerKey: String? = null,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var overflow by remember(draft) { mutableStateOf(false) }
    var inputFocused by remember { mutableStateOf(false) }
    var showAttachmentSheet by rememberSaveable { mutableStateOf(false) }
    var zoomedImage by remember { mutableStateOf<File?>(null) }
    val haptics = rememberComposerHaptics()
    val inputMax = if (compact) NiroSpacing.minTouchTarget else composerInputMaxHeight(availableHeight.value, expanded).dp
    val capsuleShape = NiroShapeTokens.composer
    val borderWidth by animateDpAsState(
        targetValue = if (inputFocused && enabled) FlagshipSpacing.accentBorder else FlagshipSpacing.hairlineBorder,
        animationSpec = NiroMotion.spatialFast(),
        label = "composerFocusBorderWidth",
    )
    val borderColor by animateColorAsState(
        targetValue = if (inputFocused && enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.borderSubtle)
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "composerFocusBorderColor",
    )
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    val inputDescription = stringResource(R.string.niro_composer_input)
    val context = LocalContext.current
    val staged = stagedOverride ?: attachments?.state?.staged.orEmpty()
    val sendWithHaptic: (List<StagedAttachment>) -> Unit = { chips ->
        haptics.perform(ComposerHapticEvent.SEND)
        onSend(chips)
    }
    val stopWithHaptic: () -> Unit = {
        haptics.perform(ComposerHapticEvent.STOP)
        onStop()
    }
    Column(
        modifier = modifier.fillMaxWidth().testTag("chat.composer")
            .animateContentSize(animationSpec = NiroMotion.sizeSpring())
            .clip(capsuleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, capsuleShape)
            .border(borderWidth, borderColor, capsuleShape)
            .padding(horizontal = NiroSpacing.md, vertical = if (compact) NiroSpacing.none else NiroSpacing.sm),
    ) {
        if (staged.isNotEmpty()) {
            AttachmentChips(
                attachments = staged,
                busy = attachments?.state?.busy == true,
                onRemove = onRemoveAttachment,
                onOpenImage = { attachment ->
                    attachments?.state?.fileFor(attachment)?.let { file -> zoomedImage = file }
                },
            )
        }
        attachments?.state?.errorFor(draftOwnerKey)?.let { message ->
            Text(
                text = localizedComposerError(context, message),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = NiroSpacing.xs).testTag("chat.composer.attachmentError"),
            )
        }
        val paused = onContinue != null
        if (paused || streaming || queuedCount > 0) {
            val status = when {
                paused && queuedCount > 0 -> stringResource(R.string.niro_chat_budget_paused_queued, queuedCount)
                paused -> stringResource(R.string.niro_chat_budget_paused)
                queuedCount > 0 -> stringResource(R.string.niro_composer_queued_stop, queuedCount)
                else -> stringResource(R.string.niro_composer_replying)
            }
            Text(
                text = status,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(NiroSpacing.xs).testTag("chat.composer.queueStatus").niroLiveRegion(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (compact) compactNavigation()
            BasicTextField(
                value = draft, onValueChange = onDraftChange, enabled = enabled,
                textStyle = style, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = if (compact) 1 else if (expanded) maxLinesExpanded else maxLinesCollapsed,
                onTextLayout = { overflow = it.lineCount > maxLinesCollapsed || it.didOverflowHeight },
                modifier = Modifier.weight(1f)
                    .heightIn(min = NiroSpacing.minTouchTarget, max = inputMax)
                    .onFocusChanged { inputFocused = it.hasFocus }
                    .padding(horizontal = NiroSpacing.sm, vertical = if (compact) NiroSpacing.none else NiroSpacing.sm)
                    .testTag("chat.composer.field").semantics { contentDescription = inputDescription },
                decorationBox = { inner ->
                    Box {
                        if (draft.isEmpty()) {
                            Text(
                                text = disabledReason ?: stringResource(
                                    if (streaming) R.string.niro_composer_queue_hint else R.string.niro_composer_hint,
                                ),
                                style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            if (!compact && (overflow || expanded || draft.lineSequence().count() > maxLinesCollapsed)) {
                NiroIconButton(
                    icon = if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
                    contentDescription = stringResource(
                        if (expanded) R.string.niro_composer_collapse else R.string.niro_composer_expand,
                    ),
                    onClick = { expanded = !expanded },
                )
            }
            if (compact) ComposerActions(draft, streaming, enabled, staged, sendWithHaptic, stopWithHaptic, onContinue)
        }
        if (!compact) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                NiroIconButton(
                    icon = Icons.Filled.Add, contentDescription = stringResource(R.string.niro_composer_add_attachment),
                    onClick = { showAttachmentSheet = true },
                    enabled = attachmentsEnabled && !streaming,
                    modifier = Modifier.testTag("chat.composer.attach"),
                )
                if (voice != null) {
                    VoiceMicButton(
                        session = voice,
                        onDenied = { message ->
                            attachments?.state?.reportFor(draftOwnerKey, message)
                            haptics.perform(ComposerHapticEvent.REFUSED)
                        },
                        enabled = attachmentsEnabled,
                    )
                }
                if (onOpenEffortSheet != null && !showModelChipInComposer) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        ComposerEffortPill(
                            effort = thinkingEffort,
                            onClick = onOpenEffortSheet,
                        )
                    }
                } else {
                    if (onOpenEffortSheet != null) {
                        ComposerEffortPill(
                            effort = thinkingEffort,
                            onClick = onOpenEffortSheet,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (showModelChipInComposer) {
                        Box(Modifier.weight(1f)) { ModelChip(modelLabel, onOpenModelSelector) }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
                ComposerActions(draft, streaming, enabled, staged, sendWithHaptic, stopWithHaptic, onContinue)
            }
        }
        if (showAttachmentSheet) {
            AttachmentSheet(
                onDismissRequest = { showAttachmentSheet = false },
                onPickPhoto = {
                    showAttachmentSheet = false
                    attachments?.pickPhoto()
                },
                onCapturePhoto = {
                    showAttachmentSheet = false
                    attachments?.capturePhoto()
                },
                onPickDocument = {
                    showAttachmentSheet = false
                    attachments?.pickDocument()
                },
                onOpenPromptTemplates = onOpenPromptTemplates?.let { open ->
                    {
                        showAttachmentSheet = false
                        open()
                    }
                },
                onOpenPersonas = onOpenPersonas?.let { open ->
                    {
                        showAttachmentSheet = false
                        open()
                    }
                },
                enabled = attachmentsEnabled && !streaming,
                busy = attachments?.state?.busy == true,
            )
        }
        // A PDF and a video are not attachable as they are: the picker runs first, on a private copy.
        val pickState = attachments?.state
        val pendingPick = pickState?.pendingPickFor(draftOwnerKey)
        if (pickState != null && pendingPick != null) {
            when (pendingPick.route) {
                MediaIntakeRoute.PDF_PAGES -> PdfPageRangePicker(
                    file = pendingPick.file,
                    onDismiss = { pickState.dismissPick(pendingPick) },
                    onAttach = { media ->
                        pickState.addPrepared(media, ownerKey = pendingPick.ownerKey)
                        pickState.dismissPick(pendingPick)
                    },
                )
                MediaIntakeRoute.VIDEO_FRAMES -> VideoFrameSlicerPicker(
                    file = pendingPick.file,
                    onDismiss = { pickState.dismissPick(pendingPick) },
                    onAttach = { media ->
                        pickState.addPrepared(media, ownerKey = pendingPick.ownerKey)
                        pickState.dismissPick(pendingPick)
                    },
                )
                MediaIntakeRoute.DIRECT -> Unit
            }
        }
    }

    // Fullscreen pinch zoom for a staged image. Dialog-hosted so it covers the window instead of the
    // bar, and closing it returns to the same draft and the same chips.
    zoomedImage?.let { file ->
        Dialog(
            onDismissRequest = { zoomedImage = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            FullscreenMediaFileViewer(
                file = file,
                contentDescription = stringResource(R.string.niro_composer_attached_image),
                onClose = { zoomedImage = null },
            )
        }
    }
}

/** Removable chips above the input: the user sees exactly what will be sent or staged. */
@Composable
private fun AttachmentChips(
    attachments: List<StagedAttachment>,
    busy: Boolean,
    onRemove: (StagedAttachment) -> Unit,
    modifier: Modifier = Modifier,
    onOpenImage: (StagedAttachment) -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = NiroSpacing.xs).horizontalScroll(rememberScrollState())
            .testTag("chat.composer.attachments"),
        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        attachments.forEach { attachment ->
            val chipShape = NiroShapeTokens.chip
            val opens = attachment.kind == AttachmentKind.IMAGE
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(chipShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer, chipShape)
                    .clickable(enabled = opens, role = Role.Button) { onOpenImage(attachment) }
                    .heightIn(min = NiroSpacing.minTouchTarget)
                    .padding(start = NiroSpacing.sm, end = NiroSpacing.none)
                    .testTag("chat.composer.attachment"),
            ) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = NiroSpacing.composerModelLabelMaxWidth),
                )
                NiroIconButton(
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.niro_composer_remove_attachment, attachment.displayName),
                    onClick = { onRemove(attachment) },
                    enabled = !busy,
                    modifier = Modifier.testTag("chat.composer.attachment.remove"),
                )
            }
        }
    }
}

@Composable
private fun ComposerActions(
    draft: String, busy: Boolean, enabled: Boolean,
    staged: List<StagedAttachment>,
    onSend: (List<StagedAttachment>) -> Unit, onStop: () -> Unit,
    onContinue: (() -> Unit)?,
) {
    if (onContinue != null) {
        NiroPrimaryButton(
            text = stringResource(R.string.niro_chat_continue),
            onClick = onContinue,
            modifier = Modifier.testTag("chat.continue"),
        )
        return
    }
    val send = { onSend(staged) }
    val action = composerPrimaryAction(busy, draft.isNotBlank(), enabled)
    val containerColor by animateColorAsState(
        targetValue = when (action) {
            ComposerPrimaryAction.STOP -> MaterialTheme.colorScheme.errorContainer
            ComposerPrimaryAction.QUEUE -> MaterialTheme.colorScheme.secondaryContainer
            ComposerPrimaryAction.SEND -> MaterialTheme.colorScheme.primary
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "composerPrimaryContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = when (action) {
            ComposerPrimaryAction.STOP -> MaterialTheme.colorScheme.onErrorContainer
            ComposerPrimaryAction.QUEUE -> MaterialTheme.colorScheme.onSecondaryContainer
            ComposerPrimaryAction.SEND -> MaterialTheme.colorScheme.onPrimary
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "composerPrimaryContent",
    )
    AnimatedContent(
        targetState = action,
        transitionSpec = {
            (fadeIn(NiroMotion.effectsQuick()) + scaleIn(animationSpec = NiroMotion.spatialFast())) togetherWith
                (fadeOut(NiroMotion.effectsQuick()) + scaleOut(animationSpec = NiroMotion.spatialFast()))
        },
        label = "composerPrimaryMorph",
    ) { targetAction ->
        NiroCircleButton(
            icon = when (targetAction) {
                ComposerPrimaryAction.STOP -> Icons.Filled.Stop
                ComposerPrimaryAction.QUEUE -> Icons.Filled.PlaylistAdd
                ComposerPrimaryAction.SEND -> Icons.Filled.ArrowUpward
            },
            contentDescription = when (targetAction) {
                ComposerPrimaryAction.STOP -> stringResource(R.string.niro_composer_stop_generating)
                ComposerPrimaryAction.QUEUE -> stringResource(R.string.niro_composer_queue)
                ComposerPrimaryAction.SEND -> stringResource(R.string.niro_composer_send)
            },
            onClick = if (targetAction == ComposerPrimaryAction.STOP) onStop else send,
            enabled = targetAction != ComposerPrimaryAction.SEND || (draft.isNotBlank() && enabled),
            containerColor = containerColor,
            contentColor = contentColor,
            modifier = Modifier
                .testTag(
                    when (targetAction) {
                        ComposerPrimaryAction.SEND -> "chat.composer.send"
                        ComposerPrimaryAction.QUEUE -> "chat.composer.queue"
                        ComposerPrimaryAction.STOP -> "chat.composer.stop"
                    },
                ),
        )
    }
    if (composerSecondaryStopVisible(action)) {
        NiroTextButton(text = stringResource(R.string.niro_composer_stop), onClick = onStop, modifier = Modifier.testTag("chat.composer.stopSecondary"))
    }
}

/** Always-visible tactile Reasoning Effort pill inside the Composer bottom action row. */
@Composable
fun ComposerEffortPill(
    effort: ThinkingEffort,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = effort.localizedLabel()
    val description = stringResource(R.string.niro_effort_pill_desc, label)
    val containerColor by animateColorAsState(
        targetValue = when (effort) {
            ThinkingEffort.MINIMAL, ThinkingEffort.LOW -> MaterialTheme.colorScheme.surfaceContainerHigh
            ThinkingEffort.MEDIUM, ThinkingEffort.HIGH -> MaterialTheme.colorScheme.secondaryContainer
            ThinkingEffort.MAX -> MaterialTheme.colorScheme.primaryContainer
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "effortPillBg",
    )
    val contentColor by animateColorAsState(
        targetValue = when (effort) {
            ThinkingEffort.MINIMAL, ThinkingEffort.LOW -> MaterialTheme.colorScheme.onSurfaceVariant
            ThinkingEffort.MEDIUM, ThinkingEffort.HIGH -> MaterialTheme.colorScheme.onSecondaryContainer
            ThinkingEffort.MAX -> MaterialTheme.colorScheme.onPrimaryContainer
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "effortPillFg",
    )
    val leadingIcon = when (effort) {
        ThinkingEffort.HIGH, ThinkingEffort.MAX -> Icons.Filled.Psychology
        else -> Icons.Filled.Tune
    }

    val hideLeadingIconForLargeFont = LocalDensity.current.fontScale >= 1.5f

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("chat.effort"),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            modifier = Modifier
                .defaultMinSize(minHeight = FlagshipSpacing.effortPillMinHeight)
                .niroPressScale()
                .clip(NiroShapeTokens.pill)
                .background(containerColor, NiroShapeTokens.pill)
                .niroHairline(NiroShapeTokens.pill, alpha = FlagshipAlpha.borderSubtle)
                .padding(horizontal = FlagshipSpacing.effortPillHorizontalPad, vertical = NiroSpacing.xs),
        ) {
            if (!hideLeadingIconForLargeFont) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(FlagshipSpacing.effortPillIconSize),
                )
            }
            AnimatedContent(
                targetState = effort,
                transitionSpec = {
                    if (NiroMotion.reduceMotion) {
                        fadeIn(NiroMotion.effectsQuick()) togetherWith fadeOut(NiroMotion.effectsQuick())
                    } else {
                        (slideInVertically(NiroMotion.spatialFast()) { height -> height / 2 } + fadeIn(NiroMotion.effectsQuick())) togetherWith
                            (slideOutVertically(NiroMotion.spatialFast()) { height -> -height / 2 } + fadeOut(NiroMotion.effectsQuick()))
                    }
                },
                label = "effortPillText",
            ) { targetEffort ->
                Text(
                    text = targetEffort.localizedLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(FlagshipSpacing.effortPillIconSize),
            )
        }
    }
}

/** Flexible label: fixed action targets win width; the complete model remains available to accessibility. */
@Composable
fun ModelChip(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, hasModel: Boolean = true) {
    val shape = NiroShapeTokens.chip
    val description = stringResource(R.string.niro_composer_model_accessibility, label)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.secondaryContainer, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm)
            .testTag("chat.composer.model").semantics { contentDescription = description },
    ) {
        Text(
            label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).widthIn(max = NiroSpacing.composerModelLabelMaxWidth),
        )
        Spacer(Modifier.width(NiroSpacing.sm))
        NiroStatusDot(color = if (hasModel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
    }
}

/** Three real sources in a tactile tile strip, plus optional quick links to Templates and Personas. */
@Composable
fun AttachmentSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    onPickPhoto: () -> Unit = {},
    onCapturePhoto: () -> Unit = {},
    onPickDocument: () -> Unit = {},
    enabled: Boolean = true,
    busy: Boolean = false,
    onOpenPromptTemplates: (() -> Unit)? = null,
    onOpenPersonas: (() -> Unit)? = null,
) {
    NiroBottomSheet(
        onDismissRequest = onDismissRequest, modifier = modifier, title = stringResource(R.string.niro_composer_add_attachment),
        subtitle = stringResource(R.string.niro_composer_attachment_info),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            AttachmentTile(
                icon = Icons.Filled.PhotoLibrary,
                label = stringResource(R.string.niro_composer_photo),
                description = stringResource(R.string.niro_composer_photo_description),
                enabled = enabled && !busy,
                onClick = onPickPhoto,
                modifier = Modifier.weight(1f),
            )
            AttachmentTile(
                icon = Icons.Filled.PhotoCamera,
                label = stringResource(R.string.niro_composer_camera),
                description = stringResource(R.string.niro_composer_camera_description),
                enabled = enabled && !busy,
                onClick = onCapturePhoto,
                modifier = Modifier.weight(1f),
            )
            AttachmentTile(
                icon = Icons.Filled.Description,
                label = stringResource(R.string.niro_composer_file),
                description = stringResource(R.string.niro_composer_file_description),
                enabled = enabled && !busy,
                onClick = onPickDocument,
                modifier = Modifier.weight(1f),
            )
        }
        if (onOpenPromptTemplates != null) {
            NiroSheetOption(
                text = stringResource(R.string.niro_settings_prompt_templates),
                supporting = stringResource(R.string.niro_settings_prompt_templates_description),
                leadingIcon = Icons.Filled.EditNote,
                onClick = onOpenPromptTemplates,
            )
        }
        if (onOpenPersonas != null) {
            NiroSheetOption(
                text = stringResource(R.string.niro_settings_personas),
                supporting = stringResource(R.string.niro_settings_personas_description),
                leadingIcon = Icons.Filled.Face,
                onClick = onOpenPersonas,
            )
        }
        if (busy) {
            Text(
                text = stringResource(R.string.niro_composer_preparing),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs).testTag("chat.composer.attachmentBusy"),
            )
        }
    }
}

@Composable
private fun AttachmentTile(
    icon: ImageVector,
    label: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = NiroShapeTokens.field
    val contentAlpha = if (enabled) FlagshipAlpha.opaque else FlagshipAlpha.disabledContent
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        modifier = modifier
            .defaultMinSize(minHeight = FlagshipSpacing.starterCardMinHeight)
            .niroPressScale(enabled = enabled)
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surfaceContainer, cardShape)
            .niroHairline(cardShape, alpha = FlagshipAlpha.borderSubtle)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(NiroSpacing.md)
            .semantics { contentDescription = "$label. $description" },
    ) {
        Box(
            modifier = Modifier
                .size(FlagshipSpacing.sheetGridIconBoxSize)
                .clip(NiroShapeTokens.pill)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = contentAlpha),
                modifier = Modifier.size(NiroSpacing.iconGlyph),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
