package com.niro.chat.ui.preview

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.niro.chat.data.AppSettings
import com.niro.chat.ui.theme.NiroTheme

@Preview(name = "Phone Light", group = "Wave 8A", widthDp = 411, heightDp = 820, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Phone Dark", group = "Wave 8A", widthDp = 411, heightDp = 820, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Phone AMOLED", group = "Wave 8A", widthDp = 411, heightDp = 820, uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_DESK)
@Preview(name = "Tablet Light", group = "Wave 8A", widthDp = 1280, heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Tablet Dark", group = "Wave 8A", widthDp = 1280, heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Tablet AMOLED", group = "Wave 8A", widthDp = 1280, heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_DESK)
annotation class Wave8Preview

@Composable
fun Wave8PreviewTheme(content: @Composable () -> Unit) {
    // Desk mode is a preview-only marker for the AMOLED variants in the shared matrix.
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val amoled = (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK
    NiroTheme(AppSettings(amoled = amoled), content)
}
