package com.niro.chat.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.SubagentCardView
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.tool.builtin.SubagentCard

@Composable
fun NiroSubagentPanel(cards: List<SubagentCard>, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(NiroSpacing.lg)
            .testTag("shell.subagents"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
    ) {
        if (cards.isEmpty()) {
            NiroEmptyState(
                title = stringResource(R.string.niro_panel_subagent_empty_title),
                description = stringResource(R.string.niro_panel_subagent_empty_desc),
                icon = Icons.Filled.AccountTree,
                modifier = Modifier.padding(top = NiroSpacing.lg),
            )
        } else {
            Text(stringResource(R.string.niro_panel_subagent), style = MaterialTheme.typography.titleMedium)
            cards.forEach { card -> SubagentCardView(card = card) }
        }
    }
}
