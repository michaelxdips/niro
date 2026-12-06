package com.niro.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.niro.chat.R
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.core.contracts.ClarificationAnswer
import com.niro.core.contracts.ClarificationSelection
import com.niro.core.contracts.PendingClarification

/**
 * The sheet the `clarify` tool parks on.
 *
 * It has no timeout and no default answer on purpose: dismissing closes the sheet and cancels the
 * question, which the tool reports as cancelled rather than guessing one. Submit stays disabled until
 * every question has either a selection or text, so an empty answer cannot be sent by accident.
 */
@Composable
fun ClarificationSheet(
    request: PendingClarification,
    onAnswer: (ClarificationAnswer) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var saved by rememberSaveable(request.id, stateSaver = ClarificationDraft.Saver) {
        mutableStateOf(ClarificationDraft(request.id))
    }
    val draft = saved.forRequest(request.id)
    val selected = draft.selected
    val texts = draft.texts
    fun choose(questionId: String, values: List<String>) {
        val current = saved.forRequest(request.id)
        saved = current.copy(selected = current.selected + (questionId to values))
    }

    val complete = request.questions.all { question ->
        val chosen = selected[question.id].orEmpty()
        val typed = texts[question.id].orEmpty().trim()
        chosen.isNotEmpty() || typed.isNotEmpty()
    }

    NiroBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = stringResource(R.string.niro_clarify_title),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(NiroSpacing.md),
        ) {
            request.questions.forEach { question ->
                Text(
                    text = question.question,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { heading() },
                )
                question.options.forEach { option ->
                    val isMulti = question.selection == ClarificationSelection.MULTI
                    val checked = selected[question.id].orEmpty().contains(option.id)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
                            .clip(NiroShapeTokens.field)
                            .niroFocusRing(NiroShapeTokens.field)
                            .then(
                                if (isMulti) {
                                    Modifier.toggleable(
                                        value = checked,
                                        role = Role.Checkbox,
                                        onValueChange = { nowOn ->
                                            val current = selected[question.id].orEmpty()
                                            choose(question.id, if (nowOn) current + option.id else current - option.id)
                                        },
                                    )
                                } else {
                                    Modifier.selectable(
                                        selected = checked,
                                        role = Role.RadioButton,
                                        onClick = { choose(question.id, listOf(option.id)) },
                                    )
                                },
                            )
                            .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isMulti) {
                            Checkbox(checked = checked, onCheckedChange = null)
                        } else {
                            RadioButton(selected = checked, onClick = null)
                        }
                        Column(Modifier.padding(start = NiroSpacing.sm)) {
                            Text(text = option.label, style = MaterialTheme.typography.bodyMedium)
                            option.detail?.let { detail ->
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (question.allowText) {
                    NiroTextField(
                        value = texts[question.id].orEmpty(),
                        onValueChange = { value ->
                            val current = saved.forRequest(request.id)
                            saved = current.copy(texts = current.texts + (question.id to value))
                        },
                        label = stringResource(R.string.niro_clarify_answer_label),
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm, Alignment.End),
            ) {
                NiroTextButton(
                    text = stringResource(R.string.niro_clarify_cancel),
                    onClick = onDismiss,
                )
                NiroPrimaryButton(
                    text = stringResource(R.string.niro_clarify_submit),
                    onClick = {
                        onAnswer(
                            ClarificationAnswer(
                                selected = request.questions.associate { question ->
                                    question.id to selected[question.id].orEmpty()
                                },
                                text = request.questions.mapNotNull { question ->
                                    texts[question.id]?.trim()?.takeIf { it.isNotEmpty() }?.let { question.id to it }
                                }.toMap(),
                            ),
                        )
                    },
                    enabled = complete,
                )
            }
        }
    }
}
