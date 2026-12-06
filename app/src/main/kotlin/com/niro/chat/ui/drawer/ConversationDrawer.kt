package com.niro.chat.ui.drawer

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.ui.components.NiroConfirmDialog
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroDropdownMenu
import com.niro.chat.ui.components.NiroGroupHeader
import com.niro.chat.ui.components.NiroHapticKind
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroMenuItem
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroSearchField
import com.niro.chat.ui.components.NiroStatusDot
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.niroPressScale
import com.niro.chat.ui.components.rememberNiroHaptics
import com.niro.chat.ui.shell.LocalNiroCompactDrawer
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.data.database.ConversationEntity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

/** Recency buckets for grouping conversation history cleanly in the drawer. */
enum class RecencyBucket {
    TODAY,
    YESTERDAY,
    WEEK,
    OLDER,
}

/** Pure helper: groups conversations into non-empty chronological recency buckets. */
fun groupConversationsByRecency(
    conversations: List<ConversationEntity>,
    nowEpochMs: Long,
): List<Pair<RecencyBucket, List<ConversationEntity>>> {
    if (conversations.isEmpty()) return emptyList()
    val startOfToday = Calendar.getInstance().apply {
        timeInMillis = nowEpochMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val dayMillis = 86_400_000L
    val startOfYesterday = startOfToday - dayMillis
    val startOfWeek = startOfToday - 7L * dayMillis

    val buckets = linkedMapOf<RecencyBucket, MutableList<ConversationEntity>>()
    conversations.forEach { conversation ->
        val updated = conversation.updatedAtEpochMs
        val bucket = when {
            updated >= startOfToday -> RecencyBucket.TODAY
            updated >= startOfYesterday -> RecencyBucket.YESTERDAY
            updated >= startOfWeek -> RecencyBucket.WEEK
            else -> RecencyBucket.OLDER
        }
        buckets.getOrPut(bucket) { mutableListOf() }.add(conversation)
    }
    return RecencyBucket.entries.mapNotNull { bucket ->
        buckets[bucket]?.takeIf { it.isNotEmpty() }?.let { bucket to it }
    }
}

/**
 * Navigation drawer entrypoint. When hosted inside [NiroWorkspaceShell], set [wrapInSheet] = false
 * and [showHeaderBrand] = false so there is strictly one `ModalDrawerSheet` and one brand header.
 */
@Composable
fun ConversationDrawerContent(
    conversations: List<ConversationEntity>,
    searchQuery: String,
    searchResults: List<ConversationEntity>,
    activeConversationId: String?,
    onSearchChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onNewChat: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    wrapInSheet: Boolean = true,
    showHeaderBrand: Boolean = wrapInSheet,
    onOpenThemeStudio: (() -> Unit)? = null,
    showNewChat: Boolean = LocalNiroCompactDrawer.current,
    showFooter: Boolean = LocalNiroCompactDrawer.current,
) {
    if (wrapInSheet) {
        ModalDrawerSheet(modifier = modifier) {
            ConversationDrawerBody(
                conversations = conversations,
                searchQuery = searchQuery,
                searchResults = searchResults,
                activeConversationId = activeConversationId,
                onSearchChange = onSearchChange,
                onSelect = onSelect,
                onNewChat = onNewChat,
                onRename = onRename,
                onDelete = onDelete,
                onOpenSettings = onOpenSettings,
                showHeaderBrand = showHeaderBrand,
                onOpenThemeStudio = onOpenThemeStudio,
                showNewChat = showNewChat,
                showFooter = showFooter,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        ConversationDrawerBody(
            conversations = conversations,
            searchQuery = searchQuery,
            searchResults = searchResults,
            activeConversationId = activeConversationId,
            onSearchChange = onSearchChange,
            onSelect = onSelect,
            onNewChat = onNewChat,
            onRename = onRename,
            onDelete = onDelete,
            onOpenSettings = onOpenSettings,
            showHeaderBrand = showHeaderBrand,
            onOpenThemeStudio = onOpenThemeStudio,
            showNewChat = showNewChat,
            showFooter = showFooter,
            modifier = modifier,
        )
    }
}

@Composable
fun ConversationDrawerBody(
    conversations: List<ConversationEntity>,
    searchQuery: String,
    searchResults: List<ConversationEntity>,
    activeConversationId: String?,
    onSearchChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onNewChat: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    showHeaderBrand: Boolean = false,
    onOpenThemeStudio: (() -> Unit)? = null,
    showNewChat: Boolean = LocalNiroCompactDrawer.current,
    showFooter: Boolean = LocalNiroCompactDrawer.current,
) {
    var searchVisible by remember { mutableStateOf(false) }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<ConversationEntity?>(null) }
    val haptics = rememberNiroHaptics()

    val searching = searchQuery.isNotBlank()
    val visible = if (searching) searchResults else conversations
    val nowMs = remember(visible.size, visible.firstOrNull()?.updatedAtEpochMs) { System.currentTimeMillis() }
    val grouped = remember(visible, searching, nowMs) {
        if (searching) emptyList() else groupConversationsByRecency(visible, nowMs)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NiroSpacing.lg)
            .testTag("drawer"),
    ) {
        if (showHeaderBrand) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = NiroSpacing.xl, bottom = NiroSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Niro",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                NiroIconButton(
                    icon = Icons.Filled.Search,
                    contentDescription = stringResource(
                        if (searchVisible) R.string.niro_drawer_hide_search else R.string.niro_drawer_search,
                    ),
                    onClick = {
                        searchVisible = !searchVisible
                        if (!searchVisible) onSearchChange("")
                    },
                    container = true,
                    modifier = Modifier.testTag("drawer.searchToggle"),
                )
            }
        } else if (showNewChat) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = NiroSpacing.sm, bottom = NiroSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_nav_new_chat),
                    onClick = {
                        haptics(NiroHapticKind.CONFIRM)
                        onNewChat()
                    },
                    leadingIcon = Icons.Filled.Add,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("drawer.newChat"),
                )
                NiroIconButton(
                    icon = Icons.Filled.Search,
                    contentDescription = stringResource(
                        if (searchVisible) R.string.niro_drawer_hide_search else R.string.niro_drawer_search,
                    ),
                    onClick = {
                        searchVisible = !searchVisible
                        if (!searchVisible) onSearchChange("")
                    },
                    container = true,
                    modifier = Modifier.testTag("drawer.searchToggle"),
                )
            }
        } else {
            NiroSearchField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = stringResource(R.string.niro_drawer_search),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = NiroSpacing.sm, bottom = NiroSpacing.sm)
                    .testTag("drawer.search"),
            )
        }

        if (showNewChat) {
            AnimatedVisibility(
                visible = searchVisible || searching,
                enter = expandVertically(NiroMotion.spatialFast()) + fadeIn(NiroMotion.effectsQuick()),
                exit = shrinkVertically(NiroMotion.spatialFast()) + fadeOut(NiroMotion.effectsQuick()),
            ) {
                NiroSearchField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = stringResource(R.string.niro_drawer_search),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = NiroSpacing.sm)
                        .testTag("drawer.search"),
                )
            }
        }

        if (showHeaderBrand) {
            NiroPrimaryButton(
                text = stringResource(R.string.niro_nav_new_chat),
                onClick = {
                    haptics(NiroHapticKind.CONFIRM)
                    onNewChat()
                },
                leadingIcon = Icons.Filled.Add,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = NiroSpacing.sm)
                    .testTag("drawer.newChat"),
            )
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
        ) {
            if (visible.isEmpty()) {
                item(key = "drawer.empty") {
                    DrawerEmptyHistory(
                        searching = searching,
                        title = stringResource(if (searching) R.string.niro_drawer_no_matches else R.string.niro_drawer_empty),
                        description = stringResource(if (searching) R.string.niro_drawer_search_hint else R.string.niro_drawer_empty_hint),
                    )
                }
            } else if (searching) {
                item(key = "drawer.search.header") {
                    NiroGroupHeader(
                        text = stringResource(R.string.niro_drawer_results),
                        modifier = Modifier.padding(start = NiroSpacing.none),
                    )
                }
                items(visible, key = { it.id }) { conversation ->
                    DrawerConversationItem(
                        conversation = conversation,
                        active = conversation.id == activeConversationId,
                        renaming = renamingId == conversation.id,
                        renameDraft = renameDraft,
                        onRenameDraftChange = { renameDraft = it },
                        onSaveRename = {
                            onRename(conversation.id, renameDraft)
                            renamingId = null
                        },
                        onCancelRename = { renamingId = null },
                        onSelect = { onSelect(conversation.id) },
                        onStartRename = {
                            renamingId = conversation.id
                            renameDraft = conversation.title.orEmpty()
                        },
                        onRequestDelete = { pendingDelete = conversation },
                    )
                }
            } else {
                grouped.forEach { (bucket, itemsInBucket) ->
                    item(key = "drawer.bucket.${bucket.name}") {
                        NiroGroupHeader(
                            text = bucket.localizedLabel(),
                            modifier = Modifier.padding(start = NiroSpacing.none),
                        )
                    }
                    items(itemsInBucket, key = { it.id }) { conversation ->
                        DrawerConversationItem(
                            conversation = conversation,
                            active = conversation.id == activeConversationId,
                            renaming = renamingId == conversation.id,
                            renameDraft = renameDraft,
                            onRenameDraftChange = { renameDraft = it },
                            onSaveRename = {
                                onRename(conversation.id, renameDraft)
                                renamingId = null
                            },
                            onCancelRename = { renamingId = null },
                            onSelect = { onSelect(conversation.id) },
                            onStartRename = {
                                renamingId = conversation.id
                                renameDraft = conversation.title.orEmpty()
                            },
                            onRequestDelete = { pendingDelete = conversation },
                        )
                    }
                }
            }
        }

        if (showFooter) {
            NiroDivider(modifier = Modifier.padding(start = NiroSpacing.none))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(vertical = NiroSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                NiroTextButton(
                    text = stringResource(R.string.niro_settings_title),
                    onClick = onOpenSettings,
                    leadingIcon = Icons.Filled.Settings,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("drawer.settings"),
                )
                if (onOpenThemeStudio != null) {
                    NiroIconButton(
                        icon = Icons.Filled.Brush,
                        contentDescription = stringResource(R.string.niro_drawer_theme_studio),
                        onClick = onOpenThemeStudio,
                        container = true,
                        modifier = Modifier.testTag("drawer.themeStudio"),
                    )
                }
            }
        } else {
            Spacer(Modifier.navigationBarsPadding())
        }
    }

    pendingDelete?.let { conversation ->
        NiroConfirmDialog(
            title = stringResource(R.string.niro_drawer_delete_title),
            text = stringResource(R.string.niro_drawer_delete_description, conversation.title ?: stringResource(R.string.niro_nav_new_chat)),
            confirmLabel = stringResource(R.string.niro_chat_delete),
            onConfirm = {
                haptics(NiroHapticKind.DESTRUCTIVE)
                onDelete(conversation.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun DrawerEmptyHistory(
    searching: Boolean,
    title: String,
    description: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Box(
            modifier = Modifier
                .size(FlagshipSpacing.drawerEmptyIconBoxSize)
                .clip(NiroShapeTokens.pill)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (searching) Icons.Filled.Search else Icons.Filled.ChatBubbleOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(FlagshipSpacing.settingsIconBadgeGlyph),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DrawerConversationItem(
    conversation: ConversationEntity,
    active: Boolean,
    renaming: Boolean,
    renameDraft: String,
    onRenameDraftChange: (String) -> Unit,
    onSaveRename: () -> Unit,
    onCancelRename: () -> Unit,
    onSelect: () -> Unit,
    onStartRename: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    if (renaming) {
        Column(
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = NiroSpacing.sm),
        ) {
            NiroTextField(
                value = renameDraft,
                onValueChange = onRenameDraftChange,
                label = stringResource(R.string.niro_drawer_title_label),
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm)) {
                NiroTextButton(text = stringResource(R.string.niro_save), onClick = onSaveRename)
                NiroTextButton(text = stringResource(R.string.niro_cancel), onClick = onCancelRename)
            }
        }
    } else {
        ConversationRow(
            conversation = conversation,
            active = active,
            onSelect = onSelect,
            onRename = onStartRename,
            onDelete = onRequestDelete,
        )
    }
}

@Composable
private fun RecencyBucket.localizedLabel(): String = stringResource(
    when (this) {
        RecencyBucket.TODAY -> R.string.niro_drawer_group_today
        RecencyBucket.YESTERDAY -> R.string.niro_drawer_group_yesterday
        RecencyBucket.WEEK -> R.string.niro_drawer_group_week
        RecencyBucket.OLDER -> R.string.niro_drawer_group_older
    },
)

internal fun formatDrawerRelativeTime(context: Context, epochMs: Long, nowEpochMs: Long): String {
    val minute = 60_000L
    val hour = 60 * minute
    val day = 24 * hour
    val delta = nowEpochMs - epochMs
    return when {
        delta < minute -> context.getString(R.string.niro_drawer_time_now)
        delta < hour -> context.getString(R.string.niro_drawer_time_minutes, delta / minute)
        delta < day -> context.getString(R.string.niro_drawer_time_hours, delta / hour)
        delta < 7 * day -> context.getString(R.string.niro_drawer_time_days, delta / day)
        else -> SimpleDateFormat("d MMM", context.resources.configuration.locales[0]).format(Date(epochMs))
    }
}

@Composable
private fun ConversationRow(
    conversation: ConversationEntity,
    active: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .niroPressScale()
            .clip(NiroShapeTokens.field)
            .niroFocusRing(NiroShapeTokens.field)
            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .semantics { selected = active }
            .clickable(role = Role.Button, onClick = onSelect)
            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (active) {
            Box(
                modifier = Modifier
                    .width(FlagshipSpacing.drawerActiveIndicatorWidth)
                    .height(NiroSpacing.xl)
                    .clip(NiroShapeTokens.pill)
                    .background(MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.width(NiroSpacing.sm))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = conversation.title ?: stringResource(R.string.niro_nav_new_chat),
                style = MaterialTheme.typography.titleMedium,
                color = if (active) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (active) {
                    NiroStatusDot(size = Wave8ComponentSpacing.compactStatusDotSize)
                    Spacer(Modifier.width(NiroSpacing.xs))
                    Text(
                        text = stringResource(R.string.niro_drawer_active_prefix) + " ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = formatDrawerRelativeTime(LocalContext.current, conversation.updatedAtEpochMs, System.currentTimeMillis()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box {
            NiroIconButton(
                icon = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.niro_drawer_conversation_options),
                onClick = { menuOpen = true },
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NiroDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                NiroMenuItem(
                    text = stringResource(R.string.niro_drawer_rename),
                    leadingIcon = Icons.Filled.Edit,
                    onClick = {
                        menuOpen = false
                        onRename()
                    },
                )
                NiroMenuItem(
                    text = stringResource(R.string.niro_chat_delete),
                    leadingIcon = Icons.Filled.Delete,
                    destructive = true,
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}
