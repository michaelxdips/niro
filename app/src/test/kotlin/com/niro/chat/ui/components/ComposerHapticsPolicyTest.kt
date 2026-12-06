package com.niro.chat.ui.components

import com.niro.chat.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Composer haptics: the outcome of a tap is felt, not guessed, and the system setting is honoured.
 *
 * A send that is accepted, a selection, and a refusal must not share one buzz, otherwise the phone
 * says "done" for something that did not happen.
 */
class ComposerHapticsPolicyTest {

    @Test
    fun anAcceptedActionUsesTheConfirmPattern() {
        assertEquals(HapticKind.CONFIRM, ComposerHapticPolicy.kind(ComposerHapticEvent.SEND))
        assertEquals(HapticKind.CONFIRM, ComposerHapticPolicy.kind(ComposerHapticEvent.COPY))
    }

    @Test
    fun stoppingIsASelectionNotARefusal() {
        assertEquals(HapticKind.SELECT, ComposerHapticPolicy.kind(ComposerHapticEvent.STOP))
    }

    @Test
    fun aRefusalIsDistinguishableFromAnAcceptedAction() {
        assertEquals(HapticKind.REJECT, ComposerHapticPolicy.kind(ComposerHapticEvent.REFUSED))
        assertNotEquals(
            ComposerHapticPolicy.kind(ComposerHapticEvent.REFUSED).name,
            ComposerHapticPolicy.kind(ComposerHapticEvent.SEND).name,
        )
    }

    @Test
    fun theSystemHapticSettingWins() {
        assertFalse("an explicit zero in Sound and vibration turns haptics off", ComposerHapticPolicy.enabled(0))
        assertTrue("the platform default is on, so a missing value must not silence the composer", ComposerHapticPolicy.enabled(1))
        assertTrue(ComposerHapticPolicy.enabled(2))
    }
}
