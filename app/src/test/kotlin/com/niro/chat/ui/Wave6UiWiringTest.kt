package com.niro.chat.ui

import com.niro.chat.ui.settings.NiroSettingsRoutes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6UiWiringTest {

    private fun appMainRoot(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        return generateSequence(start) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat") }
            .first { it.isDirectory }
    }

    @Test
    fun mainActivityAndSettingsWireConnectorsProfileSelectorAndDeepResearchCards() {
        assertEquals("settings/connectors", NiroSettingsRoutes.CONNECTORS)

        val mainActivity = appMainRoot().resolve("MainActivity.kt").readText()
        assertTrue(mainActivity.contains("composable(NiroSettingsRoutes.CONNECTORS)"))
        assertTrue(mainActivity.contains("onOpenConnectors = { navController.navigate(NiroSettingsRoutes.CONNECTORS) }"))
        assertTrue(mainActivity.contains("agentProfile = container.agentProfile"))
        assertTrue(mainActivity.contains("deepResearch = container.deepResearch"))

        val settingsScreens = appMainRoot().resolve("ui/settings/SettingsScreens.kt").readText()
        assertTrue(settingsScreens.contains("settings.home.connectors"))
    }
}
