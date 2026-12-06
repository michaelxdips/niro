package com.niro.chat.data.analytics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UsageHistoryStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): Pair<UsageHistoryStore, File> {
        val file = File(folder.newFolder("history"), "usage.jsonl")
        return UsageHistoryStore(file, clock = { 1_000L }) to file
    }

    @Test
    fun `append and read keep the reported counts`() {
        val (store, _) = store()
        store.append(120, 30, "openai", "gpt")
        store.append(0, 0)
        val records = store.records()
        assertEquals(2, records.size)
        assertEquals(120, records[0].inputTokens)
        assertEquals(30, records[0].outputTokens)
        assertEquals("openai", records[0].providerId)
        assertEquals(1_000L, records[0].atEpochMs)
        assertEquals(null, records[1].providerId)
    }

    @Test
    fun `the sink writes through the store`() {
        val (store, _) = store()
        val sink = store.asSink()
        sink.record(7, 3, 2_000L, "qwen", "qwen-max")
        val record = store.records().single()
        assertEquals(7, record.inputTokens)
        assertEquals(2_000L, record.atEpochMs)
        assertEquals("qwen-max", record.modelId)
    }

    @Test
    fun `a malformed line is skipped instead of hiding the rest`() {
        val (store, file) = store()
        store.append(1, 2)
        file.appendText("{not json}\n")
        store.append(3, 4)
        assertEquals(listOf(1, 3), store.records().map { it.inputTokens })
    }

    @Test
    fun `an absent file reads as an empty history`() {
        val file = File(folder.newFolder("none"), "usage.jsonl")
        val store = UsageHistoryStore(file)
        assertTrue(store.records().isEmpty())
        assertFalse(file.exists())
    }
}
