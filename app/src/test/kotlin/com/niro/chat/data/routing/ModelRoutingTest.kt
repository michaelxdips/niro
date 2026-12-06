package com.niro.chat.data.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rule evaluation: the right rule wins, the boundary is inclusive, and the reason names exactly what
 * fired so the choice is explainable to the user.
 */
class ModelRoutingTest {

    private val cheap = ModelRoute("groq", "llama-small")
    private val strong = ModelRoute("openai", "gpt-large")

    private fun lengthRule(
        id: String = "long",
        title: String = "Long prompts",
        minimum: Int? = null,
        maximum: Int? = null,
        keywords: List<String> = emptyList(),
        route: ModelRoute = strong,
        priority: Int = 0,
        enabled: Boolean = true,
    ) = RoutingRule(
        id = id,
        title = title,
        route = route,
        minPromptChars = minimum,
        maxPromptChars = maximum,
        keywords = keywords,
        priority = priority,
        enabled = enabled,
    )

    @Test
    fun `an explicit override wins over every rule`() {
        val policy = RoutingPolicy(rules = listOf(lengthRule(minimum = 1)))

        val decision = ModelRouter.decide("a long enough prompt", policy, override = cheap)!!

        assertEquals(RoutingSource.EXPLICIT_OVERRIDE, decision.source)
        assertEquals(cheap, decision.route)
        assertTrue(decision.reason.contains("gpt-large").not())
        assertTrue(decision.reason.contains("Explicit model override"))
    }

    @Test
    fun `a length bound is inclusive on both ends`() {
        val policy = RoutingPolicy(rules = listOf(lengthRule(minimum = 10, maximum = 20)))
        val ten = "a".repeat(10)
        val nine = "a".repeat(9)
        val twenty = "a".repeat(20)
        val twentyOne = "a".repeat(21)

        assertEquals(strong, ModelRouter.decide(ten, policy)!!.route)
        assertEquals(strong, ModelRouter.decide(twenty, policy)!!.route)
        assertNull(ModelRouter.decide(nine, policy))
        assertNull(ModelRouter.decide(twentyOne, policy))
    }

    @Test
    fun `the reason reports the measured length and the bound`() {
        val policy = RoutingPolicy(rules = listOf(lengthRule(minimum = 2000)))

        val decision = ModelRouter.decide("a".repeat(2400), policy)!!

        assertEquals(RoutingSource.RULE, decision.source)
        assertEquals("long", decision.ruleId)
        assertTrue(decision.reason.contains("Rule \"Long prompts\" matched"))
        assertTrue(decision.reason.contains("2400 chars >= 2000"))
    }

    @Test
    fun `keyword matching ignores case and the reason quotes the rule keyword`() {
        val policy = RoutingPolicy(
            rules = listOf(lengthRule(id = "sum", title = "Summaries", keywords = listOf("Summary"))),
        )

        val decision = ModelRouter.decide("please write a SUMMARY of this", policy)!!

        assertEquals(RoutingSource.RULE, decision.source)
        assertTrue(decision.reason.contains("keyword \"Summary\""))
        assertNull(ModelRouter.decide("please expand this", policy))
    }

    @Test
    fun `a rule with both conditions needs both`() {
        val policy = RoutingPolicy(rules = listOf(lengthRule(minimum = 20, keywords = listOf("code"))))

        assertNull(ModelRouter.decide("short code", policy))
        assertNotNull(ModelRouter.decide("a long enough prompt about code", policy))
    }

    @Test
    fun `higher priority wins and equal priority breaks on id`() {
        val low = lengthRule(id = "b", title = "Low", keywords = listOf("x"), route = cheap, priority = 1)
        val high = lengthRule(id = "a", title = "High", keywords = listOf("x"), route = strong, priority = 5)
        val policy = RoutingPolicy(rules = listOf(low, high))

        assertEquals("a", ModelRouter.decide("x", policy)!!.ruleId)

        val equalPriority = RoutingPolicy(
            rules = listOf(
                lengthRule(id = "zzz", title = "Z", keywords = listOf("x"), route = cheap),
                lengthRule(id = "aaa", title = "A", keywords = listOf("x"), route = strong),
            ),
        )
        assertEquals("aaa", ModelRouter.decide("x", equalPriority)!!.ruleId)
    }

    @Test
    fun `a disabled rule never fires`() {
        val policy = RoutingPolicy(
            rules = listOf(lengthRule(keywords = listOf("x"), enabled = false)),
            defaultRoute = cheap,
        )

        val decision = ModelRouter.decide("x", policy)!!

        assertEquals(RoutingSource.DEFAULT, decision.source)
        assertEquals(cheap, decision.route)
    }

    @Test
    fun `no match and no default answers null instead of inventing a route`() {
        assertNull(ModelRouter.decide("anything", RoutingPolicy()))
        assertNull(ModelRouter.decide("anything", RoutingPolicy(rules = listOf(lengthRule(minimum = 900)))))
    }

    @Test
    fun `the default reason names the route that was used`() {
        val policy = RoutingPolicy(defaultRoute = cheap)

        val decision = ModelRouter.decide("anything", policy)!!

        assertEquals(RoutingSource.DEFAULT, decision.source)
        assertEquals("No rule matched, default route groq/llama-small", decision.reason)
    }

    @Test
    fun `validation refuses the policies that would route silently`() {
        assertTrue(ModelRouter.validationErrors(RoutingPolicy()).isEmpty())

        val problems = ModelRouter.validationErrors(
            RoutingPolicy(
                rules = listOf(
                    lengthRule(id = "", title = "blank id", minimum = 1),
                    lengthRule(id = "dup", title = "one", minimum = 1),
                    lengthRule(id = "dup", title = "two", minimum = 1),
                    lengthRule(id = "inverted", title = "inverted", minimum = 50, maximum = 10),
                    lengthRule(id = "negative", title = "negative", minimum = -1),
                    lengthRule(id = "catchall", title = "catch all"),
                    lengthRule(id = "blankroute", title = "blank route", minimum = 1, route = ModelRoute("", "")),
                ),
                defaultRoute = ModelRoute("", ""),
            ),
        )

        assertTrue(problems.any { it.contains("blank id") })
        assertTrue(problems.any { it.contains("duplicate rule id \"dup\"") })
        assertTrue(problems.any { it.contains("minimum above its maximum") })
        assertTrue(problems.any { it.contains("negative minimum") })
        assertTrue(problems.any { it.contains("no condition") })
        assertTrue(problems.any { it.contains("blank provider or model") })
        assertTrue(problems.any { it.contains("default route has a blank") })
    }
}
