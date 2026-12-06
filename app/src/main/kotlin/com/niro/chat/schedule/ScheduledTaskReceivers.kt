package com.niro.chat.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Delivers one AlarmManager firing into the same path WorkManager uses.
 *
 * The alarm exists because WorkManager's own database can be missing or unreadable (a fresh install
 * whose initializer failed, a restored device). Turning the alarm into the same one-time work means
 * one code path runs tasks, whichever mechanism woke it.
 */
class ScheduledTaskAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val taskId = intent.getStringExtra(ScheduledTaskWorker.KEY_TASK_ID) ?: return
        TaskScheduler(context.applicationContext).arm(taskId, System.currentTimeMillis())
    }

    companion object {
        /** Namespaced so it can never collide with a platform or third-party broadcast. */
        const val ACTION_FIRE: String = "com.niro.chat.action.SCHEDULED_TASK_FIRE"
    }
}

/**
 * Re-arms every task after a reboot, an app update, or a time zone change.
 *
 * A `running` row at boot means the process died mid-run, so it is reset to `active` first: a task
 * must never stay stuck claiming a run that no longer exists. Nothing here runs a task that was
 * missed while the device was off; the next fire time is recomputed from now, so a task cannot
 * silently fire a burst to "catch up".
 */
class ScheduledTaskBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val repository = ScheduledTasksProvider.repository ?: return
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                repository.resetInterrupted()
                repository.rearmAll()
            } catch (_: Exception) {
                // Nothing durable to report: the next boot or app start retries the same repair. A
                // crash here would crash the receiver for every other app broadcast too.
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        val HANDLED_ACTIONS: Set<String> = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
        )
    }
}
