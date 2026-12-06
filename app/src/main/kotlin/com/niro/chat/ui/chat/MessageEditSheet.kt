package com.niro.chat.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.components.NiroBottomSheet
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.theme.NiroSpacing

/**
 * Editor for one of the user's own messages.
 *
 * Saving is a canonical edit: the row is replaced and the answer that followed it is removed, then
 * the edited question is answered again. Save stays disabled for an empty or unchanged text, so the
 * single tap that reaches the store always means something.
 */
@Composable
fun UserMessageEditSheet(
    initialText: String,
    text: String,
    onDraftChange: (String) -> Unit,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trimmed = text.trim()
    val canSave = trimmed.isNotEmpty() && trimmed != initialText.trim()

    NiroBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = stringResource(R.string.niro_chat_edit_title),
        subtitle = stringResource(R.string.niro_chat_edit_subtitle),
    ) {
        NiroTextField(
            value = text,
            onValueChange = onDraftChange,
            label = stringResource(R.string.niro_chat_your_message),
            singleLine = false,
            minLines = 3,
            maxLines = 10,
            modifier = Modifier
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm)
                .testTag("chat.edit.field"),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm, androidx.compose.ui.Alignment.End),
        ) {
            NiroTextButton(text = stringResource(R.string.niro_cancel), onClick = onDismiss)
            NiroPrimaryButton(
                text = stringResource(R.string.niro_chat_edit_save),
                onClick = { onSave(text) },
                enabled = canSave,
                modifier = Modifier.testTag("chat.edit.save"),
            )
        }
    }
}
