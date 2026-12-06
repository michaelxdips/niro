package com.niro.chat.data.portability

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Export → wipe → import through the public API (directive §19).
 *
 * The fake store implements the same contract as the Room store, so this proves the format and the
 * orchestration; `data/database`'s `PortableSqlRoundTripTest` proves the same round trip against real
 * SQLite with the shipped statements. Together they cover every layer without pretending a JVM unit
 * test can open Room.
 */
class PortableTransferTest {

    private fun transfer(store: PortableChatStore) =
        PortableTransfer(store, PortableFixtures.APP_VERSION_NAME, PortableFixtures.APP_VERSION_CODE) {
            PortableFixtures.EXPORTED_AT
        }

    @Test
    fun exportThenWipeThenImportRestoresEveryRow() = runTest {
        val source = PortableFixtures.conversations()
        val exporting = FakePortableStore(source)
        val text = transfer(exporting).export()
        assertEquals("the same rows must always produce the same archive", text, transfer(exporting).export())
        assertTrue(text.contains("\"formatVersion\":${PortableArchiveCodec.FORMAT_VERSION}"))

        val importing = FakePortableStore()
        val result = transfer(importing).import(text)
        assertEquals(PortableImportResult.Imported(conversations = 2, messages = 6, runs = 3, skippedExistingConversations = 0), result)

        // Row-by-row: counts first, then the fields a projection would lose.
        assertEquals(source, importing.conversations)
        val restored = importing.conversations.first { it.id == "c1" }
        assertEquals(4, restored.messages.size)
        assertEquals("half an answer", restored.messages.first { it.id == "m4" }.content)
        assertEquals("m3", restored.messages.first { it.id == "m4" }.parentMessageId)
        assertEquals("failed", restored.messages.first { it.id == "m4" }.status)
        assertEquals("http_500", restored.messages.first { it.id == "m4" }.errorCode)
        assertEquals(1, restored.messages.first { it.id == "m4" }.textVersion)
        assertEquals(3, restored.messages.first { it.id == "m2" }.textVersion)
        assertEquals(listOf("COMPLETED", "FAILED"), restored.runs.map { it.state })
        assertEquals("main", restored.selectedBranchId)
        assertEquals("user_stop", importing.conversations.first { it.id == "c2" }.runs.single().errorCode)
    }

    @Test
    fun aCorruptParentRefusesTheImportAndLeavesNothingBehind() = runTest {
        val source = PortableFixtures.conversations()
        val text = transfer(FakePortableStore(source)).export()
        val corrupted = text.replace("\"parentMessageId\":\"m1\"", "\"parentMessageId\":\"m-ghost\"")
        assertNotEquals("the fixture must actually be corrupted by the edit", text, corrupted)

        val target = FakePortableStore()
        val result = transfer(target).import(corrupted)

        val rejection = (result as PortableImportResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.DanglingParent)
        assertEquals("no write may be attempted", 0, target.writes)
        assertTrue("the database must be untouched", target.conversations.isEmpty())
    }

    @Test
    fun reimportingRefusesUntilMergeIsChosenExplicitly() = runTest {
        val store = FakePortableStore(PortableFixtures.conversations())
        val text = transfer(FakePortableStore(PortableFixtures.conversations())).export()

        val refused = transfer(store).import(text)
        val rejection = (refused as PortableImportResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.StoredIdConflict)
        assertEquals(0, store.writes)
        assertEquals(2, store.conversations.size)

        // Merge: everything already stored is skipped, nothing is duplicated, nothing is overwritten.
        val merged = transfer(store).import(text, DuplicatePolicy.SKIP_EXISTING_CONVERSATIONS)
        assertEquals(PortableImportResult.Imported(0, 0, 0, skippedExistingConversations = 2), merged)
        assertEquals(2, store.conversations.size)
        assertEquals(PortableFixtures.conversations(), store.conversations)
    }

    @Test
    fun aWriteTheDatabaseRefusesIsReportedAsARollback() = runTest {
        val text = transfer(FakePortableStore(PortableFixtures.conversations())).export()
        val target = FakePortableStore()
        target.refuseWrite = true

        val result = transfer(target).import(text)
        val rejection = (result as PortableImportResult.Rejected).rejection
        assertTrue(rejection is ImportRejection.StorageRefused)
        assertEquals("only the exception type is surfaced", "IllegalStateException", (rejection as ImportRejection.StorageRefused).detail)
        assertEquals(1, target.writes)
        assertTrue(target.conversations.isEmpty())
    }

    @Test
    fun exportRefusesToWriteAnArchiveTheImporterWouldReject() = runTest {
        val huge = PortableFixtures.conversation(
            "c1",
            messages = listOf(
                PortableFixtures.message("m1", role = "USER", content = "x".repeat(21 * 1024 * 1024), finalizedAtEpochMs = 1_000),
            ),
            selectedBranchId = "main",
        )
        val failure = runCatching { transfer(FakePortableStore(listOf(huge))).export() }.exceptionOrNull()
        assertTrue("expected PortableExportRejected, got $failure", failure is PortableExportRejected)
        assertTrue(failure!!.message!!.contains(PortableArchiveCodec.MAX_ARCHIVE_BYTES.toString()))
    }
}
