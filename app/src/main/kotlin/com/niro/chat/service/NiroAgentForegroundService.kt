package com.niro.chat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.niro.chat.MainActivity
import com.niro.chat.R
import com.niro.data.database.RunEventEntity
import com.niro.data.database.RunEventKind
import com.niro.data.database.RunEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps a long agent turn alive while the app is in the background.
 *
 * `foregroundServiceType="dataSync"` is a time-boxed type: Android 15 calls [onTimeout] when the
 * slice is spent, and a service that does not stop itself in response gets
 * `ForegroundServiceDidNotStopInTimeException`. [onTimeout] therefore flushes the live checkpoint
 * into `run_events`, posts a notification that the turn can be resumed, and stops itself with the
 * exact `startId` the platform passed in. Nothing is left for the system to kill.
 *
 * The service owns no engine: it talks to the chat session through [AgentRunBridgeProvider] and
 * writes only the append-only event log. A missing bridge is reported as a failed flush (the
 * notification still appears); it is never silently treated as success.
 */
class NiroAgentForegroundService : Service() {

    private var activeRunId: String = ""
    private var activeConversationId: String = ""
    private var activeMessageId: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_CANCEL) {
            handleCancel(intent, startId)
            return START_NOT_STICKY
        }
        val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        if (runId.isEmpty()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        activeRunId = runId
        activeConversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID).orEmpty()
        activeMessageId = intent.getStringExtra(EXTRA_MESSAGE_ID).orEmpty()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            progressNotification(runId),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
        return START_NOT_STICKY
    }

    /** Android 15+: the dataSync slice is over. Flush, notify, stop. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        finishAsInterrupted(startId)
    }

    /** Android 14 path; the two-argument callback calls the same handler on 15+. */
    override fun onTimeout(startId: Int) {
        finishAsInterrupted(startId)
    }

    private fun finishAsInterrupted(startId: Int) {
        val runId = activeRunId
        val checkpoint = flushCheckpoint(runId)
        postResumableNotification(runId, checkpoint?.conversationId ?: activeConversationId)
        // Always stop with the id the platform named; this is the call that prevents
        // ForegroundServiceDidNotStopInTimeException.
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun flushCheckpoint(runId: String): AgentCheckpoint? {
        if (runId.isEmpty()) return null
        return runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(FLUSH_TIMEOUT_MS) {
                val checkpoint = AgentRunBridgeProvider.bridge?.flushCheckpoint(runId)
                val event = checkpoint?.toEvent(RunEventKind.FOREGROUND_TIMEOUT, System.currentTimeMillis())
                    ?: RunEventEntity(
                        runId = runId,
                        conversationId = activeConversationId,
                        messageId = activeMessageId,
                        kind = RunEventKind.FOREGROUND_TIMEOUT,
                        payload = null,
                        createdAtEpochMs = System.currentTimeMillis(),
                    )
                runCatching { RunEvents.append(event) }
                checkpoint
            }
        }
    }

    private fun handleCancel(intent: Intent, startId: Int) {
        val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        if (runId.isNotEmpty()) {
            runCatching { AgentRunBridgeProvider.bridge?.cancel(runId) }
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(FLUSH_TIMEOUT_MS) {
                    runCatching {
                        RunEvents.append(
                            RunEventEntity(
                                runId = runId,
                                conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID).orEmpty(),
                                messageId = intent.getStringExtra(EXTRA_MESSAGE_ID).orEmpty(),
                                kind = RunEventKind.STOPPED_MID_ROUND,
                                payload = """{"source":"notification_action"}""",
                                createdAtEpochMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
            }
        }
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun progressNotification(runId: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_RUN_ID, runId)
                .apply {
                    if (activeConversationId.isNotBlank()) putExtra(EXTRA_CONVERSATION_ID, activeConversationId)
                },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(
            this,
            REQUEST_CANCEL,
            cancelIntent(runId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_niro_tile)
            .setContentTitle(getString(R.string.niro_agent_notification_progress_title))
            .setContentText(getString(R.string.niro_agent_notification_progress_text))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.niro_cancel), cancel)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun postResumableNotification(runId: String, conversationId: String) {
        val open = PendingIntent.getActivity(
            this,
            REQUEST_RESUME,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_RUN_ID, runId)
                .putExtra(EXTRA_CONVERSATION_ID, conversationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_niro_tile)
            .setContentTitle(getString(R.string.niro_agent_notification_paused_title))
            .setContentText(getString(R.string.niro_agent_notification_paused_text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_RESUME_ID, notification) }
    }

    private fun cancelIntent(runId: String): Intent =
        Intent(this, NiroAgentForegroundService::class.java)
            .setAction(ACTION_CANCEL)
            .putExtra(EXTRA_RUN_ID, runId)
            .putExtra(EXTRA_CONVERSATION_ID, activeConversationId)
            .putExtra(EXTRA_MESSAGE_ID, activeMessageId)

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.niro_agent_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.niro_agent_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_RUN: String = "com.niro.chat.action.RUN_AGENT"
        const val ACTION_CANCEL: String = "com.niro.chat.action.CANCEL_AGENT"

        const val EXTRA_RUN_ID: String = "com.niro.chat.extra.RUN_ID"
        const val EXTRA_CONVERSATION_ID: String = "com.niro.chat.extra.CONVERSATION_ID"
        const val EXTRA_MESSAGE_ID: String = "com.niro.chat.extra.MESSAGE_ID"

        const val CHANNEL_ID: String = "niro_agent_runs"

        private const val NOTIFICATION_ID = 4101
        private const val NOTIFICATION_RESUME_ID = 4102
        private const val REQUEST_OPEN = 4103
        private const val REQUEST_CANCEL = 4104
        private const val REQUEST_RESUME = 4105

        /** The checkpoint write is a small SQLite insert; never let a stuck disk outlive the slice. */
        private const val FLUSH_TIMEOUT_MS = 5_000L

        /**
         * Installed by the composition root once WorkManager is a dependency. Returning false is an
         * honest "not scheduled" and surfaces as [ForegroundStartOutcome.REFUSED].
         */
        @Volatile
        var backgroundFallback: BackgroundRunFallback = BackgroundRunFallback { false }

        /**
         * Starts the data-sync foreground service, or hands the Run to the background fallback when
         * Android refuses the start. The outcome is returned rather than swallowed so the caller can
         * queue the turn and keep the UI honest.
         */
        fun start(
            context: Context,
            runId: String,
            conversationId: String,
            messageId: String,
        ): ForegroundStartOutcome {
            val intent = Intent(context, NiroAgentForegroundService::class.java)
                .setAction(ACTION_RUN)
                .putExtra(EXTRA_RUN_ID, runId)
                .putExtra(EXTRA_CONVERSATION_ID, conversationId)
                .putExtra(EXTRA_MESSAGE_ID, messageId)
            return SafeForegroundStart(
                startService = { ContextCompat.startForegroundService(context, intent) },
                fallback = backgroundFallback,
            ).start(runId)
        }
    }
}
