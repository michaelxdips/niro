package com.niro.chat.ui.settings

import com.niro.chat.data.routing.ModelRoute
import com.niro.chat.data.routing.ModelRouter
import com.niro.chat.data.routing.RoutingPolicy
import com.niro.chat.data.routing.RoutingRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Routing edits are pure data until saved, so every rule transition is checked without Compose. */
class ModelRoutingScreenTest {

    private fun rule(
        id: String = "rule-1",
        title: String = "Long coding questions",
        keywords: List<String> = listOf("code"),
        min: Int? = null,
        max: Int? = null,
    ) = RoutingRule(
        id = id,
        title = title,
        route = ModelRoute("openai", "gpt-5"),
        minPromptChars = min,
        maxPromptChars = max,
        keywords = keywords,
        priority = 3,
        enabled = true,
    )

    @Test
    fun `a stored rule round trips through the draft`() {
        val draft = RoutingRuleDraft.from(rule(keywords = listOf("code", "debug"), min = 100))
        assertEquals("rule-1", draft.id)
        assertEquals("openai", draft.providerId)
        assertEquals("gpt-5", draft.modelId)
        assertEquals("100", draft.minPromptChars)
        assertEquals("code, debug", draft.keywords)
        assertEquals("3", draft.priority)

        val back = (draft.toRule() as RoutingDraftResult.Valid).rule
        assertEquals(rule(keywords = listOf("code", "debug"), min = 100), back)
    }

    @Test
    fun `a new draft never borrows an existing id`() {
        assertEquals("rule-1", RoutingRuleDraft.blank(emptySet()).id)
        assertEquals("rule-2", RoutingRuleDraft.blank(setOf("rule-1")).id)
        assertEquals("rule-4", RoutingRuleDraft.blank(setOf("rule-1", "rule-2", "rule-3")).id)
    }

    @Test
    fun `a rule with no condition is refused before it can shadow every prompt`() {
        val draft = RoutingRuleDraft.blank(emptySet()).copy(title = "Everything", providerId = "p", modelId = "m")
        val errors = draft.errors()
        assertTrue(errors.any { it.contains("match every prompt") })
        assertTrue(draft.toRule() is RoutingDraftResult.Invalid)
    }

    @Test
    fun `half typed numbers and inverted bounds are named`() {
        val draft = RoutingRuleDraft.blank(emptySet()).copy(
            title = "Bounds",
            providerId = "p",
            modelId = "m",
            minPromptChars = "many",
            maxPromptChars = "several",
        )
        val errors = draft.errors()
        assertTrue(errors.any { it.contains("minimum must be a whole number") })
        assertTrue(errors.any { it.contains("maximum must be a whole number") })

        val inverted = draft.copy(minPromptChars = "50", maxPromptChars = "10")
        assertTrue(inverted.errors().any { it.contains("above the maximum") })
    }

    @Test
    fun `a valid draft trims and splits its fields`() {
        val draft = RoutingRuleDraft(
            id = "rule-9",
            title = "  Summaries  ",
            providerId = " anthropic ",
            modelId = " claude ",
            minPromptChars = " 20 ",
            maxPromptChars = "",
            keywords = " summary , , summarise ",
            priority = "",
            enabled = false,
        )
        val result = draft.toRule()
        assertTrue(result is RoutingDraftResult.Valid)
        val parsed = (result as RoutingDraftResult.Valid).rule
        assertEquals("Summaries", parsed.title)
        assertEquals(ModelRoute("anthropic", "claude"), parsed.route)
        assertEquals(20, parsed.minPromptChars)
        assertNull(parsed.maxPromptChars)
        assertEquals(listOf("summary", "summarise"), parsed.keywords)
        assertEquals(0, parsed.priority)
        assertFalse(parsed.enabled)
        assertTrue(ModelRouter.validationErrors(RoutingPolicy(rules = listOf(parsed))).isEmpty())
    }

    @Test
    fun `upsert replaces by id and appends otherwise`() {
        val policy = RoutingPolicy(rules = listOf(rule(id = "rule-1", title = "Old")))
        val replaced = upsertRule(policy, rule(id = "rule-1", title = "New"))
        assertEquals(1, replaced.rules.size)
        assertEquals("New", replaced.rules.single().title)

        val appended = upsertRule(replaced, rule(id = "rule-2"))
        assertEquals(listOf("rule-1", "rule-2"), appended.rules.map { it.id })
    }

    @Test
    fun `remove and toggle only touch the named rule`() {
        val policy = RoutingPolicy(rules = listOf(rule(id = "rule-1"), rule(id = "rule-2")))
        val toggled = toggleRule(policy, "rule-1", false)
        assertFalse(toggled.rules.first { it.id == "rule-1" }.enabled)
        assertTrue(toggled.rules.first { it.id == "rule-2" }.enabled)
        assertEquals(listOf("rule-2"), removeRule(toggled, "rule-1").rules.map { it.id })
    }

    @Test
    fun `the default route is set only with both ids, and cleared with a blank one`() {
        val empty = RoutingPolicy()
        val set = withDefaultRoute(empty, "openai", "gpt-5")
        assertEquals(ModelRoute("openai", "gpt-5"), set.defaultRoute)
        assertNull(withDefaultRoute(set, "openai", "  ").defaultRoute)
        assertNull(withDefaultRoute(set, "", "gpt-5").defaultRoute)
    }

    @Test
    fun `the rule summary names the conditions and the destination`() {
        val summary = routingRuleSummary(rule(keywords = listOf("code"), min = 100))
        assertTrue(summary.contains("at least 100 chars"))
        assertTrue(summary.contains("keywords: code"))
        assertTrue(summary.contains("openai/gpt-5"))

        val lengthOnly = routingRuleSummary(rule(keywords = emptyList(), max = 500))
        assertTrue(lengthOnly.contains("at most 500 chars"))
        assertFalse(lengthOnly.contains("keywords"))
    }

    @Test
    fun `a catch all rule is rejected by the real validator`() {
        val catchAll = rule(keywords = emptyList(), min = null, max = null)
        assertTrue(ModelRouter.validationErrors(RoutingPolicy(rules = listOf(catchAll))).isNotEmpty())
    }

    @Test
    fun `routing editor preserves saved policy and draft when save is rejected`() {
        val existing = rule(id = "rule-1", title = "Existing")
        val initialPolicy = RoutingPolicy(rules = listOf(existing), defaultRoute = ModelRoute("openai", "gpt-5"))
        val draft = RoutingRuleDraft.from(existing.copy(title = "Edited"))
        val initial = RoutingEditorState(policy = initialPolicy, draft = draft)

        val rejectedSave = initial.saveRule { false }
        assertTrue(rejectedSave.rejected)
        assertEquals(initialPolicy, rejectedSave.policy)
        assertEquals(draft, rejectedSave.draft)

        val rejectedToggle = initial.setRuleEnabled("rule-1", false) { false }
        assertTrue(rejectedToggle.rejected)
        assertEquals(initialPolicy, rejectedToggle.policy)

        val rejectedDelete = initial.deleteRule("rule-1") { false }
        assertTrue(rejectedDelete.rejected)
        assertEquals(initialPolicy, rejectedDelete.policy)

        val withDefaultEdit = initial.copy(defaultProvider = "anthropic", defaultModel = "claude")
        val rejectedDefault = withDefaultEdit.saveDefault { false }
        assertTrue(rejectedDefault.rejected)
        assertEquals(initialPolicy, rejectedDefault.policy)

        val rejectedClear = initial.clearDefault { false }
        assertTrue(rejectedClear.rejected)
        assertEquals(initialPolicy, rejectedClear.policy)

        val acceptedSave = initial.saveRule { true }
        assertFalse(acceptedSave.rejected)
        assertEquals("Edited", acceptedSave.policy.rules.single().title)
        assertNull(acceptedSave.draft)
    }
}
