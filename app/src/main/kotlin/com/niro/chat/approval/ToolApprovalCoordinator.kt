package com.niro.chat.approval

import com.niro.chat.viewmodel.ToolConfirmation
import com.niro.core.contracts.RunToolScopeElement
import com.niro.core.contracts.StreamEvent
import com.niro.core.tools.ApprovalResolution
import com.niro.core.tools.ArgumentAwareAuthorization
import com.niro.core.tools.LockscreenApprovals
import com.niro.core.tools.PendingApproval
import com.niro.core.tools.PendingApprovalGate
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates interactive Allow-once confirmation between the in-app dialog and lockscreen
 * notification through one shared [PendingApprovalGate].
 *
 * Neither dialog approval nor notification approval writes persistent grants; intentional read
 * grants remain solely in `ToolPermissionStore` and are evaluated beforehand by
 * `DenyFirstAuthorization`.
 */
internal class ToolApprovalCoordinator(
    private val gate: PendingApprovalGate = LockscreenApprovals.gate,
    private val authorizationProvider: () -> ArgumentAwareAuthorization?,
    private val postNotification: (PendingApproval) -> Unit,
    private val cancelNotification: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class PendingEntry(
        val callId: String,
        val runId: String?,
        val conversationId: String?,
        val confirmation: ToolConfirmation,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, PendingEntry>()

    @Volatile
    private var activeConversationId: String? = null

    private val _pending = MutableStateFlow<ToolConfirmation?>(null)
    val pending: StateFlow<ToolConfirmation?> = _pending.asStateFlow()

    fun setActiveConversation(conversationId: String?) {
        activeConversationId = conversationId
        publishHead()
    }

    suspend fun awaitConfirmation(call: StreamEvent.ToolCallRequested): Boolean {
        val authorization = authorizationProvider() ?: return false
        val scope = coroutineContext[RunToolScopeElement]?.scope
        val openedAt = clock()
        val wait = gate.open(
            callId = call.callId,
            toolName = call.toolName,
            argumentsJson = call.argumentsJson,
            authorization = authorization,
            scope = scope,
        )
        val entry = PendingEntry(
            callId = call.callId,
            runId = scope?.runId,
            conversationId = scope?.conversationId,
            confirmation = ToolConfirmation(call.callId, call.toolName, call.argumentsJson),
        )
        synchronized(lock) {
            entries[call.callId] = entry
        }
        publishHead()
        postNotification(
            PendingApproval(
                callId = call.callId,
                toolName = call.toolName,
                argumentsJson = call.argumentsJson,
                openedAtEpochMs = openedAt,
            ),
        )
        return try {
            wait.await()
        } finally {
            gate.cancel(call.callId)
            cancelNotification(call.callId)
            synchronized(lock) {
                entries.remove(call.callId)
            }
            publishHead()
        }
    }

    fun approveOnce(): ApprovalResolution {
        val current = _pending.value ?: return ApprovalResolution.NothingPending
        val resolution = gate.allowOnce(current.callId)
        synchronized(lock) {
            entries.remove(current.callId)
        }
        publishHead()
        return resolution
    }

    fun deny(): ApprovalResolution {
        val current = _pending.value ?: return ApprovalResolution.NothingPending
        val resolution = gate.deny(current.callId)
        synchronized(lock) {
            entries.remove(current.callId)
        }
        publishHead()
        return resolution
    }

    fun cancelRun(runId: String) {
        val matching = synchronized(lock) {
            entries.values.filter { it.runId == runId }.map { it.callId }
        }
        matching.forEach { callId ->
            gate.cancel(callId)
            cancelNotification(callId)
            synchronized(lock) { entries.remove(callId) }
        }
        if (matching.isNotEmpty()) publishHead()
    }

    fun cancelConversation(conversationId: String) {
        val matching = synchronized(lock) {
            entries.values.filter { it.conversationId == conversationId }.map { it.callId }
        }
        matching.forEach { callId ->
            gate.cancel(callId)
            cancelNotification(callId)
            synchronized(lock) { entries.remove(callId) }
        }
        if (matching.isNotEmpty()) publishHead()
    }

    fun cancelPending() {
        val all = synchronized(lock) {
            val ids = entries.keys.toList()
            entries.clear()
            ids
        }
        all.forEach { callId ->
            gate.cancel(callId)
            cancelNotification(callId)
        }
        _pending.value = null
    }

    fun clearIfResolved(callId: String) {
        if (!gate.isPending(callId)) {
            synchronized(lock) { entries.remove(callId) }
            publishHead()
        }
    }

    private fun publishHead() {
        val head = synchronized(lock) {
            val preferred = activeConversationId
            val match = if (preferred != null) {
                entries.values.firstOrNull { it.conversationId == preferred }
            } else {
                null
            }
            (match ?: entries.values.firstOrNull())?.confirmation
        }
        _pending.value = head
    }
}
