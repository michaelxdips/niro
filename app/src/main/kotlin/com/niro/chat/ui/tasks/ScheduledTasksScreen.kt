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
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.niro.chat.R
import com.niro.chat.schedule.ScheduledTasksProvider
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import com.niro.tool.builtin.CronExpression
import com.niro.tool.builtin.ScheduledTaskInput
import com.niro.tool.builtin.ScheduledTaskPort
import com.niro.tool.builtin.ScheduledTaskView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State for the scheduled-tasks screen.
 *
 * It reads the store through [ScheduledTasksProvider] and refreshes a snapshot after every action,
 * because the port is a suspend snapshot rather than a live query. A build without a repository says
 * so in the status line instead of showing an empty list that reads as "no tasks".
 */
sealed interface ScheduledTaskStatus {
    data object NotWired : ScheduledTaskStatus
    data class ReadError(val detail: String) : ScheduledTaskStatus
    data class InvalidCron(val detail: String?) : ScheduledTaskStatus
    data class Created(val task: ScheduledTaskView) : ScheduledTaskStatus
    data class CreateFailed(val detail: String?) : ScheduledTaskStatus
    data class Paused(val id: String) : ScheduledTaskStatus
    data class Resumed(val id: String) : ScheduledTaskStatus
    data class QueuedNow(val id: String) : ScheduledTaskStatus
    data class Deleted(val id: String) : ScheduledTaskStatus
    data class Refused(val id: String) : ScheduledTaskStatus
}

class ScheduledTasksViewModel : ViewModel() {

    private val _tasks = MutableStateFlow<List<ScheduledTaskView>>(emptyList())
    val tasks: StateFlow<List<ScheduledTaskView>> = _tasks.asStateFlow()

    private val _status = MutableStateFlow<ScheduledTaskStatus?>(null)
    val status: StateFlow<ScheduledTaskStatus?> = _status.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val repository = ScheduledTasksProvider.repository
            if (repository == null) {
                _status.value = ScheduledTaskStatus.NotWired
                return@launch
            }
            _tasks.value = runCatching { repository.list() }.getOrElse {
                _status.value = ScheduledTaskStatus.ReadError(it.message.orEmpty())
                emptyList()
            }
        }
    }

    private val _creation = MutableStateFlow<ScheduledCreation?>(null)
    internal val creation = _creation.asStateFlow()

    internal fun consumeCreation(outcome: ScheduledCreation) {
        _creation.compareAndSet(outcome, null)
    }

    fun create(name: String, prompt: String, cron: String) {
        val submitted = ScheduledTaskDraft(name, prompt, cron)
        if (_creation.value?.status == null && _creation.value != null) return
        val repository = ScheduledTasksProvider.repository
        if (repository == null) {
            _creation.value = ScheduledCreation(submitted, ScheduledTaskStatus.NotWired)
            return
        }
        if (CronExpression.parse(cron).isFailure) {
            _creation.value = ScheduledCreation(submitted, ScheduledTaskStatus.InvalidCron(null))
            return
        }
        _creation.value = ScheduledCreation(submitted)
        viewModelScope.launch {
            val label = name.trim().ifEmpty { prompt.lineSequence().first().trim().take(60) }
            val outcome = try {
                repository.create(ScheduledTaskInput(label, prompt.trim(), cron.trim(), "", null)).fold(
                    onSuccess = { ScheduledTaskStatus.Created(it) },
                    onFailure = { ScheduledTaskStatus.CreateFailed(null) },
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ScheduledTaskStatus.CreateFailed(null)
            }
            _creation.value = ScheduledCreation(submitted, outcome)
            if (outcome is ScheduledTaskStatus.Created) {
                _status.value = outcome
                refresh()
            }
        }
    }

    fun pause(id: String) = change(id, ScheduledTaskStatus.Paused(id)) { it.pause(id) }

    fun resume(id: String) = change(id, ScheduledTaskStatus.Resumed(id)) { it.resume(id) }

    fun runNow(id: String) = change(id, ScheduledTaskStatus.QueuedNow(id)) { it.runNow(id) }

    fun delete(id: String) = change(id, ScheduledTaskStatus.Deleted(id)) { it.delete(id) }

    private fun change(
        id: String,
        success: ScheduledTaskStatus,
        action: suspend (ScheduledTaskPort) -> Boolean,
    ) {
        val repository = ScheduledTasksProvider.repository
        if (repository == null) {
            _status.value = ScheduledTaskStatus.NotWired
            return
        }
        viewModelScope.launch {
            val changed = runCatching { action(repository) }.getOrDefault(false)
            _status.value = if (changed) success else ScheduledTaskStatus.Refused(id)
            refresh()
        }
    }
}

/** What is scheduled, when it fires next, and the controls that change that. */
@Composable
fun ScheduledTasksScreen(
    onBack: () -> Unit,
    viewModel: ScheduledTasksViewModel = viewModel(),
) {
    val context = LocalContext.current
    val tasks by viewModel.tasks.collectAsState()
    val status by viewModel.status.collectAsState()
    var draft by rememberSaveable(stateSaver = ScheduledTaskDraft.Saver) { mutableStateOf(ScheduledTaskDraft()) }
    val creation by viewModel.creation.collectAsState()
    val creationStatus = creation?.status
    val creating = creation != null && creationStatus == null
    val draftMatchesSubmission = draft == creation?.draft
    LaunchedEffect(creation) {
        val outcome = creation ?: return@LaunchedEffect
        if (outcome.status is ScheduledTaskStatus.Created) {
            draft = draft.afterCreate(outcome.draft, saved = true)
            viewModel.consumeCreation(outcome)
        }
    }

    var pendingDelete by remember { mutableStateOf<ScheduledTaskView?>(null) }
    val showBack = !LocalNiroHasNavigationRail.current

    pendingDelete?.let { task ->
        NiroConfirmDialog(
            title = task.name,
            text = stringResource(R.string.niro_scheduled_next_line, task.cron, formatNextRun(task, context)),
            confirmLabel = stringResource(R.string.niro_chat_delete),
            onConfirm = {
                viewModel.delete(task.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("scheduledTasks"),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = NiroSpacing.contentMaxWidth)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = NiroSpacing.xl),
            ) {
                if (showBack) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NiroIconButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.niro_back),
                            onClick = onBack,
                            container = true,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.niro_settings_scheduled_tasks),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(
                        start = NiroSpacing.lg,
                        end = NiroSpacing.lg,
                        top = if (showBack) NiroSpacing.sm else NiroSpacing.lg,
                        bottom = NiroSpacing.sm,
                    ),
                )
                Text(
                    text = stringResource(R.string.niro_scheduled_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg),
                )

                NiroGroupHeader(text = stringResource(R.string.niro_scheduled_header))
                Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg)) {
                    NiroGroupCard {
                        if (tasks.isEmpty()) {
                            Text(
                                text = stringResource(R.string.niro_scheduled_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(NiroSpacing.lg).testTag("scheduledTasks.empty"),
                            )
                        } else {
                            tasks.forEachIndexed { index, task ->
                                if (index > 0) NiroDivider()
                                ScheduledTaskRow(
                                    task = task,
                                    onRunNow = { viewModel.runNow(task.id) },
                                    onPause = { viewModel.pause(task.id) },
                                    onResume = { viewModel.resume(task.id) },
                                    onDelete = { pendingDelete = task },
                                )
                            }
                        }
                    }
                }

                NiroGroupHeader(text = stringResource(R.string.niro_scheduled_new))
                Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg)) {
                    NiroGroupCard {
                        Column(
                            modifier = Modifier.padding(NiroSpacing.lg),
                            verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                        ) {
                            NiroTextField(
                                value = draft.prompt,
                                onValueChange = { draft = draft.copy(prompt = it) },
                                label = stringResource(R.string.niro_scheduled_prompt_label),
                                supportingText = stringResource(R.string.niro_scheduled_prompt_hint),
                                singleLine = false,
                                minLines = 2,
                                maxLines = 5,
                                modifier = Modifier.testTag("scheduledTasks.create.prompt"),
                            )
                            NiroTextField(
                                value = draft.cron,
                                onValueChange = { draft = draft.copy(cron = it) },
                                label = stringResource(R.string.niro_scheduled_cron_label),
                                placeholder = "0 7 * * 1-5",
                                isError = draftMatchesSubmission && creationStatus is ScheduledTaskStatus.InvalidCron,
                                supportingText = stringResource(if (draftMatchesSubmission && creationStatus is ScheduledTaskStatus.InvalidCron)
                                    R.string.niro_scheduled_invalid_cron else R.string.niro_scheduled_cron_hint),
                                modifier = Modifier.testTag("scheduledTasks.create.cron"),
                            )
                            NiroTextField(
                                value = draft.name,
                                onValueChange = { draft = draft.copy(name = it) },
                                label = stringResource(R.string.niro_scheduled_name_label),
                                supportingText = stringResource(R.string.niro_scheduled_name_hint),
                                modifier = Modifier.testTag("scheduledTasks.create.name"),
                            )
                            if (draftMatchesSubmission && (creationStatus is ScheduledTaskStatus.CreateFailed || creationStatus == ScheduledTaskStatus.NotWired)) {
                                Text(
                                    text = stringResource(if (creationStatus == ScheduledTaskStatus.NotWired)
                                        R.string.niro_scheduled_not_wired else R.string.niro_scheduled_create_failed),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.niroLiveRegion(),
                                )
                            }
                            NiroPrimaryButton(
                                text = stringResource(R.string.niro_scheduled_create),
                                enabled = !creating && draft.prompt.isNotBlank() && draft.cron.isNotBlank(),
                                onClick = { viewModel.create(draft.name, draft.prompt, draft.cron) },
                                modifier = Modifier.testTag("scheduledTasks.create.submit"),
                            )
                        }
                    }
                }

                status?.let { message ->
                    val statusText = when (message) {
                        ScheduledTaskStatus.NotWired -> stringResource(R.string.niro_scheduled_not_wired)
                        is ScheduledTaskStatus.ReadError -> stringResource(R.string.niro_scheduled_read_error, message.detail)
                        is ScheduledTaskStatus.InvalidCron -> message.detail ?: stringResource(R.string.niro_scheduled_invalid_cron)
                        is ScheduledTaskStatus.Created -> stringResource(
                            R.string.niro_scheduled_created,
                            message.task.name,
                            formatNextRun(message.task, context),
                        )
                        is ScheduledTaskStatus.CreateFailed -> message.detail ?: stringResource(R.string.niro_scheduled_create_failed)
                        is ScheduledTaskStatus.Paused -> stringResource(R.string.niro_scheduled_paused)
                        is ScheduledTaskStatus.Resumed -> stringResource(R.string.niro_scheduled_resumed)
                        is ScheduledTaskStatus.QueuedNow -> stringResource(R.string.niro_scheduled_queued_now)
                        is ScheduledTaskStatus.Deleted -> stringResource(R.string.niro_scheduled_deleted)
                        is ScheduledTaskStatus.Refused -> stringResource(R.string.niro_scheduled_refused, message.id)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)
                            .niroLiveRegion()
                            .testTag("scheduledTasks.status"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduledTaskRow(
    task: ScheduledTaskView,
    onRunNow: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)
            .testTag("scheduledTasks.row.${task.id}"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = task.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = when (task.state) {
                    "active" -> stringResource(R.string.niro_scheduled_state_active)
                    "paused" -> stringResource(R.string.niro_scheduled_state_paused)
                    else -> task.state.replaceFirstChar { it.uppercase() }
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            text = stringResource(R.string.niro_scheduled_next_line, task.cron, formatNextRun(task, context)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        task.lastOutcome?.let { outcome ->
            Text(
                text = stringResource(R.string.niro_scheduled_last_run, outcome),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        ) {
            NiroTonalButton(
                text = stringResource(R.string.niro_scheduled_run_now),
                onClick = onRunNow,
                enabled = task.state == "active",
                modifier = Modifier.testTag("scheduledTasks.run.${task.id}"),
            )
            if (task.state == "paused") {
                NiroTonalButton(
                    text = stringResource(R.string.niro_scheduled_resume),
                    onClick = onResume,
                    modifier = Modifier.testTag("scheduledTasks.resume.${task.id}"),
                )
            } else {
                NiroTonalButton(
                    text = stringResource(R.string.niro_scheduled_pause),
                    onClick = onPause,
                    modifier = Modifier.testTag("scheduledTasks.pause.${task.id}"),
                )
            }
            NiroTonalButton(
                text = stringResource(R.string.niro_chat_delete),
                onClick = onDelete,
                modifier = Modifier.testTag("scheduledTasks.delete.${task.id}"),
            )
        }
    }
}

/** `Tue 3 Mar 07:00` in the task's own zone, or a plain "not scheduled" while it is paused. */
private fun formatNextRun(task: ScheduledTaskView, context: android.content.Context): String {
    val at = task.nextRunAtEpochMs ?: return context.getString(R.string.niro_scheduled_not_scheduled)
    val zone = runCatching { ZoneId.of(task.timezone) }.getOrDefault(ZoneId.systemDefault())
    return NEXT_RUN_FORMAT.format(Instant.ofEpochMilli(at).atZone(zone))
}

private val NEXT_RUN_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM HH:mm")
