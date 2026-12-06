package com.niro.chat.data.usage

import com.niro.core.contracts.StreamEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UsageLedgerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `nothing is reported before the provider speaks`() {
        val ledger = UsageLedger()
        assertNull(ledger.state.value)
    }

    @Test
    fun `usage accumulates per request and in total`() {
        val ledger = UsageLedger()
        ledger.record(StreamEvent.Usage(inputTokens = 100, outputTokens = 20))
        ledger.record(StreamEvent.Usage(inputTokens = 300, outputTokens = 40))
        val snapshot = ledger.state.value!!
        assertEquals(TokenUsage(300, 40), snapshot.lastRequest)
        assertEquals(400, snapshot.runInputTokens)
        assertEquals(60, snapshot.runOutputTokens)
        assertEquals(460, snapshot.runTotalTokens)
        assertEquals(2, snapshot.requests)
    }

    @Test
    fun `starting a run clears the previous one`() {
        val ledger = UsageLedger()
        ledger.record(StreamEvent.Usage(1, 1))
        ledger.beginRun()
        assertNull(ledger.state.value)
    }

    @Test
    fun `cost needs both a received usage and a configured price`() {
        val usage = TokenUsage(1_000_000, 1_000_000)
        val pricing = ModelPricing(inputPerMillionUsd = 3.0, outputPerMillionUsd = 15.0)
        assertEquals(18.0, costUsd(usage, pricing)!!, 1e-9)
        assertNull(costUsd(null, pricing))
        assertNull(costUsd(usage, null))
        assertNull(costUsd(usage, ModelPricing(-1.0, 1.0)))
    }

    @Test
    fun `cost formatting never shows a misleading zero`() {
        assertEquals("$0.00", formatCostUsd(0.0))
        assertEquals("<$0.0001", formatCostUsd(0.00001))
        assertEquals("$0.0123", formatCostUsd(0.01234))
        assertEquals("$1.23", formatCostUsd(1.234))
    }

    @Test
    fun `occupancy is only known when usage and window both exist`() {
        val unknown = contextOccupancy(null, 128_000)
        assertFalse(unknown.known)
        assertNull(unknown.fraction)

        val noWindow = contextOccupancy(TokenUsage(10, 1), null)
        assertFalse(noWindow.known)
        assertNull(noWindow.percent)

        val known = contextOccupancy(TokenUsage(64_000, 10), 128_000)
        assertTrue(known.known)
        assertEquals(50, known.percent)
    }

    @Test
    fun `a reported overflow clamps the bar instead of drawing past its track`() {
        val occupancy = contextOccupancy(TokenUsage(200_000, 0), 128_000)
        assertEquals(1f, occupancy.fraction!!, 1e-6f)
        assertEquals(100, occupancy.percent)
    }

    @Test
    fun `prices round trip through the store and invalid rates are refused`() {
        val file = File(temporary.newFolder(), "pricing.json")
        val store = ModelPricingStore(file)
        assertNull(store.pricingFor("openai", "gpt"))

        assertTrue(store.save("openai", "gpt", ModelPricing(2.5, 10.0)))
        assertEquals(ModelPricing(2.5, 10.0), store.pricingFor("openai", "gpt"))

        assertFalse(store.save("openai", "gpt", ModelPricing(-1.0, 0.0)))
        assertEquals(ModelPricing(2.5, 10.0), store.pricingFor("openai", "gpt"))

        assertTrue(store.remove("openai", "gpt"))
        assertNull(store.pricingFor("openai", "gpt"))
        assertFalse(store.remove("openai", "gpt"))
    }
}
