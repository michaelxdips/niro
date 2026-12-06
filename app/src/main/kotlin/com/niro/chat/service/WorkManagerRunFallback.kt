package com.niro.chat.service

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf

/**
 * Takes over a Run when Android refuses to start the foreground service.
 *
 * Android 12+ forbids a background foreground-service start, and Android 15+ can refuse a dataSync
 * service outright. Returning `false` from the platform would leave the turn half-written with no
 * owner, so the same Run is enqueued as unique work instead: `KEEP` means a duplicate schedule cannot
 * restart a resumable turn twice, and the work itself is exponential-backoff with network required,
 * because every resumable run needs the provider.
 *
 * The worker does not re-run the turn here. It hands the Run back to [AgentRunBridgeProvider], which
 * the chat installs: the bridge owns the engine, and a worker that duplicated that logic would be a
 * second, silent implementation of the loop.
 */
class WorkManagerRunFallback(context: Context) : BackgroundRunFallback {

    private val appContext = context.applicationContext

    override fun schedule(runId: String): Boolean = runCatching {
        val request = OneTimeWorkRequestBuilder<ResumeRunWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setInputData(workDataOf(ResumeRunWorker.KEY_RUN_ID to runId))
            .build()
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork(workName(runId), ExistingWorkPolicy.KEEP, request)
        true
    }.getOrDefault(false)

    private fun workName(runId: String): String = "niro-run-$runId"
}

/**
 * Marks the Run as resumable and lets the app own the continuation.
 *
 * A worker cannot resurrect a conversation by itself: the transcript lives in Room and the user must
 * see the banner before anything continues. So the work writes the interruption fact through the same
 * bridge the notification action uses, and finishes. Nothing here fakes progress.
 */
class ResumeRunWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val runId = inputData.getString(KEY_RUN_ID) ?: return Result.failure()
        val bridge = AgentRunBridgeProvider.bridge ?: return Result.retry()
        val checkpoint = bridge.flushCheckpoint(runId) ?: return Result.success()
        val written = com.niro.data.database.RunEvents.append(
            checkpoint.toEvent(com.niro.data.database.RunEventKind.FOREGROUND_TIMEOUT),
        )
        // Without a durable event the banner cannot appear, so the attempt is retried rather than
        // reported as a success that never happened.
        return if (written) Result.success() else Result.retry()
    }

    companion object {
        const val KEY_RUN_ID: String = "com.niro.chat.extra.RUN_ID"
    }
}
