package com.niro.chat.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.niro.chat.AppContainer
import com.niro.chat.data.ChatRepository
import com.niro.chat.data.MessagePagingState
import com.niro.chat.data.branch.BranchRefusal
import com.niro.chat.data.branch.BranchResult
import com.niro.chat.data.branch.prefixPath
import com.niro.chat.data.rag.CloudEmbedder
import com.niro.chat.data.rag.EmbedderConfig
import com.niro.chat.data.rag.EmbedderCredentialReader
import com.niro.chat.data.rag.HybridProjectRag
import com.niro.chat.data.rag.HttpUrlEmbeddingTransport
import com.niro.chat.data.rag.RagSettingsStore
import com.niro.chat.data.rag.RoomEmbeddingIndex
import com.niro.chat.data.rag.RoomProjectKeywordSearch
import com.niro.chat.data.routing.ModelRoute
import com.niro.chat.data.routing.ModelRoutingStore
import com.niro.chat.data.routing.RoutingPolicy
import com.niro.chat.data.toModel
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.ModelId
import com.niro.core.model.RunId
import com.niro.core.contracts.GenerationOptions
import com.niro.core.presentation.ContextPolicy
import com.niro.core.presentation.DEFAULT_CONTEXT_WINDOW_TOKENS
import com.niro.core.presentation.GenerationEngine
import com.niro.core.presentation.SendAdmission
import com.niro.core.presentation.SendResult
import com.niro.core.presentation.SendState
import com.niro.core.presentation.SubmissionLedger
import com.niro.core.presentation.StreamingOverlay
import com.niro.core.presentation.ToolContinuation
import com.niro.core.tools.ToolExecutor
import com.niro.core.tools.ToolRoundDriver
import com.niro.core.tools.ToolRoundOutcome
import com.niro.core.tools.ToolRoundRunner
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.RunState
import com.niro.core.presentation.providerHistory
import com.niro.core.presentation.regenerateHistory
import com.niro.data.database.ConversationEntity
import com.niro.data.database.MessageEntity
import com.niro.data.database.MessageStatus
import com.niro.data.database.RoomToolCallRecorder
import com.niro.data.database.ToolCallRecord
import com.niro.data.database.ToolCallRecorder
import com.niro.tool.builtin.CompactCapsule
import com.niro.tool.builtin.SubagentCard
import com.niro.tool.builtin.SubagentRuntime
import java.io.File
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Cards one conversation keeps; a subagent that ran twenty times must not own the transcript. */
private const val MAX_SUBAGENT_CARDS: Int = 5

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(private val container: AppContainer) : ViewModel() {
    private val repository: ChatRepository = container.chat

    /** One startup per ViewModel lifetime; a new instance starts fresh (see DEF-02). */
    private val startupOnce = StartupOnce()

    private val engine = GenerationEngine(
        store = repository.runStore,
        scope = viewModelScope,
        clock = { System.currentTimeMillis() },
        newId = { UUID.randomUUID().toString() },
        // Real counts only: bind runId + effective provider/model synchronously at run start and
        // attribute each reported usage chunk strictly to that run.
        onUsage = { runId, usage -> container.usageLedger.recordForRun(runId, usage) },
        onRunStarted = { run ->
            container.usageLedger.beginRun(
                runId = run.id.value,
                conversationId = run.conversationId.value,
                providerId = run.providerId.value,
                modelId = run.modelId.value,
            )
        },
    )

    /** Fast / Thinking / Research / Agent plus the effort level. */
    val generationMode: StateFlow<com.niro.chat.data.modes.ModeSelection> = container.generationModes.state

    fun selectComposerMode(mode: String) {
        container.generationModes.save(container.generationModes.state.value.copy(mode = mode))
    }

    fun selectThinkingEffort(effort: String) {
        container.generationModes.save(container.generationModes.state.value.copy(effort = effort))
    }

    /**
     * Tool execution for this process.
     *
     * The confirmation callback suspends until the user answers, so a CONFIRM-tier tool cannot run
     * merely because a coroutine happened to be scheduled - it runs because a human pressed Allow.
     */

    private val approvalNotifications = com.niro.chat.approval.ApprovalNotifications(container.appContext)

    internal val toolApprovals = com.niro.chat.approval.ToolApprovalCoordinator(
        gate = com.niro.core.tools.LockscreenApprovals.gate,
        authorizationProvider = { container.toolAuthorization as? com.niro.core.tools.ArgumentAwareAuthorization },
        postNotification = approvalNotifications::post,
        cancelNotification = approvalNotifications::cancel,
    )

    /** Non-null while a tool call is waiting for the user; the UI renders it as a sheet. */
    val toolConfirm: StateFlow<ToolConfirmation?> = toolApprovals.pending

    private val toolRunner = ToolRoundRunner(
        registry = container.toolRegistry,
        authorization = container.toolAuthorization,
        executor = ToolExecutor(),
        confirm = { call -> toolApprovals.awaitConfirmation(call) },
    )

    private val toolDriver = ToolRoundDriver(toolRunner)

    /** Durable audit of executed rounds; the data module owns the SQL behind this interface. */
    private val toolCallRecorder: ToolCallRecorder = RoomToolCallRecorder(container.database.toolCallDao())

    val conversations: StateFlow<List<ConversationEntity>> =
        repository.conversations().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    internal val draftStore = ChatDraftStore()

    private val _newChatDraftKey = MutableStateFlow(draftStore.newDraftSlotKey())

    val activeDraftOwnerKey: StateFlow<String> =
        combine(_activeConversationId, _newChatDraftKey) { id, unsentKey ->
            id ?: unsentKey
        }.stateIn(viewModelScope, SharingStarted.Eagerly, _newChatDraftKey.value)

    val activeDraft: StateFlow<ConversationDraftState> =
        combine(_activeConversationId, _newChatDraftKey, draftStore.drafts) { id, unsentKey, all ->
            all[id ?: unsentKey] ?: ConversationDraftState()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, ConversationDraftState())

    private fun currentDraftOwnerKey(): String = _activeConversationId.value ?: _newChatDraftKey.value

    internal fun resolveDraftOwner(ownerKey: String?): String? = draftStore.resolveOwner(ownerKey)

    fun updateDraftText(text: String) {
        draftStore.updateText(currentDraftOwnerKey(), text)
    }

    fun stageDraftAttachments(attachments: List<com.niro.chat.data.attachment.StagedAttachment>) {
        stageDraftAttachmentsForOwner(currentDraftOwnerKey(), attachments)
    }

    fun stageDraftAttachmentsForOwner(
        ownerKey: String?,
        attachments: List<com.niro.chat.data.attachment.StagedAttachment>,
    ) {
        if (attachments.isEmpty()) return
        if (ownerKey == null) {
            draftStore.addStaged(currentDraftOwnerKey(), attachments)
            return
        }
        val resolved = draftStore.resolveOwner(ownerKey)
        if (resolved == null) {
            scheduleCleanupStagedFiles(attachments)
            return
        }
        draftStore.addStaged(resolved, attachments)
    }

    fun removeDraftAttachment(attachment: com.niro.chat.data.attachment.StagedAttachment) {
        draftStore.removeStaged(currentDraftOwnerKey(), attachment)
    }

    fun consumeDraftPromptAdditions() {
        draftStore.consumePromptAdditions(currentDraftOwnerKey())
    }

    fun applyDraftPromptAdditions(ownerKey: String) {
        draftStore.applyPromptAdditions(ownerKey, com.niro.chat.data.attachment.AttachmentPrompt::append)
    }

    /** Where the loaded window starts: a conversation and the cursor of its oldest loaded row. */
    private data class PagingCursor(val conversationId: String, val fromRowId: Long)

    private val _pagingCursor = MutableStateFlow<PagingCursor?>(null)

    private val _paging = MutableStateFlow(MessagePagingState())

    /** Pages currently loaded for [PagingCursor.conversationId]; the 600-row window is a page count. */
    private var pagesLoaded: Int = 0

    /**
     * The loaded window as one live range, oldest first. Paging down only lowers the floor, so a
     * streaming write inside the window re-emits and a row inserted above it joins without a reload ,
     * the transcript is never a stitched list of snapshots that could miss the rows in between.
     */
    private val windowRows: Flow<List<MessageEntity>> = _pagingCursor.flatMapLatest { cursor ->
        if (cursor == null) flowOf(emptyList()) else repository.messagesFrom(cursor.conversationId, cursor.fromRowId)
    }

    /**
     * Paged transcript state. [MessagePagingState.messages] is the loaded window, oldest first, and is
     * valid on its own: the screen renders it with only the first page loaded.
     */
    val pagedMessages: StateFlow<MessagePagingState> =
        combine(windowRows, _paging) { rows, state -> state.copy(messages = rows) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MessagePagingState())

    /** The loaded window only, for renderers that take a plain list. */
    val messages: StateFlow<List<MessageEntity>> =
        pagedMessages.map { it.messages }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Loads the page below the window. Keyset, so nothing already shown can be repeated; a page that
     * comes back empty proves history ran out and turns [MessagePagingState.hasMore] off.
     */
    fun loadOlder() {
        val cursor = _pagingCursor.value ?: return
        val state = _paging.value
        if (state.loadingOlder || !state.hasMore || pagesLoaded >= ChatRepository.MESSAGE_WINDOW_PAGES) return
        _paging.value = state.copy(loadingOlder = true)
        viewModelScope.launch {
            val older = runCatching { repository.messagesPage(cursor.conversationId, cursor.fromRowId) }
                .getOrElse {
                    _errorText.value = "older messages could not be loaded: ${it.message}"
                    _paging.value = _paging.value.copy(loadingOlder = false)
                    return@launch
                }
            // The conversation may have been switched while the page was in flight.
            if (_pagingCursor.value != cursor) return@launch
            val floor = older.firstOrNull()?.seq
            if (floor == null) {
                _paging.value = _paging.value.copy(loadingOlder = false, hasMore = false)
                return@launch
            }
            pagesLoaded += 1
            _paging.value = _paging.value.copy(
                loadingOlder = false,
                hasMore = pagesLoaded < ChatRepository.MESSAGE_WINDOW_PAGES &&
                    repository.hasMessagesBefore(cursor.conversationId, floor),
            )
            _pagingCursor.value = PagingCursor(cursor.conversationId, floor)
        }
    }

    /**
     * Reads the first page of a conversation and anchors the window on its oldest row.
     *
     * An empty conversation still gets a cursor (`0`, below every real cursor) rather than no window:
     * otherwise the first answer of a brand-new chat would be inserted into a range nobody observes.
     */
    private suspend fun openWindow(conversationId: String?) {
        _pagingCursor.value = null
        _paging.value = MessagePagingState()
        pagesLoaded = 0
        // Branch, capsule, retrieval and routing facts belong to the conversation that produced them;
        // carrying them across a switch would label one chat with another chat's context.
        _compactCapsule.value = null
        _ragNote.value = null
        _routingReason.value = null
        _selectedBranchId.value = if (conversationId == null) {
            null
        } else {
            runCatching { repository.conversation(conversationId)?.selectedBranchId }.getOrNull()
        }
        if (conversationId == null) return
        val newest = repository.newestMessagePage(conversationId)
        if (_activeConversationId.value != conversationId) return
        val floor = newest.firstOrNull()?.seq ?: 0L
        pagesLoaded = if (newest.isEmpty()) 0 else 1
        _paging.value = MessagePagingState(
            hasMore = newest.isNotEmpty() && repository.hasMessagesBefore(conversationId, floor),
        )
        _pagingCursor.value = PagingCursor(conversationId, floor)
    }

    /** Persisted tool calls of the visible conversation; the transcript groups them by message id. */
    val toolCalls: StateFlow<List<com.niro.data.database.ToolCallEntity>> = _activeConversationId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repository.toolCalls(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Overlay of the *visible* conversation only. Runs are keyed by conversation inside the engine,
     * so a background conversation streaming in parallel can never paint over the open transcript.
     */
    val overlay: StateFlow<StreamingOverlay?> = _activeConversationId
        .flatMapLatest { id ->
            if (id == null) flowOf(null) else engine.overlayFor(ConversationId(id))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Token counts of the visible conversation's active (or latest) run, isolated per runId. */
    val usage: StateFlow<com.niro.chat.data.usage.UsageSnapshot?> =
        combine(_activeConversationId, overlay) { id, live -> id to live?.runId }
            .flatMapLatest { (id, liveRunId) ->
                when {
                    liveRunId != null -> container.usageLedger.observeRun(liveRunId)
                    id != null -> container.usageLedger.observeConversation(id)
                    else -> flowOf(null)
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Composer state of the visible conversation: Draft / Accepted / Queued / Preparing / Streaming /
     * Completed / Stopped / Failed, plus the FIFO queue. The UI renders this instead of guessing from
     * an overlay being null.
     */
    val sendState: StateFlow<SendState> = _activeConversationId
        .flatMapLatest { id ->
            if (id == null) flowOf(SendState()) else engine.sendStateFor(ConversationId(id))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SendState())

    private val _errorText = MutableStateFlow<String?>(null)
    val errorText: StateFlow<String?> = _errorText.asStateFlow()

    /* ----------------------------------------------------------------------------------------- */
    /* branch, compaction, retrieval, routing and subagent surfaces                               */
    /* ----------------------------------------------------------------------------------------- */

    /**
     * The branch the transcript resolves for the open conversation. `null` means the conversation
     * never made a branch decision, and then every row is rendered, exactly as before branching.
     */
    private val _selectedBranchId = MutableStateFlow<String?>(null)
    val selectedBranchId: StateFlow<String?> = _selectedBranchId.asStateFlow()

    /**
     * The capsule the last assembled request carried. Null when the context fit the window. The
     * transcript shows the counts, so compaction is a visible fact instead of a silent trim.
     */
    private val _compactCapsule = MutableStateFlow<CompactCapsule?>(null)
    val compactCapsule: StateFlow<CompactCapsule?> = _compactCapsule.asStateFlow()

    /**
     * The retrieval downgrade of the last request, when project context was injected as a keyword
     * fallback. Never cleared into a "hybrid" claim: absence means no fallback was reported.
     */
    private val _ragNote = MutableStateFlow<String?>(null)
    val ragNote: StateFlow<String?> = _ragNote.asStateFlow()

    /** The sentence that explains the model chosen for the last send. Null when routing kept it. */
    private val _routingReason = MutableStateFlow<String?>(null)
    val routingReason: StateFlow<String?> = _routingReason.asStateFlow()

    private val subagentCardsByConversation = MutableStateFlow<Map<String, List<SubagentCard>>>(emptyMap())

    /** Subagent cards of the visible conversation, oldest first. Another chat's cards never leak in. */
    val subagentCards: StateFlow<List<SubagentCard>> =
        combine(_activeConversationId, subagentCardsByConversation) { id, all ->
            if (id == null) emptyList() else all[id].orEmpty()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Routing rules, read per send so an edited policy applies to the next turn. */
    private val routingStore: ModelRoutingStore =
        ModelRoutingStore(File(container.appContext.filesDir, "model-routing.json"))

    /** Embedder configuration. Its defaults are "not configured", so nothing calls out unasked. */
    private val ragSettings: RagSettingsStore =
        RagSettingsStore(File(container.appContext.filesDir, "rag-settings.json"))

    private val embeddingIndexer: MessageEmbeddingIndexer = MessageEmbeddingIndexer(
        settings = { ragSettings.load() },
        embedder = {
            val config = ragSettings.load()
            if (!config.isConfigured) {
                null
            } else {
                CloudEmbedder(
                    config = EmbedderConfig(config.endpoint, config.model, config.credentialId),
                    credentials = EmbedderCredentialReader { id -> container.credentials.read(id) },
                    transport = HttpUrlEmbeddingTransport(),
                )
            }
        },
        // Resolved per write: the database is opened lazily so an unopenable file still reaches the
        // error screen instead of crashing the ViewModel constructor.
        dao = { container.database.embeddingDao() },
    )

    /**
     * Answers "may the composer clear?", and only ever answers yes once, for the submission that is
     * still current. A rejected send leaves the draft alone, and a late answer for an older
     * submission cannot erase text typed afterwards (see `SubmissionLedger`).
     */
    private val submissionLedger = SubmissionLedger()

    private val _draftClearToken = MutableStateFlow<Long?>(null)

    /** Changes only when a draft must be cleared; the value identifies which submission. */
    val draftClearToken: StateFlow<Long?> = _draftClearToken.asStateFlow()

    private fun rejectSubmission(ownerKey: String, token: Long, message: String) {
        submissionLedger.acknowledge(ownerKey, token, accepted = false)
        _errorText.value = message
    }

    private fun acknowledgeAccepted(
        ownerKey: String,
        token: Long,
        expectedRevision: Long,
        queued: Boolean,
    ) {
        when (submissionLedger.acknowledge(ownerKey, token, accepted = true, queued = queued)) {
            SubmissionLedger.Ack.CLEAR_DRAFT, SubmissionLedger.Ack.CLEAR_DRAFT_QUEUED -> {
                if (draftStore.acknowledge(ownerKey, token, expectedRevision = expectedRevision)) {
                    _draftClearToken.value = token
                }
            }
            SubmissionLedger.Ack.KEEP_DRAFT, SubmissionLedger.Ack.STALE -> Unit
        }
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<ConversationEntity>>(emptyList())
    val searchResults: StateFlow<List<ConversationEntity>> = _searchResults.asStateFlow()

    /**
     * Answer-version choice for the active conversation, keyed by the user message that produced the
     * answers: `parentMessageId -> assistant messageId the user wants to read`. Absent means "show the
     * newest". Persisted as a view preference - older answers are never deleted.
     */
    private val _versionSelection = MutableStateFlow<Map<String, String>>(emptyMap())
    val versionSelection: StateFlow<Map<String, String>> = _versionSelection.asStateFlow()

    /** Called by the UI when the user steps through the regenerated answers of one turn. */
    fun selectAnswerVersion(parentMessageId: String, messageId: String) {
        val conversationId = _activeConversationId.value ?: return
        viewModelScope.launch {
            container.settings.selectAnswerVersion(conversationId, parentMessageId, messageId)
        }
    }

    /**
     * Mirrors the stored choice for the active conversation. Collects the preference stream itself ,
     * keying only on conversation changes would persist a selection without re-rendering the turn the
     * user just switched (found on device, fixed here).
     */
    private fun observeVersionSelection() {
        viewModelScope.launch {
            combine(_activeConversationId, container.settings.answerSelection) { id, all -> id to all }
                .collect { (conversationId, all) ->
                    if (conversationId == null) {
                        _versionSelection.value = emptyMap()
                    } else {
                        val prefix = "$conversationId|"
                        _versionSelection.value = all
                            .filterKeys { it.startsWith(prefix) }
                            .mapKeys { (key, _) -> key.removePrefix(prefix) }
                    }
                }
        }
    }

    /**
     * Startup repair, then restore the conversation the user was actually working in.
     *
     * Deliberately does NOT create an empty conversation: doing so produced ghost rows that beat the
     * real one on `updatedAt` ordering and made a cold start look like the history had been lost. A
     * conversation is created lazily by the first send (or by New Chat).
     *
     * Idempotent per ViewModel: `MainActivity`'s `LaunchedEffect(Unit)` re-runs on configuration
     * recreation while this ViewModel survives, so a second call must not repair active runs again,
     * re-select a conversation, or install a second version-selection collector (DEF-02).
     */
    fun start() {
        if (!startupOnce.tryBegin()) return
        viewModelScope.launch {
            repository.recoverInterrupted(System.currentTimeMillis())
            val existing = repository.conversationsOnce()
            val target = existing.firstOrNull { repository.messageCount(it.id) > 0 } ?: existing.firstOrNull()
            _activeConversationId.value = target?.id
            target?.let { restoreQueuedFor(it.id) }
        }
        observeVersionSelection()
        observeToolRounds()
    }

    /**
     * Watches the visible conversation for a Run paused on a tool round and drives it.
     *
     * Launched as its own coroutine per emission because the round may block on the user's approval;
     * blocking the overlay collector would freeze the transcript while the sheet is open. Repeats are
     * safe: [ToolRoundDriver] remembers the call ids of a round and ignores a second sighting.
     */
    private fun observeToolRounds() {
        viewModelScope.launch {
            _activeConversationId
                .flatMapLatest { id ->
                    if (id == null) flowOf(null) else engine.overlayFor(ConversationId(id)).map { id to it }
                }
                .collect { pair ->
                    val (conversationId, overlay) = pair ?: return@collect
                    launch { advanceToolRound(conversationId, overlay) }
                }
        }
    }

    private suspend fun advanceToolRound(conversationId: String, overlay: StreamingOverlay?) {
        if (overlay == null) return
        if (overlay.state != RunState.WAITING_FOR_TOOL) {
            // A settled Run must not inherit its round counter, read journal, or leave an old prompt pending.
            if (overlay.state.isTerminal) {
                toolDriver.forget(overlay.runId)
                toolApprovals.cancelRun(overlay.runId)
                container.fileReadJournal.clearRun(overlay.runId)
            }
            return
        }
        if (overlay.pendingToolCalls.isEmpty()) return

        val roundStartedAt = System.currentTimeMillis()
        val scope = com.niro.core.contracts.ToolExecutionScope(
            runId = overlay.runId,
            conversationId = conversationId,
            policyRevision = container.policyRevision.get(),
        )
        when (val outcome = toolDriver.onWaitingForTool(overlay.runId, overlay.pendingToolCalls, scope)) {
            is ToolRoundOutcome.Produced -> {
                // Timing covers the whole round (gate + execution), which is what the audit row means.
                val records = outcome.results.map { result ->
                    ToolCallRecord(
                        callId = result.callId,
                        toolName = result.toolName,
                        arguments = result.argumentsJson,
                        output = result.output,
                        isError = result.isError,
                    )
                }
                val endedAt = System.currentTimeMillis()
                // A failed write must not cost the user the continuation; the round already ran.
                runCatching {
                    toolCallRecorder.recordRound(
                        runId = outcome.runId,
                        messageId = overlay.messageId,
                        records = records,
                        startedAtEpochMs = roundStartedAt,
                        endedAtEpochMs = endedAt,
                    )
                }.onFailure { _errorText.value = "tool round not persisted: ${it.message}" }

                val continuation = engine.continueWithToolResults(RunId(outcome.runId), outcome.results)
                if (continuation != ToolContinuation.ACCEPTED) {
                    _errorText.value = "tool round could not be resumed: $continuation"
                }
            }
            ToolRoundOutcome.Ignored -> Unit
        }
    }

    /**
     * Resolves pending confirmation through the single shared gate without mutating persistent grants.
     */
    fun approveToolCall() {
        toolApprovals.approveOnce()
    }

    fun denyToolCall() {
        toolApprovals.deny()
    }

    fun createConversation() {        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val id = UUID.randomUUID().toString()
            repository.createConversation(id, title = null, nowEpochMs = now)
            _activeConversationId.value = id
        }
    }

    fun selectConversation(id: String) {
        _activeConversationId.value = id
        // A queued turn queued before a process death lives in the store, not in memory; rebuilding
        // it here needs the provider resolved from the current settings.
        viewModelScope.launch { restoreQueuedFor(id) }
    }

    fun updateSearch(query: String) {
        _searchQuery.value = query
        viewModelScope.launch {
            _searchResults.value = if (query.isBlank()) emptyList() else repository.search(query)
        }
    }

    fun renameConversation(id: String, title: String) {
        viewModelScope.launch { repository.rename(id, title, System.currentTimeMillis()) }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            repository.deleteConversation(id)
            // A deleted thread must not keep a frozen prompt snapshot or orphaned draft forever.
            container.promptSessions.forget(id)
            val removedDraft = draftStore.markDeleted(id)
            submissionLedger.forget(id)
            container.usageLedger.forgetConversation(id)
            if (_activeConversationId.value == id) {
                _activeConversationId.value = conversations.value.firstOrNull { it.id != id }?.id
            }
            cleanupStagedFiles(removedDraft?.staged.orEmpty())
        }
    }

    private fun scheduleCleanupStagedFiles(candidates: List<com.niro.chat.data.attachment.StagedAttachment>) {
        if (candidates.isEmpty()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            cleanupStagedFiles(candidates)
        }
    }

    private suspend fun cleanupStagedFiles(candidates: List<com.niro.chat.data.attachment.StagedAttachment>) {
        if (candidates.isEmpty()) return
        val keepStoredNames = buildSet {
            addAll(draftStore.referencedStoredNames())
            runCatching { container.database.attachmentDao().referencedStoredNames() }
                .getOrNull()
                ?.let(::addAll)
        }
        val keepSandboxPaths = draftStore.referencedSandboxPaths()
        val stager = com.niro.chat.data.attachment.AttachmentStager(
            com.niro.chat.data.attachment.AttachmentStore(File(container.appContext.filesDir, "attachments")),
            com.niro.tool.builtin.Sandbox.under(container.appContext.filesDir),
        )
        stager.deleteUnreferenced(
            attachments = candidates,
            keepStoredNames = keepStoredNames,
            keepSandboxPaths = keepSandboxPaths,
        )
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch { repository.deleteMessageSubtree(messageId) }
    }

    fun clearError() {
        _errorText.value = null
    }

    /**
     * The system prompt for a turn: the frozen session snapshot (memory, user notes, installed
     * skills) plus the project's own instructions when this chat is filed under one.
     *
     * Read on every send, and the snapshot itself is frozen per conversation: editing a note
     * mid-conversation changes the next conversation, never the one already in flight.
     */
    private suspend fun systemPrompt(
        settings: com.niro.chat.data.AppSettings,
        conversationId: String = _activeConversationId.value.orEmpty(),
    ): String {
        val base = container.promptSessions.sessionFor(conversationId, settings).systemPrompt
        val project = if (conversationId.isEmpty()) {
            null
        } else {
            runCatching { container.projects.systemInstructionsForConversation(conversationId) }.getOrNull()
        }
        return when {
            project.isNullOrBlank() -> base
            base.isEmpty() -> project
            else -> base + "\n\n" + project
        } + modeSuffix()
    }

    /**
     * What the selected mode and the active persona add to every turn.
     *
     * Appended after the frozen snapshot and the project instructions: a mode is a per-turn choice, so
     * it must not be baked into a snapshot that outlives it.
     */
    private fun modeSuffix(): String {
        val parts = ArrayList<String>(2)
        runCatching { com.niro.chat.data.modes.modeInstructions(container.generationModes.state.value) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let(parts::add)
        runCatching { container.promptLibrary.state.value.activePersona?.instructions }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let(parts::add)
        return if (parts.isEmpty()) "" else "\n\n" + parts.joinToString("\n\n")
    }

    /** The question the `clarify` tool is parked on, if any. Nothing here answers on the user's behalf. */
    val clarification: StateFlow<com.niro.core.contracts.PendingClarification?> =
        container.clarificationChannel.pending

    fun answerClarification(answer: com.niro.core.contracts.ClarificationAnswer) {
        container.clarificationChannel.submit(answer)
    }

    /** Dismissing is not an answer: the tool stays parked and the turn cannot silently continue. */
    fun dismissClarification() {
        container.clarificationChannel.cancel()
    }

    /**
     * Admits one scheduled turn in its own conversation and returns its run id.
     *
     * No queueing: a schedule that fires while another run is busy reports the failure and tries
     * again on its next cron slot, which is better than an unbounded queue of prompts nobody asked
     * for right now.
     */
    private suspend fun runScheduledTask(task: com.niro.tool.builtin.ScheduledTaskView): String {
        val settings = container.currentSettings()
        val providerId = settings.activeProviderId ?: error("no provider is configured for a scheduled run")
        val modelId = settings.activeModelId ?: error("no model is selected for a scheduled run")
        val provider = container.llmProvider(providerId)
            ?: error("provider $providerId cannot send requests for a scheduled run")
        val now = System.currentTimeMillis()
        val conversationId = UUID.randomUUID().toString()
        repository.createConversation(conversationId, title = task.name, nowEpochMs = now)
        val prompt = container.promptSessions.sessionFor(conversationId, settings).systemPrompt
        val history = budgetedHistory(
            messages = providerHistory(repository.messagesOnce(conversationId)),
            provider = provider,
            modelId = modelId,
            systemPrompt = prompt,
        )
        val admission = engine.sendOrQueue(
            conversationId = ConversationId(conversationId),
            text = task.prompt,
            provider = provider,
            credential = credentialOrReport(providerId) ?: error("the stored credential could not be read"),
            modelId = ModelId(modelId),
            systemPrompt = prompt,
            history = history,
            options = generationOptions(settings),
            queueIfBusy = false,
        )
        return when (admission) {
            is SendAdmission.Direct -> admission.runId.value
            is SendAdmission.Queued -> error("a scheduled run cannot be queued")
            is SendAdmission.Rejected -> error("the scheduled run was rejected: ${admission.reason}")
        }
    }

    /** Continue a turn parked by a spent iteration budget. Nothing else re-drives it. */
    fun continueAfterBudget() {
        val runId = overlay.value?.runId ?: return
        container.fileReadJournal.clearRun(runId)
        engine.continueAfterBudget(RunId(runId))
    }

    /**
     * The platform reads the service from the manifest, so dependencies cannot be injected: this
     * bridge is how it snapshots the live answer or cancels the Run.
     */
    init {
        viewModelScope.launch {
            _activeConversationId.collectLatest { openWindow(it) }
        }
        // A scheduled run starts in the background, so the schedule cannot call send(): that would
        // move the user's view. This owns its own conversation and returns the run id it admitted.
        com.niro.chat.schedule.ScheduledTasksProvider.executor =
            com.niro.chat.schedule.ScheduledRunExecutor { task -> runCatching { runScheduledTask(task) } }
        // A CONVERSATION-scope grant must apply to the chat the user is actually looking at.
        viewModelScope.launch {
            _activeConversationId.collect { id ->
                container.currentConversationId = id
                toolApprovals.setActiveConversation(id)
            }
        }
        com.niro.chat.service.AgentRunBridgeProvider.install(
            object : com.niro.chat.service.AgentRunBridge {
                override suspend fun flushCheckpoint(runId: String): com.niro.chat.service.AgentCheckpoint? {
                    val conversationId = runCatching {
                        container.database.chatDao().run(runId)?.conversationId
                    }.getOrNull() ?: return null
                    val live = engine.overlayFor(ConversationId(conversationId)).value ?: return null
                    // A different Run in the same conversation means this one already settled.
                    if (live.runId != runId) return null
                    return com.niro.chat.service.AgentCheckpoint(
                        runId = runId,
                        conversationId = conversationId,
                        messageId = live.messageId,
                        content = live.text,
                        reasoning = live.thinking,
                        pendingToolCallIds = live.pendingToolCalls.map { call -> call.callId },
                    )
                }

                override fun cancel(runId: String) {
                    viewModelScope.launch {
                        val conversationId = runCatching {
                            container.database.chatDao().run(runId)?.conversationId
                        }.getOrNull() ?: return@launch
                        engine.stop(ConversationId(conversationId))
                    }
                }
            },
        )
        installSubagentObservation()
    }

    /**
     * Replaces the builtin `delegate_task` with the same tool plus card reporting.
     *
     * The runtime hands its per-step detail only to its own caller, and the builtin tool keeps that
     * result to itself, so a transcript could say "subagent completed" and nothing else. Replacing
     * the registry entry is the smallest way to see it without changing another module: arguments,
     * refusals and result text stay identical, which the parity test asserts against the builtin.
     */
    private fun installSubagentObservation() {
        val existing = container.toolRegistry.get(SUBAGENT_TOOL_NAME) ?: return
        container.toolRegistry.unregister(SUBAGENT_TOOL_NAME)
        val runtime = SubagentRuntime(
            model = com.niro.chat.agent.LlmSubagentModel { subagentSession() },
            registry = container.toolRegistry,
        )
        val installed = ObservedDelegateTaskTool(
            runtime = runtime,
            conversationId = { _activeConversationId.value },
            onCard = { conversationId: String?, card: SubagentCard ->
                if (conversationId != null) {
                    val current = subagentCardsByConversation.value
                    val cards = (current[conversationId].orEmpty() + card).takeLast(MAX_SUBAGENT_CARDS)
                    subagentCardsByConversation.value = current + (conversationId to cards)
                }
            },
        )
        runCatching { container.toolRegistry.register(installed) }.onFailure { failure ->
            // Never leave the surface without the tool it advertised before this ran.
            runCatching { container.toolRegistry.register(existing) }
            _errorText.value = "delegate_task could not be observed: ${failure.message}"
        }
    }

    /** The provider/model/secret one subagent turn uses, or null when this build cannot run one. */
    private suspend fun subagentSession(): com.niro.chat.agent.LlmSubagentModel.Session? {
        val current = container.currentSettings()
        val providerId = current.activeProviderId ?: return null
        val modelId = current.activeModelId ?: return null
        val provider = container.llmProvider(providerId) ?: return null
        val isLocal = providerId == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID
        val credential = if (isLocal) com.niro.core.contracts.ProviderCredential("") else container.providers.credentialFor(providerId)
        if (!isLocal && credential.secret.isEmpty()) return null
        return com.niro.chat.agent.LlmSubagentModel.Session(provider, modelId, credential)
    }

    /**
     * @param staged chips from the composer. Converted to wire payloads here, before admission, so an
     * unreadable image is reported instead of being silently dropped from the turn.
     */
    fun send(text: String, staged: List<com.niro.chat.data.attachment.StagedAttachment> = emptyList()) {
        // Registered synchronously before coroutine suspension: captures owner conversation/new-draft
        // key, revision, and per-owner submission token so post-send edits and chat switches never race.
        val capturedConversationId = _activeConversationId.value
        val initialOwnerKey = capturedConversationId ?: _newChatDraftKey.value
        val capturedDraft = draftStore.draftFor(initialOwnerKey)
        val expectedRevision = if (capturedDraft.text == text && capturedDraft.staged == staged) {
            capturedDraft.revision
        } else {
            -1L
        }
        val submissionToken = submissionLedger.begin(initialOwnerKey)
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            var ownerKey = initialOwnerKey
            // Create the conversation inside the same coroutine as the send: a first message must not
            // be lost to a "try again" round trip.
            val conversationId = capturedConversationId ?: run {
                val id = UUID.randomUUID().toString()
                repository.createConversation(id, title = null, nowEpochMs = now)
                draftStore.migrateDraft(initialOwnerKey, id)
                submissionLedger.migrate(initialOwnerKey, id)
                ownerKey = id
                if (_newChatDraftKey.value == initialOwnerKey) {
                    _newChatDraftKey.value = draftStore.newDraftSlotKey()
                }
                if (_activeConversationId.value == null) {
                    _activeConversationId.value = id
                }
                id
            }
            val settings = container.currentSettings()
            val currentProviderId = settings.activeProviderId
            val currentModelId = settings.activeModelId
            if (currentProviderId == null) { rejectSubmission(ownerKey, submissionToken, "no provider configured"); return@launch }
            if (currentModelId == null) { rejectSubmission(ownerKey, submissionToken, "no model selected"); return@launch }

            // Smart model routing: a rule may name another provider/model for this prompt. No rule and
            // no default route means the model the user picked stays, and nothing is announced. A rule
            // that names a provider this build cannot reach keeps the current model and says so.
            val policy = runCatching { routingStore.load() }.getOrDefault(RoutingPolicy())
            val candidate = com.niro.chat.data.routing.ModelRouter.decide(text, policy)?.route?.providerId
            val configuredProviders = if (candidate == null) emptySet() else runCatching {
                container.providerConfigs(includeLocal = candidate == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID)
                    .map { it.id }.toSet()
            }.getOrDefault(setOf(currentProviderId))
            val choice = ChatRequestPlan.route(
                current = ModelRoute(currentProviderId, currentModelId),
                policy = policy,
                prompt = text,
                available = { route -> route.providerId in configuredProviders },
            )
            val providerId = choice.route.providerId
            val modelId = choice.route.modelId
            if (_activeConversationId.value == conversationId) {
                _routingReason.value = choice.reason
            }

            val provider = container.llmProvider(providerId)
            if (provider == null) {
                rejectSubmission(ownerKey, submissionToken, "provider $providerId cannot send requests yet")
                return@launch
            }
            if (!com.niro.chat.data.attachment.AttachmentPrompt.canSendDocuments(staged, provider.capabilities().tools, text)) {
                rejectSubmission(ownerKey, submissionToken, com.niro.chat.data.attachment.AttachmentPrompt.DOCUMENT_TOOLS_ERROR)
                return@launch
            }

            // Project retrieval runs before the request is assembled; the block itself carries the
            // mode that produced it, so a keyword-only fallback cannot pass for a hybrid answer.
            val project = runCatching { container.projects.projectForConversation(conversationId) }.getOrNull()
            val ragBlock = project?.let { prepareProjectContext(it.id, text) }
            val prompt = buildString {
                append(systemPrompt(settings, conversationId))
                if (ragBlock != null) append("\n\n").append(ragBlock.text)
            }

            val history = budgetedHistory(
                // The prompt needs the whole turn history, not the paged window the screen holds.
                messages = providerHistory(repository.messagesOnce(conversationId)),
                provider = provider,
                modelId = modelId,
                systemPrompt = prompt,
                conversationId = conversationId,
            )
            // An image that cannot be read back must stop the turn: sending the text alone would tell
            // the model about a picture it never received.
            val pendingAttachments = if (staged.isEmpty()) emptyList() else {
                container.attachments.pendingPayload(staged).getOrElse { error ->
                    rejectSubmission(ownerKey, submissionToken, error.message ?: "attachment could not be read")
                    return@launch
                }
            }
            val admission = engine.sendOrQueue(
                conversationId = ConversationId(conversationId),
                text = text,
                provider = provider,
                credential = credentialOrReport(providerId) ?: run {
                    submissionLedger.acknowledge(ownerKey, submissionToken, accepted = false)
                    return@launch
                },
                modelId = ModelId(modelId),
                systemPrompt = prompt,
                history = history,
                options = generationOptions(settings),
                pendingAttachments = pendingAttachments,
                queueIfBusy = true,
            )
            when (admission) {
                is SendAdmission.Direct -> {
                    _errorText.value = null
                    acknowledgeAccepted(ownerKey, submissionToken, expectedRevision, queued = false)
                    container.fileReadJournal.clearRun(admission.runId.value)
                    container.startRunNotification(
                        runId = admission.runId.value,
                        conversationId = conversationId,
                        messageId = admission.userMessageId.value,
                    )
                    // Index the question now and the answer when it settles. The conversation's title
                    // is written by the compare-and-set after the first answer exists, never here.
                    viewModelScope.launch {
                        indexStoredMessages(conversationId, listOf(admission.userMessageId.value))
                    }
                    afterAnswer(conversationId, admission.runId.value, titleRequest = text)
                }
                is SendAdmission.Queued -> {
                    _errorText.value = null
                    acknowledgeAccepted(ownerKey, submissionToken, expectedRevision, queued = true)
                }
                is SendAdmission.Rejected -> {
                    submissionLedger.acknowledge(ownerKey, submissionToken, accepted = false)
                    _errorText.value = when (admission.reason) {
                        SendResult.RejectedBusy -> "still answering - stop it first"
                        SendResult.RejectedEmpty -> null
                        SendResult.RejectedNoProvider -> "no provider configured"
                        SendResult.RejectedNoModel -> "no model selected"
                        is SendResult.Accepted -> null
                    }
                }
            }
            engine.lastError.value?.let { error ->
                _errorText.value = error.message ?: error::class.simpleName
            }
        }
    }

    /** Stops the visible conversation only; other conversations keep streaming in the background. */
    fun stop() {
        val conversationId = _activeConversationId.value
        if (conversationId == null) {
            toolApprovals.cancelPending()
            engine.stop()
        } else {
            toolApprovals.cancelConversation(conversationId)
            engine.stop(ConversationId(conversationId))
        }
    }

    /** Regenerate the answer for the user message that produced [assistantMessageId]. */
    fun regenerate(assistantMessageId: String) {
        val conversationId = _activeConversationId.value ?: return
        viewModelScope.launch {
            // Regeneration cuts history at a specific turn, so it reads the full list once instead of
            // relying on the paged window the screen currently holds.
            val all = repository.messagesOnce(conversationId)
            val assistant = all.firstOrNull { it.id == assistantMessageId } ?: return@launch
            val userMessage = assistant.parentMessageId?.let { parentId -> all.firstOrNull { it.id == parentId } }
                ?: all.lastOrNull { it.role == "USER" }
                ?: return@launch
            regenerateForUser(conversationId, userMessage.id)
        }
    }

    /**
     * Produces a fresh answer for an existing user turn.
     *
     * Shared by "Regenerate" and by the canonical edit: after an edit the old answer is gone, so the
     * edited question must be answered again or the transcript would end on a question the app
     * silently stopped answering.
     */
    private suspend fun regenerateForUser(conversationId: String, userMessageId: String) {
        val all = repository.messagesOnce(conversationId)
        val userMessage = all.firstOrNull { it.id == userMessageId } ?: return
        val settings = container.currentSettings()
        val providerId = settings.activeProviderId ?: run { _errorText.value = "no provider configured"; return }
        val modelId = settings.activeModelId ?: run { _errorText.value = "no model selected"; return }
        val provider = container.llmProvider(providerId) ?: run {
            _errorText.value = "provider $providerId cannot send requests yet"
            return
        }
        val project = runCatching { container.projects.projectForConversation(conversationId) }.getOrNull()
        val ragBlock = project?.let { prepareProjectContext(it.id, userMessage.content) }
        val prompt = buildString {
            append(systemPrompt(settings))
            if (ragBlock != null) append("\n\n").append(ragBlock.text)
        }
        val history = budgetedHistory(
            messages = historyUpToUser(all, userMessage.id),
            provider = provider,
            modelId = modelId,
            systemPrompt = prompt,
            conversationId = conversationId,
        )
        val result = engine.regenerate(
            previousUserMessage = userMessage.toModel(),
            provider = provider,
            credential = credentialOrReport(providerId) ?: return,
            modelId = ModelId(modelId),
            history = history,
            systemPrompt = prompt,
            options = generationOptions(settings),
        )
        if (result is SendResult.RejectedBusy) _errorText.value = "still answering - stop it first"
        if (result is SendResult.Accepted) {
            container.fileReadJournal.clearRun(result.runId.value)
            // The new answer becomes the active one, otherwise the persisted choice of an older
            // version would re-assert itself the moment the new answer stops streaming.
            val newRow = repository.newestMessagePage(conversationId).firstOrNull { it.runId == result.runId.value }
            if (newRow != null) {
                container.settings.selectAnswerVersion(conversationId, userMessage.id, newRow.id)
            }
            afterAnswer(conversationId, result.runId.value, titleRequest = null)
        }
    }


    /**
     * Per-send parameters the settings screen exposes. Null means "provider default" and must stay
     * null all the way to the request; the engine forwards both fields verbatim.
     */
    private suspend fun generationOptions(settings: com.niro.chat.data.AppSettings): GenerationOptions {
        // Reads the stored search mode on every send: turning search on must affect the next turn, not
        // the next process. Off by default, so a fresh install sends no search tool and no flag.
        val searchOn = container.searchSettings.settings.first().mode != com.niro.chat.data.SearchMode.OFF
        val selection = container.generationModes.state.value
        val effort = when (selection.thinkingEffort) {
            com.niro.chat.data.modes.ThinkingEffort.MINIMAL -> com.niro.core.contracts.ReasoningEffort.MINIMAL
            com.niro.chat.data.modes.ThinkingEffort.LOW -> com.niro.core.contracts.ReasoningEffort.LOW
            com.niro.chat.data.modes.ThinkingEffort.MEDIUM -> com.niro.core.contracts.ReasoningEffort.MEDIUM
            com.niro.chat.data.modes.ThinkingEffort.HIGH -> com.niro.core.contracts.ReasoningEffort.HIGH
            com.niro.chat.data.modes.ThinkingEffort.MAX -> com.niro.core.contracts.ReasoningEffort.MAX
        }
        return GenerationOptions(
            temperature = settings.temperature,
            maxOutputTokens = settings.maxOutputTokens,
            thinkingEnabled = selection.composerMode != com.niro.chat.data.modes.ComposerMode.FAST,
            reasoningEffort = effort,
            // The model can only call what it was told exists, so the registry is the source of truth.
            tools = container.toolRegistry.schemas(),
            webSearchEnabled = searchOn,
        )
    }

    /**
     * A stored credential that cannot be decrypted must be reported, not silently downgraded to an
     * unauthenticated request: the user would otherwise see a provider 401 and have no idea why.
     */
    private fun credentialOrReport(providerId: String): com.niro.core.contracts.ProviderCredential? {
        if (providerId == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID) {
            return com.niro.core.contracts.ProviderCredential("")
        }
        val credential = container.providers.credentialFor(providerId)
        val failure = container.providers.secretsUnreadable[providerId]
        if (failure != null && credential.secret.isEmpty()) {
            _errorText.value = "the stored key for $providerId could not be read ($failure) - re-enter it in Settings"
            return null
        }
        return credential
    }

    /**
     * What the provider may see for a new send: the branch the user is currently reading
     * (`core:presentation.providerHistory`), with blank assistant rows removed (an empty or failed
     * answer must not be replayed as if the model had said nothing). The engine appends the new user
     * turn itself, so the request ends with the user's message.
     */
    private fun providerHistory(all: List<MessageEntity>): List<Message> =
        com.niro.core.presentation.providerHistory(all.map { it.toModel() }, _versionSelection.value)

    /**
     * History for regenerating the answer to [userMessageId]: the selected chain up to and including
     * that user turn (`core:presentation.regenerateHistory`). Without the cut, the request would end
     * with the previous assistant answer and every later turn would leak in as context.
     */
    private fun historyUpToUser(all: List<MessageEntity>, userMessageId: String): List<Message> =
        regenerateHistory(all.map { it.toModel() }, MessageId(userMessageId), _versionSelection.value)

    /**
     * Fits a request inside the selected model's window, compacting first when the projection says
     * the context is over its threshold.
     *
     * Trimming and compaction shape this request only; durable rows stay untouched, so nothing here
     * can drop conversation history. [conversationId] names the transcript that shows the capsule,
     * and is null for a turn whose conversation is not on screen (a scheduled run).
     */
    private fun budgetedHistory(
        messages: List<Message>,
        provider: com.niro.core.contracts.LlmProvider,
        modelId: String,
        systemPrompt: String?,
        conversationId: String? = null,
    ): List<Message> {
        val window = provider.knownModels().firstOrNull { it.modelId.value == modelId }?.contextWindowTokens
            ?: DEFAULT_CONTEXT_WINDOW_TOKENS
        val planned = ChatRequestPlan.context(
            systemPrompt = systemPrompt,
            messages = messages,
            policy = ContextPolicy(contextWindowTokens = window),
        )
        if (conversationId != null && conversationId == _activeConversationId.value) {
            // Visible, not silent: the row is the evidence of what the request carried.
            _compactCapsule.value = planned.capsule
        }
        return planned.messages
    }

    /**
     * Retrieves project context for one message and remembers the downgrade it reported.
     *
     * Returns null when there is nothing worth injecting, and then no note is shown either: an empty
     * "no embedder configured" banner on every turn of a project chat would be noise, not honesty.
     */
    private suspend fun prepareProjectContext(projectId: String, query: String): ProjectContextBlock? {
        val config = ragSettings.load()
        val embedder = if (config.isConfigured) {
            CloudEmbedder(
                config = EmbedderConfig(config.endpoint, config.model, config.credentialId),
                credentials = EmbedderCredentialReader { id -> container.credentials.read(id) },
                transport = HttpUrlEmbeddingTransport(),
            )
        } else {
            null
        }
        val rag = HybridProjectRag(
            keywords = RoomProjectKeywordSearch(container.database.projectSearchDao()),
            index = if (embedder == null) null else RoomEmbeddingIndex(container.database.embeddingDao()),
            embedder = embedder,
            embeddingModel = if (embedder == null) "" else config.model,
        )
        val result = runCatching { rag.search(query, projectId) }.getOrNull() ?: return null
        val block = projectContextBlock(result)
        _ragNote.value = block?.note
        return block
    }

    /**
     * Stores the vector of the given rows, off unless an embedder is configured.
     *
     * Best effort by design: a failed embedding must not cost the user the turn. The retrieval layer
     * is the place that reports a degraded index, and it does so in words (see [ProjectContextBlock]).
     */
    private suspend fun indexStoredMessages(conversationId: String, messageIds: List<String>) {
        if (messageIds.isEmpty() || !ragSettings.load().isConfigured) return
        val projectId = runCatching { container.projects.projectForConversation(conversationId)?.id }.getOrNull()
        val rows = runCatching { repository.messagesOnce(conversationId) }.getOrDefault(emptyList())
            .filter { it.id in messageIds }
        rows.forEach { row ->
            runCatching {
                embeddingIndexer.index(
                    messageId = row.id,
                    conversationId = row.conversationId,
                    projectId = projectId,
                    text = row.content,
                    nowEpochMs = System.currentTimeMillis(),
                )
            }
        }
    }

    /**
     * Waits for one Run's answer to become durable, then indexes it and, when [titleRequest] is the
     * first turn, lets the compare-and-set name the conversation.
     *
     * The title is deliberately not written on send: a user rename that happens while the model is
     * answering must survive, and a turn that never produced an answer must not name the thread.
     */
    private fun afterAnswer(conversationId: String, runId: String, titleRequest: String?) {
        viewModelScope.launch {
            val rows = runCatching {
                repository.messages(conversationId).first { all ->
                    all.any { it.runId == runId && MessageStatus.isTerminal(it.status) }
                }
            }.getOrNull() ?: return@launch
            rows.firstOrNull { it.runId == runId }?.let { answer ->
                indexStoredMessages(conversationId, listOf(answer.id))
            }
            if (titleRequest == null) return@launch
            val currentTitle = runCatching { repository.conversation(conversationId)?.title }.getOrNull()
            val candidate = ChatRequestPlan.autoTitle(currentTitle, titleRequest) ?: return@launch
            container.autoTitle.apply(
                conversationId = conversationId,
                candidate = candidate,
                previousAutoTitle = null,
                nowEpochMs = System.currentTimeMillis(),
            )
        }
    }

    /* ----------------------------------------------------------------------------------------- */
    /* edit, branch, fork and rewind                                                              */
    /* ----------------------------------------------------------------------------------------- */

    /**
     * Rewrites the newest user message and answers it again.
     *
     * The service replaces the row and drops the answer that followed it in one transaction, so the
     * transcript never shows two versions of the same question. A refusal is reported in words.
     */
    fun editUserMessage(messageId: String, newText: String) {
        val conversationId = _activeConversationId.value ?: return
        viewModelScope.launch {
            val busy = busyRefusal(runCatching { repository.activeRuns(conversationId) }.getOrDefault(emptyList()).isNotEmpty())
            if (busy != null) {
                _errorText.value = busy
                return@launch
            }
            when (val result = container.branches.editUserMessage(messageId, newText, System.currentTimeMillis())) {
                is BranchResult.Edited -> {
                    _errorText.value = null
                    regenerateForUser(conversationId, result.messageId)
                }
                is BranchResult.Refused -> _errorText.value = branchRefusalMessage(result.reason)
                else -> _errorText.value = "the edit did not change this conversation"
            }
        }
    }

    /** Records [messageId]'s branch as the one the transcript resolves. */
    fun selectBranch(messageId: String) {
        val conversationId = _activeConversationId.value ?: return
        viewModelScope.launch {
            val busy = busyRefusal(runCatching { repository.activeRuns(conversationId) }.getOrDefault(emptyList()).isNotEmpty())
            if (busy != null) {
                _errorText.value = busy
                return@launch
            }
            if (!container.branches.selectMessageBranch(conversationId, messageId)) {
                _errorText.value = "that message has no branch to show"
                return@launch
            }
            _errorText.value = null
            _selectedBranchId.value = runCatching {
                repository.conversation(conversationId)?.selectedBranchId
            }.getOrNull()
        }
    }

    /**
     * Copies the chain that ends at [messageId] into a new conversation and opens it.
     *
     * Only the ancestry of that message is copied: forking "from here" means leaving the tail
     * behind, not carrying it along. One transaction, so a refused row leaves no half-fork.
     */
    fun forkFromMessage(messageId: String) {
        val conversationId = _activeConversationId.value ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val busy = busyRefusal(runCatching { repository.activeRuns(conversationId) }.getOrDefault(emptyList()).isNotEmpty())
            if (busy != null) {
                _errorText.value = busy
                return@launch
            }
            val rows = runCatching { repository.messagesOnce(conversationId) }.getOrDefault(emptyList())
            val chain = prefixPath(rows, messageId)
            if (chain.isNullOrEmpty()) {
                _errorText.value = branchRefusalMessage(BranchRefusal.MESSAGE_NOT_FOUND)
                return@launch
            }
            val source = runCatching { repository.conversation(conversationId) }.getOrNull()
                ?: run {
                    _errorText.value = branchRefusalMessage(BranchRefusal.CONVERSATION_NOT_FOUND)
                    return@launch
                }
            val forkId = UUID.randomUUID().toString()
            val remapped = chain.associate { it.id to UUID.randomUUID().toString() }
            val title = source.title?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it (fork)" } ?: "Fork"
            val written = runCatching {
                container.database.withTransaction {
                    container.database.chatDao().insertConversation(
                        ConversationEntity(
                            id = forkId,
                            title = title,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now,
                            selectedBranchId = source.selectedBranchId,
                            projectId = source.projectId,
                        ),
                    )
                    chain.forEach { message ->
                        container.database.chatDao().insertMessageRestored(
                            id = remapped.getValue(message.id),
                            conversationId = forkId,
                            parentMessageId = message.parentMessageId?.let(remapped::get),
                            branchId = message.branchId,
                            role = message.role,
                            content = message.content,
                            reasoning = message.reasoning,
                            finalizedAtEpochMs = message.finalizedAtEpochMs,
                            createdAtEpochMs = message.createdAtEpochMs,
                            runId = null,
                            status = if (MessageStatus.isTerminal(message.status)) {
                                message.status
                            } else {
                                MessageStatus.CANCELLED
                            },
                            errorCode = message.errorCode,
                            textVersion = message.textVersion,
                        )
                    }
                }
            }
            if (written.isFailure) {
                _errorText.value = "the conversation could not be forked: ${written.exceptionOrNull()?.message}"
                return@launch
            }
            _errorText.value = null
            _activeConversationId.value = forkId
        }
    }

    /** Drops everything after [messageId], keeping that message. The UI confirms before calling. */
    fun rewindToMessage(messageId: String) {
        val conversationId = _activeConversationId.value ?: return
        viewModelScope.launch {
            val busy = busyRefusal(runCatching { repository.activeRuns(conversationId) }.getOrDefault(emptyList()).isNotEmpty())
            if (busy != null) {
                _errorText.value = busy
                return@launch
            }
            when (val result = container.branches.rewindAfter(messageId, System.currentTimeMillis())) {
                is BranchResult.Rewound -> _errorText.value = if (result.removedMessages == 0) {
                    "nothing to rewind: that is already the last message"
                } else {
                    null
                }
                is BranchResult.Refused -> _errorText.value = branchRefusalMessage(result.reason)
                else -> _errorText.value = "the conversation could not be rewound"
            }
        }
    }

    /**
     * Rebuilds the turns that were queued when the process died and starts the oldest one. The
     * provider configuration cannot be persisted, so it is resolved from the current settings here.
     */
    private suspend fun restoreQueuedFor(conversationId: String) {
        val settings = container.currentSettings()
        val providerId = settings.activeProviderId ?: return
        val modelId = settings.activeModelId ?: return
        val provider = container.llmProvider(providerId) ?: return
        val conversation = ConversationId(conversationId)
        if (engine.activeRunIdFor(conversation) != null) return
        val durable = repository.messagesOnce(conversationId).map { it.toModel() }
        engine.restoreQueuedTurns(
            conversationId = conversation,
            provider = provider,
            credential = container.providers.credentialFor(providerId),
            modelId = ModelId(modelId),
            systemPrompt = systemPrompt(settings),
            historyFor = { record ->
                record.parentMessageId?.let { parent -> regenerateHistory(durable, parent, _versionSelection.value) }
                    ?: emptyList()
            },
        )
    }

    /**
     * Re-runs the last failed attempt by *retrying its Run*: the engine reuses the durable user
     * message, so no second user turn can appear. Falls back to plain regeneration when the Run id
     * is unknown (for example a run imported from another install).
     */
    fun retryLast() {
        viewModelScope.launch {
            // Reads the full history once: the retried turn may sit far above the paged window.
            val conversationId = _activeConversationId.value ?: return@launch
            val all = repository.messagesOnce(conversationId)
            val lastAssistant = all.lastOrNull { it.role == "ASSISTANT" } ?: return@launch
            val runId = lastAssistant.runId
            if (runId == null) {
                regenerate(lastAssistant.id)
                return@launch
            }
            val settings = container.currentSettings()
            val providerId = settings.activeProviderId
            val modelId = settings.activeModelId
            val provider = providerId?.let { container.llmProvider(it) }
            val result = engine.retry(
                runId = RunId(runId),
                previousUserMessage = lastAssistant.parentMessageId
                    ?.let { parent -> all.firstOrNull { it.id == parent } }
                    ?.toModel(),
                provider = provider,
                credential = providerId?.let { credentialOrReport(it) }
                    ?: com.niro.core.contracts.ProviderCredential(""),
                modelId = modelId?.let(::ModelId),
                history = historyUpToUser(all, lastAssistant.parentMessageId ?: lastAssistant.id),
                systemPrompt = systemPrompt(settings),
                options = generationOptions(settings),
            )
            when (result) {
                null -> {
                    _errorText.value = "cannot retry this answer - run not found"
                    regenerate(lastAssistant.id)
                }
                SendResult.RejectedBusy -> _errorText.value = "still answering - stop it first"
                else -> _errorText.value = null
            }
        }
    }
}
