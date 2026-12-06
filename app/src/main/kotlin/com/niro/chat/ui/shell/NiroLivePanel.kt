package com.niro.chat.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.niro.chat.AppContainer
import com.niro.chat.R
import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.saf.SafWorkspace
import com.niro.chat.ui.artifact.ArtifactActions
import com.niro.chat.ui.artifact.ArtifactViewerScreen
import com.niro.chat.ui.canvas.CanvasLibraryRoute
import com.niro.chat.ui.canvas.CanvasRoute
import com.niro.chat.ui.compare.CompareRoute
import com.niro.chat.ui.compare.compareSessionViewModel
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.files.FilesScreen
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.viewmodel.CanvasViewModel
import com.niro.data.database.ToolCallEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun NiroLivePanel(
    content: NiroLivePanelContent,
    container: AppContainer,
    safWorkspace: SafWorkspace,
    artifactActions: ArtifactActions,
    conversationId: String?,
    compareViewModelStoreOwner: ViewModelStoreOwner,
    callsByMessage: Map<String, List<ToolCallEntity>>,
    messageSearchKey: Any,
    onClose: () -> Unit,
    onOpenCanvasFromArtifact: (Artifact) -> Unit,
    onSelectCanvas: (String?) -> Unit,
) {
    AnimatedContent(
        targetState = content,
        transitionSpec = {
            fadeIn(NiroMotion.effectsQuick()) togetherWith fadeOut(NiroMotion.effectsQuick())
        },
        contentKey = { it::class },
        label = "livePanelTabTransition",
    ) { target ->
        when (target) {
            is NiroLivePanelContent.Artifact -> {
                val artifact = target.value
                if (artifact == null) {
                    ArtifactHistoryPanel(
                        container = container,
                        conversationId = conversationId,
                        callsByMessage = callsByMessage,
                        messageSearchKey = messageSearchKey,
                        artifactActions = artifactActions,
                        onClose = onClose,
                        onOpenCanvasFromArtifact = onOpenCanvasFromArtifact,
                    )
                } else {
                    ArtifactPanelViewer(artifact, artifactActions, onClose, onOpenCanvasFromArtifact)
                }
            }
            is NiroLivePanelContent.Canvas -> {
                val documentId = target.documentId
                if (documentId == null) {
                    CanvasLibraryRoute(
                        store = container.canvasStore,
                        onBack = onClose,
                        onOpen = onSelectCanvas,
                        showBackButton = false,
                        embeddedInPanel = true,
                    )
                } else {
                    val canvasViewModel: CanvasViewModel = viewModel(
                        key = "workspace-canvas-$documentId",
                        factory = viewModelFactory {
                            initializer { CanvasViewModel(container.canvasStore, documentId, container.canvasReviser) }
                        },
                    )
                    CanvasRoute(
                        viewModel = canvasViewModel,
                        onBack = { onSelectCanvas(null) },
                        embeddedInPanel = true,
                    )
                }
            }
            NiroLivePanelContent.Files -> FilesScreen(
                sandbox = container.artifactSandbox,
                safWorkspace = safWorkspace,
                versionStore = container.fileVersions,
                onBack = onClose,
                showBackButton = false,
                embeddedInPanel = true,
            )
            is NiroLivePanelContent.Subagents -> NiroSubagentPanel(cards = target.cards)
            NiroLivePanelContent.Compare -> {
                val compareViewModel = compareSessionViewModel(container, conversationId, compareViewModelStoreOwner)
                CompareRoute(
                    viewModel = compareViewModel,
                    onBack = onClose,
                    embeddedInPanel = true,
                )
            }
        }
    }
}

private data class ArtifactHistoryState(
    val loading: Boolean,
    val artifact: Artifact? = null,
    val error: String? = null,
)

@Composable
private fun ArtifactHistoryPanel(
    container: AppContainer,
    conversationId: String?,
    callsByMessage: Map<String, List<ToolCallEntity>>,
    messageSearchKey: Any,
    artifactActions: ArtifactActions,
    onClose: () -> Unit,
    onOpenCanvasFromArtifact: (Artifact) -> Unit,
) {
    val context = LocalContext.current
    var retry by remember(conversationId) { mutableIntStateOf(0) }
    val state by key(conversationId, callsByMessage, messageSearchKey, retry) {
        produceState(ArtifactHistoryState(loading = conversationId != null)) {
            if (conversationId != null) {
                try {
                    val artifact = withContext(Dispatchers.IO) {
                        latestArtifactInHistory(container.chat, container.artifactSandbox, conversationId, callsByMessage)
                    }
                    value = ArtifactHistoryState(loading = false, artifact = artifact)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val storageErr = context.getString(R.string.niro_canvas_storage_error)
                    value = ArtifactHistoryState(
                        loading = false,
                        error = context.getString(R.string.niro_panel_artifacts_load_error, error.message ?: storageErr),
                    )
                }
            }
        }
    }
    when {
        state.loading -> NiroLoading(label = stringResource(R.string.niro_panel_artifacts_loading))
        state.error != null -> NiroErrorBanner(message = state.error.orEmpty(), onRetry = { retry++ })
        state.artifact != null -> ArtifactPanelViewer(state.artifact!!, artifactActions, onClose, onOpenCanvasFromArtifact)
        else -> NiroEmptyState(
            title = stringResource(R.string.niro_panel_artifacts_empty_title),
            description = stringResource(R.string.niro_panel_artifacts_empty_desc),
            icon = Icons.Filled.Description,
            modifier = Modifier.padding(top = NiroSpacing.lg),
        )
    }
}

@Composable
private fun ArtifactPanelViewer(
    artifact: Artifact,
    actions: ArtifactActions,
    onClose: () -> Unit,
    onOpenCanvas: (Artifact) -> Unit,
) {
    ArtifactViewerScreen(
        artifact = artifact,
        onClose = onClose,
        onSave = actions.save,
        onShare = actions.share,
        onOpenExternally = actions.openExternally,
        onCopyText = actions.copyText,
        onOpenInCanvas = onOpenCanvas,
        embeddedInPanel = true,
    )
}
