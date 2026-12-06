package com.niro.chat.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView

/** Standardized semantic haptics across Niro's flagship interactions. */
enum class NiroHapticKind {
    TICK,
    CONFIRM,
    MODE_SWITCH,
    SEND,
    STOP,
    DESTRUCTIVE,
}

/** Returns a safe, recomposition-free haptic trigger mapped to Android flagship feedback constants. */
@Composable
fun rememberNiroHaptics(): (NiroHapticKind) -> Unit {
    val feedback = LocalHapticFeedback.current
    val view = LocalView.current
    return remember(feedback, view) {
        { kind ->
            val constant = when (kind) {
                NiroHapticKind.TICK -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    HapticFeedbackConstants.TEXT_HANDLE_MOVE
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                NiroHapticKind.MODE_SWITCH -> HapticFeedbackConstants.CLOCK_TICK
                NiroHapticKind.CONFIRM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.KEYBOARD_TAP
                }
                NiroHapticKind.SEND -> HapticFeedbackConstants.KEYBOARD_TAP
                NiroHapticKind.STOP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.REJECT
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
                NiroHapticKind.DESTRUCTIVE -> HapticFeedbackConstants.LONG_PRESS
            }
            val performed = runCatching { view.performHapticFeedback(constant) }.getOrDefault(false)
            if (!performed) {
                runCatching {
                    val fallback = when (kind) {
                        NiroHapticKind.TICK, NiroHapticKind.MODE_SWITCH -> HapticFeedbackType.TextHandleMove
                        else -> HapticFeedbackType.LongPress
                    }
                    feedback.performHapticFeedback(fallback)
                }
            }
        }
    }
}
