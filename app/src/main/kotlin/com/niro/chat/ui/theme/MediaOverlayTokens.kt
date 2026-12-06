package com.niro.chat.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Opaque theme roles keep viewer chrome readable regardless of the image or active palette. */
internal object MediaOverlayTokens {
    val stage: Color
        @Composable get() = MaterialTheme.colorScheme.surface

    val controls: Color
        @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh

    val content: Color
        @Composable get() = MaterialTheme.colorScheme.onSurface
}
