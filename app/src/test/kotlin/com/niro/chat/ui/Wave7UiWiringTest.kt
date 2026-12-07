package com.niro.chat.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave7UiWiringTest {

    private fun appMainRoot(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        return generateSequence(start) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat") }
            .first { it.isDirectory }
    }

    @Test
    fun mainActivityAndDiagnosticsWireGoalsWorkflowsAndQualityTier() {
        val mainActivity = appMainRoot().resolve("MainActivity.kt").readText()
        assertTrue(mainActivity.contains("goalController = container.goalController"))
        assertTrue(mainActivity.contains("workflowEngine = container.workflowEngine"))

        val diagnostics = appMainRoot().resolve("ui/settings/DiagnosticsScreen.kt").readText()
        assertTrue(diagnostics.contains("currentQualityProfile()"))
        assertTrue(diagnostics.contains("niro_diagnostics_quality_header"))
    }
}
