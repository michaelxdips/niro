package com.niro.chat

import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.niro.chat.data.AppLocaleController
import com.niro.chat.data.AppSettings
import com.niro.chat.data.saf.SafWorkspace
import com.niro.chat.ui.chat.ChatSurface
import com.niro.chat.ui.components.ToolConfirmDialog
import com.niro.chat.ui.drawer.ConversationDrawerContent
import com.niro.chat.ui.files.FilesScreen
import com.niro.chat.ui.projects.ProjectsScreen
import com.niro.chat.ui.settings.AddProviderScreen
import com.niro.chat.ui.settings.AppearanceScreen
import com.niro.chat.ui.settings.ExecutionSettingsScreen
import com.niro.chat.ui.settings.GenerationScreen
import com.niro.chat.ui.settings.McpSettingsScreen
import com.niro.chat.ui.settings.MemoryManagerScreen
import com.niro.chat.ui.settings.ModelsScreen
import com.niro.chat.ui.settings.NiroSettingsRoutes
import com.niro.chat.ui.settings.ProviderDetailScreen
import com.niro.chat.ui.settings.ProvidersScreen
import com.niro.chat.ui.settings.SearchSettingsScreen
import com.niro.chat.ui.settings.SettingsHomeScreen
import com.niro.chat.ui.settings.SkillsManagerScreen
import com.niro.chat.ui.settings.ThemeStudioScreen
import com.niro.chat.ui.settings.ToolsPermissionsScreen
import com.niro.chat.ui.tasks.ScheduledTasksScreen
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTheme
import com.niro.chat.viewmodel.ChatViewModel
import com.niro.chat.viewmodel.ProvidersViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A share that arrives with the process alive is consumed once, and survives a rotation.
        com.niro.chat.ui.components.SharedIntake.restore(savedInstanceState?.getString(SHARE_STATE_KEY))
        com.niro.chat.ui.components.SharedIntake.offer(intent)
        // The widget and the tile ask for a fresh chat by extra, not by a second activity.
        if (intent?.getBooleanExtra(com.niro.chat.widget.NiroWidgetIntents.EXTRA_NEW_CHAT, false) == true) {
            newChatRequests.value = newChatRequests.value + 1
        }
        intent?.getStringExtra(com.niro.chat.service.NiroAgentForegroundService.EXTRA_CONVERSATION_ID)
            ?.takeIf { it.isNotBlank() }
            ?.let { id ->
                val nextSeq = (openConversationRequests.value?.first ?: 0) + 1
                openConversationRequests.value = nextSeq to id
            }
        // The chat route draws its own floating chrome down to the bottom of the window, so the
        // system's translucent navigation-bar scrim would sit on top of the composer's own surface
        // (skills/edge-to-edge, navigation-bar contrast). SDK 29+ only.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val container = (application as NiroApplication).container

        setContent {
            val storedSettings by container.settings.settings.collectAsState(initial = null as AppSettings?)
            storedSettings?.let { settings ->
                val systemDark = isSystemInDarkTheme()
                val resolvedDark = when (settings.themeMode) {
                    AppSettings.ThemeMode.LIGHT -> false
                    AppSettings.ThemeMode.DARK -> true
                    else -> systemDark
                }
                DisposableEffect(resolvedDark) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT,
                        ) { resolvedDark },
                        navigationBarStyle = SystemBarStyle.auto(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT,
                        ) { resolvedDark },
                    )
                    onDispose {}
                }
                val base = LocalContext.current
                val systemConfiguration = LocalConfiguration.current
                val localized = remember(base, systemConfiguration, settings.language) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        AppLocaleController.legacyLocalizedContext(base, settings.language)
                    } else {
                        base
                    }
                }
                LaunchedEffect(settings.language) {
                    AppLocaleController.applyPlatformLanguage(base.applicationContext, settings.language)
                }
                val activeConfiguration = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    localized.resources.configuration
                } else {
                    systemConfiguration
                }
                val direction = if (activeConfiguration.layoutDirection == android.util.LayoutDirection.RTL) {
                    LayoutDirection.Rtl
                } else {
                    LayoutDirection.Ltr
                }
                CompositionLocalProvider(
                    LocalContext provides localized,
                    LocalConfiguration provides activeConfiguration,
                    LocalLayoutDirection provides direction,
                ) {
                    NiroTheme(settings = settings) {
                        Surface(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                            // A database that cannot be opened must be reported, not crash the first query.
                            val databaseError = container.databaseOpenError
                            if (databaseError != null) {
                                DatabaseErrorScreen(databaseError)
                            } else {
                                NiroApp(container, settings)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * A widget or tile tap that arrives while the activity is alive.
     *
     * The request is counted rather than passed as a boolean, so two taps in a row are two new chats
     * and a recomposition cannot swallow the second one.
     */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A share reaches the composer through the same once-only holder as a cold start.
        com.niro.chat.ui.components.SharedIntake.offer(intent)
        if (intent.getBooleanExtra(com.niro.chat.widget.NiroWidgetIntents.EXTRA_NEW_CHAT, false)) {
            newChatRequests.value = newChatRequests.value + 1
        }
        intent.getStringExtra(com.niro.chat.service.NiroAgentForegroundService.EXTRA_CONVERSATION_ID)
            ?.takeIf { it.isNotBlank() }
            ?.let { id ->
                val nextSeq = (openConversationRequests.value?.first ?: 0) + 1
                openConversationRequests.value = nextSeq to id
            }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SHARE_STATE_KEY, com.niro.chat.ui.components.SharedIntake.encode())
    }
}

/**
 * A widget or tile tap, counted so a repeat is never lost.
 *
 * File scope rather than a companion: the Compose tree reads it and a private companion is not
 * reachable from a top-level function.
 */
private val newChatRequests = kotlinx.coroutines.flow.MutableStateFlow(0)

private val openConversationRequests = kotlinx.coroutines.flow.MutableStateFlow<Pair<Int, String>?>(null)

/** Saved-state key for a share that arrived before a configuration change. */
private const val SHARE_STATE_KEY = "niro.pendingShare"

/** Terminal state for an unopenable database: explains the situation and changes nothing. */
@Composable
private fun DatabaseErrorScreen(message: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(NiroSpacing.xl),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text = stringResource(R.string.niro_database_error_title), style = MaterialTheme.typography.titleMedium)
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = NiroSpacing.md),
        )
        Text(
            text = stringResource(R.string.niro_database_error_description),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = NiroSpacing.md),
        )
    }
}

@Composable
private fun NiroApp(container: AppContainer, settings: AppSettings) {
    val navController = rememberNavController()
    val compareOwner = checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current)
    val scope = rememberCoroutineScope()

    val chatViewModel: ChatViewModel = viewModel(
        factory = viewModelFactory { initializer { ChatViewModel(container) } },
    )
    val providersViewModel: ProvidersViewModel = viewModel(
        factory = viewModelFactory { initializer { ProvidersViewModel(container) } },
    )

    val conversations by chatViewModel.conversations.collectAsState()
    val activeConversationId by chatViewModel.activeConversationId.collectAsState()
    val messages by chatViewModel.messages.collectAsState()
    val overlay by chatViewModel.overlay.collectAsState()
    val sendState by chatViewModel.sendState.collectAsState()
    val errorText by chatViewModel.errorText.collectAsState()
    val searchQuery by chatViewModel.searchQuery.collectAsState()
    val searchResults by chatViewModel.searchResults.collectAsState()
    val versionSelection by chatViewModel.versionSelection.collectAsState()
    val toolConfirm by chatViewModel.toolConfirm.collectAsState()
    val draftClearToken by chatViewModel.draftClearToken.collectAsState()
    val toolCalls by chatViewModel.toolCalls.collectAsState()
    val clarification by chatViewModel.clarification.collectAsState()
    val usage by chatViewModel.usage.collectAsState()
    val modeSelection by chatViewModel.generationMode.collectAsState()
    val compactCapsule by chatViewModel.compactCapsule.collectAsState()
    val ragNote by chatViewModel.ragNote.collectAsState()
    val routingReason by chatViewModel.routingReason.collectAsState()
    val subagentCards by chatViewModel.subagentCards.collectAsState()
    val selectedBranchId by chatViewModel.selectedBranchId.collectAsState()
    val activeDraft by chatViewModel.activeDraft.collectAsState()
    val activeDraftOwnerKey by chatViewModel.activeDraftOwnerKey.collectAsState()
    val composerAttachments = com.niro.chat.ui.components.rememberComposerAttachments(compareOwner)
    // Cost is shown only when the user entered a rate for the active model.
    val activePricing = remember(settings.activeProviderId, settings.activeModelId) {
        container.modelPricing.pricingFor(settings.activeProviderId, settings.activeModelId)
    }
    // Grouped here, not in the timeline: a card belongs to the assistant message it answers.
    val toolCallsByMessage = remember(toolCalls) { toolCalls.groupBy { it.messageId } }
    // A tool round is running: say which one, instead of showing an unexplained busy transcript.
    val pendingToolNames = overlay
        ?.takeIf { it.state == com.niro.core.model.RunState.WAITING_FOR_TOOL && it.pendingToolCalls.isNotEmpty() }
        ?.pendingToolCalls
        ?.joinToString { call -> call.toolName }
    val toolActivity = pendingToolNames?.let { stringResource(R.string.niro_status_running_tools, it) }
    // Projected once per tool-call change rather than per frame: the artifact projection stats files,
    // and an answer being streamed must not re-stat them for every token.
    val messageTextById = remember(messages) { messages.associate { it.id to it.content } }
    val assistantMessageTextById = remember(messages, activeConversationId) {
        messages.filter { it.conversationId == activeConversationId && it.role == "ASSISTANT" }
            .associate { it.id to it.content }
    }
    val artifactsByMessage = remember(toolCalls, assistantMessageTextById) {
        assistantMessageTextById.mapValues { (messageId, message) ->
            com.niro.chat.data.artifact.projectArtifacts(
                calls = toolCallsByMessage[messageId].orEmpty().map { call ->
                    com.niro.chat.data.artifact.ArtifactCall(
                        toolName = call.toolName,
                        output = call.output,
                        argumentsJson = call.arguments,
                        isError = call.isError,
                    )
                },
                sandbox = container.artifactSandbox,
                message = message,
            ).map { it.copy(sourceMessageId = messageId) }
        }
    }
    val citationsByMessage = remember(toolCalls, messageTextById) {
        toolCallsByMessage.mapValues { (messageId, calls) ->
            com.niro.chat.data.CitationSources.citedBy(
                answer = messageTextById[messageId].orEmpty(),
                outputs = calls
                    .filter { it.toolName.substringAfterLast('.').lowercase() == "web_search" && !it.isError }
                    .map { it.output },
            )
        }
    }
    var selectedArtifactMessageId by rememberSaveable(activeConversationId) { mutableStateOf<String?>(null) }
    var selectedArtifactPath by rememberSaveable(activeConversationId) { mutableStateOf<String?>(null) }
    var artifactViewerOpen by rememberSaveable(activeConversationId) { mutableStateOf(false) }
    var livePanelKind by rememberSaveable { mutableStateOf(com.niro.chat.ui.shell.NiroLivePanelKind.ARTIFACT) }
    var livePanelExpanded by rememberSaveable { mutableStateOf(true) }
    var canvasDocumentId by rememberSaveable { mutableStateOf<String?>(null) }
    val openArtifact = selectedArtifactMessageId?.let { artifactsByMessage[it] }
        ?.firstOrNull { it.path == selectedArtifactPath }
    val latestArtifact = com.niro.chat.ui.shell.latestArtifactForMessages(messages.map { it.id }, artifactsByMessage)
    val context = LocalContext.current
    // One instance for the whole process: it holds the persisted tree grant.
    val safWorkspace = remember { SafWorkspace(context) }
    val artifactActions = com.niro.chat.ui.artifact.rememberArtifactActions(
        sandbox = container.artifactSandbox,
        onMessage = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
    )
    val openArtifactInCanvas: (com.niro.chat.data.artifact.Artifact, Boolean) -> Unit = { artifact, inPanel ->
        scope.launch {
            try {
                val seed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.niro.chat.ui.canvas.seedCanvasFromArtifact(container.canvasStore, artifact, artifact.sourceMessageId)
                }
                when (seed) {
                    is com.niro.chat.ui.canvas.CanvasSeedResult.Ready -> {
                        artifactViewerOpen = false
                        if (inPanel) {
                            canvasDocumentId = seed.documentId
                            livePanelKind = com.niro.chat.ui.shell.NiroLivePanelKind.CANVAS
                            livePanelExpanded = true
                        } else {
                            navController.navigate(com.niro.chat.ui.canvas.NiroCanvasRoutes.canvas(seed.documentId))
                        }
                    }
                    is com.niro.chat.ui.canvas.CanvasSeedResult.Refused ->
                        Toast.makeText(context, seed.reason, Toast.LENGTH_SHORT).show()
                    is com.niro.chat.ui.canvas.CanvasSeedResult.Unsupported ->
                        Toast.makeText(context, seed.reason, Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val detail = error.message ?: context.getString(R.string.niro_canvas_storage_error)
                Toast.makeText(context, context.getString(R.string.niro_canvas_open_failed, detail), Toast.LENGTH_SHORT).show()
            }
        }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val chatUiState = rememberSaveableStateHolder()

    LaunchedEffect(Unit) { chatViewModel.start() }

    // A widget or tile tap means "new chat", counted so a second tap is not swallowed.
    val newChatRequest by newChatRequests.collectAsState()
    var consumedNewChat by remember { mutableStateOf(0) }
    LaunchedEffect(newChatRequest) {
        if (newChatRequest > consumedNewChat) {
            consumedNewChat = newChatRequest
            chatViewModel.createConversation()
            if (navController.currentDestination?.route != com.niro.chat.ui.shell.NiroRoutes.CHAT) {
                navController.navigate(com.niro.chat.ui.shell.NiroRoutes.CHAT) { launchSingleTop = true }
            }
        }
    }

    val openConversationRequest by openConversationRequests.collectAsState()
    var consumedOpenConversation by remember { mutableStateOf(0) }
    LaunchedEffect(openConversationRequest) {
        val req = openConversationRequest ?: return@LaunchedEffect
        if (req.first > consumedOpenConversation) {
            consumedOpenConversation = req.first
            chatViewModel.selectConversation(req.second)
            if (navController.currentDestination?.route != com.niro.chat.ui.shell.NiroRoutes.CHAT) {
                navController.navigate(com.niro.chat.ui.shell.NiroRoutes.CHAT) { launchSingleTop = true }
            }
        }
    }

    val widgetContext = LocalContext.current.applicationContext
    val topConversationTitle = conversations.firstOrNull()?.title
    LaunchedEffect(conversations.size, topConversationTitle) {
        com.niro.chat.widget.NiroChatWidgetProvider.requestRefresh(widgetContext)
    }

    // The LAN page sends only through this bridge, so a remote turn is the same turn as a local one.
    DisposableEffect(chatViewModel) {
        com.niro.chat.lan.LanRuntime.bridge.install { conversationId, text ->
            val current = kotlinx.coroutines.runBlocking { container.currentSettings() }
            if (current.activeProviderId == null || current.activeModelId == null) {
                false
            } else {
                if (chatViewModel.activeConversationId.value != conversationId) {
                    chatViewModel.selectConversation(conversationId)
                }
                chatViewModel.send(text)
                true
            }
        }
        onDispose { com.niro.chat.lan.LanRuntime.bridge.install(null) }
    }

    val modelLabel = when {
        settings.activeProviderId == null -> stringResource(R.string.niro_error_no_model)
        settings.activeModelId == null -> stringResource(R.string.niro_settings_model_missing_for_provider, settings.activeProviderId)
        else -> settings.activeModelId!!
    }

    val entry by navController.currentBackStackEntryAsState()
    val currentRoute = entry?.destination?.route.orEmpty()
    val openHistory = { scope.launch { drawerState.open() }; Unit }
    val closeHistory = { scope.launch { drawerState.close() }; Unit }

    // One shell owns navigation and the drawer for every route, so the chat cannot end up with a
    // second drawer and the pillars keep the same position on a phone and on a tablet.
    com.niro.chat.ui.shell.NiroWorkspaceShell(
        selectedRoute = currentRoute,
        onSelectRoute = { route ->
            closeHistory()
            if (route != currentRoute) {
                navController.navigate(route) {
                    popUpTo(com.niro.chat.ui.shell.NiroRoutes.CHAT) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        },
        drawerState = drawerState,
        onOpenHistory = openHistory,
        onNewChat = {
            chatViewModel.createConversation()
            closeHistory()
            if (currentRoute != "chat") navController.navigate("chat") { launchSingleTop = true }
        },
        onOpenThemeStudio = {
            closeHistory()
            navController.navigate("settings/theme") { launchSingleTop = true }
        },
        onOpenSettings = {
            closeHistory()
            navController.navigate("settings") { launchSingleTop = true }
        },
        livePanelKind = livePanelKind,
        onSelectLivePanel = { livePanelKind = it; artifactViewerOpen = false },
        livePanelExpanded = livePanelExpanded,
        onLivePanelExpandedChange = { expanded ->
            livePanelExpanded = expanded
            if (!expanded) artifactViewerOpen = false
        },
        livePanel = {
            com.niro.chat.ui.shell.NiroLivePanel(
                content = com.niro.chat.ui.shell.resolveLivePanelContent(
                    kind = livePanelKind,
                    selectedArtifact = openArtifact,
                    latestArtifact = latestArtifact,
                    canvasDocumentId = canvasDocumentId,
                    subagentCards = subagentCards,
                ),
                container = container,
                safWorkspace = safWorkspace,
                artifactActions = artifactActions,
                conversationId = activeConversationId,
                callsByMessage = toolCallsByMessage,
                messageSearchKey = assistantMessageTextById,
                onClose = { livePanelExpanded = false; artifactViewerOpen = false },
                onOpenCanvasFromArtifact = { artifact -> openArtifactInCanvas(artifact, true) },
                onSelectCanvas = { canvasDocumentId = it },
                compareViewModelStoreOwner = compareOwner,
            )
        },
        drawerExtra = {
            ConversationDrawerContent(
                conversations = conversations,
                searchQuery = searchQuery,
                searchResults = searchResults,
                activeConversationId = activeConversationId,
                onSearchChange = chatViewModel::updateSearch,
                onSelect = {
                    chatViewModel.selectConversation(it)
                    closeHistory()
                    if (currentRoute != "chat") navController.navigate("chat") { launchSingleTop = true }
                },
                onNewChat = {
                    chatViewModel.createConversation()
                    closeHistory()
                    if (currentRoute != "chat") navController.navigate("chat") { launchSingleTop = true }
                },
                onRename = chatViewModel::renameConversation,
                onDelete = { id ->
                    chatViewModel.deleteConversation(id)
                    composerAttachments.dismissPicksForOwner(id, chatViewModel::resolveDraftOwner)
                },
                onOpenSettings = {
                    closeHistory()
                    navController.navigate("settings") { launchSingleTop = true }
                },
                wrapInSheet = false,
                showHeaderBrand = false,
                onOpenThemeStudio = {
                    closeHistory()
                    navController.navigate("settings/theme") { launchSingleTop = true }
                },
            )
        },
    ) { isExpanded ->
    NavHost(
        navController = navController,
        startDestination = "chat",
        enterTransition = {
            if (com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(targetState.destination.route) &&
                com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(initialState.destination.route)
            ) {
                com.niro.chat.ui.theme.NiroNavTransitions.pillarEnter()
            } else {
                com.niro.chat.ui.theme.NiroNavTransitions.pushEnter()
            }
        },
        exitTransition = {
            if (com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(targetState.destination.route) &&
                com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(initialState.destination.route)
            ) {
                com.niro.chat.ui.theme.NiroNavTransitions.pillarExit()
            } else {
                com.niro.chat.ui.theme.NiroNavTransitions.pushExit()
            }
        },
        popEnterTransition = {
            if (com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(targetState.destination.route) &&
                com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(initialState.destination.route)
            ) {
                com.niro.chat.ui.theme.NiroNavTransitions.pillarEnter()
            } else {
                com.niro.chat.ui.theme.NiroNavTransitions.popEnter()
            }
        },
        popExitTransition = {
            if (com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(targetState.destination.route) &&
                com.niro.chat.ui.theme.NiroNavTransitions.isPillarRoute(initialState.destination.route)
            ) {
                com.niro.chat.ui.theme.NiroNavTransitions.pillarExit()
            } else {
                com.niro.chat.ui.theme.NiroNavTransitions.popExit()
            }
        },
    ) {
        composable("chat") {
                chatUiState.SaveableStateProvider(activeConversationId ?: "new-chat") {
                // One Box: the viewer covers the chat, it does not replace it, so closing it returns
                // to the same scroll position instead of a re-created list.
                Box(Modifier.fillMaxSize()) {
                ChatSurface(
                    messages = messages,
                    overlay = overlay,
                    sendState = sendState,
                    activeModelLabel = modelLabel,
                    onOpenDrawer = openHistory,
                    onOpenSettings = { navController.navigate("settings") },
                    onNewChat = chatViewModel::createConversation,
                    onSend = chatViewModel::send,
                    onStop = chatViewModel::stop,
                    onRegenerate = chatViewModel::regenerate,
                    onDeleteMessage = chatViewModel::deleteMessage,
                    onOpenModelSelector = { navController.navigate("settings/models") },
                    errorText = com.niro.chat.ui.chat.localizedChatError(errorText),
                    onErrorShown = chatViewModel::clearError,
                    // Answer-version navigation: the chosen version is a persisted view preference, so
                    // stepping through regenerated answers never deletes or rewrites a message row.
                    versionSelection = versionSelection,
                    onSelectVersion = chatViewModel::selectAnswerVersion,
                    toolActivity = toolActivity,
                    draftClearToken = draftClearToken,
                    toolCallsByMessage = toolCallsByMessage,
                    artifactsByMessage = artifactsByMessage,
                    citationsByMessage = citationsByMessage,
                    onOpenArtifact = { artifact ->
                        selectedArtifactMessageId = messages.asReversed().firstOrNull { message ->
                            artifactsByMessage[message.id].orEmpty().any { it == artifact }
                        }?.id
                        selectedArtifactPath = artifact.path
                        artifactViewerOpen = true
                        livePanelKind = com.niro.chat.ui.shell.NiroLivePanelKind.ARTIFACT
                        livePanelExpanded = true
                    },
                    onSaveArtifact = artifactActions.save,
                    onShareArtifact = artifactActions.share,
                    onOpenArtifactExternally = artifactActions.openExternally,
                    onOpenCitation = { citation ->                        // Only a web URL: the rows come from a search provider, and a stray scheme must
                        // never open an app the user did not choose.
                        val uri = runCatching { android.net.Uri.parse(citation.url) }.getOrNull()
                        if (uri != null && uri.scheme?.lowercase() in setOf("http", "https")) {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW, uri),
                                )
                            }
                        }
                    },
                    onContinue = chatViewModel::continueAfterBudget,
                    clarification = clarification,
                    onClarificationAnswer = chatViewModel::answerClarification,
                    onClarificationDismiss = chatViewModel::dismissClarification,
                    modeSelection = modeSelection,
                    onModeChange = { mode -> chatViewModel.selectComposerMode(mode.id) },
                    onEffortChange = { effort -> chatViewModel.selectThinkingEffort(effort.id) },
                    usage = usage,
                    pricing = activePricing,
                    compactCapsule = compactCapsule,
                    contextNote = ragNote,
                    routingReason = routingReason,
                    subagentCards = subagentCards,
                    selectedBranchId = selectedBranchId,
                    latestUserMessageId = com.niro.chat.viewmodel.latestEditableUserMessageId(messages),
                    onEditMessage = chatViewModel::editUserMessage,
                    onSelectBranch = chatViewModel::selectBranch,
                    onForkFromMessage = chatViewModel::forkFromMessage,
                    onRewindToMessage = chatViewModel::rewindToMessage,
                    latestAnswer = messages.lastOrNull { message -> message.role == "ASSISTANT" }?.content,
                    onOpenPromptTemplates = {
                        navController.navigate(com.niro.chat.ui.modes.LibraryRoutes.PROMPT_TEMPLATES)
                    },
                    onOpenPersonas = {
                        navController.navigate(com.niro.chat.ui.modes.LibraryRoutes.PERSONAS)
                    },
                    onOpenCompare = {
                        if (isExpanded) {
                            livePanelKind = com.niro.chat.ui.shell.NiroLivePanelKind.COMPARE
                            livePanelExpanded = true
                            artifactViewerOpen = false
                        } else {
                            val route = com.niro.chat.ui.shell.NiroRoutes.COMPARE
                            val destination = activeConversationId?.let { "$route?conversationId=${android.net.Uri.encode(it)}" }
                            navController.navigate(destination ?: route)
                        }
                    },
                    onOpenCanvas = {
                        if (isExpanded) {
                            livePanelKind = com.niro.chat.ui.shell.NiroLivePanelKind.CANVAS
                            livePanelExpanded = true
                            artifactViewerOpen = false
                        } else {
                            navController.navigate(com.niro.chat.ui.shell.NiroRoutes.CANVAS_ROOT)
                        }
                    },
                    onOpenThemeStudio = { navController.navigate("settings/theme") },
                    isExpandedShell = isExpanded,
                    draftText = activeDraft.text,
                    onDraftTextChange = chatViewModel::updateDraftText,
                    stagedAttachments = activeDraft.staged,
                    draftPromptAdditions = activeDraft.promptAdditions,
                    onAddStagedAttachments = chatViewModel::stageDraftAttachments,
                    onRemoveStagedAttachment = chatViewModel::removeDraftAttachment,
                    onConsumeDraftPromptAdditions = chatViewModel::consumeDraftPromptAdditions,
                    draftOwnerKey = activeDraftOwnerKey,
                    onAddStagedAttachmentsForOwner = chatViewModel::stageDraftAttachmentsForOwner,
                    onApplyDraftPromptAdditions = chatViewModel::applyDraftPromptAdditions,
                    attachmentsOwner = compareOwner,
                )
                ToolConfirmDialog(
                    request = toolConfirm,
                    onAllow = chatViewModel::approveToolCall,
                    onDeny = chatViewModel::denyToolCall,
                )
                if (!isExpanded && artifactViewerOpen) {
                    openArtifact?.let { artifact ->
                        com.niro.chat.ui.artifact.ArtifactViewerScreen(
                            artifact = artifact,
                            onClose = { artifactViewerOpen = false },
                            onSave = artifactActions.save,
                            onShare = artifactActions.share,
                            onOpenExternally = artifactActions.openExternally,
                            onCopyText = artifactActions.copyText,
                            onOpenInCanvas = { openArtifactInCanvas(it, false) },
                        )
                    }
                }
                }
            }
        }

        composable("settings") {
            SettingsHomeScreen(
                settings = settings,
                onBack = { navController.popBackStack() },
                onOpenProviders = { navController.navigate("settings/providers") },
                onOpenModels = { navController.navigate("settings/models") },
                onOpenGeneration = { navController.navigate("settings/generation") },
                onOpenAppearance = { navController.navigate("settings/appearance") },
                onOpenMcp = { navController.navigate("settings/mcp") },
                onOpenSearch = { navController.navigate("settings/search") },
                onOpenTools = { navController.navigate("settings/tools") },
                onOpenMemory = { navController.navigate("settings/memory") },
                onOpenSkills = { navController.navigate("settings/skills") },
                onOpenTheme = { navController.navigate("settings/theme") },
                onOpenProjects = { navController.navigate("projects") },
                onOpenFiles = { navController.navigate("files") },
                onOpenScheduledTasks = { navController.navigate(NiroSettingsRoutes.SCHEDULED_TASKS) },
                onOpenExecution = { navController.navigate(NiroSettingsRoutes.EXECUTION) },
                onOpenLan = { navController.navigate(NiroSettingsRoutes.LAN) },
                onOpenAnalytics = { navController.navigate(NiroSettingsRoutes.ANALYTICS) },
                onOpenBackup = { navController.navigate(NiroSettingsRoutes.BACKUP) },
                onOpenNetwork = { navController.navigate(NiroSettingsRoutes.NETWORK) },
                onOpenDiagnostics = { navController.navigate(NiroSettingsRoutes.DIAGNOSTICS) },
                onOpenConnectors = { navController.navigate(NiroSettingsRoutes.CONNECTORS) },
                onOpenRoute = { route -> navController.navigate(route) },
            )
        }

        composable(NiroSettingsRoutes.SCHEDULED_TASKS) {
            ScheduledTasksScreen(onBack = { navController.popBackStack() })
        }

        composable(NiroSettingsRoutes.EXECUTION) {
            ExecutionSettingsScreen(
                store = container.layer2,
                credentials = container.credentials,
                onBack = { navController.popBackStack() },
                sshTransportAvailable = true,
                desktopRunners = container.desktopRunners,
            )
        }

        composable(NiroSettingsRoutes.LAN) {
            com.niro.chat.ui.settings.LanServerSettingsScreen(onBack = { navController.popBackStack() })
        }

        composable(NiroSettingsRoutes.ANALYTICS) {
            val repository = remember {
                com.niro.chat.data.analytics.AnalyticsRepository(
                    container.chat,
                    container.usageHistory,
                    container.modelPricing,
                )
            }
            com.niro.chat.ui.settings.UsageAnalyticsScreen(
                repository = repository,
                onBack = { navController.popBackStack() },
            )
        }

        composable(NiroSettingsRoutes.BACKUP) {
            com.niro.chat.ui.settings.AutoBackupScreen(onBack = { navController.popBackStack() })
        }

        composable(NiroSettingsRoutes.NETWORK) {
            LaunchedEffect(providersViewModel) { providersViewModel.refresh() }
            val rows by providersViewModel.rows.collectAsState()
            val catalogStatus by providersViewModel.catalogStatus.collectAsState()
            com.niro.chat.ui.settings.ProviderNetworkScreen(
                store = container.providerNetwork,
                providers = rows.map { row -> row.id to row.displayName },
                onBack = { navController.popBackStack() },
                catalogStatus = catalogStatus,
                onRetry = providersViewModel::refresh,
            )
        }

        composable(NiroSettingsRoutes.DIAGNOSTICS) {
            com.niro.chat.ui.settings.DiagnosticsScreen(onBack = { navController.popBackStack() })
        }

        composable(NiroSettingsRoutes.CONNECTORS) {
            com.niro.chat.ui.settings.ConnectorsScreen(
                catalog = container.connectorCatalog,
                driveGrants = container.driveGrants,
                githubConnector = container.githubConnector,
                intentLauncher = container.intentDraftLauncher,
                onBack = { navController.popBackStack() },
            )
        }

        // The fifth pillar: one hub for the things the agent reads and obeys, instead of a jump
        // straight into MCP that hid Memory, Skills and Permissions behind a second trip.
        composable(com.niro.chat.ui.shell.NiroRoutes.AGENT_BRAIN) {
            com.niro.chat.ui.settings.AgentBrainHubScreen(
                onOpenRoute = { route -> navController.navigate(route) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(com.niro.chat.ui.shell.NiroRoutes.CANVAS_ROOT) {
            com.niro.chat.ui.canvas.CanvasLibraryRoute(
                store = container.canvasStore,
                onBack = { navController.popBackStack() },
                onOpen = { id -> navController.navigate(com.niro.chat.ui.canvas.NiroCanvasRoutes.canvas(id)) },
            )
        }

        composable(com.niro.chat.ui.shell.NiroRoutes.CANVAS) { entry ->
            val documentId = entry.arguments
                ?.getString(com.niro.chat.ui.canvas.NiroCanvasRoutes.DOCUMENT_ARG)
                .orEmpty()
            if (documentId.isBlank()) {
                com.niro.chat.ui.canvas.CanvasLibraryRoute(
                    store = container.canvasStore,
                    onBack = { navController.popBackStack() },
                    onOpen = { id -> navController.navigate(com.niro.chat.ui.canvas.NiroCanvasRoutes.canvas(id)) },
                )
            } else {
                val canvasViewModel: com.niro.chat.viewmodel.CanvasViewModel = viewModel(
                    key = "canvas-$documentId",
                    factory = viewModelFactory {
                        initializer {
                            com.niro.chat.viewmodel.CanvasViewModel(
                                store = container.canvasStore,
                                documentId = documentId,
                                reviser = container.canvasReviser,
                            )
                        }
                    },
                )
                com.niro.chat.ui.canvas.CanvasRoute(
                    viewModel = canvasViewModel,
                    onBack = { navController.popBackStack() },
                )
            }
        }

        composable(
            "${com.niro.chat.ui.shell.NiroRoutes.COMPARE}?conversationId={conversationId}",
            arguments = listOf(androidx.navigation.navArgument("conversationId") {
                type = androidx.navigation.NavType.StringType
                nullable = true
                defaultValue = null
            }),
        ) { entry ->
            val compareViewModel = com.niro.chat.ui.compare.compareSessionViewModel(
                container = container,
                conversationId = entry.arguments?.getString("conversationId"),
                viewModelStoreOwner = compareOwner,
            )
            com.niro.chat.ui.compare.CompareRoute(
                viewModel = compareViewModel,
                onBack = { navController.popBackStack() },
            )
        }

        composable(com.niro.chat.ui.shell.NiroAgentBrainRoutes.MODEL_ROUTING) {
            com.niro.chat.ui.settings.ModelRoutingScreen(
                initialPolicy = container.modelRouting.load(),
                onSave = container.modelRouting::save,
                onBack = { navController.popBackStack() },
            )
        }

        composable(com.niro.chat.ui.shell.NiroAgentBrainRoutes.PROJECT_RAG) {
            com.niro.chat.ui.settings.RagSettingsScreen(
                initial = container.ragSettings.load(),
                onSave = container.ragSettings::save,
                onBack = { navController.popBackStack() },
            )
        }

        composable(com.niro.chat.ui.shell.NiroAgentBrainRoutes.LOCAL_MODELS) {
            val localModels: com.niro.chat.localmodels.LocalModelsViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        com.niro.chat.localmodels.LocalModelsViewModel(
                            context.applicationContext as android.app.Application,
                            container.localModelsRepository,
                            container.settings,
                        )
                    }
                },
            )
            val unavailable = stringResource(R.string.niro_local_selection_unavailable)
            val selected = stringResource(R.string.niro_local_selected)
            com.niro.chat.localmodels.LocalModelsRoute(
                viewModel = localModels,
                onUseModel = { modelId ->
                    scope.launch {
                        val available = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            container.localModelsAccess.provider()?.knownModels()?.any { it.modelId.value == modelId } == true
                        }
                        if (available) {
                            container.settings.updateSettings {
                                it.copy(activeProviderId = com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID, activeModelId = modelId)
                            }
                        }
                        Toast.makeText(context, if (available) selected else unavailable, Toast.LENGTH_SHORT).show()
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(com.niro.chat.ui.modes.LibraryRoutes.PROMPT_TEMPLATES) {
            val library by container.promptLibrary.state.collectAsState()
            com.niro.chat.ui.modes.PromptTemplateLibraryScreen(
                state = library,
                onSave = container.promptLibrary::saveTemplate,
                onDelete = container.promptLibrary::deleteTemplate,
                onBack = { navController.popBackStack() },
            )
        }

        composable(com.niro.chat.ui.modes.LibraryRoutes.PERSONAS) {
            val library by container.promptLibrary.state.collectAsState()
            com.niro.chat.ui.modes.PersonaLibraryScreen(
                state = library,
                onSave = container.promptLibrary::savePersona,
                onDelete = container.promptLibrary::deletePersona,
                onSelectActive = container.promptLibrary::selectPersona,
                onBack = { navController.popBackStack() },
            )
        }

        // The Tasks pillar shows the model's own todo plan; the cron schedules live under Settings,
        // because they are automation configuration rather than the work in front of the user.
        composable("tasks") {
            com.niro.chat.ui.tasks.TasksScreen(
                sandboxRoot = container.toolSandbox.root,
                onBack = { navController.popBackStack() },
                desktopRunners = container.desktopRunners,
                deepResearch = container.deepResearch,
                goalController = container.goalController,
                workflowEngine = container.workflowEngine,
            )
        }

        composable(com.niro.chat.ui.shell.NiroRoutes.PORTABILITY) {
            val info = remember { context.packageManager.getPackageInfo(context.packageName, 0) }
            val transfer = remember {
                com.niro.chat.data.portability.PortableTransfer(
                    store = com.niro.chat.data.portability.RoomPortableChatStore(container.database),
                    appVersionName = info.versionName ?: "0.0.0",
                    appVersionCode = info.longVersionCode.toInt(),
                )
            }
            val safIo = remember { com.niro.chat.data.portability.PortableSafIo(context.contentResolver) }
            com.niro.chat.ui.settings.PortableTransferScreen(
                transfer = transfer,
                safIo = safIo,
                onBack = { navController.popBackStack() },
            )
        }

        composable("settings/provider/{providerId}/diagnostics") { entry ->
            val providerId = entry.arguments?.getString("providerId").orEmpty()
            com.niro.chat.ui.settings.ProviderDiagnosticsScreen(
                providerId = providerId,
                providerLabel = providerId,
                modelId = settings.activeModelId?.takeIf { settings.activeProviderId == providerId },
                diagnostics = remember(providerId) {
                    com.niro.chat.data.provider.ConnectionDiagnostics(
                        providerFor = { id -> container.llmProvider(id) },
                        credentialFor = { id -> container.credentials.get(id).orEmpty() },
                    )
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable("settings/theme") {
            ThemeStudioScreen(
                settings = settings,
                onUpdate = { transform -> scope.launch { container.settings.updateSettings(transform) } },
                onBack = { navController.popBackStack() },
            )
        }

        composable("settings/tools") {
            ToolsPermissionsScreen(
                settings = settings,
                onUpdate = { transform -> scope.launch { container.settings.updateSettings(transform) } },
                loadGrants = { container.toolPermissions.grants() },
                onRevokeGrant = { grant -> container.toolPermissions.revoke(grant) },
                onRevokeAll = { container.toolPermissions.revokeAll() },
                onBack = { navController.popBackStack() },
                agentProfile = container.agentProfile,
            )
        }

        composable("settings/memory") {
            MemoryManagerScreen(store = container.agentNotes, onBack = { navController.popBackStack() })
        }

        composable("settings/skills") {
            SkillsManagerScreen(library = container.skillLibrary, onBack = { navController.popBackStack() })
        }

        composable("projects") {
            ProjectsScreen(
                repository = container.projects,
                references = container.projectReferences,
                onBack = { navController.popBackStack() },
                onOpenConversation = { id ->
                    chatViewModel.selectConversation(id)
                    navController.navigate(com.niro.chat.ui.shell.NiroRoutes.CHAT) {
                        popUpTo(com.niro.chat.ui.shell.NiroRoutes.CHAT) { inclusive = false }
                        launchSingleTop = true
                    }
                },
            )
        }

        composable("files") {
            FilesScreen(
                sandbox = container.artifactSandbox,
                safWorkspace = safWorkspace,
                versionStore = container.fileVersions,
                onBack = { navController.popBackStack() },
            )
        }

        composable("settings/mcp") {
            McpSettingsScreen(onBack = { navController.popBackStack() })
        }

        composable("settings/search") {
            SearchSettingsScreen(
                store = container.searchSettings,
                credentials = container.credentials,
                onBack = { navController.popBackStack() },
            )
        }

        composable("settings/providers") {
            ProvidersScreen(
                viewModel = providersViewModel,
                onBack = { navController.popBackStack() },
                onOpenProvider = { id ->
                    val route = if (id == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID) {
                        com.niro.chat.ui.shell.NiroAgentBrainRoutes.LOCAL_MODELS
                    } else "settings/provider/$id"
                    navController.navigate(route)
                },
                onAddProvider = { navController.navigate("settings/provider/add") },
            )
        }

        composable("settings/provider/add") {
            AddProviderScreen(viewModel = providersViewModel, onBack = { navController.popBackStack() })
        }

        composable("settings/provider/{providerId}") { entry ->
            val providerId = entry.arguments?.getString("providerId").orEmpty()
            ProviderDetailScreen(
                providerId = providerId,
                viewModel = providersViewModel,
                onBack = { navController.popBackStack() },
                onOpenDiagnostics = {
                    navController.navigate("settings/provider/$providerId/diagnostics")
                },
            )
        }

        composable("settings/models") {
            ModelsScreen(
                viewModel = providersViewModel,
                onBack = { navController.popBackStack() },
                onOpenProvider = { id ->
                    val route = if (id == com.niro.chat.localmodels.LocalModelsAccess.PROVIDER_ID) {
                        com.niro.chat.ui.shell.NiroAgentBrainRoutes.LOCAL_MODELS
                    } else "settings/provider/$id"
                    navController.navigate(route)
                },
            )
        }

        composable("settings/generation") {
            GenerationScreen(
                settings = settings,
                onUpdate = { transform -> scope.launch { container.settings.updateSettings(transform) } },
                onBack = { navController.popBackStack() },
            )
        }

        composable("settings/appearance") {
            AppearanceScreen(
                settings = settings,
                onUpdate = { transform -> scope.launch { container.settings.updateSettings(transform) } },
                onBack = { navController.popBackStack() },
            )
        }
    }
    }
    androidx.activity.compose.BackHandler(enabled = drawerState.isOpen, onBack = closeHistory)
}
