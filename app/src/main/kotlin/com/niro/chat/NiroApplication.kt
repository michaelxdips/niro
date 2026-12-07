package com.niro.chat

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.niro.chat.data.AppSettings
import com.niro.chat.data.ChatRepository
import com.niro.chat.data.CustomProviderConfig
import com.niro.chat.data.KnownModel
import com.niro.chat.data.ProviderCatalog
import com.niro.chat.data.ProviderConfig
import com.niro.chat.data.ProviderFactory
import com.niro.chat.data.SettingsStore
import com.niro.chat.data.ToolPermissionStore
import java.io.File
import com.niro.chat.security.SecureCredentialStore
import com.niro.core.contracts.LlmProvider
import com.niro.provider.cloud.RetryingProvider
import com.niro.core.tools.PermissionEffect
import com.niro.core.tools.PermissionRule
import com.niro.core.tools.RuleBasedAuthorization
import com.niro.core.tools.ToolTier
import com.niro.core.tools.ToolAuthorization
import com.niro.core.tools.ToolRegistry
import com.niro.tool.builtin.BuiltinTools
import com.niro.tool.builtin.Sandbox
import com.niro.data.database.ChatDatabase
import com.niro.data.database.DatabasePreflight
import com.niro.data.database.security.CredentialRead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Manual dependency container: one composition root, no generated graph. Every dependency is
 * reachable from here, which keeps the wiring auditable at this size (DECISIONS.md D-003).
 */
class AppContainer(private val context: Context) {

    /**
     * Non-null when the stored database could not be opened (from a future build, or not ours). The
     * app must show this instead of crashing or silently starting with an empty database.
     */
    var databaseOpenError: String? = null
        private set

    /**
     * Lazily built so an unopenable file never reaches Room: when the preflight below classifies the
     * stored database as unreadable or from a future build, this throws the preflight's message
     * instead, and the UI shows that message (see `MainActivity`'s database error screen) rather than
     * crash-looping on the first DAO call.
     */
    val database: ChatDatabase by lazy {
        databaseOpenError?.let { throw IllegalStateException(it) }
        Room.databaseBuilder(context, ChatDatabase::class.java, DB_NAME)
            // Migration 1 to 2 lives in data/database; without this line Room refuses to open a v1 file.
            .addMigrations(*ChatDatabase.MIGRATIONS)
            // A fresh file is created from the entity declarations, which cannot carry triggers, so
            // the append-only guard is installed on every open instead of only by the migration.
            .addCallback(com.niro.data.database.RunEventsSchema.callback())
            // No destructive fallback anywhere: losing user conversations to a schema change is worse
            // than refusing to open the database (DECISIONS.md D-010).
            .build()
    }

    init {
        // Classify the file first; the result decides whether `database` may be built at all.
        runCatching { DatabasePreflight.requireOpenable(context.getDatabasePath(DB_NAME)) }
            .onFailure { databaseOpenError = it.message ?: "the stored database could not be opened" }
    }

    val credentials: SecureCredentialStore = SecureCredentialStore(context)

    val settings: SettingsStore = SettingsStore(context)

    val localModelsRepository: com.niro.chat.localmodels.LocalModelsRepository by lazy {
        com.niro.chat.localmodels.LocalModelsRepository(
            File(context.filesDir, "local-models"),
            com.niro.chat.localmodels.LocalModelsSettingsStore(File(context.filesDir, "local-models.properties")),
        )
    }

    val localModelsAccess: com.niro.chat.localmodels.LocalModelsAccess by lazy {
        com.niro.chat.localmodels.LocalModelsAccess(
            repository = localModelsRepository,
            detector = com.niro.chat.localmodels.LocalRuntimeDetector({ com.niro.chat.localmodels.installedLocalLibraryPresent(context) }),
            settingsStore = settings,
        )
    }

    val providers: ProviderFactory = ProviderFactory(
        credentials,
        networkProfile = { providerId -> providerNetwork.resolved(providerId).profile },
    )

    /** Per-provider proxy and custom headers; header values live only in the Keystore store. */
    val providerNetwork: com.niro.chat.data.network.ProviderNetworkStore =
        com.niro.chat.data.network.ProviderNetworkStore(
            File(context.filesDir, "provider-network.json"),
            com.niro.chat.data.network.CredentialSecretValues(credentials),
        )

    val chat: ChatRepository = ChatRepository(database)

    /** Layer 2 (Termux and SSH) settings. Its defaults are off, and nothing loads while it is off. */
    val layer2: com.niro.chat.remote.Layer2SettingsStore = com.niro.chat.remote.Layer2SettingsStore(context)

    /**
     * Layer 2 execution with the real SSH wire.
     *
     * Built on first use, and the controller returns an empty channel list while the master switch is
     * off: no socket, no package query and no Termux intent happens before the user enables it. The
     * transport verifies the pinned host key before authentication, and the private key comes from the
     * Keystore store, never from this file.
     */
    val remoteExecution: com.niro.chat.remote.RemoteExecutionController by lazy {
        com.niro.chat.remote.RemoteExecutionController(
            context = context,
            store = layer2,
            credentials = credentials,
            sshTransport = com.niro.chat.remote.JschSshTransportAdapter(),
        )
    }

    val connectorCatalog: com.niro.chat.connectors.ConnectorCatalogStore by lazy {
        com.niro.chat.connectors.ConnectorCatalogStore(File(context.filesDir, "connector-catalog.json"))
    }

    val driveGrants: com.niro.chat.connectors.DriveScopedGrantStore by lazy {
        com.niro.chat.connectors.DriveScopedGrantStore(connectorCatalog)
    }

    val intentDraftLauncher: com.niro.chat.connectors.IntentDraftLauncher by lazy {
        com.niro.chat.connectors.IntentDraftLauncher(context)
    }

    val driveConnector: com.niro.chat.connectors.DriveFileConnector by lazy {
        com.niro.chat.connectors.DriveFileConnector(
            grantStore = driveGrants,
            catalog = connectorCatalog,
            reader = { grant ->
                val uri = runCatching { android.net.Uri.parse(grant.fileId) }.getOrNull()
                    ?: return@DriveFileConnector Result.failure(
                        com.niro.chat.connectors.ConnectorError.InvalidInput("Invalid Drive URI grant"),
                    )
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText().take(64 * 1024)
                    } ?: error("Drive file could not be opened")
                }
            },
        )
    }

    val offlineInbox: com.niro.chat.data.intake.OfflineShareInboxStore by lazy {
        com.niro.chat.data.intake.OfflineShareInboxStore(File(context.filesDir, "offline-inbox.json"))
    }

    val deepResearch: com.niro.chat.research.DeepResearchEngine by lazy {
        com.niro.chat.research.DeepResearchEngine(
            storeFile = File(context.filesDir, "research-jobs.json"),
            fetcher = com.niro.chat.research.ResearchFetcher { target ->
                val fetchTool = toolRegistry.get("web_fetch")
                    ?: return@ResearchFetcher Result.failure(IllegalStateException("web_fetch unavailable"))
                when (val res = fetchTool.execute("""{"url":"${target.locator.replace("\"", "\\\"")}"}""")) {
                    is com.niro.core.contracts.ToolResult.Success -> {
                        val content = res.content
                        Result.success(
                            com.niro.chat.research.FetchedSource(
                                locator = target.locator,
                                title = target.locator,
                                quote = content.take(280),
                                pageOrOffset = "web",
                                rawText = content,
                            ),
                        )
                    }
                    is com.niro.core.contracts.ToolResult.Failure -> Result.failure(IllegalStateException(res.message))
                    com.niro.core.contracts.ToolResult.Denied -> Result.failure(IllegalStateException("web_fetch denied"))
                }
            },
        )
    }

    val githubConnector: com.niro.chat.connectors.GitHubDeviceFlowConnector by lazy {
        com.niro.chat.connectors.GitHubDeviceFlowConnector(
            clientId = "",
            catalog = connectorCatalog,
            readToken = { id -> (credentials.read(id) as? CredentialRead.Readable)?.value },
            saveToken = { id, token -> credentials.put(id, token) },
            deleteToken = { id -> credentials.remove(id) },
        )
    }

    /** Opt-in paired desktop/server runners (Wave 3). Off until Layer 2 + explicit pairing. */
    val desktopRunners: com.niro.chat.remote.DesktopRunnerManager by lazy {
        com.niro.chat.remote.DesktopRunnerManager(
            currentSettings = { layer2.settings.first() },
            readToken = { id -> (credentials.read(id) as? CredentialRead.Readable)?.value },
            deleteToken = { id -> credentials.remove(id) },
            transport = com.niro.chat.remote.HttpRunnerTransport(),
            sessionFile = File(context.filesDir, "runner-sessions.json"),
            revokeInStore = { id -> layer2.revokeRunner(id) },
        )
    }

    /** Schedules, opened on first use so a preflight failure still reaches the error screen. */
    val scheduledTasks: com.niro.chat.schedule.ScheduledTaskRepository by lazy {
        com.niro.chat.schedule.ScheduledTaskRepository(
            dao = database.scheduledTaskDao(),
            scheduler = com.niro.chat.schedule.TaskScheduler(context),
        )
    }

    /**
     * The port the tools see.
     *
     * Resolved on first tool call rather than now: the tool surface is built before any screen runs,
     * and opening the database here would turn an unreadable file into a crash in the application
     * constructor instead of the error screen.
     */
    private val scheduledTaskPort: com.niro.tool.builtin.ScheduledTaskPort by lazy { scheduledTasks }

    /** What a BroadcastReceiver or Worker needs when it cannot be handed a dependency. */
    val appContext: Context get() = context

    /** Real token counts from the provider, per run. Nothing here is estimated. */
    val usageHistory: com.niro.chat.data.analytics.UsageHistoryStore =
        com.niro.chat.data.analytics.UsageHistoryStore(File(context.filesDir, "usage-history.jsonl"))

    val usageLedger: com.niro.chat.data.usage.UsageLedger =
        com.niro.chat.data.usage.UsageLedger(history = usageHistory.asSink())

    /** User-entered rates. Cost stays hidden until a rate exists for the active model. */
    val modelPricing: com.niro.chat.data.usage.ModelPricingStore =
        com.niro.chat.data.usage.ModelPricingStore(File(context.filesDir, "model-pricing.json"))

    /** Fast/Thinking/Research/Agent plus the thinking effort, persisted between launches. */
    val generationModes: com.niro.chat.data.modes.GenerationModeStore =
        com.niro.chat.data.modes.GenerationModeStore(File(context.filesDir, "generation-mode.json"))

    /** Prompt templates and personas, plus the one active persona. */
    val promptLibrary: com.niro.chat.data.prompts.PromptLibraryController by lazy {
        com.niro.chat.data.prompts.PromptLibraryController(
            templates = com.niro.chat.data.prompts.PromptTemplateStore(File(context.filesDir, "prompt-templates.json")),
            personas = com.niro.chat.data.prompts.PersonaStore(File(context.filesDir, "personas.json")),
            activePersona = com.niro.chat.data.prompts.ActivePersonaStore(File(context.filesDir, "active-persona.txt")),
            scope = syncScope,
        )
    }

    /** Branch navigation and the title CAS, both opened on first use. */
    val branches: com.niro.chat.data.branch.ConversationBranchService by lazy {
        com.niro.chat.data.branch.ConversationBranchService(database)
    }

    val autoTitle: com.niro.chat.data.title.AutoTitleService by lazy {
        com.niro.chat.data.title.AutoTitleService(database)
    }

    /** Canvas documents live beside artifacts, so one root owns every file the app shows. */
    val canvasStore: com.niro.chat.data.canvas.CanvasStore by lazy {
        com.niro.chat.data.canvas.CanvasStore(artifactSandbox)
    }

    /** Routing rules and RAG settings: plain files, no secret in either. */
    val modelRouting: com.niro.chat.data.routing.ModelRoutingStore =
        com.niro.chat.data.routing.ModelRoutingStore(File(context.filesDir, "model-routing.json"))

    val ragSettings: com.niro.chat.data.rag.RagSettingsStore =
        com.niro.chat.data.rag.RagSettingsStore(File(context.filesDir, "rag-settings.json"))

    /**
     * One targeted revision call for the canvas.
     *
     * The same resolution path as a normal turn, so a missing provider or an unreadable credential is
     * a sentence the user sees instead of a canvas that silently does nothing.
     */
    val canvasReviser: com.niro.chat.ui.canvas.CanvasReviser = com.niro.chat.ui.canvas.CanvasReviser { prompt ->
        val session = activeSubagentSession() ?: error("no provider or model is configured for a revision")
        val text = StringBuilder()
        session.provider.stream(
            com.niro.core.contracts.GenerationRequest(
                modelId = com.niro.core.model.ModelId(session.modelId),
                messages = listOf(
                    com.niro.core.model.Message(
                        id = com.niro.core.model.MessageId("canvas-" + java.util.UUID.randomUUID()),
                        conversationId = com.niro.core.model.ConversationId("canvas"),
                        parentMessageId = null,
                        branchId = com.niro.core.model.BranchId("main"),
                        role = com.niro.core.model.MessageRole.USER,
                        content = prompt,
                        createdAtEpochMs = System.currentTimeMillis(),
                    ),
                ),
                systemPrompt = "You revise documents. Return only the revised document.",
                temperature = null,
                maxOutputTokens = null,
            ),
            session.credential,
        ).collect { event ->
            when (event) {
                is com.niro.core.contracts.StreamEvent.TextDelta -> text.append(event.text)
                is com.niro.core.contracts.StreamEvent.Failed -> throw IllegalStateException(
                    event.error.message ?: event.error::class.simpleName,
                )
                else -> Unit
            }
        }
        text.toString()
    }

    /** The compare arena, wired to the real provider list and to the active conversation. */
    fun buildCompareViewModel(activeConversationId: String?): com.niro.chat.viewmodel.CompareViewModel =
        com.niro.chat.viewmodel.CompareViewModel(
            loadChoices = {
                providerConfigs().flatMap { config ->
                    config.knownModels.map { model ->
                        com.niro.chat.viewmodel.CompareChoice(config.id, model.modelId, model.displayName)
                    }
                }
            },
            buildLane = { id, label, choice ->
                val provider = llmProvider(choice.providerId)
                if (provider == null) {
                    null
                } else {
                    com.niro.chat.data.compare.CompareLane(
                        id = id,
                        label = label,
                        provider = provider,
                        modelId = com.niro.core.model.ModelId(choice.modelId),
                        credential = providers.credentialFor(choice.providerId),
                    )
                }
            },
            onWinner = { winner ->
                appendAssistantAnswer(
                    conversationId = activeConversationId,
                    content = winner.text,
                    providerId = winner.providerId,
                    modelId = winner.modelId,
                )
            },
        )

    /**
     * Writes a finished answer straight into the transcript, with its Run row.
     *
     * The compare arena produces text outside the engine, so it needs the same durable shape a normal
     * turn has: no Run without a message, no message without a Run.
     */
    private suspend fun appendAssistantAnswer(
        conversationId: String?,
        content: String,
        providerId: String,
        modelId: String,
    ) {
        val now = System.currentTimeMillis()
        val messageId = java.util.UUID.randomUUID().toString()
        val runId = java.util.UUID.randomUUID().toString()
        database.withTransaction {
            val dao = database.chatDao()
            val destination = com.niro.chat.data.compare.requireCompareDestination(conversationId, dao::conversation)
            val branchId = destination.selectedBranchId ?: "main"
            dao.insertRun(
                com.niro.data.database.RunEntity(
                    id = runId,
                    conversationId = destination.id,
                    userMessageId = messageId,
                    assistantMessageId = messageId,
                    providerId = providerId,
                    modelId = modelId,
                    state = "COMPLETED",
                    startedAtEpochMs = now,
                    endedAtEpochMs = now,
                    errorCode = null,
                ),
            )
            dao.insertMessage(
                com.niro.data.database.MessageEntity(
                    id = messageId,
                    conversationId = destination.id,
                    parentMessageId = null,
                    branchId = branchId,
                    role = "ASSISTANT",
                    content = content,
                    reasoning = null,
                    finalizedAtEpochMs = now,
                    createdAtEpochMs = now,
                    runId = runId,
                ),
            )
        }
    }

    /**
     * The harness tool surface. The sandbox root is app-private storage, so a tool can create and
     * read files without asking the platform for a single permission, and nothing outside
     * `filesDir/tool-sandbox` is reachable even if a model sends `../..`.
     */
    val toolRegistry: ToolRegistry = ToolRegistry()

    /** Cross-process gate the `clarify` tool parks on; the chat answers through the same object. */
    val clarificationChannel: com.niro.core.contracts.ClarificationChannel =
        com.niro.core.contracts.ClarificationChannel()

    /**
     * Read-before-write journal shared by `file_read` and the edit tools.
     *
     * The chat clears it when a run starts, so a read in an earlier turn cannot authorise a write in
     * this one.
     */
    val fileReadJournal: com.niro.tool.builtin.FileReadJournal = com.niro.tool.builtin.FileReadJournal()

    /** MEMORY.md and USER.md, kept on disk so the user can read and edit what the model was told. */
    val agentNotes: com.niro.chat.agent.AgentNotesStore =
        com.niro.chat.agent.AgentNotesStore(File(context.filesDir, "agent"))

    /** SKILL.md files; only the body a request asks for is ever read. */
    val skillLibrary: com.niro.tool.builtin.SkillLibrary =
        com.niro.tool.builtin.SkillLibrary(File(context.filesDir, "skills"))

    /**
     * One frozen prompt snapshot per conversation: editing memory or installing a skill mid-chat
     * cannot change what the model was already told in this session.
     */
    val promptSessions: com.niro.chat.agent.PromptSessionStore =
        com.niro.chat.agent.PromptSessionStore(
            notes = agentNotes,
            skills = { skillLibrary.skills().map { skill -> com.niro.chat.agent.SkillSummary(skill.name, skill.description) } },
        )

    /**
     * The subagent lane. Depth 1, two concurrent, eight steps, read-only tools only: it reads what it
     * needs and returns one answer, so a subagent cannot write, cannot clarify and cannot recurse.
     */
    private val subagentRuntime: com.niro.tool.builtin.SubagentRuntime =
        com.niro.tool.builtin.SubagentRuntime(
            model = com.niro.chat.agent.LlmSubagentModel { activeSubagentSession() },
            registry = toolRegistry,
        )

    /**
     * Eager on purpose. As a `by lazy` this was never forced by any caller, so the registry stayed
     * empty and every request advertised zero tools - the whole tool surface was invisible in the
     * real app while the JVM tests passed because they registered tools by hand.
     */
    val toolSandbox: Sandbox = BuiltinTools.register(
        toolRegistry,
        context.filesDir,
        hosts = com.niro.tool.builtin.BuiltinHosts(
            clarifications = clarificationChannel,
            sessions = com.niro.chat.tools.LazySessionSearch { database },
            deviceFacts = com.niro.tool.builtin.AndroidDeviceInfoSource(context),
            subagents = subagentRuntime,
            readJournal = fileReadJournal,
            scheduledTasks = scheduledTaskPort,
            // The engine is installed here, so `execute_code` is advertised; without it the tool is
            // simply absent instead of failing every call.
            scriptEngine = com.niro.tool.builtin.QuickJsScriptEngine(),
            // On-device OCR, bundled: the model ships in the APK, so recognising text needs no network
            // and no download. Absent host means `image_ocr` is not advertised at all.
            ocr = com.niro.tool.builtin.MlKitOcrEngine(),
            // Cloud BYOK image generation, wired through the active provider and Keystore secret.
            imageGenerator = com.niro.chat.tools.AppImageGenerator(this),
        ),
    ).also {
        com.niro.tool.builtin.SkillTools.register(toolRegistry, skillLibrary)
        com.niro.tool.builtin.OfficeAndDataTools.register(toolRegistry, it)
    }

    /**
     * Resolves the active provider, model and credential on demand.
     *
     * Null means "this subagent cannot run", and the tool says so instead of guessing a model. The
     * credential is read through [ProviderFactory.credentialFor], so an unreadable secret is an
     * absent session rather than an unauthenticated request.
     */
    private suspend fun activeSubagentSession(): com.niro.chat.agent.LlmSubagentModel.Session? {
        val current = currentSettings()
        val providerId = current.activeProviderId ?: return null
        val modelId = current.activeModelId ?: return null
        val provider = llmProvider(providerId) ?: return null
        val isLocal = providerId == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID
        val credential = if (isLocal) com.niro.core.contracts.ProviderCredential("") else providers.credentialFor(providerId)
        if (!isLocal && credential.secret.isEmpty()) return null
        return com.niro.chat.agent.LlmSubagentModel.Session(provider, modelId, credential)
    }

    /**
     * Deny-first authorization, rebuilt whenever the stored policy changes.
     *
     * The order is structural inside [DenyFirstAuthorization]: sensitive floor, then deny globs, then
     * stored grants, then the autonomy mode. A grant can therefore never outrank a deny rule, and the
     * runner reads this delegating object on every call, so a settings change applies to the next tool
     * without restarting anything.
     */
    /** Execution profile store separating read-only PLAN, RESEARCH, and BUILD turns. */
    val agentProfile: com.niro.chat.data.modes.AgentProfileStore =
        com.niro.chat.data.modes.AgentProfileStore(File(context.filesDir, "agent-profile.json"))

    val policyRevision = java.util.concurrent.atomic.AtomicLong(0L)

    private val autonomy = java.util.concurrent.atomic.AtomicReference<com.niro.core.tools.ArgumentAwareAuthorization>(
        com.niro.core.tools.DenyFirstAuthorization(),
    )

    private val profiledAutonomy: com.niro.core.tools.ArgumentAwareAuthorization =
        com.niro.chat.data.modes.AgentProfileAuthorization(
            delegate = object : com.niro.core.tools.ArgumentAwareAuthorization {
                override fun decide(toolName: String, argumentsJson: String): ToolTier =
                    autonomy.get().decide(toolName, argumentsJson)

                override fun decide(
                    scope: com.niro.core.contracts.ToolExecutionScope?,
                    toolName: String,
                    argumentsJson: String,
                ): ToolTier = autonomy.get().decide(scope, toolName, argumentsJson)
            },
            activeProfile = { agentProfile.state.value },
            effectLookup = { name -> toolRegistry.get(name)?.effect },
        )

    val toolAuthorization: ToolAuthorization = profiledAutonomy

    /** The conversation the user is looking at, so a CONVERSATION-scope grant applies to it. */
    @Volatile
    var currentConversationId: String? = null

    private fun rebuildAuthorization(settings: AppSettings) {
        policyRevision.incrementAndGet()
        autonomy.set(
            com.niro.core.tools.DenyFirstAuthorization(
                denyGlobs = settings.denyGlobs,
                grants = { toolPermissions.grants() },
                mode = { com.niro.core.tools.AutonomyMode.fromId(settings.autonomyMode) },
                conversationId = { currentConversationId },
            ),
        )
    }

    /**
     * Reads staged bytes back for one turn. Shares [toolSandbox] with the tool surface: a document
     * staged from the picker and the path the model is told to read are the same file, so the copy
     * cannot drift from the prompt.
     */
    val attachments: com.niro.chat.data.attachment.AttachmentStager =
        com.niro.chat.data.attachment.AttachmentStager(
            com.niro.chat.data.attachment.AttachmentStore(File(context.filesDir, "attachments")),
            toolSandbox,
        )

    /** Which tools the user already approved; survives restarts, unlike the in-memory gate. */
    val toolPermissions: ToolPermissionStore =
        ToolPermissionStore(File(context.filesDir, "tool-permissions.json"))

    /** Search configuration. The `web_search` tool follows it; nothing here holds a secret. */
    val searchSettings: com.niro.chat.data.SearchSettingsStore =
        com.niro.chat.data.SearchSettingsStore(context)

    /** Configured MCP servers, with their tokens living only in the Keystore-backed store. */
    val mcpServers: com.niro.chat.data.McpServerStore = com.niro.chat.data.McpServerStore.create(
        context,
        com.niro.chat.data.KeystoreMcpSecretStore(credentials),
    )

    /** Artifacts are sandbox files, resolved through one root so a card cannot point outside it. */
    val artifactSandbox: com.niro.chat.data.artifact.ArtifactSandbox =
        com.niro.chat.data.artifact.ArtifactSandbox.under(context.filesDir)

    /** Projects, opened on first use so a preflight failure still reaches the error screen. */
    val projects: com.niro.chat.data.projects.ProjectRepository by lazy {
        com.niro.chat.data.projects.RoomProjectRepository(database.projectDao())
    }

    /** Reference files a project exposes to the model; they live inside the tool sandbox. */
    val projectReferences: com.niro.chat.data.projects.ProjectReferenceStore by lazy {
        com.niro.chat.data.projects.ProjectReferenceStore(artifactSandbox)
    }

    /** Per-project reference document indexer with chunk provenance and project isolation. */
    val projectDocIndexer: com.niro.chat.data.rag.ProjectDocumentIndexer by lazy {
        com.niro.chat.data.rag.ProjectDocumentIndexer(
            referenceStore = projectReferences,
            indexFile = File(context.filesDir, "project-doc-index.json"),
        )
    }

    /** Discovers in-scope AGENTS.md files and resolves @file/@folder mention previews. */
    val projectContextResolver: com.niro.chat.data.projects.ProjectContextResolver =
        com.niro.chat.data.projects.ProjectContextResolver()

    val goalController: com.niro.chat.agent.GoalAndBudgetController by lazy {
        com.niro.chat.agent.GoalAndBudgetController(File(context.filesDir, "agent-goals.json"))
    }

    val compactionStore: com.niro.chat.data.compaction.PersistentCompactionStore by lazy {
        com.niro.chat.data.compaction.PersistentCompactionStore(File(context.filesDir, "branch-compactions.json"))
    }

    val hookEngine: com.niro.chat.agent.ToolHookEngine by lazy {
        com.niro.chat.agent.ToolHookEngine(
            baseAuthorization = profiledAutonomy,
        )
    }

    val studyNotebooks: com.niro.chat.research.StudyNotebookStore by lazy {
        com.niro.chat.research.StudyNotebookStore(File(context.filesDir, "study-notebooks.json"))
    }

    val conversationMeta: com.niro.chat.data.ConversationMetaStore by lazy {
        com.niro.chat.data.ConversationMetaStore(File(context.filesDir, "conversation-meta.json"))
    }

    val skillPluginRegistry: com.niro.chat.agent.SkillAndPluginRegistry by lazy {
        com.niro.chat.agent.SkillAndPluginRegistry(File(context.filesDir, "skill-plugins.json"))
    }

    val subagentSessions: com.niro.chat.agent.SubagentSessionStore by lazy {
        com.niro.chat.agent.SubagentSessionStore(File(context.filesDir, "subagent-sessions.json"))
    }

    val workflowEngine: com.niro.chat.agent.WorkflowDagEngine by lazy {
        com.niro.chat.agent.WorkflowDagEngine(File(context.filesDir, "workflows.json"))
    }

    val eventGateway: com.niro.chat.agent.EventGatewayDeduplicator by lazy {
        com.niro.chat.agent.EventGatewayDeduplicator(File(context.filesDir, "gateway-events.json"))
    }

    val evaluationHarness: com.niro.chat.agent.EvaluationHarness by lazy {
        com.niro.chat.agent.EvaluationHarness(File(context.filesDir, "eval-runs.json"))
    }

    val scopedMemory: com.niro.chat.agent.ScopedMemoryStore by lazy {
        com.niro.chat.agent.ScopedMemoryStore(File(context.filesDir, "scoped-memory.json"))
    }

    val sourceMonitor: com.niro.chat.research.SourceMonitorEngine by lazy {
        com.niro.chat.research.SourceMonitorEngine(File(context.filesDir, "source-monitors.json"))
    }

    val artifactCollaboration: com.niro.chat.data.canvas.ArtifactCollaborationStore by lazy {
        com.niro.chat.data.canvas.ArtifactCollaborationStore(File(context.filesDir, "artifact-collab.json"))
    }

    val voiceDrafts: com.niro.chat.voice.VoiceSegmentDraftStore by lazy {
        com.niro.chat.voice.VoiceSegmentDraftStore(File(context.filesDir, "voice-drafts.json"))
    }

    fun currentQualityProfile(): com.niro.chat.data.QualityTierProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val thermal = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && pm != null) {
            when {
                pm.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE ->
                    com.niro.chat.data.ThermalStateLevel.SEVERE
                pm.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE ->
                    com.niro.chat.data.ThermalStateLevel.MODERATE
                else -> com.niro.chat.data.ThermalStateLevel.NONE
            }
        } else {
            com.niro.chat.data.ThermalStateLevel.NONE
        }
        val snapshot = com.niro.chat.data.DeviceTelemetrySnapshot(
            availableRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L),
            lowMemoryFlag = memInfo.lowMemory,
            batterySaverEnabled = pm?.isPowerSaveMode == true,
            thermalState = thermal,
            isMeteredNetwork = false,
        )
        return com.niro.chat.data.AdaptiveQualityTierResolver.resolve(snapshot)
    }

    /**
     * The same content-addressed store the edit tools write, so the Files explorer shows the history
     * of what the agent actually changed instead of a second, parallel one.
     */
    val fileVersions: com.niro.chat.data.files.FileVersionStore =
        com.niro.chat.data.files.SnapshotVersionStore(
            com.niro.tool.builtin.FileSnapshotStore(File(context.filesDir, "tool-snapshots")),
        )

    /**
     * Starts the data-sync notification for one Run, or hands it to the work queue when Android
     * refuses the start. The outcome is returned so the caller can keep the UI honest.
     */
    fun startRunNotification(
        runId: String,
        conversationId: String,
        messageId: String,
    ): com.niro.chat.service.ForegroundStartOutcome =
        com.niro.chat.service.NiroAgentForegroundService.start(context, runId, conversationId, messageId)

    private val searchTools = com.niro.chat.tools.SearchToolSync(toolRegistry)

    private val mcpTools = com.niro.chat.tools.McpToolSync(toolRegistry)

    private suspend fun activeDesktopRunnerId(requested: String?): String? {
        val runners = layer2.settings.first().runners.filter { !it.revoked && it.pinnedFingerprint.isNotBlank() }
        val explicit = requested?.trim()?.takeIf { it.isNotEmpty() }
        return if (explicit != null) {
            runners.firstOrNull { it.id == explicit }?.id
        } else {
            runners.firstOrNull()?.id
        }
    }

    private val runnerToolBridge = object : com.niro.chat.tools.DesktopRunnerToolBridge {
        override suspend fun status(runnerId: String?): Result<String> {
            val id = activeDesktopRunnerId(runnerId)
                ?: return Result.failure(IllegalStateException("no active paired desktop runner"))
            return desktopRunners.gitStatus(id).map { status ->
                buildString {
                    appendLine("branch: ${status.branch}")
                    appendLine("worktree: ${status.worktreePath}")
                    appendLine("ahead: ${status.ahead}, behind: ${status.behind}")
                    if (status.dirtyFiles.isEmpty()) {
                        appendLine("dirtyFiles: clean")
                    } else {
                        appendLine("dirtyFiles:")
                        status.dirtyFiles.forEach { appendLine("- $it") }
                    }
                }.trimEnd()
            }
        }

        override suspend fun diff(runnerId: String?, runId: String?): Result<String> {
            val id = activeDesktopRunnerId(runnerId)
                ?: return Result.failure(IllegalStateException("no active paired desktop runner"))
            return desktopRunners.gitDiff(id, runId).map { diff ->
                buildString {
                    appendLine("branch: ${diff.branch} (base: ${diff.baseRef})")
                    if (diff.files.isEmpty()) {
                        appendLine("changes: clean")
                    } else {
                        diff.files.forEach { file ->
                            appendLine("- ${file.path} [${file.status}] +${file.additions}/-${file.deletions}")
                            if (file.hunkPreview.isNotBlank()) {
                                appendLine(file.hunkPreview)
                            }
                        }
                    }
                    if (diff.truncated) appendLine("(diff truncated)")
                }.trimEnd()
            }
        }

        override suspend fun startSession(
            runnerId: String?,
            prompt: String,
            worktreeBranch: String?,
        ): Result<String> {
            val id = activeDesktopRunnerId(runnerId)
                ?: return Result.failure(IllegalStateException("no active paired desktop runner"))
            val submissionId = "tool-" + java.util.UUID.randomUUID()
            return desktopRunners.startRun(id, submissionId, prompt, worktreeBranch).map { record ->
                buildString {
                    appendLine("runId: ${record.runId}")
                    appendLine("status: ${record.terminalStatus?.name ?: if (record.pendingApproval != null) "APPROVAL_NEEDED" else "RUNNING"}")
                    if (record.planSteps.isNotEmpty()) {
                        appendLine("plan:")
                        record.planSteps.forEachIndexed { idx, step -> appendLine("${idx + 1}. $step") }
                    }
                    record.pendingApproval?.let { approval ->
                        appendLine("pendingApproval: ${approval.summary} (${approval.command})")
                    }
                }.trimEnd()
            }
        }

        override suspend fun runTests(runnerId: String?, command: String): Result<String> {
            val id = activeDesktopRunnerId(runnerId)
                ?: return Result.failure(IllegalStateException("no active paired desktop runner"))
            return desktopRunners.runTests(id, command).map { summary ->
                buildString {
                    appendLine("command: ${summary.command}")
                    appendLine("exitCode: ${summary.exitCode}, passed: ${summary.passed}, failed: ${summary.failed}, skipped: ${summary.skipped} (${summary.durationMs}ms)")
                    summary.diagnostics.forEach { diag ->
                        val loc = diag.line?.let { "${diag.file}:$it" } ?: diag.file
                        appendLine("- ${diag.name} at $loc: ${diag.message}")
                    }
                }.trimEnd()
            }
        }
    }

    private val remoteTools = com.niro.chat.tools.RemoteToolSync(
        registry = toolRegistry,
        sshTransportAvailable = true,
        termuxInstalled = { com.niro.chat.remote.TermuxRunCommand(context).installed() },
        runner = { channel, command, host -> remoteExecution.run(channel, command, host) },
        runnerBridge = runnerToolBridge,
    )

    /** Outlives any screen: the tool surface must follow settings even with no chat open. */
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The tool surface is data, so it is reconciled from stored state instead of being decided once at
     * construction. These collectors are keyed on persisted flows, which emit their current value
     * immediately: a fresh process applies the stored configuration without the user opening settings.
     */
    init {
        syncScope.launch {
            settings.settings.collect { current -> rebuildAuthorization(current) }
        }
        syncScope.launch {
            searchSettings.settings.collect { config ->
                val key = (credentials.read(config.credentialId) as? CredentialRead.Readable)?.value
                searchTools.apply(config, key)
            }
        }
        syncScope.launch {
            mcpServers.servers().collect { servers -> mcpTools.sync(servers, mcpServers::headers) }
        }
        syncScope.launch {
            layer2.settings.collect { config -> remoteTools.apply(config) }
        }
        syncScope.launch {
            com.niro.chat.connectors.ConnectorToolSync(
                registry = toolRegistry,
                catalog = connectorCatalog,
                intentLauncher = { spec -> intentDraftLauncher.openDraft(spec) },
                driveConnector = driveConnector,
                githubConnector = githubConnector,
            ).sync()
            if (toolRegistry.get("deep_research_report") == null) {
                toolRegistry.register(
                    object : com.niro.core.contracts.ToolProvider {
                        override val name: String = "deep_research_report"
                        override val effect: com.niro.core.contracts.ToolEffect = com.niro.core.contracts.ToolEffect.READ_ONLY
                        override val description: String =
                            "Read the Markdown citation report for an existing Deep Research job id."
                        override fun parametersSchema(): String =
                            """{"type":"object","properties":{"job_id":{"type":"string"}},"required":["job_id"]}"""
                        override suspend fun execute(argumentsJson: String): com.niro.core.contracts.ToolResult {
                            val obj = runCatching {
                                kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson)
                            }.getOrNull() as? kotlinx.serialization.json.JsonObject
                                ?: return com.niro.core.contracts.ToolResult.Failure("invalid arguments")
                            val id = (obj["job_id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                                ?: return com.niro.core.contracts.ToolResult.Failure("missing required argument: job_id")
                            return deepResearch.exportMarkdown(id).fold(
                                onSuccess = { com.niro.core.contracts.ToolResult.Success(it) },
                                onFailure = { com.niro.core.contracts.ToolResult.Failure(it.message ?: "research report unavailable") },
                            )
                        }
                    },
                )
            }
            if (toolRegistry.get("project_search_docs") == null) {
                toolRegistry.register(
                    object : com.niro.core.contracts.ToolProvider {
                        override val name: String = "project_search_docs"
                        override val effect: com.niro.core.contracts.ToolEffect = com.niro.core.contracts.ToolEffect.READ_ONLY
                        override val description: String =
                            "Search indexed reference documents scoped strictly to a projectId."
                        override fun parametersSchema(): String =
                            """{"type":"object","properties":{"project_id":{"type":"string"},"query":{"type":"string"},"limit":{"type":"integer"}},"required":["project_id","query"]}"""
                        override suspend fun execute(argumentsJson: String): com.niro.core.contracts.ToolResult {
                            val obj = runCatching {
                                kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson)
                            }.getOrNull() as? kotlinx.serialization.json.JsonObject
                                ?: return com.niro.core.contracts.ToolResult.Failure("invalid arguments")
                            val projectId = (obj["project_id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                                ?: return com.niro.core.contracts.ToolResult.Failure("missing required argument: project_id")
                            val query = (obj["query"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                                ?: return com.niro.core.contracts.ToolResult.Failure("missing required argument: query")
                            val limit = (obj["limit"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 8
                            projectDocIndexer.syncProject(projectId)
                            val hits = projectDocIndexer.search(projectId, query, limit)
                            return if (hits.isEmpty()) {
                                com.niro.core.contracts.ToolResult.Success("No matching project document chunks found.")
                            } else {
                                com.niro.core.contracts.ToolResult.Success(
                                    hits.joinToString("\n") { h ->
                                        "${h.fileName}#chunk${h.chunkIndex}[${h.charStart}..${h.charEnd}] (${h.contentHash.take(8)}): ${h.snippet}"
                                    },
                                )
                            }
                        }
                    },
                )
            }
        }
    }

    /** Built-in providers plus user-defined ones, with their known model lists attached. */
    suspend fun providerConfigs(includeLocal: Boolean = true): List<ProviderConfig> {
        val known = settings.knownModels.first()
        val builtIns = ProviderCatalog.builtIns.map { builtIn ->
            ProviderConfig(
                id = builtIn.id,
                displayName = builtIn.displayName,
                baseUrl = builtIn.defaultBaseUrl,
                apiFormat = builtIn.apiFormat,
                knownModels = known.filter { it.providerId == builtIn.id },
            )
        }
        val custom = settings.customProviders.first().map { config ->
            ProviderConfig(
                id = config.id,
                displayName = config.displayName,
                baseUrl = config.baseUrl,
                apiFormat = config.apiFormat,
                knownModels = known.filter { it.providerId == config.id },
            )
        }
        val local = if (includeLocal) kotlinx.coroutines.withContext(Dispatchers.IO) { localModelsAccess.provider() }
            ?.let { provider ->
                ProviderConfig(
                    id = provider.id.value,
                    displayName = "Local models",
                    baseUrl = "On this device",
                    apiFormat = com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID,
                    knownModels = provider.knownModels().map { model ->
                        KnownModel(provider.id.value, model.modelId.value, model.displayName, model.contextWindowTokens)
                    },
                )
            } else null
        return builtIns + custom.filterNot { it.id == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID } + listOfNotNull(local)
    }

    suspend fun currentSettings(): AppSettings = settings.settings.first()

    suspend fun llmProvider(providerId: String): LlmProvider? {
        if (providerId == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID) {
            return kotlinx.coroutines.withContext(Dispatchers.IO) { localModelsAccess.provider() }
        }
        val config = providerConfigs(includeLocal = false).firstOrNull { it.id == providerId } ?: return null
        // Wrapped at the composition root: a transient 429/503 is retried only while nothing has
        // reached the user, and no adapter has to know that policy exists.
        return runCatching { RetryingProvider(providers.create(config)) }.getOrNull()
    }

    /** Executes one scheduled task cleanly even during cold start without UI or ViewModel. */
    suspend fun executeScheduledTask(task: com.niro.tool.builtin.ScheduledTaskView): Result<com.niro.chat.schedule.ScheduledExecutionResult> {
        if (databaseOpenError != null) {
            return Result.failure(IllegalStateException("database could not be opened: $databaseOpenError"))
        }
        val settings = currentSettings()
        val providerId = settings.activeProviderId
            ?: return Result.failure(IllegalStateException("no provider is configured for a scheduled run"))
        val modelId = settings.activeModelId
            ?: return Result.failure(IllegalStateException("no model is selected for a scheduled run"))
        val provider = llmProvider(providerId)
            ?: return Result.failure(IllegalStateException("provider $providerId cannot send requests for a scheduled run"))
        val isLocal = providerId == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID
        val credential = if (isLocal) com.niro.core.contracts.ProviderCredential("") else providers.credentialFor(providerId)
        if (!isLocal && credential.secret.isEmpty()) {
            return Result.failure(IllegalStateException("the stored credential could not be read"))
        }
        val searchOn = searchSettings.settings.first().mode != com.niro.chat.data.SearchMode.OFF
        val modeSelection = generationModes.state.value
        val effort = when (modeSelection.thinkingEffort) {
            com.niro.chat.data.modes.ThinkingEffort.MINIMAL -> com.niro.core.contracts.ReasoningEffort.MINIMAL
            com.niro.chat.data.modes.ThinkingEffort.LOW -> com.niro.core.contracts.ReasoningEffort.LOW
            com.niro.chat.data.modes.ThinkingEffort.MEDIUM -> com.niro.core.contracts.ReasoningEffort.MEDIUM
            com.niro.chat.data.modes.ThinkingEffort.HIGH -> com.niro.core.contracts.ReasoningEffort.HIGH
            com.niro.chat.data.modes.ThinkingEffort.MAX -> com.niro.core.contracts.ReasoningEffort.MAX
        }
        val options = com.niro.core.contracts.GenerationOptions(
            temperature = settings.temperature,
            maxOutputTokens = settings.maxOutputTokens,
            thinkingEnabled = modeSelection.composerMode != com.niro.chat.data.modes.ComposerMode.FAST,
            reasoningEffort = effort,
            tools = toolRegistry.schemas(),
            webSearchEnabled = searchOn,
        )
        return com.niro.chat.schedule.executeScheduledTaskRun(
            task = task,
            store = chat.runStore,
            createConversation = { id, title ->
                chat.createConversation(id, title = title, nowEpochMs = System.currentTimeMillis())
            },
            registry = toolRegistry,
            provider = provider,
            credential = credential,
            modelId = com.niro.core.model.ModelId(modelId),
            systemPrompt = promptSessions.sessionFor("scheduled-${task.id}", settings).systemPrompt,
            options = options,
            onRunStarted = { run ->
                usageLedger.beginRun(
                    runId = run.id.value,
                    conversationId = run.conversationId.value,
                    providerId = run.providerId.value,
                    modelId = run.modelId.value,
                )
            },
            onUsage = { runId, usage -> usageLedger.recordForRun(runId, usage) },
        )
    }

    suspend fun saveCustomProvider(config: CustomProviderConfig) = settings.upsertCustomProvider(config)

    suspend fun removeProvider(providerId: String) {
        credentials.remove(providerId)
        settings.removeCustomProvider(providerId)
        settings.replaceKnownModels(providerId, emptyList())
    }

    suspend fun saveModels(providerId: String, models: List<KnownModel>) = settings.replaceKnownModels(providerId, models)
}

class NiroApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // A refused background start must not leave the turn ownerless; the work queue takes it.
        com.niro.chat.service.NiroAgentForegroundService.backgroundFallback =
            com.niro.chat.service.WorkManagerRunFallback(this)
        // The writer resolves the DAO lazily: a database this build cannot open still has to reach
        // the error screen, so installing the log must not be the thing that opens it.
        com.niro.data.database.RunEvents.install { event ->
            if (container.databaseOpenError != null) -1L else container.database.runEventDao().append(event)
        }
        // A Worker and a receiver are created by the platform, so they read the schedule and the
        // cold-start runner through here even before any Activity or ViewModel opens.
        com.niro.chat.schedule.ScheduledTasksProvider.install(container.scheduledTasks)
        com.niro.chat.schedule.ScheduledTasksProvider.executor =
            com.niro.chat.schedule.ScheduledRunExecutor { task -> container.executeScheduledTask(task) }
        runCatching {
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
            scope.launch {
                // A run cut off by process death is reset and every schedule re-armed from its cron.
                container.scheduledTasks.resetInterrupted()
                container.scheduledTasks.rearmAll()
            }
        }
    }
}

/** Database file name used by both the preflight and the Room builder. */
private const val DB_NAME = "niro.db"
