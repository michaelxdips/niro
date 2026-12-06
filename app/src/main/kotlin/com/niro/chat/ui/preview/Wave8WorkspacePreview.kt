package com.niro.chat.ui.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.shell.NiroLivePanelKind
import com.niro.chat.ui.shell.NiroRoutes
import com.niro.chat.ui.shell.NiroWorkspaceShell
import com.niro.chat.ui.theme.NiroSpacing

@Wave8Preview
@Composable
private fun WorkspacePreview() = Wave8PreviewTheme {
    var selectedRoute by rememberSaveable { mutableStateOf(NiroRoutes.CHAT) }
    var selectedPanel by rememberSaveable { mutableStateOf(NiroLivePanelKind.ARTIFACT) }
    var panelExpanded by rememberSaveable { mutableStateOf(true) }
    NiroWorkspaceShell(
        selectedRoute = selectedRoute,
        onSelectRoute = { selectedRoute = it },
        livePanel = { PreviewPane(stringResource(R.string.niro_pillar_files)) },
        livePanelKind = selectedPanel,
        onSelectLivePanel = { selectedPanel = it },
        livePanelExpanded = panelExpanded,
        onLivePanelExpandedChange = { panelExpanded = it },
    ) {
        PreviewPane(stringResource(R.string.niro_pillar_chats))
    }
}

@Composable
private fun PreviewPane(title: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(NiroSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}
