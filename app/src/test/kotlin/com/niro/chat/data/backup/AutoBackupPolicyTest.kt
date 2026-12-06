package com.niro.chat.data.backup

import androidx.work.WorkInfo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoBackupPolicyTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `file names are identifiable and time ordered`() {
        val name = BackupRetention.fileNameFor(0L)
        assertEquals("niro-backup-19700101T000000Z.json", name)
        assertTrue(BackupRetention.isOurs(name))
        assertFalse(BackupRetention.isOurs("photo.jpg"))
        assertFalse(BackupRetention.isOurs("niro-backup-.json"))
        assertFalse(BackupRetention.isOurs("niro-backup-x.txt"))
        assertTrue(BackupRetention.fileNameFor(0L) < BackupRetention.fileNameFor(86_400_000L))
    }

    @Test
    fun `retention keeps the newest copies and never touches foreign files`() {
        val files = listOf(
            BackupFile("niro-backup-20260101T000000Z.json", 100),
            BackupFile("niro-backup-20260102T000000Z.json", 200),
            BackupFile("niro-backup-20260103T000000Z.json", 300),
            BackupFile("niro-backup-20260104T000000Z.json", 400),
            BackupFile("holiday.jpg", 999),
        )
        val expired = BackupRetention.expired(files, keepCopies = 2)
        assertEquals(
            listOf("niro-backup-20260102T000000Z.json", "niro-backup-20260101T000000Z.json"),
            expired.map { it.name },
        )
        assertTrue(expired.none { it.name == "holiday.jpg" })
    }

    @Test
    fun `one copy is always kept`() {
        val files = listOf(
            BackupFile("niro-backup-20260101T000000Z.json", 10),
            BackupFile("niro-backup-20260102T000000Z.json", 20),
        )
        assertEquals(1, BackupRetention.expired(files, keepCopies = 0).size)
        assertEquals(0, BackupRetention.expired(emptyList(), 5).size)
    }

    @Test
    fun `settings refuse values the scheduler cannot honour`() {
        assertNotNull(AutoBackupSettings(intervalHours = 1).validationError())
        assertNotNull(AutoBackupSettings(keepCopies = 0).validationError())
        assertNotNull(AutoBackupSettings(keepCopies = 50).validationError())
        assertNull(AutoBackupSettings(enabled = true, treeUri = "content://tree/x", intervalHours = 24).validationError())
    }

    @Test
    fun `scheduling requires opt in, a folder and a valid interval`() {
        assertFalse(AutoBackupSettings().canSchedule())
        assertFalse(AutoBackupSettings(enabled = true).canSchedule())
        assertFalse(AutoBackupSettings(treeUri = "content://tree/x").canSchedule())
        assertTrue(
            AutoBackupSettings(enabled = true, treeUri = "content://tree/x", intervalHours = 12).canSchedule(),
        )
    }

    @Test
    fun `store update and worker result metadata preserve newer user settings`() {
        val file = File(folder.root, "auto-backup.json")
        val uiStore = AutoBackupStore(file)
        val workerStore = AutoBackupStore(file)

        uiStore.write(AutoBackupSettings(enabled = true, treeUri = "content://tree/a", intervalHours = 24, keepCopies = 5))
        // User updates interval and keepCopies while worker is exporting.
        uiStore.update { it.copy(intervalHours = 12, keepCopies = 3) }

        val afterSuccess = workerStore.recordBackupSuccess(1_700_000_000_000L)
        assertEquals(12, afterSuccess.intervalHours)
        assertEquals(3, afterSuccess.keepCopies)
        assertEquals(1_700_000_000_000L, afterSuccess.lastBackupAtEpochMs)
        assertNull(afterSuccess.lastError)

        // UI saves another tweak; timestamp must survive.
        val afterUiEdit = uiStore.update { it.copy(keepCopies = 7) }
        assertEquals(1_700_000_000_000L, afterUiEdit.lastBackupAtEpochMs)
        assertEquals(7, afterUiEdit.keepCopies)

        val afterFailure = workerStore.recordBackupFailure("SAF grant revoked")
        assertEquals("SAF grant revoked", afterFailure.lastError)
        assertEquals(1_700_000_000_000L, afterFailure.lastBackupAtEpochMs)
        assertEquals(7, afterFailure.keepCopies)
    }

    @Test
    fun `work status summary prioritizes active and manual failure states honestly`() {
        assertEquals(BackupWorkPhase.IDLE, summarizeBackupWork(emptyList(), emptyList()).phase)

        val running = summarizeBackupWork(
            manual = listOf(BackupWorkSnapshot(WorkInfo.State.RUNNING)),
            periodic = listOf(BackupWorkSnapshot(WorkInfo.State.ENQUEUED)),
        )
        assertEquals(BackupWorkPhase.RUNNING, running.phase)

        val manualFailed = summarizeBackupWork(
            manual = listOf(BackupWorkSnapshot(WorkInfo.State.FAILED, "Export failed.")),
            periodic = listOf(BackupWorkSnapshot(WorkInfo.State.ENQUEUED)),
        )
        assertEquals(BackupWorkPhase.FAILED, manualFailed.phase)
        assertEquals("Export failed.", manualFailed.error)

        val queued = summarizeBackupWork(
            manual = listOf(BackupWorkSnapshot(WorkInfo.State.ENQUEUED)),
            periodic = emptyList(),
        )
        assertEquals(BackupWorkPhase.ENQUEUED, queued.phase)

        val succeeded = summarizeBackupWork(
            manual = listOf(BackupWorkSnapshot(WorkInfo.State.SUCCEEDED)),
            periodic = emptyList(),
        )
        assertEquals(BackupWorkPhase.SUCCEEDED, succeeded.phase)

        val cancelled = summarizeBackupWork(
            manual = listOf(BackupWorkSnapshot(WorkInfo.State.CANCELLED)),
            periodic = emptyList(),
        )
        assertEquals(BackupWorkPhase.CANCELLED, cancelled.phase)
    }
}
