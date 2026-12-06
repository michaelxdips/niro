package com.niro.chat.ui.components

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.niro.chat.ui.haptics.HapticKind
import com.niro.chat.ui.haptics.SemanticHaptics

/**
 * The composer actions that confirm themselves with a haptic.
 *
 * [STOP] is a light selection tick, not a refusal: stopping is something the user asked for.
 */
enum class ComposerHapticEvent {
    SEND,
    STOP,
    COPY,
    REFUSED,
}

/**
 * Mapping kept as data so it is testable off device, and so the three outcomes stay distinguishable:
 * an accepted action, a light selection, and a refusal each feel different.
 */
object ComposerHapticPolicy {

    fun kind(event: ComposerHapticEvent): HapticKind = when (event) {
        ComposerHapticEvent.SEND, ComposerHapticEvent.COPY -> HapticKind.CONFIRM
        ComposerHapticEvent.STOP -> HapticKind.SELECT
        ComposerHapticEvent.REFUSED -> HapticKind.REJECT
    }

    /**
     * `Settings.System.HAPTIC_FEEDBACK_ENABLED` is the setting a user toggles in Sound and vibration;
     * anything but an explicit 0 keeps haptics on, which matches the platform default.
     */
    fun enabled(hapticFeedbackSetting: Int): Boolean = hapticFeedbackSetting != 0
}

/**
 * Semantic haptics for the composer, gated on the system setting at the moment of the tap.
 *
 * No permission is requested for the setting read, and a device without a vibrator simply does
 * nothing: [SemanticHaptics] already reports that, so this class never fakes feedback.
 */
class ComposerHaptics(context: Context) {

    private val resolver = context.applicationContext.contentResolver
    private val haptics = SemanticHaptics(context.applicationContext)

    fun perform(event: ComposerHapticEvent) {
        if (!ComposerHapticPolicy.enabled(hapticFeedbackSetting())) return
        haptics.perform(ComposerHapticPolicy.kind(event))
    }

    private fun hapticFeedbackSetting(): Int = runCatching {
        Settings.System.getInt(resolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
    }.getOrDefault(1)
}

@Composable
fun rememberComposerHaptics(): ComposerHaptics {
    val context = LocalContext.current.applicationContext
    return remember(context) { ComposerHaptics(context) }
}
