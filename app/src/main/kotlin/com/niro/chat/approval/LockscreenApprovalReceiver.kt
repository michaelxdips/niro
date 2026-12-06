package com.niro.chat.approval

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.niro.core.tools.ApprovalResolution
import com.niro.core.tools.LockscreenApprovals

/**
 * The two notification actions, resolved straight into [LockscreenApprovals.gate].
 *
 * "Directly" is literal: the receiver does not open the activity, does not start a service, and does
 * not write an approval to disk. It asks the same gate the in-app dialog asks, so a deny rule, an
 * expired approval, or a second tap on the same action resolves exactly as it would in the app.
 *
 * Allow once never becomes a stored grant: the gate completes one wait, and the next call asks again.
 */
class LockscreenApprovalReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val notifications = ApprovalNotifications(context.applicationContext)
        dispatchAction(
            action = intent.action,
            callId = intent.getStringExtra(EXTRA_CALL_ID),
            gate = LockscreenApprovals.gate,
            onCancel = notifications::cancel,
            onRefused = notifications::postRefused,
        )
    }

    companion object {
        /** Namespaced so no other app can target this receiver with a meaningful action. */
        const val ACTION_ALLOW_ONCE: String = "com.niro.chat.action.APPROVAL_ALLOW_ONCE"
        const val ACTION_DENY: String = "com.niro.chat.action.APPROVAL_DENY"
        const val EXTRA_CALL_ID: String = "com.niro.chat.extra.APPROVAL_CALL_ID"

        internal fun dispatchAction(
            action: String?,
            callId: String?,
            gate: com.niro.core.tools.PendingApprovalGate = LockscreenApprovals.gate,
            onCancel: (String) -> Unit,
            onRefused: (String, String) -> Unit,
        ): ApprovalResolution? {
            val id = callId?.takeIf { it.isNotBlank() } ?: return null
            val resolution = when (action) {
                ACTION_ALLOW_ONCE -> gate.allowOnce(id)
                ACTION_DENY -> gate.deny(id)
                else -> return null
            }
            when (resolution) {
                ApprovalResolution.Approved, ApprovalResolution.Denied -> onCancel(id)
                is ApprovalResolution.Refused -> onRefused(id, resolution.reason)
                ApprovalResolution.NothingPending -> onCancel(id)
            }
            return resolution
        }
    }
}
