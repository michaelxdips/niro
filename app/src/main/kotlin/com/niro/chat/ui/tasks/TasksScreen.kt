package com.niro.chat.ui.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.agent.GoalAndBudgetController
import com.niro.chat.agent.GoalStatus
import com.niro.chat.agent.PersistentGoalRecord
import com.niro.chat.agent.WorkflowDagEngine
import com.niro.chat.agent.WorkflowRunRecord
import com.niro.chat.agent.WorkflowRunStatus
import com.niro.chat.remote.DesktopRunnerManager
import com.niro.chat.remote.RunnerRunRecord
import com.niro.chat.remote.RunnerTerminalStatus
import com.niro.chat.research.ClaimVerificationStatus
import com.niro.chat.research.DeepResearchEngine
import com.niro.chat.research.ResearchJobRecord
import com.niro.chat.research.ResearchSourceStatus
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tasks pillar.
 *
 * The plan is the same file `todo_list` and `todo_update` write, read straight from the tool sandbox,
 * so what this screen shows is exactly what the model was told. It is read only on purpose: the tool
 * owns every transition, and a second writer would be a way for the UI and the model to disagree
 * about what the plan says.
 *
 * No empty scaffolding: back and refresh are the only controls, and both do work.
 */
@Composable
fun TasksScreen(
    sandboxRoot: File,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    desktopRunners: DesktopRunnerManager? = null,
    deepResearch: DeepResearchEngine? = null,
    goalController: GoalAndBudgetController? = null,
    workflowEngine: WorkflowDagEngine? = null,
) {
    var refreshToken by remember(sandboxRoot) { mutableIntStateOf(0) }
    var plan by remember(sandboxRoot, refreshToken) { mutableStateOf<Result<List<String>>?>(null) }
    val runnerSessions by (desktopRunners?.sessions ?: remember {
        MutableStateFlow(emptyList())
    }).collectAsState()
    val researchJobs by (deepResearch?.jobs ?: remember {
        MutableStateFlow(emptyList())
    }).collectAsState()
    val goals by (goalController?.goals ?: remember {
        MutableStateFlow(emptyList())
    }).collectAsState()
    val workflows by (workflowEngine?.workflows ?: remember {
        MutableStateFlow(emptyList())
    }).collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(sandboxRoot, refreshToken) {
        plan = try {
            Result.success(withContext(Dispatchers.IO) { readPlan(sandboxRoot) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    val showBack = !LocalNiroHasNavigationRail.current
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        topBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = NiroSpacing.contentMaxWidth)
                        .fillMaxWidth()
                        .padding(
                            start = if (showBack) NiroSpacing.sm else NiroSpacing.lg,
                            end = NiroSpacing.lg,
                            top = NiroSpacing.sm,
                            bottom = NiroSpacing.sm,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showBack) {
                        NiroIconButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.niro_back),
                            onClick = onBack,
                            modifier = Modifier.testTag("tasks.back"),
                        )
                    }
                    Text(
                        text = stringResource(R.string.niro_pillar_tasks),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = if (showBack) NiroSpacing.sm else NiroSpacing.none),
                    )
                    NiroIconButton(
                        icon = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.niro_tasks_refresh_desc),
                        onClick = {
                            refreshToken += 1
                            desktopRunners?.let { manager ->
                                scope.launch {
                                    runnerSessions.filterNot { it.isTerminal }.forEach { run ->
                                        manager.reattach(run.runId)
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("tasks.refresh"),
                    )
                }
            }
        },
    ) { padding ->
        val current = plan
        val items = current?.getOrNull().orEmpty()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            val centered = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = NiroSpacing.contentMaxWidth)
                .fillMaxSize()
            when {
                current == null -> Column(centered.padding(NiroSpacing.lg).testTag("tasks.loading")) {
                    NiroLoading(label = stringResource(R.string.niro_tasks_loading))
                }

                current.isFailure && runnerSessions.isEmpty() && researchJobs.isEmpty() && goals.isEmpty() && workflows.isEmpty() -> Box(centered) {
                    NiroErrorBanner(
                        message = stringResource(R.string.niro_tasks_read_error),
                        modifier = Modifier.padding(NiroSpacing.lg).niroLiveRegion(),
                        onRetry = { refreshToken += 1 },
                    )
                }

                items.isEmpty() && runnerSessions.isEmpty() && researchJobs.isEmpty() && goals.isEmpty() && workflows.isEmpty() -> Column(
                    centered.padding(NiroSpacing.lg),
                    verticalArrangement = Arrangement.Top,
                ) {
                    NiroEmptyState(
                        title = stringResource(R.string.niro_tasks_empty_title),
                        description = stringResource(R.string.niro_tasks_empty_desc),
                        icon = Icons.Filled.Checklist,
                    )
                }

                else -> LazyColumn(
                    modifier = centered.testTag("tasks.list"),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(NiroSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    if (items.isNotEmpty()) {
                        item {
                            NiroGroupHeader(text = stringResource(R.string.niro_tasks_plan_header))
                        }
                        item {
                            NiroGroupCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(NiroSpacing.lg),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.niro_tasks_plan_count, items.size),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                NiroDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(NiroSpacing.lg),
                                ) {
                                    Text(
                                        text = stringResource(R.string.niro_tasks_plan_readonly),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        itemsIndexed(items) { index, item ->
                            NiroGroupCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${index + 1}.",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(end = NiroSpacing.md),
                                    )
                                    Text(
                                        text = item,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    if (runnerSessions.isNotEmpty()) {
                        item {
                            NiroGroupHeader(text = stringResource(R.string.niro_tasks_desktop_header))
                        }
                        items(runnerSessions.asReversed(), key = { it.runId }) { record ->
                            DesktopRunReviewCard(
                                record = record,
                                onApprove = {
                                    val approval = record.pendingApproval ?: return@DesktopRunReviewCard
                                    val manager = desktopRunners ?: return@DesktopRunReviewCard
                                    scope.launch {
                                        manager.respondApproval(record.runId, approval.approvalId, approved = true)
                                            .onFailure { snackbar.showSnackbar(it.message ?: "Approval failed.") }
                                    }
                                },
                                onDeny = {
                                    val approval = record.pendingApproval ?: return@DesktopRunReviewCard
                                    val manager = desktopRunners ?: return@DesktopRunReviewCard
                                    scope.launch {
                                        manager.respondApproval(record.runId, approval.approvalId, approved = false)
                                            .onFailure { snackbar.showSnackbar(it.message ?: "Rejection failed.") }
                                    }
                                },
                                onReconnect = {
                                    val manager = desktopRunners ?: return@DesktopRunReviewCard
                                    scope.launch {
                                        manager.reattach(record.runId)
                                            .onFailure { snackbar.showSnackbar(it.message ?: "Reconnect failed.") }
                                    }
                                },
                                onStop = {
                                    val manager = desktopRunners ?: return@DesktopRunReviewCard
                                    scope.launch {
                                        manager.requestStop(record.runId)
                                            .onFailure { snackbar.showSnackbar(it.message ?: "Stop request failed.") }
                                    }
                                },
                            )
                        }
                    }

                    if (goals.isNotEmpty()) {
                        item {
                            NiroGroupHeader(text = stringResource(R.string.niro_tasks_goals_header))
                        }
                        items(goals.asReversed(), key = { it.goalId }) { goal ->
                            PersistentGoalCard(
                                goal = goal,
                                onPause = { goalController?.pause(goal.goalId) },
                                onResume = { goalController?.resume(goal.goalId) },
                                onStop = { goalController?.stop(goal.goalId) },
                            )
                        }
                    }

                    if (workflows.isNotEmpty()) {
                        item {
                            NiroGroupHeader(text = stringResource(R.string.niro_tasks_workflows_header))
                        }
                        items(workflows.asReversed(), key = { it.workflowId }) { wf ->
                            WorkflowDagReviewCard(
                                workflow = wf,
                                onApproveReview = { stepId ->
                                    val engine = workflowEngine ?: return@WorkflowDagReviewCard
                                    scope.launch {
                                        engine.approveReviewStep(wf.workflowId, stepId, approved = true)
                                    }
                                },
                                onRejectReview = { stepId ->
                                    val engine = workflowEngine ?: return@WorkflowDagReviewCard
                                    scope.launch {
                                        engine.approveReviewStep(wf.workflowId, stepId, approved = false)
                                    }
                                },
                            )
                        }
                    }

                    if (researchJobs.isNotEmpty()) {
                        item {
                            NiroGroupHeader(text = stringResource(R.string.niro_tasks_research_header))
                        }
                        items(researchJobs.asReversed(), key = { it.jobId }) { job ->
                            val clipboard = LocalClipboardManager.current
                            DeepResearchReviewCard(
                                job = job,
                                onRecheck = {
                                    val engine = deepResearch ?: return@DeepResearchReviewCard
                                    scope.launch {
                                        engine.recheckSources(job.jobId)
                                            .onFailure { snackbar.showSnackbar(it.message ?: "Recheck failed.") }
                                    }
                                },
                                onCopyReport = {
                                    val engine = deepResearch ?: return@DeepResearchReviewCard
                                    engine.exportMarkdown(job.jobId).fold(
                                        onSuccess = { md ->
                                            clipboard.setText(AnnotatedString(md))
                                            scope.launch { snackbar.showSnackbar("Copied Markdown report.") }
                                        },
                                        onFailure = { err ->
                                            scope.launch { snackbar.showSnackbar(err.message ?: "Export failed.") }
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopRunReviewCard(
    record: RunnerRunRecord,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onReconnect: () -> Unit,
    onStop: () -> Unit,
) {
    val statusText = when (record.terminalStatus) {
        RunnerTerminalStatus.COMPLETED -> stringResource(R.string.niro_tasks_desktop_status_completed, record.exitCode ?: 0)
        RunnerTerminalStatus.FAILED -> stringResource(R.string.niro_tasks_desktop_status_failed, record.exitCode ?: 1)
        RunnerTerminalStatus.CANCELLED -> stringResource(R.string.niro_tasks_desktop_status_cancelled)
        RunnerTerminalStatus.WORKSPACE_REVOKED -> stringResource(R.string.niro_tasks_desktop_status_revoked)
        null -> when {
            record.stopping -> stringResource(R.string.niro_tasks_desktop_status_stopping)
            record.pendingApproval != null -> stringResource(R.string.niro_tasks_desktop_status_approval)
            else -> stringResource(R.string.niro_tasks_desktop_status_running)
        }
    }

    NiroGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NiroSpacing.lg)
                .testTag("tasks.desktop.${record.runId}"),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            Text(
                text = record.prompt,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${record.adapterKind.label} · $statusText",
                style = MaterialTheme.typography.labelLarge,
                color = if (record.terminalStatus == RunnerTerminalStatus.FAILED ||
                    record.terminalStatus == RunnerTerminalStatus.WORKSPACE_REVOKED
                ) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
            if (record.planSteps.isNotEmpty()) {
                record.planSteps.forEachIndexed { idx, step ->
                    Text(
                        text = "${idx + 1}. $step",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            record.pendingApproval?.let { approval ->
                NiroDivider()
                Text(
                    text = stringResource(R.string.niro_tasks_desktop_approval_prompt, approval.summary, approval.command),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_tasks_desktop_approve),
                        onClick = onApprove,
                        enabled = !record.stopping && !record.isTerminal,
                    )
                    NiroTonalButton(
                        text = stringResource(R.string.niro_tasks_desktop_deny),
                        onClick = onDeny,
                        enabled = !record.stopping && !record.isTerminal,
                    )
                }
            }
            record.diff?.let { diff ->
                NiroDivider()
                Text(
                    text = stringResource(R.string.niro_tasks_desktop_diff_summary, diff.branch, diff.files.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                diff.files.take(6).forEach { file ->
                    Text(
                        text = "${file.path} (${file.status}) +${file.additions}/-${file.deletions}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            record.testResult?.let { tests ->
                NiroDivider()
                Text(
                    text = stringResource(
                        R.string.niro_tasks_desktop_tests_summary,
                        tests.exitCode,
                        tests.passed,
                        tests.failed,
                        tests.skipped,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (tests.exitCode == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                tests.diagnostics.take(4).forEach { diag ->
                    val location = diag.line?.let { "${diag.file}:$it" } ?: diag.file
                    Text(
                        text = "${diag.name} ($location): ${diag.message}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            NiroDivider()
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroTonalButton(
                    text = stringResource(R.string.niro_tasks_desktop_reconnect),
                    onClick = onReconnect,
                )
                NiroTextButton(
                    text = stringResource(
                        if (record.stopping) R.string.niro_tasks_desktop_stopping else R.string.niro_tasks_desktop_stop,
                    ),
                    onClick = onStop,
                    enabled = !record.stopping && !record.isTerminal,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersistentGoalCard(
    goal: PersistentGoalRecord,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    NiroGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NiroSpacing.lg)
                .testTag("tasks.goal.${goal.goalId}"),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            Text(
                text = goal.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.niro_tasks_goal_summary,
                    goal.status.name,
                    goal.usedTokens,
                    goal.maxTokens,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (goal.status == GoalStatus.PAUSED_BUDGET) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            if (goal.status == GoalStatus.ACTIVE || goal.status == GoalStatus.PAUSED_USER || goal.status == GoalStatus.PAUSED_BUDGET) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    if (goal.status == GoalStatus.ACTIVE) {
                        NiroTonalButton(text = stringResource(R.string.niro_tasks_goal_pause), onClick = onPause)
                    } else {
                        NiroTonalButton(text = stringResource(R.string.niro_tasks_goal_resume), onClick = onResume)
                    }
                    NiroTextButton(text = stringResource(R.string.niro_tasks_desktop_stop), onClick = onStop)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkflowDagReviewCard(
    workflow: WorkflowRunRecord,
    onApproveReview: (String) -> Unit,
    onRejectReview: (String) -> Unit,
) {
    NiroGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NiroSpacing.lg)
                .testTag("tasks.workflow.${workflow.workflowId}"),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            Text(
                text = workflow.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.niro_tasks_workflow_summary,
                    workflow.status.name,
                    workflow.completedSteps.size,
                    workflow.steps.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (workflow.status == WorkflowRunStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            val reviewStep = workflow.pendingReviewStepId
            if (workflow.status == WorkflowRunStatus.WAITING_REVIEW && reviewStep != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_tasks_desktop_approve),
                        onClick = { onApproveReview(reviewStep) },
                    )
                    NiroTonalButton(
                        text = stringResource(R.string.niro_tasks_desktop_deny),
                        onClick = { onRejectReview(reviewStep) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeepResearchReviewCard(
    job: ResearchJobRecord,
    onRecheck: () -> Unit,
    onCopyReport: () -> Unit,
) {
    val supportedCount = job.claims.count { it.status == ClaimVerificationStatus.SUPPORTED }
    val conflictingCount = job.claims.count { it.status == ClaimVerificationStatus.CONFLICTING }
    val verifiedSources = job.sources.count { it.status == ResearchSourceStatus.VERIFIED }

    NiroGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NiroSpacing.lg)
                .testTag("tasks.research.${job.jobId}"),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
        ) {
            Text(
                text = job.plan.objective,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.niro_tasks_research_summary,
                    verifiedSources,
                    job.sources.size,
                    supportedCount,
                    conflictingCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (conflictingCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroTonalButton(
                    text = stringResource(R.string.niro_tasks_research_recheck),
                    onClick = onRecheck,
                )
                NiroTextButton(
                    text = stringResource(R.string.niro_tasks_research_copy_report),
                    onClick = onCopyReport,
                )
            }
        }
    }
}

/** The plan file lives at `todo/todo.txt` under the sandbox root the tools were registered with. */
internal fun planFile(sandboxRoot: File): File = File(File(sandboxRoot, "todo"), "todo.txt")

/**
 * Reads the plan with the same bounds the tool enforces: blank lines dropped, at most [maxItems]
 * entries, and each line clamped so a corrupted file cannot make one row taller than the screen.
 */
internal fun readPlan(sandboxRoot: File, maxItems: Int = 200, maxLineLength: Int = 500): List<String> {
    return try {
        Files.newBufferedReader(planFile(sandboxRoot).toPath(), Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() }
                .take(maxItems)
                .map { it.take(maxLineLength) }
                .toList()
        }
    } catch (_: NoSuchFileException) {
        emptyList()
    }
}
