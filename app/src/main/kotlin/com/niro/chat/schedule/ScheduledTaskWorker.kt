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
import com.niro.chat.MainActivity
import com.niro.chat.R

/**
 * Runs one scheduled task firing.
 *
 * The worker owns nothing: it reads the task id from its input, asks the repository to claim and run
 * it, and finishes. A refused claim is a normal outcome (the task was paused, deleted, or another
 * firing already took it), so it is reported as success. Only an exception retries, and WorkManager
 * bounds that with its own backoff.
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
                onSuccess = { ran ->
                    if (ran) postNotification(taskId, succeeded = true)
                    Result.success()
                },
                onFailure = {
                    postNotification(taskId, succeeded = false)
                    Result.retry()
                },
            )
    }

    private fun postNotification(taskId: String, succeeded: Boolean) {
        val appContext = applicationContext
        ensureChannel(appContext)
        val open = PendingIntent.getActivity(
            appContext,
            (taskId.hashCode() and 0x7FFFFFF) + 100,
            Intent(appContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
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
        private const val BASE_NOTIFICATION_ID = 5100
    }
}
