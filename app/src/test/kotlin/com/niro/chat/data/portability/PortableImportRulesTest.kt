package com.niro.chat.data.portability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The validation rules an import must satisfy before a single row is written (directive §19).
 *
 * Each test breaks exactly one rule on an otherwise valid archive, so a rule that stops being enforced
 * shows up as one failing test rather than as a corrupt database discovered later.
 */
class PortableImportRulesTest {

    private val fixture = PortableFixtures.conversations()
    private val first = fixture[0]
    private val second = fixture[1]

    @Test
    fun aWellFormedArchiveIsAcceptedWhole() {
        val plan = PortableImportRules.plan(archive(fixture), StoredIds.EMPTY, DuplicatePolicy.REFUSE)
        val write = plan as ImportPlan.Write
        assertEquals(fixture, write.conversations)
        assertEquals(0, write.skippedExistingConversations)
    }

    @Test
    fun aRepeatedConversationIdIsRefused() {
        val rejection = rejectionOf(archive(listOf(first, first)))
        assertTrue(rejection is ImportRejection.DuplicateIdInArchive)
        assertEquals("conversation", (rejection as ImportRejection.DuplicateIdInArchive).kind)
    }

    @Test
    fun aRepeatedMessageIdIsRefused() {
        val duplicate = first.copy(messages = first.messages + first.messages.first())
        val rejection = rejectionOf(archive(listOf(duplicate)))
        assertEquals("message", (rejection as ImportRejection.DuplicateIdInArchive).kind)
    }

    @Test
    fun aRepeatedRunIdIsRefused() {
        val duplicate = first.copy(runs = first.runs + first.runs.first())
        val rejection = rejectionOf(archive(listOf(duplicate)))
        assertEquals("run", (rejection as ImportRejection.DuplicateIdInArchive).kind)
    }

    @Test
    fun aBlankIdIsRefused() {
        val rejection = rejectionOf(archive(listOf(first.copy(id = " "))))
        assertTrue(rejection is ImportRejection.BlankId)
    }

    @Test
    fun aParentThatDoesNotExistInTheArchiveIsRefused() {
        val broken = first.copy(
            messages = first.messages.map { message ->
                if (message.id == "m4") message.copy(parentMessageId = "m-ghost") else message
            },
        )
        val rejection = rejectionOf(archive(listOf(broken)))
        assertTrue(rejection is ImportRejection.DanglingParent)
        assertEquals("m-ghost", (rejection as ImportRejection.DanglingParent).parentMessageId)
    }

    @Test
    fun aParentInAnotherConversationIsRefused() {
        // m1 exists in the archive, but inside c1; pointing c2's first message at it would splice two
        // conversations into one history.
        val spliced = second.copy(
            messages = second.messages.map { message ->
                if (message.id == "m5") message.copy(parentMessageId = "m1") else message
            },
        )
        val rejection = rejectionOf(archive(listOf(first, spliced)))
        assertTrue(rejection is ImportRejection.ParentOutsideConversation)
    }

    @Test
    fun anUnknownMessageStatusIsRefused() {
        val broken = first.copy(
            messages = first.messages.map { message ->
                if (message.id == "m2") message.copy(status = "vibing") else message
            },
        )
        val rejection = rejectionOf(archive(listOf(broken)))
        assertTrue(rejection is ImportRejection.UnknownMessageStatus)
    }

    @Test
    fun aLiveRunIsRefused() {
        val broken = first.copy(
            runs = first.runs.map { run -> if (run.id == "r1") run.copy(state = "STREAMING") else run },
        )
        val rejection = rejectionOf(archive(listOf(broken)))
        assertTrue(rejection is ImportRejection.NonTerminalRun)
        assertEquals("STREAMING", (rejection as ImportRejection.NonTerminalRun).state)
    }

    @Test
    fun aMessagePointingAtAMissingRunIsRefused() {
        val broken = first.copy(
            messages = first.messages.map { message ->
                if (message.id == "m2") message.copy(runId = "r-ghost") else message
            },
        )
        val rejection = rejectionOf(archive(listOf(broken)))
        assertTrue(rejection is ImportRejection.MessageRunMissing)
    }

    @Test
    fun aRunPointingAtAMissingMessageIsRefused() {
        val broken = first.copy(
            runs = first.runs.map { run -> if (run.id == "r1") run.copy(assistantMessageId = "m-ghost") else run },
        )
        val rejection = rejectionOf(archive(listOf(broken)))
        assertTrue(rejection is ImportRejection.RunMessageMissing)
        assertEquals("m-ghost", (rejection as ImportRejection.RunMessageMissing).messageId)
    }

    @Test
    fun aSelectedBranchWithNoMessagesIsRefused() {
        val rejection = rejectionOf(archive(listOf(first.copy(selectedBranchId = "branch-that-is-gone"))))
        assertTrue(rejection is ImportRejection.SelectedBranchMissing)
    }

    @Test
    fun anExistingConversationIsRefusedByDefault() {
        val stored = StoredIds(conversations = setOf("c1"), messages = emptySet(), runs = emptySet())
        val rejection = (PortableImportRules.plan(archive(fixture), stored, DuplicatePolicy.REFUSE) as ImportPlan.Rejected).rejection
        assertTrue(rejection is ImportRejection.StoredIdConflict)
        assertEquals("conversation", (rejection as ImportRejection.StoredIdConflict).kind)
    }

    @Test
    fun mergeImportsOnlyTheConversationsThatAreNew() {
        val stored = StoredIds(conversations = setOf("c1"), messages = emptySet(), runs = emptySet())
        val plan = PortableImportRules.plan(archive(fixture), stored, DuplicatePolicy.SKIP_EXISTING_CONVERSATIONS)
        val write = plan as ImportPlan.Write
        assertEquals(listOf("c2"), write.conversations.map { it.id })
        assertEquals(1, write.skippedExistingConversations)
    }

    @Test
    fun mergeWithNothingNewWritesNothing() {
        val stored = StoredIds(
            conversations = setOf("c1", "c2"),
            messages = emptySet(),
            runs = emptySet(),
        )
        val plan = PortableImportRules.plan(archive(fixture), stored, DuplicatePolicy.SKIP_EXISTING_CONVERSATIONS)
        val write = plan as ImportPlan.Write
        assertTrue(write.conversations.isEmpty())
        assertEquals(2, write.skippedExistingConversations)
    }

    @Test
    fun mergeStillRefusesAMessageIdCollisionInANewConversation() {
        // Rewriting ids would break the parent links the archive exists to preserve, so a collision
        // inside a conversation that is itself new is a refusal, not a rename.
        val stored = StoredIds(conversations = emptySet(), messages = setOf("m5"), runs = emptySet())
        val rejection = (
            PortableImportRules.plan(archive(fixture), stored, DuplicatePolicy.SKIP_EXISTING_CONVERSATIONS)
                as ImportPlan.Rejected
            ).rejection
        assertTrue(rejection is ImportRejection.StoredIdConflict)
        assertEquals("message", (rejection as ImportRejection.StoredIdConflict).kind)
    }

    private fun archive(conversations: List<PortableConversation>) = PortableArchive(
        formatVersion = PortableArchiveCodec.FORMAT_VERSION,
        exportedAtEpochMs = PortableFixtures.EXPORTED_AT,
        appVersionName = PortableFixtures.APP_VERSION_NAME,
        appVersionCode = PortableFixtures.APP_VERSION_CODE,
        conversations = conversations,
    )

    private fun rejectionOf(archive: PortableArchive, policy: DuplicatePolicy = DuplicatePolicy.REFUSE): ImportRejection =
        (PortableImportRules.plan(archive, StoredIds.EMPTY, policy) as ImportPlan.Rejected).rejection
}
