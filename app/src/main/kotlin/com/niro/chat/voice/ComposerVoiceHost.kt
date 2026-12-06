package com.niro.chat.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.niro.chat.R
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import com.niro.chat.ui.theme.niroFocusRing
import androidx.compose.runtime.saveable.Saver

/** What a finished transcript does: land in the draft, or send the turn as spoken. */
data class VoiceHostSettings(
    val handsFreeSend: Boolean = false,
    val readAnswers: Boolean = true,
)

sealed interface VoiceTranscriptOutcome {
    /** The new draft, with the transcript appended after what the user already typed. */
    data class Insert(val draft: String) : VoiceTranscriptOutcome

    /** Hands-free: the transcript is the message, no second tap. */
    data class Send(val text: String) : VoiceTranscriptOutcome
}

/** Null for a blank transcript: an empty capture must not touch the draft. */
fun voiceTranscriptOutcome(
    settings: VoiceHostSettings,
    draft: String,
    transcript: String,
): VoiceTranscriptOutcome? {
    val spoken = transcript.trim()
    if (spoken.isEmpty()) return null
    if (settings.handsFreeSend) return VoiceTranscriptOutcome.Send(spoken)
    val merged = when {
        draft.isBlank() -> spoken
        draft.endsWith(" ") || draft.endsWith("\n") -> draft + spoken
        else -> "$draft $spoken"
    }
    return VoiceTranscriptOutcome.Insert(merged)
}

/**
 * The answer worth reading aloud: only when the user asked for it and the turn is one voice started.
 * Reading an answer nobody spoke for would talk over the user's reading.
 */
fun answerToSpeak(settings: VoiceHostSettings, awaitingAnswer: Boolean, answer: String?): String? {
    if (!settings.readAnswers || !awaitingAnswer) return null
    val text = answer?.trim().orEmpty()
    return text.ifEmpty { null }
}

/** Composer-side voice state; survives rotation with [Saver]. */
class ComposerVoiceSession(
    initialOpen: Boolean = false,
    initialHandsFreeSend: Boolean = false,
    initialReadAnswers: Boolean = true,
    initialAwaitingAnswer: Boolean = false,
    initialStartListeningOnOpen: Boolean = false,
) {

    var open by mutableStateOf(initialOpen)
        private set
    /** Writable: the two switches are the user's, and the host owns no copy of them. */
    var handsFreeSend by mutableStateOf(initialHandsFreeSend)
    var readAnswers by mutableStateOf(initialReadAnswers)
    var awaitingAnswer by mutableStateOf(initialAwaitingAnswer)
        private set
    var startListeningOnOpen by mutableStateOf(initialStartListeningOnOpen)
        private set

    val settings: VoiceHostSettings get() = VoiceHostSettings(handsFreeSend, readAnswers)

    /** Opens the panel; `startListening` is true only after the permission launcher said yes. */
    fun openPanel(startListening: Boolean = false) {
        open = true
        startListeningOnOpen = startListening
    }

    fun close() {
        open = false
        startListeningOnOpen = false
        awaitingAnswer = false
    }

    /** Hands-free send happened: the next answer is read aloud. */
    fun transcriptSent() {
        awaitingAnswer = true
    }

    fun answerHandled() {
        awaitingAnswer = false
    }

    fun startRequestHandled() {
        startListeningOnOpen = false
    }

    companion object {
        val Saver: Saver<ComposerVoiceSession, Any> = listSaver(
            save = { session ->
                listOf(
                    session.open,
                    session.handsFreeSend,
                    session.readAnswers,
                    session.awaitingAnswer,
                    session.startListeningOnOpen,
                )
            },
            restore = { values ->
                ComposerVoiceSession(
                    initialOpen = values.getOrElse(0) { false },
                    initialHandsFreeSend = values.getOrElse(1) { false },
                    initialReadAnswers = values.getOrElse(2) { true },
                    initialAwaitingAnswer = values.getOrElse(3) { false },
                    initialStartListeningOnOpen = values.getOrElse(4) { false },
                )
            },
        )
    }
}

@Composable
fun rememberComposerVoiceSession(): ComposerVoiceSession =
    rememberSaveable(saver = ComposerVoiceSession.Saver) { ComposerVoiceSession() }

/** The polite refusal, in the composer's own error slot. */
const val MICROPHONE_DENIED_MESSAGE: String =
    "Microphone permission is off, so voice input cannot start. The draft is unchanged."

/**
 * Composer microphone.
 *
 * `RECORD_AUDIO` is requested on this tap and nowhere else, and a denial is handed to [onDenied] so the
 * composer says why instead of appearing broken. Nothing starts recording from composition, a resume,
 * or a hotword: an explicit tap is the only path into the overlay.
 */
@Composable
fun VoiceMicButton(
    session: ComposerVoiceSession,
    onDenied: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            session.openPanel(startListening = true)
        } else {
            onDenied(context.getString(R.string.niro_voice_mic_denied))
        }
    }
    NiroIconButton(
        icon = Icons.Filled.Mic,
        contentDescription = stringResource(R.string.niro_composer_voice_input),
        onClick = {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) session.openPanel(startListening = true) else permission.launch(Manifest.permission.RECORD_AUDIO)
        },
        enabled = enabled,
        modifier = modifier.testTag("chat.composer.voice"),
    )
}

/**
 * Host for the hands-free overlay: the switches, the overlay itself, and reading the answer back.
 *
 * It is a self-contained composable so the chat surface only has to mount it; it owns no draft state
 * of its own and reports every edit upward. Closing the panel releases the speech engines through the
 * overlay's own dispose path.
 */
@Composable
fun ComposerVoiceHost(
    session: ComposerVoiceSession,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Unit,
    modifier: Modifier = Modifier,
    latestAnswer: String? = null,
    controller: VoiceController = rememberVoiceController(),
) {
    if (!session.open) return
    val latestDraft by rememberUpdatedState(draft)
    val latestOnDraftChange by rememberUpdatedState(onDraftChange)
    val latestOnSend by rememberUpdatedState(onSend)

    fun handleTranscript(transcript: String) {
        when (val outcome = voiceTranscriptOutcome(session.settings, latestDraft, transcript)) {
            is VoiceTranscriptOutcome.Insert -> latestOnDraftChange(outcome.draft)
            is VoiceTranscriptOutcome.Send -> {
                latestOnSend(outcome.text)
                session.transcriptSent()
            }
            null -> Unit
        }
    }

    // Reads the latest draft through rememberUpdatedState, so a transcript that arrives minutes later
    // still appends to what the user has typed since the panel opened.
    val onTranscript: (String) -> Unit = { text -> handleTranscript(text) }

    LaunchedEffect(session.startListeningOnOpen) {
        if (!session.startListeningOnOpen) return@LaunchedEffect
        session.startRequestHandled()
        controller.startListening(onTranscript)
    }

    LaunchedEffect(latestAnswer, session.awaitingAnswer) {
        val spoken = answerToSpeak(session.settings, session.awaitingAnswer, latestAnswer) ?: return@LaunchedEffect
        session.answerHandled()
        controller.speak(spoken)
    }

    Dialog(onDismissRequest = { session.close() }) {
        Surface(
            modifier = modifier
                .widthIn(
                    min = Wave8ComponentSpacing.voiceDialogMinWidth,
                    max = Wave8ComponentSpacing.voiceDialogMaxWidth,
                )
                .testTag("voice.host"),
            shape = NiroShapeTokens.field,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(vertical = NiroSpacing.sm)) {
                VoiceToggle(
                    label = stringResource(R.string.niro_voice_send_when_finished),
                    checked = session.handsFreeSend,
                    onChange = { value -> session.handsFreeSend = value },
                    tag = "voice.handsFree",
                )
                VoiceToggle(
                    label = stringResource(R.string.niro_voice_read_answers),
                    checked = session.readAnswers,
                    onChange = { value -> session.readAnswers = value },
                    tag = "voice.readAnswers",
                )
                HandsFreeVoiceOverlay(
                    onTranscript = { text -> onTranscript(text) },
                    onClose = { session.close() },
                    controller = controller,
                    embedded = true,
                    latestAnswer = latestAnswer,
                )
            }
        }
    }
}

@Composable
private fun VoiceToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = NiroSpacing.minTouchTarget)
            .niroFocusRing(androidx.compose.ui.graphics.RectangleShape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = NiroSpacing.lg)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}
