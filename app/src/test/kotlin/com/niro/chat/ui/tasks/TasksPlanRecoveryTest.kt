package com.niro.chat.ui.tasks

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TasksPlanRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun malformedPlanFailsInsteadOfLookingEmptyAndCanBeReadAgain() {
        val root = folder.newFolder("sandbox")
        val file = planFile(root)
        check(file.parentFile!!.mkdirs())
        file.writeBytes(byteArrayOf(0xC3.toByte(), 0x28))

        assertThrows(IOException::class.java) { readPlan(root) }

        file.writeText("Recovered task\n")
        assertEquals(listOf("Recovered task"), readPlan(root))
    }
}
