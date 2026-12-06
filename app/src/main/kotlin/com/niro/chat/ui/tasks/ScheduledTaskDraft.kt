package com.niro.chat.ui.tasks

import androidx.compose.runtime.saveable.listSaver

internal data class ScheduledTaskDraft(val name: String = "", val prompt: String = "", val cron: String = "") {
    fun afterCreate(submitted: ScheduledTaskDraft, saved: Boolean): ScheduledTaskDraft =
        if (saved && this == submitted) ScheduledTaskDraft() else this

    companion object {
        val Saver = listSaver<ScheduledTaskDraft, String>(
            save = { listOf(it.name, it.prompt, it.cron) },
            restore = { ScheduledTaskDraft(it[0], it[1], it[2]) },
        )
    }
}

internal data class ScheduledCreation(val draft: ScheduledTaskDraft, val status: ScheduledTaskStatus? = null)
