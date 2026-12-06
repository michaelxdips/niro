package com.niro.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** GFM task lists, and the rule that they never swallow a neighbouring bullet list. */
class TaskListMarkdownTest {

    @Test
    fun `plain checkbox items become a task list`() {
        val blocks = parseMarkdownBlocks("- [ ] buy milk\n- [x] pay rent\n* [X] ship")
        assertEquals(
            listOf(
                MdBlock.TaskList(
                    listOf(
                        MdTaskItem(false, "buy milk"),
                        MdTaskItem(true, "pay rent"),
                        MdTaskItem(true, "ship"),
                    ),
                ),
            ),
            blocks,
        )
    }

    @Test
    fun `a task item after bullets starts a new block`() {
        val blocks = parseMarkdownBlocks("- plain\n- [ ] task")
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.BulletList(listOf("plain")), blocks[0])
        assertEquals(MdBlock.TaskList(listOf(MdTaskItem(false, "task"))), blocks[1])
    }

    @Test
    fun `a bullet after a task list starts a new block`() {
        val blocks = parseMarkdownBlocks("- [ ] task\n- plain")
        assertEquals(MdBlock.TaskList(listOf(MdTaskItem(false, "task"))), blocks[0])
        assertEquals(MdBlock.BulletList(listOf("plain")), blocks[1])
    }

    @Test
    fun `a task list surrounded by prose keeps its position`() {
        val blocks = parseMarkdownBlocks("intro\n- [x] done\noutro")
        assertEquals(3, blocks.size)
        assertEquals(MdBlock.Paragraph("intro"), blocks[0])
        assertEquals(MdBlock.TaskList(listOf(MdTaskItem(true, "done"))), blocks[1])
        assertEquals(MdBlock.Paragraph("outro"), blocks[2])
    }

    @Test
    fun `plain text projection keeps the checkbox state`() {
        val plain = markdownToPlainText("- [x] done\n- [ ] todo")
        assertEquals("- [x] done\n- [ ] todo", plain)
    }
}
