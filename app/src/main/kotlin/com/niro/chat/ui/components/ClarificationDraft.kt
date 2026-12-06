package com.niro.chat.ui.components

import androidx.compose.runtime.saveable.listSaver

internal data class ClarificationDraft(
    val requestId: String,
    val selected: Map<String, List<String>> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
) {
    fun forRequest(id: String): ClarificationDraft = if (id == requestId) this else ClarificationDraft(id)

    companion object {
        val Saver = listSaver<ClarificationDraft, Any>(
            save = { draft ->
                listOf(
                    draft.requestId,
                    ArrayList(draft.selected.map { (key, values) -> arrayListOf(key, *values.toTypedArray()) }),
                    ArrayList(draft.texts.map { (key, value) -> arrayListOf(key, value) }),
                )
            },
            restore = { saved ->
                @Suppress("UNCHECKED_CAST")
                val choices = saved[1] as List<List<String>>
                @Suppress("UNCHECKED_CAST")
                val answers = saved[2] as List<List<String>>
                ClarificationDraft(
                    saved[0] as String,
                    choices.associate { it.first() to it.drop(1) },
                    answers.associate { it[0] to it[1] },
                )
            },
        )
    }
}
