package com.niro.chat.ui.tasks

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Tasks pillar reads the same file the todo tools write. The bounds matter: the tool caps at 200
 * items, and a corrupted file must not become one giant row.
 */
class TasksPlanTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aMissingPlanIsAnEmptyListNotACrash() {
        val root = folder.newFolder("sandbox")
        assertEquals(emptyList<String>(), readPlan(root))
    }

    @Test
    fun thePlanIsReadInOrderWithBlanksDropped() {
        val root = folder.newFolder("sandbox")
        val dir = File(root, "todo").apply { mkdirs() }
        File(dir, "todo.txt").writeText("first\n\nsecond\n   \nthird\n")
        assertEquals(listOf("first", "second", "third"), readPlan(root))
    }

    @Test
    fun theItemCountAndLineLengthAreBothBounded() {
        val root = folder.newFolder("sandbox")
        val dir = File(root, "todo").apply { mkdirs() }
        File(dir, "todo.txt").writeText((1..300).joinToString("\n") { "item $it " + "x".repeat(600) })
        val plan = readPlan(root, maxItems = 200, maxLineLength = 500)
        assertEquals(200, plan.size)
        assertTrue(plan.all { it.length <= 500 })
        assertTrue(plan.first().startsWith("item 1 "))
    }
}
