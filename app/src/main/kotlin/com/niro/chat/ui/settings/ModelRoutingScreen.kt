package com.niro.chat.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.data.routing.ModelRoute
import com.niro.chat.data.routing.ModelRouter
import com.niro.chat.data.routing.RoutingPolicy
import com.niro.chat.data.routing.RoutingRule
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.NiroVSpace
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroLiveRegion
import kotlinx.coroutines.launch

/**
 * Editable form of one routing rule. Numbers stay strings while editing, because a half-typed
 * number is a state the user is allowed to be in; [toRule] is where it becomes an int or an error.
 */
data class RoutingRuleDraft(
    val id: String = "",
    val title: String = "",
    val providerId: String = "",
    val modelId: String = "",
    val minPromptChars: String = "",
    val maxPromptChars: String = "",
    val keywords: String = "",
    val priority: String = "0",
    val enabled: Boolean = true,
) {
    companion object {
        fun from(rule: RoutingRule): RoutingRuleDraft = RoutingRuleDraft(
            id = rule.id,
            title = rule.title,
            providerId = rule.route.providerId,
            modelId = rule.route.modelId,
            minPromptChars = rule.minPromptChars?.toString().orEmpty(),
            maxPromptChars = rule.maxPromptChars?.toString().orEmpty(),
            keywords = rule.keywords.joinToString(", "),
            priority = rule.priority.toString(),
            enabled = rule.enabled,
        )

        /** A blank draft with an id no existing rule uses, so Save cannot silently overwrite one. */
        fun blank(existingIds: Set<String>): RoutingRuleDraft {
            var index = 1
            while ("rule-$index" in existingIds) index++
            return RoutingRuleDraft(id = "rule-$index")
        }
    }
}

sealed interface RoutingDraftResult {
    data class Valid(val rule: RoutingRule) : RoutingDraftResult
    data class Invalid(val errors: List<String>) : RoutingDraftResult
}

/** Why [this] cannot become a rule, empty when it can. */
fun RoutingRuleDraft.errors(): List<String> {
    val problems = mutableListOf<String>()
    if (title.isBlank()) problems += "a rule needs a title"
    if (providerId.isBlank()) problems += "a rule needs a provider id"
    if (modelId.isBlank()) problems += "a rule needs a model id"
    val minimum = parseCount(minPromptChars, "minimum", problems)
    val maximum = parseCount(maxPromptChars, "maximum", problems)
    parseCount(priority, "priority", problems)
    if (minimum != null && minimum < 0) problems += "the minimum cannot be negative"
    if (maximum != null && maximum < 0) problems += "the maximum cannot be negative"
    if (minimum != null && maximum != null && minimum > maximum) {
        problems += "the minimum cannot be above the maximum"
    }
    if (keywords.isBlank() && minPromptChars.isBlank() && maxPromptChars.isBlank()) {
        problems += "a rule needs a length or at least one keyword, or it would match every prompt"
    }
    return problems
}

/** Trims every field; a valid draft yields a rule whose id and route are never blank. */
fun RoutingRuleDraft.toRule(): RoutingDraftResult {
    val problems = errors()
    if (problems.isNotEmpty()) return RoutingDraftResult.Invalid(problems)
    return RoutingDraftResult.Valid(
        RoutingRule(
            id = id.ifBlank { title.trim().lowercase().replace(' ', '-') },
            title = title.trim(),
            route = ModelRoute(providerId = providerId.trim(), modelId = modelId.trim()),
            minPromptChars = minPromptChars.trim().toIntOrNull(),
            maxPromptChars = maxPromptChars.trim().toIntOrNull(),
            keywords = keywords.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() },
            priority = priority.trim().toIntOrNull() ?: 0,
            enabled = enabled,
        ),
    )
}

private fun parseCount(raw: String, label: String, into: MutableList<String>): Int? {
    if (raw.isBlank()) return null
    val value = raw.trim().toIntOrNull()
    if (value == null) into += "the $label must be a whole number"
    return value
}

/** Replaces the rule with the same id, or appends it. Order never changes the outcome. */
fun upsertRule(policy: RoutingPolicy, rule: RoutingRule): RoutingPolicy {
    val existing = policy.rules.indexOfFirst { it.id == rule.id }
    val rules = if (existing >= 0) {
        policy.rules.toMutableList().apply { set(existing, rule) }
    } else {
        policy.rules + rule
    }
    return policy.copy(rules = rules)
}

fun removeRule(policy: RoutingPolicy, ruleId: String): RoutingPolicy =
    policy.copy(rules = policy.rules.filterNot { it.id == ruleId })

fun toggleRule(policy: RoutingPolicy, ruleId: String, enabled: Boolean): RoutingPolicy =
    policy.copy(rules = policy.rules.map { if (it.id == ruleId) it.copy(enabled = enabled) else it })

/** `null` clears the default, which means "keep the model the user already selected". */
fun withDefaultRoute(policy: RoutingPolicy, providerId: String, modelId: String): RoutingPolicy {
    val provider = providerId.trim()
    val model = modelId.trim()
    return if (provider.isEmpty() || model.isEmpty()) {
        policy.copy(defaultRoute = null)
    } else {
        policy.copy(defaultRoute = ModelRoute(providerId = provider, modelId = model))
    }
}

/** One line under the rule title: what it matches, then where it sends the turn. */
fun routingRuleSummary(rule: RoutingRule): String {
    val conditions = buildList {
        rule.minPromptChars?.let { add("at least $it chars") }
        rule.maxPromptChars?.let { add("at most $it chars") }
        rule.keywords.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { add("keywords: ${it.joinToString(", ")}") }
    }
    val match = if (conditions.isEmpty()) "matches nothing" else conditions.joinToString(", ")
    return "$match, to ${rule.route.label}"
}

internal data class RoutingEditorState(
    val policy: RoutingPolicy,
    val draft: RoutingRuleDraft? = null,
    val defaultProvider: String = policy.defaultRoute?.providerId.orEmpty(),
    val defaultModel: String = policy.defaultRoute?.modelId.orEmpty(),
    val rejected: Boolean = false,
) {
    fun saveRule(onSave: (RoutingPolicy) -> Boolean): RoutingEditorState {
        val rule = (draft?.toRule() as? RoutingDraftResult.Valid)?.rule ?: return this
        return persist(copy(policy = upsertRule(policy, rule), draft = null), onSave)
    }

    fun setRuleEnabled(id: String, enabled: Boolean, onSave: (RoutingPolicy) -> Boolean): RoutingEditorState =
        persist(
            copy(policy = toggleRule(policy, id, enabled), draft = draft?.let { if (it.id == id) it.copy(enabled = enabled) else it }),
            onSave,
        )

    fun deleteRule(id: String, onSave: (RoutingPolicy) -> Boolean): RoutingEditorState =
        persist(copy(policy = removeRule(policy, id), draft = draft?.takeUnless { it.id == id }), onSave)

    fun saveDefault(onSave: (RoutingPolicy) -> Boolean): RoutingEditorState {
        if (defaultProvider.isBlank() || defaultModel.isBlank()) return this
        val next = withDefaultRoute(policy, defaultProvider, defaultModel)
        return persist(copy(policy = next, defaultProvider = defaultProvider.trim(), defaultModel = defaultModel.trim()), onSave)
    }

    fun clearDefault(onSave: (RoutingPolicy) -> Boolean): RoutingEditorState =
        persist(copy(policy = policy.copy(defaultRoute = null), defaultProvider = "", defaultModel = ""), onSave)

    private fun persist(next: RoutingEditorState, onSave: (RoutingPolicy) -> Boolean): RoutingEditorState =
        if (onSave(next.policy)) next.copy(rejected = false) else copy(rejected = true)
}

/**
 * Smart model routing: the rules, the default route, and the errors that stop a save.
 *
 * Every edit is persisted immediately through [onSave]; a refused write is shown instead of leaving
 * the screen claiming a policy the store does not have. A rule that matches every prompt is refused
 * by [ModelRouter.validationErrors], which is what keeps a catch-all out of the list by accident.
 */
@Composable
fun ModelRoutingScreen(
    initialPolicy: RoutingPolicy,
    onSave: (RoutingPolicy) -> Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(RoutingEditorState(initialPolicy)) }
    val policy = state.policy
    val draft = state.draft

    fun showDraft(value: RoutingRuleDraft?) {
        state = state.copy(draft = value, rejected = false)
    }

    fun applyChange(next: RoutingEditorState) {
        state = next
        if (next.rejected) {
            scope.launch { snackbar.showSnackbar(context.getString(R.string.niro_routing_policy_rejected)) }
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_brain_model_routing),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "routing.screen",
    ) {
        SettingsGroup(header = stringResource(R.string.niro_routing_rules_header)) {
            if (policy.rules.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_routing_rules_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(NiroSpacing.lg)
                        .niroLiveRegion(),
                )
            }
            policy.rules.forEachIndexed { index, rule ->
                if (index > 0) NiroDivider()
                NiroRow(
                    title = rule.title,
                    supporting = localizedRuleSummary(rule),
                    badge = stringResource(if (rule.enabled) R.string.niro_routing_on_badge else R.string.niro_mcp_off_badge),
                    onClick = { showDraft(RoutingRuleDraft.from(rule)) },
                    modifier = Modifier.testTag("routing.rule.${rule.id}"),
                    trailing = {
                        NiroTextButton(
                            text = stringResource(
                                if (rule.enabled) R.string.niro_routing_disable else R.string.niro_routing_enable,
                            ),
                            onClick = { applyChange(state.setRuleEnabled(rule.id, !rule.enabled, onSave)) },
                            modifier = Modifier.testTag("routing.toggle.${rule.id}"),
                        )
                        NiroTextButton(
                            text = stringResource(R.string.niro_mcp_delete),
                            onClick = { applyChange(state.deleteRule(rule.id, onSave)) },
                            modifier = Modifier.testTag("routing.delete.${rule.id}"),
                        )
                    },
                )
            }
            NiroDivider()
            NiroTonalButton(
                text = stringResource(
                    if (draft == null) R.string.niro_tools_deny_add_button else R.string.niro_routing_editing_rule,
                ),
                onClick = { showDraft(RoutingRuleDraft.blank(state.policy.rules.map { it.id }.toSet())) },
                enabled = draft == null,
                modifier = Modifier
                    .padding(NiroSpacing.lg)
                    .testTag("routing.add"),
            )
        }

        val editor = draft
        if (editor != null) {
            SettingsGroup(header = stringResource(R.string.niro_routing_rule_header)) {
                Column(Modifier.padding(NiroSpacing.lg)) {
                    NiroTextField(
                        value = editor.title,
                        onValueChange = { showDraft(editor.copy(title = it)) },
                        label = stringResource(R.string.niro_routing_field_title),
                        placeholder = stringResource(R.string.niro_routing_field_title_placeholder),
                        modifier = Modifier.testTag("routing.field.title"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroTextField(
                        value = editor.providerId,
                        onValueChange = { showDraft(editor.copy(providerId = it)) },
                        label = stringResource(R.string.niro_routing_field_provider),
                        placeholder = "openai",
                        modifier = Modifier.testTag("routing.field.provider"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroTextField(
                        value = editor.modelId,
                        onValueChange = { showDraft(editor.copy(modelId = it)) },
                        label = stringResource(R.string.niro_routing_field_model),
                        placeholder = "gpt-5",
                        modifier = Modifier.testTag("routing.field.model"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroTextField(
                        value = editor.minPromptChars,
                        onValueChange = { showDraft(editor.copy(minPromptChars = it)) },
                        label = stringResource(R.string.niro_routing_field_min),
                        singleLine = true,
                        modifier = Modifier.testTag("routing.field.min"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroTextField(
                        value = editor.maxPromptChars,
                        onValueChange = { showDraft(editor.copy(maxPromptChars = it)) },
                        label = stringResource(R.string.niro_routing_field_max),
                        singleLine = true,
                        modifier = Modifier.testTag("routing.field.max"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroTextField(
                        value = editor.keywords,
                        onValueChange = { showDraft(editor.copy(keywords = it)) },
                        label = stringResource(R.string.niro_routing_field_keywords),
                        placeholder = stringResource(R.string.niro_routing_field_keywords_placeholder),
                        modifier = Modifier.testTag("routing.field.keywords"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroTextField(
                        value = editor.priority,
                        onValueChange = { showDraft(editor.copy(priority = it)) },
                        label = stringResource(R.string.niro_routing_field_priority),
                        singleLine = true,
                        modifier = Modifier.testTag("routing.field.priority"),
                    )
                    NiroVSpace(NiroSpacing.sm)
                    NiroRow(
                        title = stringResource(R.string.niro_mcp_enabled_title),
                        supporting = stringResource(R.string.niro_routing_field_enabled_desc),
                        toggleState = editor.enabled,
                        onClick = { showDraft(editor.copy(enabled = !editor.enabled)) },
                        modifier = Modifier.testTag("routing.field.enabled"),
                    )
                    val problems = localizedDraftErrors(editor)
                    problems.forEach { problem ->
                        Text(
                            text = problem,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.niroLiveRegion(),
                        )
                    }
                    NiroVSpace(NiroSpacing.sm)
                    NiroPrimaryButton(
                        text = stringResource(R.string.niro_routing_save_rule),
                        onClick = { applyChange(state.saveRule(onSave)) },
                        enabled = problems.isEmpty(),
                        modifier = Modifier.testTag("routing.saveRule"),
                    )
                    NiroTextButton(
                        text = stringResource(R.string.niro_cancel),
                        onClick = { showDraft(null) },
                        modifier = Modifier.testTag("routing.cancelRule"),
                    )
                }
            }
        }

        SettingsGroup(header = stringResource(R.string.niro_routing_default_header)) {
            Column(Modifier.padding(NiroSpacing.lg)) {
                val route = policy.defaultRoute
                Text(
                    text = if (route == null) {
                        stringResource(R.string.niro_routing_default_none)
                    } else {
                        stringResource(R.string.niro_routing_default_some, route.label)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.niroLiveRegion(),
                )
                NiroVSpace(NiroSpacing.sm)
                NiroTextField(
                    value = state.defaultProvider,
                    onValueChange = { state = state.copy(defaultProvider = it, rejected = false) },
                    label = stringResource(R.string.niro_routing_field_provider),
                    modifier = Modifier.testTag("routing.default.provider"),
                )
                NiroVSpace(NiroSpacing.sm)
                NiroTextField(
                    value = state.defaultModel,
                    onValueChange = { state = state.copy(defaultModel = it, rejected = false) },
                    label = stringResource(R.string.niro_routing_field_model),
                    modifier = Modifier.testTag("routing.default.model"),
                )
                NiroVSpace(NiroSpacing.sm)
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_routing_save_default),
                    onClick = { applyChange(state.saveDefault(onSave)) },
                    enabled = state.defaultProvider.isNotBlank() && state.defaultModel.isNotBlank(),
                    modifier = Modifier.testTag("routing.default.save"),
                )
                if (policy.defaultRoute != null) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_routing_clear_default),
                        onClick = { applyChange(state.clearDefault(onSave)) },
                        modifier = Modifier.testTag("routing.default.clear"),
                    )
                }
            }
        }

        val policyProblems = ModelRouter.validationErrors(policy)
        if (policyProblems.isNotEmpty()) {
            SettingsGroup(header = stringResource(R.string.niro_routing_problems_header)) {
                Column(Modifier.padding(NiroSpacing.lg)) {
                    policyProblems.forEach { problem ->
                        Text(
                            text = problem,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun localizedRuleSummary(rule: RoutingRule): String {
    val conditions = buildList {
        rule.minPromptChars?.let { add(stringResource(R.string.niro_routing_summary_min, it)) }
        rule.maxPromptChars?.let { add(stringResource(R.string.niro_routing_summary_max, it)) }
        rule.keywords.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let {
            add(stringResource(R.string.niro_routing_summary_keywords, it.joinToString(", ")))
        }
    }
    val match = if (conditions.isEmpty()) stringResource(R.string.niro_routing_summary_nothing) else conditions.joinToString(", ")
    return stringResource(R.string.niro_routing_summary_format, match, rule.route.label)
}

@Composable
private fun localizedDraftErrors(draft: RoutingRuleDraft): List<String> {
    val problems = mutableListOf<String>()
    if (draft.title.isBlank()) problems += stringResource(R.string.niro_routing_err_title)
    if (draft.providerId.isBlank()) problems += stringResource(R.string.niro_routing_err_provider)
    if (draft.modelId.isBlank()) problems += stringResource(R.string.niro_routing_err_model)
    val minimum = draft.minPromptChars.trim().let {
        if (it.isEmpty()) null else it.toIntOrNull().also { v -> if (v == null) problems += stringResource(R.string.niro_routing_err_int_min) }
    }
    val maximum = draft.maxPromptChars.trim().let {
        if (it.isEmpty()) null else it.toIntOrNull().also { v -> if (v == null) problems += stringResource(R.string.niro_routing_err_int_max) }
    }
    if (draft.priority.isNotBlank() && draft.priority.trim().toIntOrNull() == null) {
        problems += stringResource(R.string.niro_routing_err_int_priority)
    }
    if (minimum != null && minimum < 0) problems += stringResource(R.string.niro_routing_err_neg_min)
    if (maximum != null && maximum < 0) problems += stringResource(R.string.niro_routing_err_neg_max)
    if (minimum != null && maximum != null && minimum > maximum) {
        problems += stringResource(R.string.niro_routing_err_range)
    }
    if (draft.keywords.isBlank() && draft.minPromptChars.isBlank() && draft.maxPromptChars.isBlank()) {
        problems += stringResource(R.string.niro_routing_err_condition)
    }
    return problems
}
