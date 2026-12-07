package com.niro.chat.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

interface TaskSchedulePort {
    fun arm(taskId: String, atEpochMs: Long, force: Boolean = false): Boolean
    fun armAlarm(taskId: String, atEpochMs: Long)
    fun cancel(taskId: String)
}

/**
 * Arms a scheduled task so it fires without the app being open.
 *
 * Scheduled cron slots use `workName(taskId)` with `ExistingWorkPolicy.REPLACE` so recalculated next
 * fire times update the slot cleanly, whereas manual Run Now requests (`force = true`) use
 * `manualWorkName(taskId)` with `ExistingWorkPolicy.KEEP` so neither drops the other.
 */
class TaskScheduler(private val context: Context) : TaskSchedulePort {

    override fun arm(taskId: String, atEpochMs: Long, force: Boolean): Boolean {
        val delayMs = (atEpochMs - System.currentTimeMillis()).coerceAtLeast(0)
        val accepted = runCatching {
            val request = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(
                    workDataOf(
                        ScheduledTaskWorker.KEY_TASK_ID to taskId,
                        ScheduledTaskWorker.KEY_FORCE to force,
                    ),
                )
                .addTag(TAG)
                .build()
            val uniqueName = if (force) manualWorkName(taskId) else workName(taskId)
            val policy = if (force) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(uniqueName, policy, request)
            true
        }.getOrDefault(false)
        if (!accepted && !force) armAlarm(taskId, atEpochMs)
        return accepted
    }

    /** The AlarmManager path, on its own so the boot receiver can arm it unconditionally. */
    override fun armAlarm(taskId: String, atEpochMs: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = alarmIntent(taskId) ?: return
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        runCatching {
            if (exact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMs, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMs, pending)
            }
        }
    }

    override fun cancel(taskId: String) {
        runCatching {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(workName(taskId))
            manager.cancelUniqueWork(manualWorkName(taskId))
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        alarmIntent(taskId)?.let { alarmManager?.cancel(it) }
    }

    private fun alarmIntent(taskId: String): PendingIntent? = runCatching {
        val intent = Intent(context, ScheduledTaskAlarmReceiver::class.java)
            .setAction(ScheduledTaskAlarmReceiver.ACTION_FIRE)
            .putExtra(ScheduledTaskWorker.KEY_TASK_ID, taskId)
        PendingIntent.getBroadcast(
            context,
            requestCode(taskId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }.getOrNull()

    companion object {
        const val TAG: String = "niro-scheduled-task"

        fun workName(taskId: String): String = "niro-task-$taskId"

        fun manualWorkName(taskId: String): String = "niro-task-now-$taskId"

        /** Stable per task, so re-arming replaces the pending alarm instead of stacking one. */
        fun requestCode(taskId: String): Int = taskId.hashCode() and 0x7FFFFFF
    }
}
