package com.niro.chat.data.intake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every share shape must land as text, attachments, or an explicit refusal. */
class ShareIntakeTest {

    private fun send(
        text: String? = null,
        streams: List<String> = emptyList(),
        type: String? = null,
    ) = ShareIntake.plan(IncomingIntent(ShareIntake.ACTION_SEND, type, streams, text))

    @Test
    fun `plain shared text goes to the draft`() {
        assertEquals(IntakePlan.Text("hello"), send(text = "hello"))
    }

    @Test
    fun `a shared file becomes an attachment`() {
        val plan = send(streams = listOf("content://media/1"), type = "image/png")

        assertEquals(IntakePlan.Attachments(listOf("content://media/1")), plan)
    }

    @Test
    fun `a share with text and a file keeps both`() {
        val plan = send(text = "caption", streams = listOf("content://doc/9"))

        assertEquals(IntakePlan.Attachments(listOf("content://doc/9"), text = "caption"), plan)
    }

    @Test
    fun `blank text beside a file is dropped instead of adding an empty line`() {
        val plan = send(text = "   ", streams = listOf("content://doc/9"))

        assertEquals(IntakePlan.Attachments(listOf("content://doc/9"), text = null), plan)
    }

    @Test
    fun `an empty send is refused with a reason and a user notification`() {
        val plan = send()

        assertTrue(plan is IntakePlan.Ignored)
        plan as IntakePlan.Ignored
        assertTrue(plan.notifyUser)
        assertTrue(plan.reason.contains("no text or file"))
    }

    @Test
    fun `multiple files are deduplicated`() {
        val plan = ShareIntake.plan(
            IncomingIntent(
                ShareIntake.ACTION_SEND_MULTIPLE,
                "image/*",
                listOf("content://a", "content://b", "content://a", " "),
            ),
        )

        assertEquals(IntakePlan.Attachments(listOf("content://a", "content://b")), plan)
    }

    @Test
    fun `more than the ceiling is reported, not silently dropped`() {
        val uris = (1..13).map { "content://item/$it" }
        val plan = ShareIntake.plan(IncomingIntent(ShareIntake.ACTION_SEND_MULTIPLE, "image/*", uris))

        plan as IntakePlan.Attachments
        assertEquals(ShareIntake.MAX_ATTACHMENTS, plan.uris.size)
        assertEquals(3, plan.droppedCount)
        assertEquals(uris.take(ShareIntake.MAX_ATTACHMENTS), plan.uris)
    }

    @Test
    fun `an empty multiple share is refused`() {
        val plan = ShareIntake.plan(IncomingIntent(ShareIntake.ACTION_SEND_MULTIPLE, "image/*", emptyList()))

        assertTrue(plan is IntakePlan.Ignored)
        assertTrue((plan as IntakePlan.Ignored).notifyUser)
    }

    @Test
    fun `editable process text replaces the selection`() {
        val plan = ShareIntake.plan(
            IncomingIntent(ShareIntake.ACTION_PROCESS_TEXT, "text/plain", processText = "selected"),
        )

        assertEquals(IntakePlan.Text("selected", replaceSelection = true), plan)
    }

    @Test
    fun `read-only process text is inserted instead of replacing`() {
        val plan = ShareIntake.plan(
            IncomingIntent(
                ShareIntake.ACTION_PROCESS_TEXT,
                "text/plain",
                processText = "quoted",
                processTextReadOnly = true,
            ),
        )

        assertEquals(IntakePlan.Text("quoted", replaceSelection = false), plan)
    }

    @Test
    fun `blank process text is refused`() {
        val plan = ShareIntake.plan(
            IncomingIntent(ShareIntake.ACTION_PROCESS_TEXT, "text/plain", processText = "  "),
        )

        assertTrue(plan is IntakePlan.Ignored)
    }

    @Test
    fun `the launcher intent is ignored without bothering the user`() {
        assertEquals(
            IntakePlan.Ignored("not a share intent"),
            ShareIntake.plan(IncomingIntent(ShareIntake.ACTION_MAIN, null)),
        )
        assertEquals(
            IntakePlan.Ignored("not a share intent"),
            ShareIntake.plan(IncomingIntent(null, null)),
        )
    }

    @Test
    fun `an unknown action is reported`() {
        val plan = ShareIntake.plan(IncomingIntent("android.intent.action.VIEW", "image/png"))

        assertTrue(plan is IntakePlan.Ignored)
        assertTrue((plan as IntakePlan.Ignored).notifyUser)
        assertTrue(plan.reason.contains("unsupported action"))
    }
}
