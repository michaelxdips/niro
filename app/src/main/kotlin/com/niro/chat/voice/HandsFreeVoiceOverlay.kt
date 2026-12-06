package com.niro.chat.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.niro.chat.R
import com.niro.chat.data.voice.AudioRecordRecorder
import com.niro.chat.data.voice.CloudSpeechSynthesizer
import com.niro.chat.data.voice.CloudTextSpeaker
import com.niro.chat.data.voice.MediaPlayerClipPlayer
import com.niro.chat.data.voice.SystemSpeechToText
import com.niro.chat.data.voice.SystemTextSpeaker
import com.niro.chat.data.voice.VoiceError
import com.niro.chat.data.voice.VoicePhase
import com.niro.chat.data.voice.VoiceSettingsStore
import com.niro.chat.data.voice.WhisperTranscriber
import com.niro.chat.ui.components.NiroCircleButton
import com.niro.chat.ui.components.NiroErrorBanner
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroLoading
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.data.voice.VoiceMode
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.Wave8ComponentSpacing
import java.io.File

/**
 * Hands-free overlay: one explicit tap starts a capture, one tap stops it.
 *
 * The overlay owns the controller it is given (or creates), and releases engines on dispose. The
 * microphone permission is requested at the moment of the first tap; a denial is shown in the overlay
 * through [VoiceController.reportPermissionDenied], never swallowed. There is no always-listening
 * mode, no hotword and no automatic start on composition.
 */
@Composable
fun HandsFreeVoiceOverlay(
    onTranscript: (String) -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    controller: VoiceController = rememberVoiceController(),
    embedded: Boolean = false,
    latestAnswer: String? = null,
) {
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    HandsFreeVoiceOverlayContent(
        controller = controller,
        onTranscript = onTranscript,
        onClose = onClose,
        embedded = embedded,
        latestAnswer = latestAnswer,
        modifier = modifier,
    )
}

/** Dialog form for hosts that want the overlay above the chat without reserving layout height. */
@Composable
fun HandsFreeVoiceOverlayDialog(
    onTranscript: (String) -> Unit,
    onDismiss: () -> Unit,
    controller: VoiceController = rememberVoiceController(),
    latestAnswer: String? = null,
) {
    Dialog(onDismissRequest = onDismiss) {
        HandsFreeVoiceOverlay(
            onTranscript = onTranscript,
            onClose = onDismiss,
            controller = controller,
            latestAnswer = latestAnswer,
        )
    }
}

@Composable
private fun HandsFreeVoiceOverlayContent(
    controller: VoiceController,
    onTranscript: (String) -> Unit,
    onClose: (() -> Unit)?,
    embedded: Boolean,
    latestAnswer: String?,
    modifier: Modifier,
) {
    val state by controller.state.collectAsState()
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            controller.startListening(onTranscript)
        } else {
            controller.reportPermissionDenied()
        }
    }

    fun onMicrophoneTap() {
        if (state.isListening) {
            controller.stopListening()
            return
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            controller.startListening(onTranscript)
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val body: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .then(if (embedded) Modifier.fillMaxWidth().testTag("voice.overlay") else Modifier)
                .verticalScroll(rememberScrollState())
                .padding(NiroSpacing.lg),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.niro_voice_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(
                            if (state.mode == VoiceMode.WHISPER_BYOK) {
                                R.string.niro_voice_mode_whisper
                            } else {
                                R.string.niro_voice_mode_device
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onClose != null) {
                    NiroIconButton(
                        icon = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.niro_voice_close_desc),
                        onClick = onClose,
                        modifier = Modifier.testTag("voice.close"),
                    )
                }
            }

            if (state.phase == VoicePhase.TRANSCRIBING) {
                NiroLoading(
                    label = stringResource(R.string.niro_voice_status_transcribing),
                    modifier = Modifier
                        .padding(top = NiroSpacing.sm)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("voice.status"),
                )
            } else {
                Text(
                    text = statusLine(state.phase),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = NiroSpacing.sm)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("voice.status"),
                )
            }

            val transcript = state.partialTranscript.ifBlank { state.lastTranscript }
            if (transcript.isNotBlank()) {
                Text(
                    text = transcript,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(top = NiroSpacing.xs)
                        .testTag("voice.transcript"),
                )
            }

            state.error?.let { error ->
                val errorText = when (error) {
                    VoiceError.MicrophonePermissionMissing -> stringResource(R.string.niro_voice_mic_denied)
                    else -> error.message
                }
                NiroErrorBanner(
                    message = errorText,
                    onDismiss = { controller.dismissError() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = NiroSpacing.sm)
                        .testTag("voice.error"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = NiroSpacing.md),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NiroCircleButton(
                    icon = if (state.isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                    contentDescription = stringResource(
                        if (state.isListening) {
                            R.string.niro_voice_stop_listening_desc
                        } else {
                            R.string.niro_voice_start_listening_desc
                        },
                    ),
                    onClick = ::onMicrophoneTap,
                    enabled = state.phase != VoicePhase.TRANSCRIBING,
                    containerColor = if (state.isListening) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    contentColor = if (state.isListening) {
                        MaterialTheme.colorScheme.onError
                    } else {
                        MaterialTheme.colorScheme.onPrimary
                    },
                    modifier = Modifier.testTag("voice.mic"),
                    size = Wave8ComponentSpacing.voiceMicButtonSize,
                )
                Spacer(Modifier.width(NiroSpacing.md))
                val speakTarget = latestAnswer?.takeIf { it.isNotBlank() } ?: state.lastTranscript
                if (state.phase == VoicePhase.SPEAKING) {
                    NiroTextButton(
                        text = stringResource(R.string.niro_voice_stop_speaking),
                        onClick = { controller.stopSpeaking() },
                        modifier = Modifier.testTag("voice.stopSpeaking"),
                    )
                } else {
                    NiroTextButton(
                        text = stringResource(R.string.niro_voice_read_last),
                        onClick = { controller.speak(speakTarget) },
                        enabled = speakTarget.isNotBlank(),
                        modifier = Modifier.testTag("voice.speak"),
                    )
                }
            }
        }
    }

    if (embedded) {
        body()
    } else {
        Surface(
            modifier = modifier
                .widthIn(
                    min = Wave8ComponentSpacing.voiceDialogMinWidth,
                    max = Wave8ComponentSpacing.voiceDialogMaxWidth,
                )
                .testTag("voice.overlay"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = Wave8ComponentSpacing.voiceOverlayTonalElevation,
            content = body,
        )
    }
}

@Composable
private fun statusLine(phase: VoicePhase): String = stringResource(
    when (phase) {
        VoicePhase.IDLE -> R.string.niro_voice_status_idle
        VoicePhase.LISTENING -> R.string.niro_voice_status_listening
        VoicePhase.RECORDING -> R.string.niro_voice_status_recording
        VoicePhase.TRANSCRIBING -> R.string.niro_voice_status_transcribing
        VoicePhase.SPEAKING -> R.string.niro_voice_status_speaking
        VoicePhase.ERROR -> R.string.niro_voice_status_error
    },
)

/**
 * Builds the production controller. The cloud paths are constructed but remain inert until
 * [VoiceSettingsStore] reports a configured, enabled path; keys are read per request from
 * `SecureCredentialStore`, never passed in here.
 */
@Composable
fun rememberVoiceController(): VoiceController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) {
        val settings = VoiceSettingsStore(context)
        val whisper = WhisperTranscriber(
            endpoint = { settings.whisper().endpoint },
            model = { settings.whisper().model },
            secret = { settings.whisperSecret() },
        )
        val cloudSpeaker = CloudTextSpeaker(
            synthesizer = CloudSpeechSynthesizer(
                endpoint = { settings.tts().endpoint },
                model = { settings.tts().model },
                voice = { settings.tts().voice },
                secret = { settings.ttsSecret() },
            ),
            player = MediaPlayerClipPlayer(File(context.cacheDir, "voice")),
        )
        VoiceController(
            speech = SystemSpeechToText(context),
            recorder = AudioRecordRecorder(context),
            transcriber = whisper,
            deviceSpeaker = SystemTextSpeaker(context),
            cloudSpeaker = cloudSpeaker,
            whisperActive = { settings.whisperActive() },
            cloudTtsActive = { settings.cloudTtsActive() },
            scope = scope,
        )
    }
}
