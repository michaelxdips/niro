package com.niro.core.tools

import com.niro.core.contracts.ToolExecutionScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/** One tool call waiting for a human, in the shape a notification needs to render it. */
data class PendingApproval(
    val callId: String,
    val toolName: String,
    val argumentsJson: String,
    val openedAtEpochMs: Long,
)

/**
 * What one approval action decided.
 *
 * [Refused] is a decision, not an error: the action arrived, and the gate will not use it. The three
 * reasons it can appear are "no such approval", "the approval expired" and "the deny floor forbids
 * this tool", and they are reported separately so a notification action can say why nothing ran.
 */
sealed interface ApprovalResolution {
    data object Approved : ApprovalResolution

    data object Denied : ApprovalResolution

    data class Refused(val reason: String) : ApprovalResolution

    data object NothingPending : ApprovalResolution
}

/**
 * The single place a pending tool approval is opened and resolved, so the confirmation dialog and a
 * lockscreen notification resolve the same object instead of keeping two copies of "waiting".
 *
 * Three properties are enforced here rather than in the UI:
 *
 * - **The deny floor is consulted at resolution time.** [allowOnce] re-evaluates the
 *   [ArgumentAwareAuthorization] captured when the call was opened. A rule added while the
 *   notification sits on the lockscreen therefore still wins, and a `DENIED` answer cannot be
 *   approved by tapping Allow.
 * - **Nothing auto-allows.** An unanswered approval expires to a refusal ([resolveExpired], or the
 *   caller's own timeout). There is no path that completes the wait with `true` except
 *   [allowOnce], and that requires an action from the user.
 * - **A resolution is consumed once.** The entry is removed before the deferred is completed, so a
 *   duplicated broadcast (a replayed PendingIntent) resolves nothing the second time.
 */
class PendingApprovalGate(
    private val clock: () -> Long = System::currentTimeMillis,
    /** Five minutes: long enough to read a notification, short enough to never look hung. */
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {

    private class Entry(
        val approval: PendingApproval,
        val authorization: ArgumentAwareAuthorization,
        val scope: ToolExecutionScope?,
        val deferred: CompletableDeferred<Boolean>,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Registers a call and returns the wait the tool round is suspended on. */
    fun open(
        callId: String,
        toolName: String,
        argumentsJson: String,
        authorization: ArgumentAwareAuthorization,
        scope: ToolExecutionScope? = null,
    ): Deferred<Boolean> {
        val deferred = CompletableDeferred<Boolean>()
        val entry = Entry(
            approval = PendingApproval(callId, toolName, argumentsJson, clock()),
            authorization = authorization,
            scope = scope,
            deferred = deferred,
        )
        // A reused call id means the previous wait is over; deny it rather than leave it suspended.
        entries.put(callId, entry)?.deferred?.complete(false)
        return deferred
    }

    /**
     * Approves one call for one execution. Returns [ApprovalResolution.Refused] when the approval
     * expired, when it is unknown, or when the deny floor refuses the call, and in every refused case
     * the waiting tool round is completed with `false`.
     */
    fun allowOnce(callId: String): ApprovalResolution {
        // Removing first is what makes a replayed broadcast resolve nothing: one entry, one decision.
        val entry = entries.remove(callId) ?: return ApprovalResolution.NothingPending
        if (entry.approval.openedAtEpochMs + ttlMs <= clock()) {
            entry.deferred.complete(false)
            return ApprovalResolution.Refused("this approval expired before it was answered")
        }
        val tier = entry.authorization.decide(entry.scope, entry.approval.toolName, entry.approval.argumentsJson)
        if (tier == ToolTier.DENIED) {
            entry.deferred.complete(false)
            return ApprovalResolution.Refused(
                "the deny floor forbids ${entry.approval.toolName}; approval cannot override it",
            )
        }
        entry.deferred.complete(true)
        return ApprovalResolution.Approved
    }

    /** Refuses one call. The tool round continues with a refusal, exactly like the dialog's Deny. */
    fun deny(callId: String): ApprovalResolution {
        val entry = entries.remove(callId) ?: return ApprovalResolution.NothingPending
        entry.deferred.complete(false)
        return ApprovalResolution.Denied
    }

    /**
     * Removes an entry without deciding it, completing the wait as a refusal. Called by the tool
     * round's own timeout path, so a sheet or notification that vanished cannot leave it suspended.
     */
    fun cancel(callId: String) {
        entries.remove(callId)?.deferred?.complete(false)
    }

    /** Everything still waiting, for the notifier and for tests. Order is not significant. */
    fun pending(): List<PendingApproval> = entries.values.map { it.approval }

    /** Expires every wait older than [ttlMs], completing each as a refusal. Returns their ids. */
    fun resolveExpired(nowEpochMs: Long = clock()): List<String> {
        val expired = entries.values
            .filter { it.approval.openedAtEpochMs + ttlMs <= nowEpochMs }
            .map { it.approval.callId }
        return expired.filter { callId ->
            val entry = entries.remove(callId)
            entry?.deferred?.complete(false)
            entry != null
        }
    }

    fun isPending(callId: String): Boolean = entries.containsKey(callId)

    companion object {
        const val DEFAULT_TTL_MS: Long = 300_000L
    }
}

/**
 * The process-wide gate and the pending calls behind it.
 *
 * A singleton on purpose: the confirmation surface lives in the chat ViewModel, the BroadcastReceiver
 * that answers from the lockscreen lives in the manifest, and neither can be handed the other. One
 * object both can reach is what makes the notification resolve the real pending call rather than a
 * parallel copy of it. It holds nothing that outlives a process, so a restart forgets every pending
 * approval, which is the safe direction.
 */
object LockscreenApprovals {
    val gate: PendingApprovalGate = PendingApprovalGate()
}
