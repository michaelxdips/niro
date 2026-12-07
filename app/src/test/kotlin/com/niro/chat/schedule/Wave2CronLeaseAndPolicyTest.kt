package com.niro.chat.schedule

import com.niro.core.contracts.GenerationOptions
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import com.niro.core.model.Run
import com.niro.core.model.RunId
import com.niro.core.model.RunState
import com.niro.core.presentation.QueuedTurnRecord
import com.niro.core.presentation.RunStore
import com.niro.core.tools.ToolRegistry
import com.niro.data.database.ScheduledTaskDao
import com.niro.data.database.ScheduledTaskEntity
import com.niro.data.database.ScheduledTaskOutcome
import com.niro.data.database.ScheduledTaskSql
import com.niro.data.database.ScheduledTaskState
import com.niro.tool.builtin.ScheduledRunPolicy
import com.niro.tool.builtin.ScheduledTaskView
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Wave2CronLeaseAndPolicyTest {

    @Before
    fun setUp() {
        ScheduledTasksProvider.uninstall()
    }

    @After
    fun tearDown() {
        ScheduledTasksProvider.uninstall()
    }

    private class FakeSchedulePort : TaskSchedulePort {
        val armed = mutableListOf<Triple<String, Long, Boolean>>()
        val alarms = mutableListOf<Pair<String, Long>>()
        val cancelled = mutableListOf<String>()

        override fun arm(taskId: String, atEpochMs: Long, force: Boolean): Boolean {
            armed += Triple(taskId, atEpochMs, force)
            return true
        }

        override fun armAlarm(taskId: String, atEpochMs: Long) {
            alarms += taskId to atEpochMs
        }

        override fun cancel(taskId: String) {
            cancelled += taskId
        }
    }

    private class FakeScheduledDao(initial: ScheduledTaskEntity) : ScheduledTaskDao {
        private val rowFlow = MutableStateFlow(listOf(initial))
        private var current: ScheduledTaskEntity? = initial
        var staleFinishAttempted = false
        var finishWriteCount = 0

        override suspend fun insert(task: ScheduledTaskEntity): Long = -1L
        override fun tasks(): Flow<List<ScheduledTaskEntity>> = rowFlow
        override suspend fun due(nowEpochMs: Long, limit: Int): List<ScheduledTaskEntity> = emptyList()
        override suspend fun all(): List<ScheduledTaskEntity> = listOfNotNull(current)
        override suspend fun byId(id: String): ScheduledTaskEntity? = current?.takeIf { it.id == id }

        override suspend fun claim(id: String, nowEpochMs: Long): Int = claimWithLease(id, "legacy", nowEpochMs)
        override suspend fun claimNow(id: String, nowEpochMs: Long): Int = claimNowWithLease(id, "legacy", nowEpochMs)

        override suspend fun claimWithLease(id: String, leaseToken: String, nowEpochMs: Long): Int {
            val row = current ?: return 0
            if (row.id != id || row.state != ScheduledTaskState.ACTIVE) return 0
            val next = row.nextRunAtEpochMs ?: return 0
            if (next > nowEpochMs) return 0
            current = row.copy(state = ScheduledTaskState.RUNNING, lastRunAtEpochMs = nowEpochMs, lastRunId = leaseToken)
            return 1
        }

        override suspend fun claimNowWithLease(id: String, leaseToken: String, nowEpochMs: Long): Int {
            val row = current ?: return 0
            if (row.id != id || row.state != ScheduledTaskState.ACTIVE) return 0
            current = row.copy(state = ScheduledTaskState.RUNNING, lastRunAtEpochMs = nowEpochMs, lastRunId = leaseToken)
            return 1
        }

        override suspend fun finish(
            id: String,
            state: String,
            outcome: String,
            lastRunId: String?,
            nextRunAtEpochMs: Long?,
            consecutiveFailures: Int,
            nowEpochMs: Long,
        ): Int = finishWithLease(id, current?.lastRunId ?: "", state, outcome, lastRunId, nextRunAtEpochMs, consecutiveFailures, nowEpochMs)

        override suspend fun finishWithLease(
            id: String,
            expectedLeaseToken: String,
            state: String,
            outcome: String,
            lastRunId: String?,
            nextRunAtEpochMs: Long?,
            consecutiveFailures: Int,
            nowEpochMs: Long,
        ): Int {
            val row = current ?: return 0
            if (row.id != id || row.state != ScheduledTaskState.RUNNING || row.lastRunId != expectedLeaseToken) {
                staleFinishAttempted = true
                return 0
            }
            finishWriteCount++
            current = row.copy(
                state = state,
                lastOutcome = outcome,
                lastRunId = lastRunId,
                nextRunAtEpochMs = nextRunAtEpochMs,
                consecutiveFailures = consecutiveFailures,
                updatedAtEpochMs = nowEpochMs,
            )
            return 1
        }

        override suspend fun updateNextRun(id: String, nextRunAtEpochMs: Long, nowEpochMs: Long): Int {
            val row = current ?: return 0
            if (row.id != id || row.state != ScheduledTaskState.ACTIVE) return 0
            current = row.copy(nextRunAtEpochMs = nextRunAtEpochMs, updatedAtEpochMs = nowEpochMs)
            return 1
        }

        override suspend fun pause(id: String, nowEpochMs: Long): Int = 0
        override suspend fun resume(id: String, nextRunAtEpochMs: Long, nowEpochMs: Long): Int = 0
        override suspend fun delete(id: String): Int = 0
        override suspend fun resetRunning(nowEpochMs: Long): Int {
            val row = current ?: return 0
            if (row.state != ScheduledTaskState.RUNNING) return 0
            current = row.copy(state = ScheduledTaskState.ACTIVE, lastOutcome = ScheduledTaskOutcome.INTERRUPTED)
            return 1
        }
        override suspend fun countInState(state: String): Int = if (current?.state == state) 1 else 0
    }

    @Test
    fun `missing executor returns Failed outcome rather than reporting success`() = runBlocking {
        val task = ScheduledTaskEntity(
            id = "t1",
            name = "Brief",
            prompt = "Hello",
            conversationId = null,
            cron = "0 7 * * *",
            timezone = "UTC",
            state = ScheduledTaskState.ACTIVE,
            nextRunAtEpochMs = 1_000L,
            lastRunAtEpochMs = null,
            lastOutcome = null,
            lastRunId = null,
            consecutiveFailures = 0,
            createdAtEpochMs = 500L,
            updatedAtEpochMs = 500L,
        )
        val dao = FakeScheduledDao(task)
        val repo = ScheduledTaskRepository(dao, FakeSchedulePort(), clock = { 2_000L })

        val outcome = repo.runClaimed("t1", force = false)
        assertTrue("missing executor must return Failed, got $outcome", outcome is ScheduledFiringOutcome.Failed)
        assertTrue(dao.byId("t1")!!.lastOutcome!!.startsWith(ScheduledTaskOutcome.FAILED))
    }

    @Test
    fun `stale firing after reset and second claim cannot overwrite newer firing`() = runBlocking {
        val task = ScheduledTaskEntity(
            id = "t1",
            name = "Brief",
            prompt = "Hello",
            conversationId = null,
            cron = "0 7 * * *",
            timezone = "UTC",
            state = ScheduledTaskState.ACTIVE,
            nextRunAtEpochMs = 1_000L,
            lastRunAtEpochMs = null,
            lastOutcome = null,
            lastRunId = null,
            consecutiveFailures = 0,
            createdAtEpochMs = 500L,
            updatedAtEpochMs = 500L,
        )
        val dao = FakeScheduledDao(task)
        val repo = ScheduledTaskRepository(dao, FakeSchedulePort(), clock = { 2_000L })

        val oldExecutorStarted = CompletableDeferred<Unit>()
        val releaseOldExecutor = CompletableDeferred<Unit>()
        val callIndex = AtomicInteger(0)

        ScheduledTasksProvider.executor = ScheduledRunExecutor {
            val idx = callIndex.incrementAndGet()
            if (idx == 1) {
                oldExecutorStarted.complete(Unit)
                releaseOldExecutor.await()
                Result.success(ScheduledExecutionResult(runId = "run-old", conversationId = "conv-old"))
            } else {
                Result.success(ScheduledExecutionResult(runId = "run-new", conversationId = "conv-new"))
            }
        }

        val oldOutcomeDeferred = this@runBlocking.async { repo.runClaimed("t1", force = true) }
        oldExecutorStarted.await()

        // Simulate reset + new claim while old firing is still blocked in flight.
        assertEquals(1, repo.resetInterrupted())
        val newOutcome = repo.runClaimed("t1", force = true)
        assertTrue(newOutcome is ScheduledFiringOutcome.Succeeded)
        assertEquals("run-new", dao.byId("t1")!!.lastRunId)

        // Now release old firing; its late completion must write 0 rows and preserve run-new.
        releaseOldExecutor.complete(Unit)
        val oldOutcome = oldOutcomeDeferred.await()
        assertEquals(ScheduledFiringOutcome.Refused, oldOutcome)
        assertTrue(dao.staleFinishAttempted)
        assertEquals(1, dao.finishWriteCount)
        assertEquals("run-new", dao.byId("t1")!!.lastRunId)
    }

    @Test
    fun `rearmAll persists computed nextRunAtEpochMs in DAO before arming scheduler`() = runBlocking {
        val task = ScheduledTaskEntity(
            id = "t1",
            name = "Brief",
            prompt = "Hello",
            conversationId = null,
            cron = "0 7 * * *",
            timezone = "UTC",
            state = ScheduledTaskState.ACTIVE,
            nextRunAtEpochMs = 100L,
            lastRunAtEpochMs = null,
            lastOutcome = null,
            lastRunId = null,
            consecutiveFailures = 0,
            createdAtEpochMs = 50L,
            updatedAtEpochMs = 50L,
        )
        val dao = FakeScheduledDao(task)
        val port = FakeSchedulePort()
        val repo = ScheduledTaskRepository(dao, port, clock = { 2_000L })

        repo.rearmAll()

        val armedAt = port.armed.single().second
        assertEquals(armedAt, dao.byId("t1")!!.nextRunAtEpochMs)
        assertTrue(armedAt > 2_000L)
    }

    @Test
    fun `cold start executor uses read-only allowlist, refuses CONFIRM calls without hanging, and waits for terminal state`() = runBlocking {
        val messages = mutableListOf<Message>()
        val runs = mutableListOf<Run>()
        val runStore = object : RunStore {
            override suspend fun appendUserMessage(message: Message) { messages += message }
            override suspend fun beginRun(run: Run, assistantPlaceholder: Message) {
                runs += run
                messages += assistantPlaceholder
            }
            override suspend fun writeChunk(messageId: MessageId, runId: RunId, content: String, reasoning: String?): Boolean = true
            override suspend fun finalize(run: Run, content: String, reasoning: String?, atEpochMs: Long): Boolean {
                runs.replaceAll { if (it.id == run.id) run else it }
                return true
            }
            override suspend fun settleFailure(run: Run, error: com.niro.core.contracts.GenerationError, atEpochMs: Long) {
                runs.replaceAll { if (it.id == run.id) run else it }
            }
            override suspend fun cancelInterruptedRuns(atEpochMs: Long): Int = 0
        }

        val writeExecutions = AtomicInteger(0)
        val readExecutions = AtomicInteger(0)
        val registry = ToolRegistry().apply {
            register(object : ToolProvider {
                override val name = "device_info"
                override val description = "info"
                override fun parametersSchema() = "{}"
                override suspend fun execute(argumentsJson: String): ToolResult {
                    readExecutions.incrementAndGet()
                    return ToolResult.Success("android 16")
                }
            })
            register(object : ToolProvider {
                override val name = "file_write"
                override val description = "write"
                override fun parametersSchema() = "{}"
                override suspend fun execute(argumentsJson: String): ToolResult {
                    writeExecutions.incrementAndGet()
                    return ToolResult.Success("mutated")
                }
            })
        }

        val capturedRequests = mutableListOf<GenerationRequest>()
        var round = 0
        val provider = object : LlmProvider {
            override val id = ProviderId("p")
            override fun knownModels(): List<ModelDescriptor> = emptyList()
            override suspend fun listModels(credential: ProviderCredential) = Result.success(emptyList<ModelDescriptor>())
            override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = flow {
                capturedRequests += request
                if (round++ == 0) {
                    emit(StreamEvent.ToolCallRequested("c1", "file_write", """{"path":"x.txt","content":"bad"}"""))
                    emit(StreamEvent.ToolCallRequested("c2", "device_info", "{}"))
                    emit(StreamEvent.Completed("tool_calls"))
                } else {
                    emit(StreamEvent.TextDelta("scheduled done"))
                    emit(StreamEvent.Completed("stop"))
                }
            }
        }

        val createdConversations = mutableListOf<String>()
        val result = executeScheduledTaskRun(
            task = ScheduledTaskView("t1", "Morning", "Check status", "0 7 * * *", "UTC", ScheduledTaskState.ACTIVE, 1L, null, null, 0),
            store = runStore,
            createConversation = { id: String, _: String? -> createdConversations += id },
            registry = registry,
            provider = provider,
            credential = ProviderCredential("secret"),
            modelId = ModelId("model-1"),
            systemPrompt = "system",
            options = GenerationOptions(tools = registry.schemas()),
        )

        assertTrue("expected terminal success result, got $result", result.isSuccess)
        val execResult = result.getOrThrow()
        assertEquals(createdConversations.single(), execResult.conversationId)
        assertEquals(RunState.COMPLETED, runs.single { it.id.value == execResult.runId }.state)
        assertFalse("write tool schema must not be exposed to unattended cron", "file_write" in capturedRequests.first().tools.keys)
        assertTrue("approved read tool schema must be exposed", "device_info" in capturedRequests.first().tools.keys)
        assertEquals(0, writeExecutions.get())
        assertEquals(1, readExecutions.get())
        val replayed = capturedRequests[1].toolResults
        assertTrue("file_write call must receive explicit refusal", replayed.first { it.callId == "c1" }.isError)
        assertEquals("android 16", replayed.first { it.callId == "c2" }.output)
    }
}
