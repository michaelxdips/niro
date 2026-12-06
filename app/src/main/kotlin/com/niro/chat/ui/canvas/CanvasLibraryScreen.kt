package com.niro.chat.ui.canvas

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.data.canvas.CanvasStore
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroEmptyState
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroVSpace
import com.niro.chat.ui.shell.LocalNiroHasNavigationRail
import com.niro.chat.ui.theme.NiroSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CanvasLibraryRoute(
    store: CanvasStore,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    showBackButton: Boolean = !LocalNiroHasNavigationRail.current,
    embeddedInPanel: Boolean = false,
) {
    val context = LocalContext.current
    var documentIds by remember(store) { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember(store) { mutableStateOf(true) }
    var loadError by remember(store) { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var createError by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(store, refresh) {
        loading = true
        loadError = null
        try {
            documentIds = withContext(Dispatchers.IO) { store.documentIds() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val storageErr = context.getString(R.string.niro_canvas_storage_error)
            loadError = context.getString(R.string.niro_canvas_load_error, error.message ?: storageErr)
        } finally {
            loading = false
        }
    }

    val body: @Composable (Modifier) -> Unit = { hostModifier ->
        Column(
            modifier = hostModifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(NiroSpacing.screenMarginSettings)
                .testTag("canvas.library"),
        ) {
            if (showBackButton && !embeddedInPanel) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    NiroIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.niro_back),
                        onClick = onBack,
                    )
                    Text(stringResource(R.string.niro_panel_canvas), style = MaterialTheme.typography.titleMedium)
                }
                NiroVSpace(NiroSpacing.md)
            } else if (!embeddedInPanel) {
                Text(stringResource(R.string.niro_panel_canvas), style = MaterialTheme.typography.headlineMedium)
                NiroVSpace(NiroSpacing.md)
            }
            NiroTextField(
                value = name,
                onValueChange = { name = it; createError = null },
                label = stringResource(R.string.niro_canvas_name_label),
                supportingText = createError ?: stringResource(R.string.niro_canvas_name_hint),
                isError = createError != null,
                enabled = !creating,
                modifier = Modifier.testTag("canvas.library.name"),
            )
            NiroVSpace(NiroSpacing.sm)
            NiroPrimaryButton(
                text = if (creating) stringResource(R.string.niro_canvas_creating) else stringResource(R.string.niro_canvas_create),
                enabled = !creating && name.isNotBlank(),
                onClick = {
                    val requested = name
                    creating = true
                    createError = null
                    scope.launch {
                        try {
                            when (val result = withContext(Dispatchers.IO) { createCanvasDocument(store, requested) }) {
                                is CanvasCreateResult.Created -> onOpen(result.documentId)
                                is CanvasCreateResult.Refused -> createError = result.reason
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            val storageErr = context.getString(R.string.niro_canvas_storage_error)
                            createError = context.getString(R.string.niro_canvas_create_error, error.message ?: storageErr)
                        } finally {
                            creating = false
                        }
                    }
                },
                modifier = Modifier.testTag("canvas.library.create"),
            )
            NiroVSpace(NiroSpacing.lg)
            when {
                loading -> NiroLoading(label = stringResource(R.string.niro_canvas_loading_list))
                loadError != null -> NiroErrorBanner(message = loadError.orEmpty(), onRetry = { refresh++ })
                documentIds.isEmpty() -> NiroEmptyState(
                    title = stringResource(R.string.niro_canvas_empty_list_title),
                    description = stringResource(R.string.niro_canvas_empty_list_desc),
                    icon = Icons.Filled.EditNote,
                )
                else -> NiroGroupCard {
                    documentIds.forEachIndexed { index, id ->
                        if (index > 0) NiroDivider()
                        NiroRow(
                            title = id,
                            supporting = stringResource(R.string.niro_canvas_open_doc),
                            onClick = { onOpen(id) },
                            modifier = Modifier.testTag("canvas.library.document.$id"),
                        )
                    }
                }
            }
        }
    }

    if (embeddedInPanel) {
        body(modifier)
    } else {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                body(
                    Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = NiroSpacing.contentMaxWidth),
                )
            }
        }
    }
}
