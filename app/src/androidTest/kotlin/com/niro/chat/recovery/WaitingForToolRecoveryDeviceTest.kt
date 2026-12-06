package com.niro.chat.recovery

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.chat.data.ChatRepository
import com.niro.data.database.ChatDao
import com.niro.data.database.ChatDatabase
import com.niro.data.database.ConversationEntity
import com.niro.data.database.MessageEntity
import com.niro.data.database.MessageStatus
import com.niro.data.database.RunEntity
import com.niro.data.database.RunStateSql
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A Run parked in `WAITING_FOR_TOOL` when the process dies must come back as a terminal Run with its
 * partial answer still readable, that is exactly what [ChatRepository.recoverInterrupted] does at
 * startup, and it runs here against a real Room database on device rather than a SQL simulator.
 */
@RunWith(AndroidJUnit4::class)
class WaitingForToolRecoveryDeviceTest {

    private lateinit var database: ChatDatabase
    private lateinit var dao: ChatDao
    private lateinit var repository: ChatRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            ChatDatabase::class.java,
        ).build()
        dao = database.chatDao()
        repository = ChatRepository(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun recoverySettlesWaitingForToolToTerminalAndKeepsPartialText() = runBlocking {
        val startedAt = 1_700_000_000_000L
        val recoveredAt = startedAt + 5_000L

        dao.insertConversation(
            ConversationEntity(
                id = CONVERSATION_ID,
                title = "Tool round in flight",
                createdAtEpochMs = startedAt,
                updatedAtEpochMs = startedAt,
                selectedBranchId = null,
            ),
        )
        dao.insertMessage(
            MessageEntity(
                id = "user-message",
                conversationId = CONVERSATION_ID,
                parentMessageId = null,
                branchId = BRANCH_ID,
                role = "USER",
                content = "read that file",
                reasoning = null,
                finalizedAtEpochMs = startedAt,
                createdAtEpochMs = startedAt,
                runId = null,
            ),
        )
        dao.insertMessage(
            MessageEntity(
                id = ASSISTANT_MESSAGE_ID,
                conversationId = CONVERSATION_ID,
                parentMessageId = "user-message",
                branchId = BRANCH_ID,
                role = "ASSISTANT",
                content = "",
                reasoning = null,
                finalizedAtEpochMs = null,
                createdAtEpochMs = startedAt + 1,
                runId = RUN_ID,
            ),
        )
        dao.insertRun(
            RunEntity(
                id = RUN_ID,
                conversationId = CONVERSATION_ID,
                userMessageId = "user-message",
                assistantMessageId = ASSISTANT_MESSAGE_ID,
                providerId = "provider",
                modelId = "model",
                state = WAITING_FOR_TOOL,
                startedAtEpochMs = startedAt,
                endedAtEpochMs = null,
                errorCode = null,
            ),
        )

        // The slot is held while the tool round is pending, and text already arrived.
        assertEquals(1, dao.activeRuns(CONVERSATION_ID).size)
        assertEquals(1, dao.writeStreamingChunk(ASSISTANT_MESSAGE_ID, RUN_ID, PARTIAL_TEXT, null))

        // What the app calls on startup after a process death.
        assertEquals(1, repository.recoverInterrupted(recoveredAt))

        val run = dao.run(RUN_ID)!!
        assertTrue("run must be terminal, was ${run.state}", run.state in RunStateSql.TERMINAL_STATES)
        assertEquals("CANCELLED", run.state)
        assertEquals("process_died", run.errorCode)
        assertEquals(recoveredAt, run.endedAtEpochMs)
        assertNull("terminal run must free the conversation slot", run.activeSlot)

        val message = dao.messageById(ASSISTANT_MESSAGE_ID)!!
        assertEquals("partial answer must survive recovery", PARTIAL_TEXT, message.content)
        assertEquals(MessageStatus.CANCELLED, message.status)
        assertEquals(recoveredAt, message.finalizedAtEpochMs)

        assertTrue(dao.activeRuns(CONVERSATION_ID).isEmpty())

        // A second startup must not rewrite the now-immutable row.
        assertEquals(0, repository.recoverInterrupted(recoveredAt + 1_000L))
        assertEquals(PARTIAL_TEXT, dao.messageById(ASSISTANT_MESSAGE_ID)!!.content)
        assertEquals(recoveredAt, dao.messageById(ASSISTANT_MESSAGE_ID)!!.finalizedAtEpochMs)
    }

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val BRANCH_ID = "branch-1"
        const val RUN_ID = "run-1"
        const val ASSISTANT_MESSAGE_ID = "assistant-message"
        const val WAITING_FOR_TOOL = "WAITING_FOR_TOOL"
        const val PARTIAL_TEXT = "Reading the file, one moment"
    }
}
