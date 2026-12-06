package com.niro.chat.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.data.analytics.AnalyticsRepository
import com.niro.chat.data.analytics.AnalyticsSnapshot
import com.niro.chat.data.analytics.UsageBreakdown
import com.niro.chat.data.usage.formatCostUsd
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroGroupCard
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException

/**
 * Usage and cost, read from the stored rows and the received-usage history.
 *
 * Nothing is estimated: a total is the sum of what providers reported, a cost exists only where the
 * user entered a price, and the screen states how many requests could not be priced or attributed
 * instead of showing a smaller number as if it were complete.
 */
@Composable
fun UsageAnalyticsScreen(repository: AnalyticsRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var retry by remember(repository) { mutableIntStateOf(0) }
    var snapshot by remember(repository, retry) { mutableStateOf<Result<AnalyticsSnapshot>?>(null) }
    val numbers = remember(context) {
        NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
    }

    LaunchedEffect(repository, retry) {
        snapshot = try {
            Result.success(repository.snapshot())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    SettingsPageScaffold(
        title = context.getString(R.string.niro_analytics_title),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.analytics",
    ) {
        val result = snapshot
        when {
            result == null -> {
                NiroLoading(
                    label = context.getString(R.string.niro_analytics_loading),
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
                return@SettingsPageScaffold
            }
            result.isFailure -> {
                NiroErrorBanner(
                    message = context.getString(R.string.niro_analytics_read_error),
                    onRetry = { retry += 1 },
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg).niroLiveRegion(),
                )
                return@SettingsPageScaffold
            }
        }
        val current = result.getOrThrow()
        if (!current.hasUsage) {
            Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.xs)) {
                NiroGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(FlagshipSpacing.emptyBannerIconSize)
                                .clip(NiroShapeTokens.field)
                                .background(MaterialTheme.colorScheme.secondaryContainer, NiroShapeTokens.field),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Insights,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(FlagshipSpacing.emptyBannerGlyphSize),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                        ) {
                            Text(
                                text = stringResource(R.string.niro_analytics_empty_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.niro_analytics_empty_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        SettingsGroup(header = context.getString(R.string.niro_analytics_overview)) {
            SettingsCardBody(verticalArrangement = Arrangement.spacedBy(NiroSpacing.md)) {
                val costValue = current.total.costUsd?.let(::formatCostUsd)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    AnalyticsMetricTile(
                        label = context.getString(R.string.niro_analytics_total_tokens),
                        value = numbers.format(current.total.totalTokens),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    AnalyticsMetricTile(
                        label = context.getString(R.string.niro_analytics_requests),
                        value = numbers.format(current.total.requests),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    AnalyticsMetricTile(
                        label = context.getString(R.string.niro_analytics_cost),
                        value = costValue ?: stringResource(R.string.niro_analytics_cost_unavailable_short),
                        note = if (costValue == null) {
                            context.getString(R.string.niro_analytics_not_computable)
                        } else {
                            null
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                if (current.total.unattributedRequests > 0) {
                    Text(
                        text = context.getString(
                            R.string.niro_analytics_unattributed,
                            current.total.unattributedRequests,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (current.total.unpricedRequests > 0) {
                    Text(
                        text = context.getString(R.string.niro_analytics_unpriced, current.total.unpricedRequests),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = context.getString(R.string.niro_analytics_pricing_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (current.hasUsage) {
            SettingsGroup(header = context.getString(R.string.niro_analytics_by_day)) {
                val peak = current.byDay.maxOfOrNull { it.totals.totalTokens }?.coerceAtLeast(1) ?: 1
                SettingsCardBody(verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs)) {
                    current.byDay.forEach { day ->
                        DayBar(day, peak, numbers)
                    }
                }
            }
            SettingsGroup(header = context.getString(R.string.niro_analytics_by_provider)) {
                current.byProviderModel.forEachIndexed { index, entry ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = entry.label,
                        supporting = context.getString(
                            R.string.niro_analytics_provider_summary,
                            numbers.format(entry.totals.totalTokens),
                            numbers.format(entry.totals.requests),
                        ),
                        badge = entry.totals.costUsd?.let(::formatCostUsd),
                    )
                }
            }
        }

        SettingsGroup(header = context.getString(R.string.niro_analytics_local_facts)) {
            NiroRow(
                title = context.getString(R.string.niro_analytics_conversations),
                leadingIcon = Icons.Filled.ChatBubbleOutline,
                tonalIconBadge = true,
                trailing = {
                    MetricCountText(text = numbers.format(current.room.conversations))
                },
            )
            NiroDivider()
            NiroRow(
                title = context.getString(R.string.niro_analytics_messages),
                leadingIcon = Icons.Filled.Forum,
                tonalIconBadge = true,
                trailing = {
                    MetricCountText(text = numbers.format(current.room.messages))
                },
            )
            NiroDivider()
            NiroRow(
                title = context.getString(R.string.niro_analytics_tool_calls),
                leadingIcon = Icons.Filled.Build,
                tonalIconBadge = true,
                trailing = {
                    MetricCountText(text = numbers.format(current.room.toolCalls))
                },
            )
            NiroDivider()
            NiroRow(
                title = context.getString(R.string.niro_analytics_tool_failures),
                leadingIcon = Icons.Filled.ErrorOutline,
                tonalIconBadge = true,
                trailing = {
                    MetricCountText(
                        text = numbers.format(current.room.toolFailures),
                        highlightError = current.room.toolFailures > 0,
                    )
                },
            )
        }
    }
}

@Composable
private fun AnalyticsMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    note: String? = null,
) {
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = FlagshipSpacing.analyticsTileMinHeight)
            .clip(NiroShapeTokens.field)
            .background(MaterialTheme.colorScheme.surfaceContainer, NiroShapeTokens.field)
            .niroHairline(NiroShapeTokens.field, alpha = FlagshipAlpha.borderSubtle)
            .padding(NiroSpacing.md),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (note != null) {
            Text(
                text = note,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetricCountText(
    text: String,
    highlightError: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
        color = if (highlightError) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        textAlign = TextAlign.End,
    )
}

@Composable
private fun DayBar(day: UsageBreakdown, peak: Int, numbers: NumberFormat) {
    val targetFraction = (day.totals.totalTokens.toFloat() / peak.toFloat()).coerceIn(0.02f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = NiroMotion.spatialStandard(),
        label = "analyticsDayBar",
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = NiroSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Text(
            text = day.label.substringAfterLast('-'),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(NiroSpacing.xxl),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(FlagshipSpacing.analyticsBarHeight)
                .clip(NiroShapeTokens.pill)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, NiroShapeTokens.pill),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFraction)
                    .height(FlagshipSpacing.analyticsBarHeight)
                    .clip(NiroShapeTokens.pill)
                    .background(MaterialTheme.colorScheme.primary, NiroShapeTokens.pill),
            )
        }
        Text(
            text = numbers.format(day.totals.totalTokens),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(FlagshipSpacing.analyticsCountWidth),
        )
    }
}
