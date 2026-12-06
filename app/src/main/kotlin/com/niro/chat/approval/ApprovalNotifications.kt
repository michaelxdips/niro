package com.niro.chat.approval

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.niro.core.tools.PendingApproval
import com.niro.core.tools.PendingApprovalGate

/**
 * The lockscreen approval notification: what Niro wants to run, and two actions that resolve the
 * real pending call.
 *
 * The content is `VISIBILITY_PRIVATE` with an explicit public version that carries only the tool
 * name, because a tool call's arguments can name paths and URLs that do not belong on a lockscreen.
 * The actions are on the public version too, which is the point: the user can decide without
 * unlocking, and the decision travels through [LockscreenApprovalReceiver] into the same gate the
 * in-app dialog uses.
 *
 * `setTimeoutAfter` removes the notification when the approval expires. That is a removal, never an
 * approval: nothing here can complete a wait with `true`, and the gate refuses an Allow that arrives
 * after the deadline.
 */
class ApprovalNotifications(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)

    fun post(approval: PendingApproval) {
        ensureChannel()
        val allow = broadcast(approval.callId, LockscreenApprovalReceiver.ACTION_ALLOW_ONCE)
        val deny = broadcast(approval.callId, LockscreenApprovalReceiver.ACTION_DENY)
        val title = context.getString(com.niro.chat.R.string.niro_approval_title, approval.toolName)
        val inner = base(allow, deny)
            .setContentTitle(title)
            .setContentText(redact(approval.argumentsJson))
            .setStyle(NotificationCompat.BigTextStyle().bigText("${approval.toolName}\n${approval.argumentsJson}"))
        val publicVersion = base(allow, deny)
            .setContentTitle(title)
            .setContentText(context.getString(com.niro.chat.R.string.niro_approval_public_text))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        post(approval.callId, inner.setPublicVersion(publicVersion).build())
    }

    /** Replaces a notification whose action was refused, so the refusal is not silent. */
    fun postRefused(callId: String, reason: String) {
        ensureChannel()
        val notification = base(null, null)
            .setContentTitle(context.getString(com.niro.chat.R.string.niro_approval_refused_title))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setOngoing(false)
            .setAutoCancel(true)
            .setTimeoutAfter(REFUSED_VISIBLE_MS)
            .build()
        post(callId, notification)
    }

    fun cancel(callId: String) {
        manager.cancel(notificationId(callId))
    }

    private fun post(callId: String, notification: android.app.Notification) {
        // A build without the notification permission still has the in-app dialog, so a failed post
        // is not an error path; it must not throw from a receiver either.
        runCatching { manager.notify(notificationId(callId), notification) }
    }

    private fun openAppIntent(): PendingIntent? = runCatching {
        PendingIntent.getActivity(
            context,
            OPEN_REQUEST_CODE,
            Intent(context, com.niro.chat.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }.getOrNull()

    private fun base(allow: PendingIntent?, deny: PendingIntent?) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(com.niro.chat.R.drawable.ic_niro_tile)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOngoing(true)
        .setAutoCancel(false)
        .setOnlyAlertOnce(true)
        .setTimeoutAfter(PendingApprovalGate.DEFAULT_TTL_MS)
        .apply {
            openAppIntent()?.let { setContentIntent(it) }
            if (allow != null) addAction(0, context.getString(com.niro.chat.R.string.niro_approval_allow_once), allow)
            if (deny != null) addAction(0, context.getString(com.niro.chat.R.string.niro_approval_deny), deny)
        }

    private fun broadcast(callId: String, action: String): PendingIntent? = runCatching {
        val intent = Intent(context, LockscreenApprovalReceiver::class.java)
            .setAction(action)
            .putExtra(LockscreenApprovalReceiver.EXTRA_CALL_ID, callId)
        PendingIntent.getBroadcast(
            context,
            (notificationId(callId) * 31) + action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }.getOrNull()

    private fun ensureChannel() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(com.niro.chat.R.string.niro_approval_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(com.niro.chat.R.string.niro_approval_channel_desc)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
        )
    }

    /** Never a full argument dump on the collapsed line: long JSON says nothing at a glance. */
    private fun redact(argumentsJson: String): String =
        argumentsJson.replace('\n', ' ').take(COLLAPSED_CHARS)

    private companion object {
        const val CHANNEL_ID = "niro_tool_approvals"
        const val OPEN_REQUEST_CODE = 4201
        const val COLLAPSED_CHARS = 160
        const val REFUSED_VISIBLE_MS = 10_000L

        fun notificationId(callId: String): Int = callId.hashCode() and 0x7FFFFFF
    }
}
