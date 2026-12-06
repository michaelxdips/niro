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

/**
 * Arms a scheduled task so it fires without the app being open.
 *
 * WorkManager is the first choice because it survives process death and respects Doze. AlarmManager
 * is the fallback for the case WorkManager cannot be used at all (its initializer not installed, its
 * database unreadable): a task the user created must not silently stop existing because a library
 * failed to start. `setExactAndAllowWhileIdle` is used only when the platform grants exact alarms;
 * otherwise the inexact variant is armed and the worker runs as soon as the system allows.
 *
 * Neither path runs the task itself: both deliver a broadcast or a worker with the task id, and the
 * claim in [ScheduledTaskSql] decides whether that firing owns a run.
 */
class TaskScheduler(private val context: Context) {

    /**
     * Schedules the next firing. Returns true when WorkManager accepted the work, false when the
     * alarm fallback was armed instead. Both are "scheduled"; the return value is for the caller's
     * status text, not a success flag.
     */
    fun arm(taskId: String, atEpochMs: Long, force: Boolean = false): Boolean {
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
            // KEEP: only pending work blocks a new request, so re-arming after a completed run still
            // updates the delay, while an in-flight run is never cancelled by a re-arm.
            WorkManager.getInstance(context).enqueueUniqueWork(workName(taskId), ExistingWorkPolicy.KEEP, request)
            true
        }.getOrDefault(false)
        if (!accepted) armAlarm(taskId, atEpochMs)
        return accepted
    }

    /** The AlarmManager path, on its own so the boot receiver can arm it unconditionally. */
    fun armAlarm(taskId: String, atEpochMs: Long) {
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

    fun cancel(taskId: String) {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(workName(taskId)) }
        val manager = context.getSystemService(AlarmManager::class.java)
        alarmIntent(taskId)?.let { manager?.cancel(it) }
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

        /** Stable per task, so re-arming replaces the pending alarm instead of stacking one. */
        fun requestCode(taskId: String): Int = taskId.hashCode() and 0x7FFFFFF
    }
}
