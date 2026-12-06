package com.niro.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.core.model.Citation

/**
 * Citations under an answer: one chip per cited source, and a sources sheet with the full rows.
 *
 * Stateless on purpose: the transcript owns which sheet is open, because only it knows which answer
 * the reader is looking at. Every gesture leaves the composable as a lambda, so the same bar works in
 * the chat surface and in previews without a view model.
 */
@Composable
fun CitationBar(
    citations: List<Citation>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onCitationClick: (Citation) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (citations.isEmpty()) return

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = NiroSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        citations.forEach { citation ->
            CitationChip(citation = citation, onClick = { onCitationClick(citation) })
        }
        NiroTextButton(
            text = if (expanded) {
                stringResource(R.string.niro_citation_hide_sources)
            } else {
                stringResource(R.string.niro_citation_sources_count, citations.size)
            },
            onClick = { onExpandedChange(!expanded) },
            modifier = Modifier.testTag("citation.sources"),
        )
    }

    if (expanded) {
        NiroBottomSheet(
            onDismissRequest = { onExpandedChange(false) },
            title = stringResource(R.string.niro_citation_sources_title),
            subtitle = if (citations.size == 1) {
                stringResource(R.string.niro_citation_single_source)
            } else {
                stringResource(R.string.niro_citation_multi_sources, citations.size)
            },
        ) {
            citations.forEach { citation ->
                SourceRow(
                    citation = citation,
                    onClick = {
                        onCitationClick(citation)
                        onExpandedChange(false)
                    },
                )
                NiroDivider()
            }
        }
    }
}

@Composable
private fun CitationChip(citation: Citation, onClick: () -> Unit) {
    val fill = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .clip(NiroShapeTokens.chip)
            .niroFocusRing(NiroShapeTokens.chip)
            .niroControlBorder(shape = NiroShapeTokens.chip, fill = fill)
            .background(fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm)
            .testTag("citation.chip.${citation.index}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "[${citation.index}]",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(NiroSpacing.xs))
        Text(
            text = citation.title.ifBlank { citation.url },
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = FlagshipSpacing.citationMaxWidth),
        )
    }
}

@Composable
private fun SourceRow(citation: Citation, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .niroFocusRing()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)
            .testTag("citation.source.${citation.index}"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
    ) {
        Text(
            text = "[${citation.index}] ${citation.title.ifBlank { citation.url }}",
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = citation.url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (citation.snippet.isNotBlank()) {
            Text(
                text = citation.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
