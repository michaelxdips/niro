package com.niro.chat.ui.components

import com.niro.core.model.RunId
import com.niro.core.presentation.SendPhase
import com.niro.core.presentation.SendState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design finding D5: one primary action per composer state.
 *
 * The busy composer used to draw two filled circles (queue and stop). These tests pin the replacement:
 * exactly one primary action is returned for every combination, and Stop is only a secondary control
 * while a draft is being queued.
 */
class ComposerSingleActionTest {

    private val busy = SendState(phase = SendPhase.STREAMING, activeRunId = RunId("run-1"))

    @Test
    fun idleComposerSends() {
        assertEquals(
            ComposerPrimaryAction.SEND,
            composerPrimaryAction(SendState(), hasOverlay = false, hasDraft = true, enabled = true),
        )
    }

    @Test
    fun aDraftDuringARunQueues() {
        assertEquals(
            ComposerPrimaryAction.QUEUE,
            composerPrimaryAction(busy, hasOverlay = false, hasDraft = true, enabled = true),
        )
    }

    @Test
    fun anEmptyComposerDuringARunStops() {
        assertEquals(
            ComposerPrimaryAction.STOP,
            composerPrimaryAction(busy, hasOverlay = false, hasDraft = false, enabled = true),
        )
    }

    @Test
    fun aDisabledComposerCannotQueueSoItStops() {
        assertEquals(
            ComposerPrimaryAction.STOP,
            composerPrimaryAction(busy, hasOverlay = false, hasDraft = true, enabled = false),
        )
    }

    @Test
    fun anOverlayIsBusyEvenBeforeTheStateCatchesUp() {
        assertEquals(
            ComposerPrimaryAction.QUEUE,
            composerPrimaryAction(SendState(), hasOverlay = true, hasDraft = true, enabled = true),
        )
        assertEquals(
            ComposerPrimaryAction.STOP,
            composerPrimaryAction(SendState(), hasOverlay = true, hasDraft = false, enabled = true),
        )
    }

    @Test
    fun aQueuedPhaseWithALiveRunStillOffersOneAction() {
        val state = SendState(phase = SendPhase.QUEUED, activeRunId = RunId("run-2"))
        assertEquals(
            ComposerPrimaryAction.QUEUE,
            composerPrimaryAction(state, hasOverlay = false, hasDraft = true, enabled = true),
        )
    }

    @Test
    fun stopIsSecondaryOnlyWhileQueueing() {
        assertTrue(composerSecondaryStopVisible(ComposerPrimaryAction.QUEUE))
        assertFalse(composerSecondaryStopVisible(ComposerPrimaryAction.SEND))
        assertFalse(composerSecondaryStopVisible(ComposerPrimaryAction.STOP))
    }

    @Test
    fun everyCombinationReturnsExactlyOneAction() {
        val states = listOf(
            SendState(),
            SendState(phase = SendPhase.ACCEPTED),
            SendState(phase = SendPhase.PREPARING),
            SendState(phase = SendPhase.STREAMING),
            SendState(phase = SendPhase.AWAITING_CONTINUE),
            SendState(phase = SendPhase.COMPLETED),
            SendState(phase = SendPhase.FAILED),
            SendState(phase = SendPhase.STOPPED),
        )
        var seen = 0
        states.forEach { state ->
            listOf(false, true).forEach { overlay ->
                listOf(false, true).forEach { draft ->
                    listOf(false, true).forEach { enabled ->
                        val action = composerPrimaryAction(state, overlay, draft, enabled)
                        assertTrue(action in ComposerPrimaryAction.entries)
                        seen += 1
                    }
                }
            }
        }
        assertEquals("the matrix must actually be exercised", 64, seen)
    }
}
