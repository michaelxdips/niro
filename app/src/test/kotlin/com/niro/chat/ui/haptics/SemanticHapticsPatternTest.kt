package com.niro.chat.ui.haptics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticHapticsPatternTest {

    @Test
    fun `every kind has matching timings and amplitudes`() {
        HapticKind.entries.forEach { kind ->
            assertEquals(HapticPattern.timings(kind).size, HapticPattern.amplitudes(kind).size)
            assertTrue(HapticPattern.timings(kind).first() == 0L)
            assertTrue(HapticPattern.amplitudes(kind).all { it in 0..255 })
        }
    }

    @Test
    fun `confirm and reject are distinguishable`() {
        val confirm = HapticPattern.timings(HapticKind.CONFIRM)
        val reject = HapticPattern.timings(HapticKind.REJECT)
        assertTrue(confirm.size != reject.size)
        assertTrue(confirm.sum() < reject.sum())
        assertTrue(HapticPattern.amplitudes(HapticKind.SELECT).sum() < HapticPattern.amplitudes(HapticKind.CONFIRM).sum())
    }
}
