package com.niro.chat.ui.tasks

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduledTaskDraftTest {
    @Test
    fun `restored exact input survives a refused create and clears only matching success`() {
        val submitted = ScheduledTaskDraft(" name ", "  prompt\n", "invalid cron")
        val restored = with(ScheduledTaskDraft.Saver) {
            checkNotNull(restore(checkNotNull(SaverScope { true }.save(submitted))))
        }
        assertEquals(submitted, restored.afterCreate(submitted, saved = false))
        assertEquals(ScheduledTaskDraft(), restored.afterCreate(submitted, saved = true))
        val edited = restored.copy(cron = "0 7 * * 1-5")
        assertEquals(edited, edited.afterCreate(submitted, saved = true))
    }
}
