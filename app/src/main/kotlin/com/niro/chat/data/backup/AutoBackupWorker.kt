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
import com.niro.chat.data.portability.PortableTransfer
import com.niro.chat.data.portability.RoomPortableChatStore
import java.io.File
import java.util.concurrent.TimeUnit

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
        val export = runCatching {
            PortableTransfer(
                store = RoomPortableChatStore(application.container.database),
                appVersionName = version.first,
                appVersionCode = version.second,
            ).export()
        }.getOrElse { error ->
            return failBackup(store, error.message ?: "Export failed.")
        }
        val now = System.currentTimeMillis()
        val writer = SafBackupWriter(application.contentResolver)
        val written = writer.write(treeUri, BackupRetention.fileNameFor(now), export)
            .getOrElse { error ->
                return failBackup(store, error.message ?: "Backup write failed.")
            }
        writer.prune(treeUri, settings.keepCopies)
        store.recordBackupSuccess(now)
        return Result.success(workDataOf(KEY_DOCUMENT to written.toString()))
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
