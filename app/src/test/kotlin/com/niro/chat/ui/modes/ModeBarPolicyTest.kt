package com.niro.chat.ui.modes

import com.niro.chat.data.modes.ComposerMode
import com.niro.chat.data.modes.ThinkingEffort
import com.niro.chat.data.usage.TokenUsage
import com.niro.chat.data.usage.UsageSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeBarPolicyTest {

    @Test
    fun effortControlIsReachableAcrossAllResponseModesAndIncludesMax() {
        ComposerMode.ordered.forEach { mode ->
            assertTrue("Expected effort control to be reachable in $mode", shouldShowEffortControl(mode))
        }
        assertEquals(
            listOf(
                ThinkingEffort.MINIMAL,
                ThinkingEffort.LOW,
                ThinkingEffort.MEDIUM,
                ThinkingEffort.HIGH,
                ThinkingEffort.MAX,
            ),
            ThinkingEffort.ordered,
        )
    }

    @Test
    fun tokenCostHudStaysHiddenUntilRealUsageArrives() {
        assertFalse(hasVisibleUsageSnapshot(null))
        assertTrue(
            hasVisibleUsageSnapshot(
                UsageSnapshot(
                    lastRequest = TokenUsage(inputTokens = 120, outputTokens = 80),
                    runInputTokens = 120,
                    runOutputTokens = 80,
                    requests = 1,
                ),
            ),
        )
    }
}
