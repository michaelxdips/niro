package com.niro.chat.data.portability

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frontier export conversion: shape detection, linear ordering, and the hand-off to the same import
 * path a native archive uses. A conversion that produces something the importer refuses is a failed
 * conversion, so the round trip is the assertion that matters.
 */
class FrontierImporterTest {

    private val chatGptExport = """
        [
          {
            "id": "conv-1",
            "title": "Trip plan",
            "create_time": 1700000000.0,
            "update_time": 1700000200.0,
            "mapping": {
              "n1": {
                "message": {
                  "author": { "role": "user" },
                  "content": { "content_type": "text", "parts": ["Plan a trip to Bali"] },
                  "create_time": 1700000000.0
                }
              },
              "n3": {
                "message": {
                  "author": { "role": "assistant" },
                  "content": { "content_type": "text", "parts": ["Sure.", "Pick a month first."] },
                  "create_time": 1700000100.0
                }
              },
              "n2": {
                "message": {
                  "author": { "role": "system" },
                  "content": { "content_type": "text", "parts": ["You are a helpful assistant."] },
                  "create_time": 1699999999.0
                }
              }
            }
          }
        ]
    """.trimIndent()

    private val claudeExport = """
        [
          {
            "uuid": "claude-conv-1",
            "name": "Notes",
            "created_at": "2024-01-02T03:04:05.000000+00:00",
            "updated_at": "2024-01-02T03:06:05.000000+00:00",
            "chat_messages": [
              {
                "uuid": "a1",
                "sender": "human",
                "created_at": "2024-01-02T03:04:05.000000+00:00",
                "text": "Summarise this file",
                "content": [{ "type": "text", "text": "Summarise this file" }]
              },
              {
                "uuid": "a2",
                "sender": "assistant",
                "created_at": "2024-01-02T03:05:05.000000+00:00",
                "text": "It is a short memo.",
                "content": [{ "type": "text", "text": "It is a short memo." }]
              }
            ]
          }
        ]
    """.trimIndent()

    @Test
    fun detectionReadsTheTwoExportedShapes() {
        assertEquals(FrontierArchive.CHATGPT, FrontierImporter.detect(chatGptExport))
        assertEquals(FrontierArchive.CLAUDE, FrontierImporter.detect(claudeExport))
        assertNull(FrontierImporter.detect("""{"conversations":[{"title":"nope"}]}"""))
        assertNull(FrontierImporter.detect("not json at all"))
    }

    @Test
    fun chatGptNodesBecomeOneOrderedLinearBranch() {
        val converted = FrontierImporter.convert(chatGptExport)
        assertTrue("expected a conversion, got $converted", converted is FrontierImport.Converted)
        val safe = converted as FrontierImport.Converted
        val archive = safe.archive
        assertEquals(1, archive.conversations.size)
        val conversation = archive.conversations.single()
        assertEquals("chatgpt-conv-1", conversation.id)
        assertEquals("Trip plan", conversation.title)
        assertEquals("main", conversation.selectedBranchId)
        assertEquals(2, conversation.messages.size)
        assertEquals("USER", conversation.messages[0].role)
        assertEquals("ASSISTANT", conversation.messages[1].role)
        assertEquals("Sure.\nPick a month first.", conversation.messages[1].content)
        assertEquals(conversation.messages[0].id, conversation.messages[1].parentMessageId)
        assertEquals(1700000000000L, conversation.messages[0].createdAtEpochMs)
        assertEquals(1700000100000L, conversation.messages[1].createdAtEpochMs)
        assertTrue(conversation.runs.isEmpty())
        assertNull(conversation.messages[1].runId)
        assertEquals(1, safe.skippedMessages)
    }

    @Test
    fun claudeMessagesBecomeOneOrderedLinearBranch() {
        val converted = FrontierImporter.convert(claudeExport)
        assertTrue("expected a conversion, got $converted", converted is FrontierImport.Converted)
        val archive = (converted as FrontierImport.Converted).archive
        val conversation = archive.conversations.single()
        assertEquals("claude-claude-conv-1", conversation.id)
        assertEquals("Notes", conversation.title)
        assertEquals(2, conversation.messages.size)
        assertEquals("USER", conversation.messages[0].role)
        assertEquals("ASSISTANT", conversation.messages[1].role)
        assertEquals("Summarise this file", conversation.messages[0].content)
        assertEquals(conversation.messages[0].id, conversation.messages[1].parentMessageId)
        assertTrue("timestamps must be parsed from ISO 8601", conversation.messages[0].createdAtEpochMs > 1_600_000_000_000L)
        assertEquals(0, converted.skippedMessages)
    }

    @Test
    fun aConvertedExportImportsThroughTheNativeTransaction() = runTest {
        val converted = FrontierImporter.convert(chatGptExport) as FrontierImport.Converted
        val store = FakePortableStore()
        val transfer = PortableTransfer(store, "0.2.0", 2) { PortableFixtures.EXPORTED_AT }
        val result = transfer.import(PortableArchiveCodec.encode(converted.archive))
        assertEquals(PortableImportResult.Imported(1, 2, 0, 0), result)
        assertEquals(1, store.writes)
        assertEquals(2, store.conversations.single().messages.size)
    }

    @Test
    fun theClaudePathAlsoSurvivesTheNativeValidation() = runTest {
        val converted = FrontierImporter.convert(claudeExport) as FrontierImport.Converted
        val store = FakePortableStore()
        val transfer = PortableTransfer(store, "0.2.0", 2) { PortableFixtures.EXPORTED_AT }
        val result = transfer.import(PortableArchiveCodec.encode(converted.archive))
        assertEquals(1, store.conversations.size)
        assertEquals(2, (result as PortableImportResult.Imported).messages)
    }

    @Test
    fun anUnknownFileIsRejectedWithoutQuotingIt() {
        val result = FrontierImporter.convert("""{"hello":"world"}""")
        assertTrue(result is FrontierImport.Rejected)
        val reason = (result as FrontierImport.Rejected).reason
        assertTrue(reason.contains("ChatGPT"))
        assertTrue(reason.contains("Claude"))
        assertTrue("the rejection must not echo the payload", !reason.contains("world"))
    }

    @Test
    fun anEmptyExportIsRejectedInsteadOfImportingNothing() {
        val result = FrontierImporter.convert("[]")
        assertTrue(result is FrontierImport.Rejected)
        assertEquals(
            "This file is neither a ChatGPT nor a Claude export. Nothing was imported.",
            (result as FrontierImport.Rejected).reason,
        )
    }

    @Test
    fun aConversationWithNoReadableMessageIsRejected() {
        val result = FrontierImporter.convert(
            """
            [
              {
                "id": "c1",
                "title": "Empty",
                "mapping": {
                  "n1": { "message": { "author": { "role": "system" }, "content": { "parts": ["prompt"] } } }
                }
              }
            ]
            """.trimIndent(),
        )
        assertTrue(result is FrontierImport.Rejected)
        assertTrue((result as FrontierImport.Rejected).reason.contains("No readable conversation"))
    }
}
