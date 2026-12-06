package com.niro.chat.ui.tasks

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
) {
    var refreshToken by remember(sandboxRoot) { mutableIntStateOf(0) }
    var plan by remember(sandboxRoot, refreshToken) { mutableStateOf<Result<List<String>>?>(null) }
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
                        onClick = { refreshToken += 1 },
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

                current.isFailure -> Box(centered) {
                    NiroErrorBanner(
                        message = stringResource(R.string.niro_tasks_read_error),
                        modifier = Modifier.padding(NiroSpacing.lg).niroLiveRegion(),
                        onRetry = { refreshToken += 1 },
                    )
                }

                items.isEmpty() -> Column(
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
