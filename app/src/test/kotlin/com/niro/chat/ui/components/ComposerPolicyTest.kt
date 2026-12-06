package com.niro.chat.ui.components

import com.niro.core.model.RunId
import com.niro.core.presentation.SendPhase
import com.niro.core.presentation.SendState
import org.junit.Assert.*
import org.junit.Test

/** Catches overlay-only busy detection and input growth that consumes the whole short viewport. */
class ComposerPolicyTest {
    @Test fun preparingAndAcceptedKeepStopAvailableBeforeFirstDelta() {
        assertTrue(composerBusy(SendState(phase = SendPhase.ACCEPTED), false))
        assertTrue(composerBusy(SendState(phase = SendPhase.PREPARING), false))
    }

    @Test fun queuedPhaseDoesNotHideAnActiveRun() {
        assertTrue(composerBusy(SendState(phase = SendPhase.QUEUED, activeRunId = RunId("run")), false))
    }

    @Test fun overlayKeepsStopAvailableWhileStateCatchesUp() {
        assertTrue(composerBusy(SendState(), true))
    }

    @Test fun terminalPhasesReturnToSend() {
        listOf(SendPhase.DRAFT, SendPhase.COMPLETED, SendPhase.STOPPED, SendPhase.FAILED).forEach {
            assertFalse(composerBusy(SendState(phase = it), false))
        }
    }

    @Test fun shortViewportReservesSpaceForControlsAndTranscript() {
        assertEquals(48f, composerInputMaxHeight(180f, false), .01f)
        assertEquals(48f, composerInputMaxHeight(180f, true), .01f)
    }

    @Test fun expandedDraftGrowsButIsStillBoundedOnLargeWindows() {
        assertEquals(120f, composerInputMaxHeight(600f, false), .01f)
        assertEquals(280f, composerInputMaxHeight(600f, true), .01f)
        assertEquals(280f, composerInputMaxHeight(1600f, true), .01f)
    }

    @Test fun compactModeIsDrivenByAvailableHeightNotPhoneModel() {
        assertTrue(useCompactComposer(160f))
        assertTrue(useCompactComposer(247f))
        assertFalse(useCompactComposer(248f))
        assertFalse(useCompactComposer(550f))
    }

    @Test fun viewportGrowthCannotShrinkTheInputBudget() {
        val heights = (180..900 step 10).map { composerInputMaxHeight(it.toFloat(), true) }
        assertTrue(heights.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(heights.all { it in 48f..280f })
    }
}
