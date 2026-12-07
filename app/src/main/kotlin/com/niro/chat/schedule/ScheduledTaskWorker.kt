package com.niro.chat.schedule

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.niro.chat.MainActivity
import com.niro.chat.R
import com.niro.chat.service.NiroAgentForegroundService

/**
 * Runs one scheduled task firing.
 *
 * Notifications reflect the durable terminal [ScheduledFiringOutcome]:
 * - [ScheduledFiringOutcome.Succeeded]: posts success notification pointing to the exact firing/conversation/run.
 * - [ScheduledFiringOutcome.Failed]: posts failure notification and returns `Result.failure()`.
 * - [ScheduledFiringOutcome.Refused]: posts nothing (refused claim or superseded lease).
 */
class ScheduledTaskWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val repository = ScheduledTasksProvider.repository ?: return Result.failure()
        val force = inputData.getBoolean(KEY_FORCE, false)
        return runCatching { repository.runClaimed(taskId, force) }
            .fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is ScheduledFiringOutcome.Succeeded -> {
                            postNotification(
                                taskId = outcome.taskId,
                                succeeded = true,
                                firingId = outcome.firingId,
                                runId = outcome.runId,
                                conversationId = outcome.conversationId,
                            )
                            Result.success(
                                workDataOf(
                                    KEY_TASK_ID to outcome.taskId,
                                    EXTRA_FIRING_ID to outcome.firingId,
                                    EXTRA_RUN_ID to outcome.runId,
                                    NiroAgentForegroundService.EXTRA_CONVERSATION_ID to outcome.conversationId,
                                ),
                            )
                        }
                        is ScheduledFiringOutcome.Failed -> {
                            postNotification(
                                taskId = outcome.taskId,
                                succeeded = false,
                                firingId = outcome.firingId,
                                runId = null,
                                conversationId = null,
                            )
                            Result.failure(
                                workDataOf(
                                    KEY_TASK_ID to outcome.taskId,
                                    EXTRA_FIRING_ID to outcome.firingId,
                                    KEY_ERROR to outcome.reason,
                                ),
                            )
                        }
                        ScheduledFiringOutcome.Refused -> Result.success()
                    }
                },
                onFailure = { error ->
                    postNotification(taskId = taskId, succeeded = false, firingId = null, runId = null, conversationId = null)
                    Result.retry()
                },
            )
    }

    private fun postNotification(
        taskId: String,
        succeeded: Boolean,
        firingId: String?,
        runId: String?,
        conversationId: String?,
    ) {
        val appContext = applicationContext
        ensureChannel(appContext)
        val launchIntent = Intent(appContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(KEY_TASK_ID, taskId)
        if (!firingId.isNullOrBlank()) launchIntent.putExtra(EXTRA_FIRING_ID, firingId)
        if (!runId.isNullOrBlank()) launchIntent.putExtra(EXTRA_RUN_ID, runId)
        if (!conversationId.isNullOrBlank()) {
            launchIntent.putExtra(NiroAgentForegroundService.EXTRA_CONVERSATION_ID, conversationId)
        }
        val open = PendingIntent.getActivity(
            appContext,
            (taskId.hashCode() and 0x7FFFFFF) + 100,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = appContext.getString(
            if (succeeded) R.string.niro_schedule_done_title else R.string.niro_schedule_fail_title,
        )
        val text = appContext.getString(
            if (succeeded) R.string.niro_schedule_done_text else R.string.niro_schedule_fail_text,
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_niro_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        runCatching {
            NotificationManagerCompat.from(appContext)
                .notify((taskId.hashCode() and 0x7FFFFFF) + BASE_NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.niro_schedule_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.niro_schedule_channel_desc)
            },
        )
    }

    companion object {
        const val CHANNEL_ID: String = "niro_scheduled_tasks"
        const val KEY_TASK_ID: String = "com.niro.chat.extra.SCHEDULED_TASK_ID"
        const val KEY_FORCE: String = "com.niro.chat.extra.SCHEDULED_TASK_FORCE"
        const val EXTRA_FIRING_ID: String = "com.niro.chat.extra.SCHEDULED_FIRING_ID"
        const val EXTRA_RUN_ID: String = "com.niro.chat.extra.SCHEDULED_RUN_ID"
        const val KEY_ERROR: String = "error"
        private const val BASE_NOTIFICATION_ID = 5100
    }
}
