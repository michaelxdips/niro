package com.niro.chat

import com.niro.chat.agent.EvalRunRecord
import com.niro.chat.agent.EvalSuiteCase
import com.niro.chat.agent.EvaluationHarness
import com.niro.chat.agent.EventGatewayDeduplicator
import com.niro.chat.agent.GatewayEventReceipt
import com.niro.chat.agent.SubagentSessionStatus
import com.niro.chat.agent.SubagentSessionStore
import com.niro.chat.agent.WorkflowDagEngine
import com.niro.chat.agent.WorkflowRunStatus
import com.niro.chat.agent.WorkflowStepSpec
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave7WorkflowsSubagentsEvalTest {

    @Test
    fun subagentSessionStorePersistsTimelinesSteersAndStopsChildrenIndependently() {
        val tempRoot = createTempDirectory("niro-subagents-test").toFile()
        try {
            val file = File(tempRoot, "subagent-sessions.json")
            val store = SubagentSessionStore(file)
            val childA = store.startSession("parent-1", modelId = "gpt-4o", objective = "Inspect auth")
            val childB = store.startSession("parent-1", modelId = "claude-sonnet-4", objective = "Inspect UI")

            store.appendTimeline(childA.sessionId, "Opened Auth.kt")
            store.steer(childA.sessionId, "Check Keystore handling next")
            store.stopSession(childA.sessionId)

            assertTrue(store.recordFinalResult(childB.sessionId, "UI uses Material 3 tokens cleanly."))
            // Duplicate final result recording must be rejected idempotently.
            assertFalse(store.recordFinalResult(childB.sessionId, "Duplicate overwrite"))

            val reloaded = SubagentSessionStore(file)
            val loadedA = reloaded.get(childA.sessionId)!!
            val loadedB = reloaded.get(childB.sessionId)!!
            assertEquals(SubagentSessionStatus.STOPPED, loadedA.status)
            assertTrue(loadedA.timeline.any { it.contains("Keystore") })
            assertEquals(SubagentSessionStatus.COMPLETED, loadedB.status)
            assertEquals("UI uses Material 3 tokens cleanly.", loadedB.finalSummary)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun workflowDagEngineExecutesTopologicallyPausesForReviewAndDeduplicatesGatewayEvents() = runBlocking {
        val tempRoot = createTempDirectory("niro-workflow-test").toFile()
        try {
            val engine = WorkflowDagEngine(File(tempRoot, "workflows.json"))

            // Cycle must fail validation.
            val cyclic = engine.createWorkflow(
                title = "Cyclic",
                steps = listOf(
                    WorkflowStepSpec("a", "Step A", dependsOn = listOf("b")),
                    WorkflowStepSpec("b", "Step B", dependsOn = listOf("a")),
                ),
            )
            assertTrue(cyclic.isFailure)

            val wf1 = engine.createWorkflow(
                title = "Release Pipeline",
                steps = listOf(
                    WorkflowStepSpec("fetch", "Fetch changelog"),
                    WorkflowStepSpec("review", "Human approval", dependsOn = listOf("fetch"), requiresHumanReview = true),
                    WorkflowStepSpec("publish", "Publish artifact", dependsOn = listOf("review")),
                ),
            ).getOrThrow()

            val wf2 = engine.createWorkflow(
                title = "Independent Audit",
                steps = listOf(WorkflowStepSpec("scan", "Run lint check")),
            ).getOrThrow()

            val paused = engine.advanceNext(wf1.workflowId) { step -> Result.success("ran:${step.stepId}") }.getOrThrow()
            assertEquals(WorkflowRunStatus.WAITING_REVIEW, paused.status)

            // Independent workflow still runs while wf1 waits for review.
            val wf2Done = engine.advanceNext(wf2.workflowId) { Result.success("lint:ok") }.getOrThrow()
            assertEquals(WorkflowRunStatus.COMPLETED, wf2Done.status)

            val approved = engine.approveReviewStep(wf1.workflowId, "review", approved = true).getOrThrow()
            val completed = engine.advanceNext(approved.workflowId) { step -> Result.success("ran:${step.stepId}") }.getOrThrow()
            assertEquals(WorkflowRunStatus.COMPLETED, completed.status)
            assertEquals("ran:publish", completed.outputs["publish"])

            val gateway = EventGatewayDeduplicator(
                File(tempRoot, "gateway-events.json"),
                allowedChannels = setOf("github_webhook"),
            )
            val first = gateway.ingest("github_webhook", "evt-101", payload = "PR #12 merged", dryRun = true)
            val dup = gateway.ingest("github_webhook", "evt-101", payload = "PR #12 merged", dryRun = true)
            val unauth = gateway.ingest("unknown_webhook", "evt-102", payload = "bad", dryRun = false)
            assertTrue(first is GatewayEventReceipt.Accepted)
            assertTrue(dup is GatewayEventReceipt.Duplicate)
            assertTrue(unauth is GatewayEventReceipt.RejectedChannel)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun evaluationHarnessComparesTwoModelRunsAndRedactsSecretsInExport() {
        val tempRoot = createTempDirectory("niro-eval-test").toFile()
        try {
            val harness = EvaluationHarness(File(tempRoot, "eval-runs.json"))
            val suite = listOf(
                EvalSuiteCase(caseId = "c1", prompt = "Summarize Kotlin coroutine safety", expectedSubstring = "SupervisorJob"),
            )
            val runA = EvalRunRecord(
                runId = "eval-a",
                suiteId = "core-v1",
                providerId = "openai",
                modelId = "gpt-4o",
                results = mapOf("c1" to "Use SupervisorJob with Authorization: Bearer sk-secret-1234567890abcd"),
                latencyMs = 420L,
                totalTokens = 180,
                costUsd = 0.004,
            )
            val runB = EvalRunRecord(
                runId = "eval-b",
                suiteId = "core-v1",
                providerId = "anthropic",
                modelId = "claude-sonnet-4",
                results = mapOf("c1" to "Always isolate child failures with SupervisorJob."),
                latencyMs = 510L,
                totalTokens = 160,
                costUsd = 0.005,
            )
            harness.recordRun(runA)
            harness.recordRun(runB)

            val comparison = harness.compare("eval-a", "eval-b", suite)
            assertEquals(1.0, comparison.passRateA, 1e-6)
            assertEquals(1.0, comparison.passRateB, 1e-6)
            assertEquals(-90L, comparison.latencyDeltaMs)

            val exported = harness.exportRedactedReport("eval-a")
            assertFalse(exported.contains("sk-secret-1234567890abcd"))
            assertTrue(exported.contains("[REDACTED]"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
