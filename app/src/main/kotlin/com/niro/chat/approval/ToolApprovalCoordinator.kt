package com.niro.chat.approval

import com.niro.chat.viewmodel.ToolConfirmation
import com.niro.core.contracts.StreamEvent
import com.niro.core.tools.ApprovalResolution
import com.niro.core.tools.ArgumentAwareAuthorization
import com.niro.core.tools.LockscreenApprovals
import com.niro.core.tools.PendingApproval
import com.niro.core.tools.PendingApprovalGate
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
    private val _pending = MutableStateFlow<ToolConfirmation?>(null)
    val pending: StateFlow<ToolConfirmation?> = _pending.asStateFlow()

    suspend fun awaitConfirmation(call: StreamEvent.ToolCallRequested): Boolean {
        val authorization = authorizationProvider() ?: return false
        val openedAt = clock()
        val wait = gate.open(
            callId = call.callId,
            toolName = call.toolName,
            argumentsJson = call.argumentsJson,
            authorization = authorization,
        )
        _pending.value = ToolConfirmation(call.callId, call.toolName, call.argumentsJson)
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
            if (_pending.value?.callId == call.callId) _pending.value = null
        }
    }

    fun approveOnce(): ApprovalResolution {
        val current = _pending.value ?: return ApprovalResolution.NothingPending
        val resolution = gate.allowOnce(current.callId)
        if (_pending.value?.callId == current.callId) _pending.value = null
        return resolution
    }

    fun deny(): ApprovalResolution {
        val current = _pending.value ?: return ApprovalResolution.NothingPending
        val resolution = gate.deny(current.callId)
        if (_pending.value?.callId == current.callId) _pending.value = null
        return resolution
    }

    fun cancelPending() {
        val current = _pending.value ?: return
        gate.cancel(current.callId)
        cancelNotification(current.callId)
        if (_pending.value?.callId == current.callId) _pending.value = null
    }

    fun clearIfResolved(callId: String) {
        if (_pending.value?.callId == callId && !gate.isPending(callId)) {
            _pending.value = null
        }
    }
}
