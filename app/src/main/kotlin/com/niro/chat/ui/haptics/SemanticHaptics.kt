package com.niro.chat.ui.haptics

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Three semantic haptic outcomes, so a tap that worked feels different from one that did not.
 *
 * The waveform is data ([HapticPattern]) so the mapping is testable off device; the wrapper only
 * applies it when the device actually has a vibrator. Nothing here runs on a background write:
 * haptics confirm a user-visible action, they do not announce state changes by themselves.
 */
enum class HapticKind {
    /** The primary action was accepted (message sent, setting saved). */
    CONFIRM,

    /** The action was refused. Distinct rhythm, not just a stronger buzz. */
    REJECT,

    /** A light tick for selecting a control; safe to fire on every tap in a row. */
    SELECT,
}

object HapticPattern {

    /** Timings start with a zero delay and end without a trailing gap. */
    fun timings(kind: HapticKind): LongArray = when (kind) {
        HapticKind.CONFIRM -> longArrayOf(0, 18)
        HapticKind.REJECT -> longArrayOf(0, 28, 56, 28)
        HapticKind.SELECT -> longArrayOf(0, 8)
    }

    /** Amplitudes are 0..255; 0 means "device default" on some OEM implementations. */
    fun amplitudes(kind: HapticKind): IntArray = when (kind) {
        HapticKind.CONFIRM -> intArrayOf(0, 140)
        HapticKind.REJECT -> intArrayOf(0, 200, 0, 255)
        HapticKind.SELECT -> intArrayOf(0, 90)
    }

    fun effect(kind: HapticKind): VibrationEffect =
        VibrationEffect.createWaveform(timings(kind), amplitudes(kind), -1)
}

class SemanticHaptics(context: Context) {

    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(VibratorManager::class.java))?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
    }.getOrNull()

    fun perform(kind: HapticKind) {
        val device = vibrator ?: return
        if (!device.hasVibrator()) return
        runCatching { device.vibrate(HapticPattern.effect(kind)) }
    }

    fun confirm() = perform(HapticKind.CONFIRM)

    fun reject() = perform(HapticKind.REJECT)

    fun select() = perform(HapticKind.SELECT)
}
