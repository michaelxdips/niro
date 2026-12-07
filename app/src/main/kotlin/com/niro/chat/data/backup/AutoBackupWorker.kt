package com.niro.chat.data.backup

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.niro.chat.NiroApplication
import com.niro.chat.data.portability.DuplicatePolicy
import com.niro.chat.data.portability.ImportPlan
import com.niro.chat.data.portability.PortableArchiveCodec
import com.niro.chat.data.portability.PortableImportRules
import com.niro.chat.data.portability.PortableTransfer
import com.niro.chat.data.portability.RoomPortableChatStore
import com.niro.chat.data.portability.StoredIds
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class BackupDocument(
    val name: String,
    val handle: String,
    val lastModifiedMs: Long,
)

interface BackupStorage {
    suspend fun write(name: String, text: String): Result<String>
    suspend fun read(handle: String, maxBytes: Long): Result<String>
    suspend fun delete(handle: String): Boolean
    suspend fun list(): List<BackupDocument>
}

class SafBackupStorage(
    private val writer: SafBackupWriter,
    private val treeUri: Uri,
) : BackupStorage {

    override suspend fun write(name: String, text: String): Result<String> =
        writer.write(treeUri, name, text).map { it.toString() }

    override suspend fun read(handle: String, maxBytes: Long): Result<String> =
        writer.read(Uri.parse(handle), maxBytes)

    override suspend fun delete(handle: String): Boolean =
        writer.delete(Uri.parse(handle))

    override suspend fun list(): List<BackupDocument> =
        writer.list(treeUri).map { doc ->
            BackupDocument(
                name = doc.name,
                handle = doc.uri.toString(),
                lastModifiedMs = doc.lastModifiedMs,
            )
        }
}

object AutoBackupCoordinator {
    val mutex: Mutex = Mutex()
}

sealed interface AutoBackupOutcome {
    data class Succeeded(
        val handle: String,
        val fileName: String,
        val prunedNames: List<String>,
    ) : AutoBackupOutcome

    data class Failed(val message: String) : AutoBackupOutcome
}

object AutoBackupPipeline {

    suspend fun run(
        store: AutoBackupStore,
        storage: BackupStorage,
        keepCopies: Int,
        exportText: suspend () -> String,
        nowEpochMs: () -> Long = System::currentTimeMillis,
        discriminator: () -> String = { UUID.randomUUID().toString().replace("-", "").take(8) },
        mutex: Mutex = AutoBackupCoordinator.mutex,
    ): AutoBackupOutcome = mutex.withLock {
        val exported = try {
            exportText()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val message = error.message ?: "Export failed."
            store.recordBackupFailure(message)
            return@withLock AutoBackupOutcome.Failed(message)
        }

        val expectedArchive = when (val decoded = PortableArchiveCodec.decode(exported)) {
            is PortableArchiveCodec.DecodeResult.Decoded -> decoded.archive
            is PortableArchiveCodec.DecodeResult.Rejected -> {
                val message = decoded.rejection.userMessage
                store.recordBackupFailure(message)
                return@withLock AutoBackupOutcome.Failed(message)
            }
        }

        val now = nowEpochMs()
        val fileName = BackupRetention.uniqueFileNameFor(now, discriminator())
        val handle = storage.write(fileName, exported).getOrElse { error ->
            val message = error.message ?: "Backup write failed."
            store.recordBackupFailure(message)
            return@withLock AutoBackupOutcome.Failed(message)
        }

        val readBack = storage.read(handle, PortableArchiveCodec.MAX_ARCHIVE_BYTES).getOrElse { error ->
            storage.delete(handle)
            val message = error.message ?: "Backup verification read failed."
            store.recordBackupFailure(message)
            return@withLock AutoBackupOutcome.Failed(message)
        }

        val verified = when (val decoded = PortableArchiveCodec.decode(readBack)) {
            is PortableArchiveCodec.DecodeResult.Decoded -> {
                val plan = PortableImportRules.plan(decoded.archive, StoredIds.EMPTY, DuplicatePolicy.REFUSE)
                plan is ImportPlan.Write && decoded.archive == expectedArchive
            }
            is PortableArchiveCodec.DecodeResult.Rejected -> false
        }

        if (!verified) {
            storage.delete(handle)
            val message = "Written backup failed integrity verification."
            store.recordBackupFailure(message)
            return@withLock AutoBackupOutcome.Failed(message)
        }

        val documents = storage.list()
        val byName = documents.associateBy { it.name }
        val expired = BackupRetention.expired(
            existing = documents.map { BackupFile(it.name, it.lastModifiedMs) },
            keepCopies = keepCopies,
            protectedNames = setOf(fileName),
        )
        val prunedNames = expired.mapNotNull { candidate ->
            val doc = byName[candidate.name] ?: return@mapNotNull null
            if (storage.delete(doc.handle)) doc.name else null
        }

        store.recordBackupSuccess(now)
        AutoBackupOutcome.Succeeded(
            handle = handle,
            fileName = fileName,
            prunedNames = prunedNames,
        )
    }
}

/**
 * One scheduled backup run.
 *
 * The body is the same export the portable transfer screen writes, sent into the SAF tree the user
 * chose. It refuses to run when the opt-in is off, when no folder is stored, when the database this
 * build cannot open, or when the export is larger than the archive ceiling. Each refusal returns a
 * failure with a message the screen can display; none of them silently "succeed".
 */
class AutoBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = AutoBackupStore(File(applicationContext.filesDir, STORE_FILE))
        val settings = store.read()
        val forced = inputData.getBoolean(KEY_FORCE, false)
        if (!settings.enabled && !forced) {
            // A schedule can outlive the setting that armed it (for example after a restore). Cancel
            // it here instead of waking once a day to do nothing.
            WorkManager.getInstance(applicationContext).cancelUniqueWork(AutoBackupScheduler.UNIQUE_NAME)
            return Result.success()
        }
        val treeUri = settings.treeUri
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: return failBackup(store, "No backup folder is chosen.")
        val application = applicationContext as? NiroApplication
            ?: return Result.retry()
        if (application.container.databaseOpenError != null) {
            return failBackup(store, "The conversation database could not be opened.")
        }
        val version = packageVersion()
        val outcome = AutoBackupPipeline.run(
            store = store,
            storage = SafBackupStorage(SafBackupWriter(application.contentResolver), treeUri),
            keepCopies = settings.keepCopies,
            exportText = {
                PortableTransfer(
                    store = RoomPortableChatStore(application.container.database),
                    appVersionName = version.first,
                    appVersionCode = version.second,
                ).export()
            },
        )
        return when (outcome) {
            is AutoBackupOutcome.Succeeded -> Result.success(workDataOf(KEY_DOCUMENT to outcome.handle))
            is AutoBackupOutcome.Failed -> Result.failure(workDataOf(KEY_ERROR to outcome.message))
        }
    }

    private fun failBackup(store: AutoBackupStore, message: String): Result {
        store.recordBackupFailure(message)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    private fun packageVersion(): Pair<String, Int> = runCatching {
        val info = applicationContext.packageManager.getPackageInfo(applicationContext.packageName, 0)
        val code = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
        (info.versionName ?: "0") to code
    }.getOrDefault("0" to 0)

    companion object {
        const val STORE_FILE = "auto-backup.json"
        const val KEY_ERROR = "error"
        const val KEY_DOCUMENT = "document"
        const val KEY_FORCE = "force"
    }
}

/**
 * Arms or cancels the periodic job.
 *
 * `UPDATE` keeps one unique job whose interval and constraints follow the stored settings, so the
 * user changing the interval cannot leave two schedules running.
 */
object AutoBackupScheduler {

    const val UNIQUE_NAME = "niro-auto-backup"
    const val RUN_NOW_NAME = "niro-auto-backup-now"

    fun apply(context: Context, settings: AutoBackupSettings) {
        val work = WorkManager.getInstance(context)
        if (!settings.canSchedule()) {
            work.cancelUniqueWork(UNIQUE_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            settings.intervalHours.toLong(),
            TimeUnit.HOURS,
        )
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .addTag(UNIQUE_NAME)
            .build()
        work.enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * One manual run, independent of the schedule.
     *
     * It deliberately does not touch the periodic job: pressing "back up now" must not arm a daily
     * backup the user turned off. The worker gets [AutoBackupWorker.KEY_FORCE] so it runs even while
     * the schedule is off, and still refuses without a folder.
     */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<AutoBackupWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInputData(workDataOf(AutoBackupWorker.KEY_FORCE to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(RUN_NOW_NAME, ExistingWorkPolicy.REPLACE, request)
    }
}
