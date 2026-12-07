package com.niro.chat.data.portability

import com.niro.chat.data.backup.AutoBackupCoordinator
import com.niro.chat.data.backup.AutoBackupOutcome
import com.niro.chat.data.backup.AutoBackupPipeline
import com.niro.chat.data.backup.AutoBackupSettings
import com.niro.chat.data.backup.AutoBackupStore
import com.niro.chat.data.backup.BackupDocument
import com.niro.chat.data.backup.BackupFile
import com.niro.chat.data.backup.BackupRetention
import com.niro.chat.data.backup.BackupStorage
import com.niro.core.model.RunState
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave2PortableBackupValidationTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun transfer(store: PortableChatStore) = PortableTransfer(
        store = store,
        appVersionName = PortableFixtures.APP_VERSION_NAME,
        appVersionCode = PortableFixtures.APP_VERSION_CODE,
        nowEpochMs = { PortableFixtures.EXPORTED_AT },
    )

    @Test
    fun exportRefusesNonTerminalRunsAcrossAllFormats() = runTest {
        val active = PortableFixtures.conversation(
            id = "c-active",
            messages = listOf(
                PortableFixtures.message("m1", branch = "main", role = "USER", content = "run tool", createdAt = 1_000),
                PortableFixtures.message("m2", parent = "m1", branch = "main", role = "ASSISTANT", content = "", createdAt = 1_100, runId = "r1", status = "streaming"),
            ),
            runs = listOf(
                PortableFixtures.run(
                    id = "r1",
                    userMessageId = "m1",
                    assistantMessageId = "m2",
                    state = RunState.WAITING_FOR_TOOL.name,
                    started = 1_000,
                    ended = null,
                ),
            ),
            selectedBranchId = "main",
        )
        val store = FakePortableStore(listOf(active))
        PortableExportFormat.entries.forEach { format ->
            val failure = runCatching { transfer(store).export(format) }.exceptionOrNull()
            assertTrue("expected PortableExportRejected for $format, got $failure", failure is PortableExportRejected)
        }
    }

    @Test
    fun exportRefusesDanglingParentAcrossAllFormats() = runTest {
        val broken = PortableFixtures.conversation(
            id = "c-broken",
            messages = listOf(
                PortableFixtures.message("m2", parent = "missing-parent", branch = "main", role = "USER", content = "orphan", createdAt = 1_000),
            ),
            selectedBranchId = "main",
        )
        val store = FakePortableStore(listOf(broken))
        PortableExportFormat.entries.forEach { format ->
            val failure = runCatching { transfer(store).export(format) }.exceptionOrNull()
            assertTrue("expected PortableExportRejected for $format, got $failure", failure is PortableExportRejected)
        }
    }

    @Test
    fun uniqueBackupNamesStayDistinctAndProtectedDuringPrune() {
        val first = BackupRetention.uniqueFileNameFor(1_700_000_000_000L, "manual-1")
        val second = BackupRetention.uniqueFileNameFor(1_700_000_000_000L, "periodic-2")
        assertNotEquals(first, second)
        assertTrue(BackupRetention.isOurs(first))
        assertTrue(BackupRetention.isOurs(second))

        // Protected freshly verified file must never expire even when provider reports lastModifiedMs = 0L.
        val files = listOf(
            BackupFile(first, lastModifiedMs = 0L),
            BackupFile("niro-backup-20260101T000000Z.json", lastModifiedMs = 9_999L),
            BackupFile("niro-backup-20260102T000000Z.json", lastModifiedMs = 10_000L),
            BackupFile("user-notes.txt", lastModifiedMs = 1L),
        )
        val expired = BackupRetention.expired(files, keepCopies = 1, protectedNames = setOf(first))
        assertFalse(expired.any { it.name == first })
        assertFalse(expired.any { it.name == "user-notes.txt" })
        assertEquals(
            setOf("niro-backup-20260101T000000Z.json", "niro-backup-20260102T000000Z.json"),
            expired.map { it.name }.toSet(),
        )
    }

    @Test
    fun pipelineVerifiesReadBackPrunesOldCopiesAndRecordsSuccess() = runTest {
        val settingsFile = File(folder.root, "auto-backup.json")
        val store = AutoBackupStore(settingsFile)
        store.write(AutoBackupSettings(enabled = true, treeUri = "content://tree/backups", keepCopies = 2))

        val storage = FakeBackupStorage().apply {
            seed("niro-backup-20260101T000000Z.json", validArchiveJson(), lastModifiedMs = 100L)
            seed("niro-backup-20260102T000000Z.json", validArchiveJson(), lastModifiedMs = 200L)
        }
        val exported = validArchiveJson()

        val outcome = AutoBackupPipeline.run(
            store = store,
            storage = storage,
            keepCopies = 2,
            exportText = { exported },
            nowEpochMs = { 1_700_000_000_000L },
            discriminator = { "ok1" },
        )

        assertTrue("expected Succeeded, got $outcome", outcome is AutoBackupOutcome.Succeeded)
        val succeeded = outcome as AutoBackupOutcome.Succeeded
        assertTrue(storage.files.containsKey(succeeded.handle))
        assertEquals(listOf("niro-backup-20260101T000000Z.json"), succeeded.prunedNames)
        assertEquals(setOf(succeeded.fileName, "niro-backup-20260102T000000Z.json"), storage.names())
        val updated = store.read()
        assertEquals(1_700_000_000_000L, updated.lastBackupAtEpochMs)
        assertNull(updated.lastError)
    }

    @Test
    fun pipelineMidWriteFailurePreservesExistingBackupsAndPriorTimestamp() = runTest {
        val settingsFile = File(folder.root, "auto-backup.json")
        val store = AutoBackupStore(settingsFile)
        store.write(
            AutoBackupSettings(
                enabled = true,
                treeUri = "content://tree/backups",
                keepCopies = 1,
                lastBackupAtEpochMs = 500L,
            ),
        )

        val storage = FakeBackupStorage(failOnWrite = true).apply {
            seed("niro-backup-20260101T000000Z.json", validArchiveJson(), lastModifiedMs = 100L)
        }

        val outcome = AutoBackupPipeline.run(
            store = store,
            storage = storage,
            keepCopies = 1,
            exportText = { validArchiveJson() },
            nowEpochMs = { 1_700_000_000_000L },
            discriminator = { "iofail" },
        )

        assertTrue(outcome is AutoBackupOutcome.Failed)
        assertEquals(setOf("niro-backup-20260101T000000Z.json"), storage.names())
        assertEquals(0, storage.deletedNames.size)
        val updated = store.read()
        assertEquals(500L, updated.lastBackupAtEpochMs)
        assertFalse(updated.lastError.isNullOrBlank())
    }

    @Test
    fun pipelineCorruptReadBackDeletesBadFileAndSkipsPrune() = runTest {
        val settingsFile = File(folder.root, "auto-backup.json")
        val store = AutoBackupStore(settingsFile)
        store.write(
            AutoBackupSettings(
                enabled = true,
                treeUri = "content://tree/backups",
                keepCopies = 1,
                lastBackupAtEpochMs = 700L,
            ),
        )

        val storage = FakeBackupStorage(corruptReadBack = true).apply {
            seed("niro-backup-20260101T000000Z.json", validArchiveJson(), lastModifiedMs = 100L)
        }

        val outcome = AutoBackupPipeline.run(
            store = store,
            storage = storage,
            keepCopies = 1,
            exportText = { validArchiveJson() },
            nowEpochMs = { 1_700_000_000_000L },
            discriminator = { "corrupt" },
        )

        assertTrue(outcome is AutoBackupOutcome.Failed)
        // Corrupt newly written file was deleted; existing verified good backup was NOT pruned.
        assertEquals(setOf("niro-backup-20260101T000000Z.json"), storage.names())
        assertEquals(listOf(BackupRetention.uniqueFileNameFor(1_700_000_000_000L, "corrupt")), storage.deletedNames)
        val updated = store.read()
        assertEquals(700L, updated.lastBackupAtEpochMs)
        assertFalse(updated.lastError.isNullOrBlank())
    }

    @Test
    fun concurrentBackupRunsSerializeAndKeepLatestVerifiedBackup() = runTest {
        val settingsFile = File(folder.root, "auto-backup.json")
        val store = AutoBackupStore(settingsFile)
        store.write(AutoBackupSettings(enabled = true, treeUri = "content://tree/backups", keepCopies = 1))

        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val exportCalls = AtomicInteger(0)
        val overlapObserved = AtomicInteger(0)
        val activeCalls = AtomicInteger(0)
        val storage = FakeBackupStorage()
        val counter = AtomicInteger(0)

        val firstJob = async {
            AutoBackupPipeline.run(
                store = store,
                storage = storage,
                keepCopies = 1,
                exportText = {
                    val active = activeCalls.incrementAndGet()
                    if (active > 1) overlapObserved.incrementAndGet()
                    val idx = exportCalls.incrementAndGet()
                    if (idx == 1) {
                        firstEntered.complete(Unit)
                        releaseFirst.await()
                    }
                    activeCalls.decrementAndGet()
                    validArchiveJson()
                },
                nowEpochMs = { 1_700_000_000_000L },
                discriminator = { "run${counter.incrementAndGet()}" },
                mutex = AutoBackupCoordinator.mutex,
            )
        }
        firstEntered.await()

        val secondJob = async {
            AutoBackupPipeline.run(
                store = store,
                storage = storage,
                keepCopies = 1,
                exportText = {
                    val active = activeCalls.incrementAndGet()
                    if (active > 1) overlapObserved.incrementAndGet()
                    exportCalls.incrementAndGet()
                    activeCalls.decrementAndGet()
                    validArchiveJson()
                },
                nowEpochMs = { 1_700_000_000_000L },
                discriminator = { "run${counter.incrementAndGet()}" },
                mutex = AutoBackupCoordinator.mutex,
            )
        }
        kotlinx.coroutines.yield()
        assertEquals(1, exportCalls.get())
        releaseFirst.complete(Unit)

        val firstOutcome = firstJob.await() as AutoBackupOutcome.Succeeded
        val secondOutcome = secondJob.await() as AutoBackupOutcome.Succeeded
        assertEquals(0, overlapObserved.get())
        assertNotEquals(firstOutcome.fileName, secondOutcome.fileName)
        assertEquals(setOf(secondOutcome.fileName), storage.names())
    }

    private suspend fun validArchiveJson(): String =
        transfer(FakePortableStore(PortableFixtures.conversations())).export()

    private class FakeBackupStorage(
        private val failOnWrite: Boolean = false,
        private val corruptReadBack: Boolean = false,
    ) : BackupStorage {

        data class Entry(val name: String, var content: String, val lastModifiedMs: Long)

        val files = linkedMapOf<String, Entry>()
        val deletedNames = mutableListOf<String>()
        private var nextClock = 1_000L

        fun seed(name: String, content: String, lastModifiedMs: Long) {
            files["handle-$name"] = Entry(name, content, lastModifiedMs)
        }

        fun names(): Set<String> = files.values.mapTo(linkedSetOf()) { it.name }

        override suspend fun write(name: String, text: String): Result<String> = runCatching {
            if (failOnWrite) throw IOException("simulated mid-write IO failure")
            val handle = "handle-$name"
            val stored = if (corruptReadBack) "{corrupt-truncated" else text
            files[handle] = Entry(name, stored, nextClock++)
            handle
        }

        override suspend fun read(handle: String, maxBytes: Long): Result<String> = runCatching {
            files[handle]?.content ?: throw IOException("missing handle $handle")
        }

        override suspend fun delete(handle: String): Boolean {
            val removed = files.remove(handle) ?: return false
            deletedNames += removed.name
            return true
        }

        override suspend fun list(): List<BackupDocument> =
            files.entries.map { (handle, entry) ->
                BackupDocument(name = entry.name, handle = handle, lastModifiedMs = entry.lastModifiedMs)
            }
    }
}
