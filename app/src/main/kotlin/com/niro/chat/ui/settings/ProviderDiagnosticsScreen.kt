package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.niro.chat.R
import com.niro.chat.data.provider.ConnectionDiagnostics
import com.niro.chat.data.provider.DiagnosticOutcome
import com.niro.chat.data.provider.DiagnosticReport
import com.niro.chat.data.provider.DiagnosticStep
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.theme.NiroSpacing
import kotlinx.coroutines.launch

/**
 * Test Connection, step by step.
 *
 * The button is the only action: it runs the four checks again in order. Every step prints what it
 * did and what it saw, so a failure points at one repair (adapter, key, endpoint, model) instead of
 * one opaque "connection failed".
 */
@Composable
fun ProviderDiagnosticsScreen(
    providerId: String,
    providerLabel: String,
    modelId: String?,
    diagnostics: ConnectionDiagnostics,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    var running by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = NiroSpacing.contentMaxWidth)
                    .fillMaxSize(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        start = NiroSpacing.sm,
                        end = NiroSpacing.lg,
                        top = NiroSpacing.sm,
                        bottom = NiroSpacing.sm,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NiroIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.niro_back),
                        onClick = onBack,
                        container = true,
                        modifier = Modifier.testTag("provider.diagnostics.back"),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = NiroSpacing.sm),
                    ) {
                        Text(
                            text = stringResource(R.string.niro_conn_test_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = providerLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag("provider.diagnostics"),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(NiroSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    item {
                        NiroPrimaryButton(
                            text = stringResource(
                                when {
                                    running -> R.string.niro_conn_test_running
                                    report == null -> R.string.niro_conn_test_run
                                    else -> R.string.niro_conn_test_run_again
                                },
                            ),
                            enabled = !running,
                            leadingIcon = Icons.Filled.NetworkCheck,
                            onClick = {
                                scope.launch {
                                    running = true
                                    report = runCatching { diagnostics.run(providerId, modelId) }
                                        .getOrElse { failure ->
                                            val word = failure::class.simpleName
                                                ?: context.getString(R.string.niro_conn_test_error_word)
                                            DiagnosticReport(
                                                providerId = providerId,
                                                modelId = modelId,
                                                steps = listOf(
                                                    DiagnosticStep(
                                                        name = context.getString(R.string.niro_conn_test_harness_name),
                                                        action = context.getString(R.string.niro_conn_test_harness_action),
                                                        observation = context.getString(R.string.niro_conn_test_harness_error, word),
                                                        outcome = DiagnosticOutcome.FAIL,
                                                        elapsedMs = 0,
                                                    ),
                                                ),
                                            )
                                        }
                                    running = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("provider.diagnostics.run"),
                        )
                    }
                    if (running) {
                        item {
                            NiroLoading(label = stringResource(R.string.niro_conn_test_running))
                        }
                    }
                    item {
                        Text(
                            text = stringResource(R.string.niro_conn_test_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val steps = report?.steps.orEmpty()
                    if (steps.isNotEmpty()) {
                        item {
                            NiroGroupHeader(
                                text = stringResource(
                                    if (report?.passed == true) R.string.niro_conn_test_passed else R.string.niro_conn_test_attention,
                                ),
                            )
                        }
                    }
                    itemsIndexed(steps) { index, step ->
                        DiagnosticStepCard(index = index, step = step)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticStepCard(index: Int, step: DiagnosticStep) {
    val outcomeColor: Color = when (step.outcome) {
        DiagnosticOutcome.PASS -> MaterialTheme.colorScheme.primary
        DiagnosticOutcome.WARN -> MaterialTheme.colorScheme.tertiary
        DiagnosticOutcome.FAIL -> MaterialTheme.colorScheme.error
        DiagnosticOutcome.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    NiroGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NiroSpacing.lg)
                .testTag("provider.diagnostics.step.$index")
                .semantics {
                    contentDescription = "${step.name}: ${step.outcome.name.lowercase()}. ${step.observation}"
                },
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${index + 1}. ${step.name}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = localizedOutcomeLabel(step.outcome),
                    style = MaterialTheme.typography.labelLarge,
                    color = outcomeColor,
                )
            }
            Text(
                text = stringResource(R.string.niro_conn_test_did, step.action),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.niro_conn_test_saw, step.observation),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (step.elapsedMs > 0) {
                NiroDivider()
                Text(
                    text = stringResource(R.string.niro_conn_test_elapsed, step.elapsedMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun localizedOutcomeLabel(outcome: DiagnosticOutcome): String = stringResource(
    when (outcome) {
        DiagnosticOutcome.PASS -> R.string.niro_conn_outcome_pass
        DiagnosticOutcome.WARN -> R.string.niro_conn_outcome_warn
        DiagnosticOutcome.FAIL -> R.string.niro_conn_outcome_fail
        DiagnosticOutcome.SKIPPED -> R.string.niro_conn_outcome_skipped
    },
)
