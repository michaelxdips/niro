package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.theme.NiroSpacing

/**
 * The settings chrome the new screens share: floating back control, oversized page title, snackbar
 * host, and one scrolling column bounded to the reading width.
 */
@Composable
internal fun SettingsPageScaffold(
    title: String,
    onBack: () -> Unit,
    snackbar: SnackbarHostState,
    testTag: String,
    showBackButton: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag(testTag),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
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
                if (showBackButton) {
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
                        if (actions != null) {
                            Spacer(Modifier.weight(1f))
                            actions()
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(
                            start = NiroSpacing.lg,
                            end = NiroSpacing.lg,
                            top = NiroSpacing.sm,
                            bottom = NiroSpacing.md,
                        ),
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = NiroSpacing.lg,
                                end = NiroSpacing.lg,
                                top = NiroSpacing.lg,
                                bottom = NiroSpacing.md,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (actions != null) {
                            Spacer(Modifier.widthIn(min = NiroSpacing.sm))
                            actions()
                        }
                    }
                }
                content()
            }
        }
    }
}

/** A card group with a small heading, matching the settings screens. */
@Composable
internal fun SettingsGroup(
    header: String,
    selectableGroup: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    com.niro.chat.ui.components.NiroGroupHeader(text = header)
    Column(
        modifier = Modifier
            .padding(horizontal = NiroSpacing.lg)
            .then(if (selectableGroup) Modifier.selectableGroup() else Modifier),
    ) {
        com.niro.chat.ui.components.NiroGroupCard { content() }
    }
}

/** Standard padded interior block inside a [SettingsGroup] or card. */
@Composable
internal fun SettingsCardBody(
    modifier: Modifier = Modifier,
    verticalArrangement: androidx.compose.foundation.layout.Arrangement.Vertical =
        androidx.compose.foundation.layout.Arrangement.spacedBy(NiroSpacing.sm),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}
