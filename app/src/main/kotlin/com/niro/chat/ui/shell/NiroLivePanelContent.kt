package com.niro.chat.ui.shell

import com.niro.chat.data.artifact.Artifact
import com.niro.tool.builtin.SubagentCard

sealed interface NiroLivePanelContent {
    data class Artifact(val value: com.niro.chat.data.artifact.Artifact?) : NiroLivePanelContent
    data class Canvas(val documentId: String?) : NiroLivePanelContent
    data object Files : NiroLivePanelContent
    data class Subagents(val cards: List<SubagentCard>) : NiroLivePanelContent
    data object Compare : NiroLivePanelContent
}

fun resolveLivePanelContent(
    kind: NiroLivePanelKind,
    selectedArtifact: Artifact? = null,
    latestArtifact: Artifact? = null,
    canvasDocumentId: String? = null,
    subagentCards: List<SubagentCard> = emptyList(),
): NiroLivePanelContent = when (kind) {
    NiroLivePanelKind.ARTIFACT -> NiroLivePanelContent.Artifact(selectedArtifact ?: latestArtifact)
    NiroLivePanelKind.CANVAS -> NiroLivePanelContent.Canvas(canvasDocumentId?.takeIf { it.isNotBlank() })
    NiroLivePanelKind.FILES -> NiroLivePanelContent.Files
    NiroLivePanelKind.SUBAGENT -> NiroLivePanelContent.Subagents(subagentCards)
    NiroLivePanelKind.COMPARE -> NiroLivePanelContent.Compare
}

fun latestArtifactForMessages(
    messageIds: List<String>,
    artifactsByMessage: Map<String, List<Artifact>>,
): Artifact? = messageIds.asReversed().firstNotNullOfOrNull { id -> artifactsByMessage[id]?.lastOrNull() }
