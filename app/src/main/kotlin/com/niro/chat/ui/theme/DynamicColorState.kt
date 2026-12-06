package com.niro.chat.ui.theme

import android.os.Build

/** Wallpaper colours override only the palette, not the saved appearance choices. */
internal data class DynamicColorState(val supported: Boolean, val saved: Boolean) {
    val effective: Boolean get() = supported && saved

    companion object {
        fun resolve(saved: Boolean, sdk: Int = Build.VERSION.SDK_INT): DynamicColorState =
            DynamicColorState(supported = sdk >= Build.VERSION_CODES.S, saved = saved)
    }
}
