package com.niro.chat

import com.niro.chat.agent.GoalAndBudgetController
import com.niro.chat.agent.GoalStatus
import com.niro.chat.agent.HookEventType
import com.niro.chat.agent.HookOutcome
import com.niro.chat.agent.ProgressiveToolFilter
import com.niro.chat.agent.ToolHookDefinition
import com.niro.chat.agent.ToolHookEngine
import com.niro.chat.data.AdaptiveQualityTierResolver
import com.niro.chat.data.DeviceTelemetrySnapshot
import com.niro.chat.data.QualityTier
import com.niro.chat.data.ThermalStateLevel
import com.niro.chat.data.compaction.PersistentCompactionStore
import com.niro.chat.data.modes.AgentExecutionProfile
import com.niro.chat.data.routing.ExecutionFallbackPolicy
import com.niro.chat.data.routing.ExecutionLocality
import com.niro.chat.data.routing.FallbackDecision
import com.niro.chat.data.routing.FailureCategory
import com.niro.core.contracts.ToolEffect
import com.niro.core.tools.DenyFirstAuthorization
import com.niro.core.tools.ToolTier
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6AgentResilienceAndControlsTest {

    @Test
    fun goalAndBudgetControllerDistinguishesBudgetPauseFromVerifiedCompletionAcrossRestarts() {
        val tempRoot = createTempDirectory("niro-goals-test").toFile()
        try {
            val file = File(tempRoot, "goals.json")
            val controller = GoalAndBudgetController(file)
            val goalA = controller.createGoal(
                title = "Audit authentication module",
                verificationCriteria = "All auth unit tests green",
                maxTokens = 1000,
                maxCostUsd = 0.25,
                maxDurationMs = 60_000L,
            )
            val goalB = controller.createGoal(
                title = "Document schema",
                verificationCriteria = "Markdown published",
                maxTokens = 5000,
                maxCostUsd = 1.0,
                maxDurationMs = 120_000L,
            )

            val underCap = controller.recordUsage(goalA.goalId, tokensDelta = 400, costUsdDelta = 0.10, elapsedMsDelta = 5_000L)
            assertEquals(GoalStatus.ACTIVE, underCap.status)

            val overCap = controller.recordUsage(goalA.goalId, tokensDelta = 700, costUsdDelta = 0.05, elapsedMsDelta = 5_000L)
            assertEquals(GoalStatus.PAUSED_BUDGET, overCap.status)
            assertNull(overCap.verifiedRunId)

            val reloaded = GoalAndBudgetController(file)
            assertEquals(GoalStatus.PAUSED_BUDGET, reloaded.get(goalA.goalId)?.status)

            reloaded.resume(goalA.goalId)
            val completed = reloaded.completeWithEvidence(goalA.goalId, runId = "run-99", evidenceSummary = "SHA:abc123")
            assertEquals(GoalStatus.COMPLETED_VERIFIED, completed.status)
            assertEquals("run-99", completed.verifiedRunId)

            reloaded.stop(goalB.goalId)
            assertEquals(GoalStatus.STOPPED, reloaded.get(goalB.goalId)?.status)
            assertEquals(GoalStatus.COMPLETED_VERIFIED, reloaded.get(goalA.goalId)?.status)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun executionFallbackRequiresExplicitConsentBeforeCrossingLocalityOrCarryingAttachments() {
        val localToCloud = ExecutionFallbackPolicy.evaluate(
            failureCategory = FailureCategory.CAPABILITY_MISMATCH,
            fromLocality = ExecutionLocality.LOCAL_DEVICE,
            toLocality = ExecutionLocality.CLOUD_API,
            fromProviderId = "local",
            toProviderId = "openai",
            hasAttachments = false,
        )
        assertTrue(localToCloud is FallbackDecision.RequiresUserConsent)

        val cloudWithAttachments = ExecutionFallbackPolicy.evaluate(
            failureCategory = FailureCategory.QUOTA,
            fromLocality = ExecutionLocality.CLOUD_API,
            toLocality = ExecutionLocality.CLOUD_API,
            fromProviderId = "openai",
            toProviderId = "anthropic",
            hasAttachments = true,
        )
        assertTrue(cloudWithAttachments is FallbackDecision.RequiresUserConsent)

        val sameProviderNetwork = ExecutionFallbackPolicy.evaluate(
            failureCategory = FailureCategory.NETWORK,
            fromLocality = ExecutionLocality.CLOUD_API,
            toLocality = ExecutionLocality.CLOUD_API,
            fromProviderId = "openai",
            toProviderId = "openai",
            hasAttachments = true,
        )
        assertTrue(sameProviderNetwork is FallbackDecision.AllowAutomaticRetry)
    }

    @Test
    fun persistentCompactionStoreSurvivesRestartAndInvalidatesOnSourceMessageEdit() {
        val tempRoot = createTempDirectory("niro-compact-test").toFile()
        try {
            val file = File(tempRoot, "compactions.json")
            val store = PersistentCompactionStore(file)
            val capsule = store.saveCapsule(
                conversationId = "conv-1",
                branchId = "main",
                coveredMessageIds = listOf("m1", "m2", "m3"),
                sourceHash = "hash-v1",
                summaryText = "User asked to refactor OAuth PKCE flow.",
            )
            assertEquals("hash-v1", capsule.sourceHash)

            val reloaded = PersistentCompactionStore(file)
            assertNotNull(reloaded.validCapsuleFor("conv-1", "main", currentSourceHash = "hash-v1"))
            // Different branch stays isolated.
            assertNull(reloaded.validCapsuleFor("conv-1", "feature-branch", currentSourceHash = "hash-v1"))
            // Source message edit changes hash -> invalidated automatically.
            assertNull(reloaded.validCapsuleFor("conv-1", "main", currentSourceHash = "hash-v2-edited"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun progressiveToolFilterAndDeclarativeHooksRespectDenyFirstAndTimeout() = runBlocking {
        val registrySchemas = mapOf(
            "file_read" to """{"type":"object"}""",
            "file_write" to """{"type":"object"}""",
            "mcp_github_issue_list" to """{"type":"object"}""",
            "mcp_slack_post" to """{"type":"object"}""",
        )
        val effects = mapOf(
            "file_read" to ToolEffect.READ_ONLY,
            "file_write" to ToolEffect.MUTATING,
            "mcp_github_issue_list" to ToolEffect.READ_ONLY,
            "mcp_slack_post" to ToolEffect.EXTERNAL,
        )

        val selected = ProgressiveToolFilter.selectForTurn(
            prompt = "Inspect GitHub issue and read config file",
            allSchemas = registrySchemas,
            profile = AgentExecutionProfile.PLAN,
            allowedMcpPrefixes = setOf("mcp_github_"),
            effectLookup = { effects[it] },
            maxTools = 2,
        )
        assertTrue(selected.containsKey("file_read"))
        assertTrue(selected.containsKey("mcp_github_issue_list"))
        assertFalse(selected.containsKey("file_write"))
        assertFalse(selected.containsKey("mcp_slack_post"))

        val denyAuth = DenyFirstAuthorization(denyGlobs = listOf("*rm -rf*"))
        val engine = ToolHookEngine(
            hooks = listOf(
                ToolHookDefinition(id = "h1", event = HookEventType.BEFORE_TOOL, toolPattern = "shell*", blockReason = "Blocked by policy"),
                ToolHookDefinition(id = "h2", event = HookEventType.BEFORE_TOOL, toolPattern = "file_read", simulatedDelayMs = 250L, timeoutMs = 40L),
            ),
            baseAuthorization = denyAuth,
        )

        // Deny-first always stays DENIED even if a hook wants to inspect or allow.
        val denyOutcome = engine.runBeforeTool("shell_exec", """{"cmd":"rm -rf /"}""")
        assertEquals(ToolTier.DENIED, (denyOutcome as HookOutcome.Blocked).effectiveTier)

        val hookBlock = engine.runBeforeTool("shell_exec", """{"cmd":"ls"}""")
        assertTrue(hookBlock is HookOutcome.Blocked)

        val timeoutOutcome = engine.runBeforeTool("file_read", """{"path":"a.txt"}""")
        assertTrue(timeoutOutcome is HookOutcome.TimedOut)
        assertTrue(engine.logs().any { it.timedOut })
    }

    @Test
    fun adaptiveQualityTierDegradesPredictablyUnderThermalAndLowMemoryWithNotice() {
        val flagship = AdaptiveQualityTierResolver.resolve(
            DeviceTelemetrySnapshot(
                availableRamMb = 5200,
                lowMemoryFlag = false,
                batterySaverEnabled = false,
                thermalState = ThermalStateLevel.NONE,
                isMeteredNetwork = false,
            ),
        )
        assertEquals(QualityTier.HIGH, flagship.tier)
        assertNull(flagship.transitionNotice)

        val constrained = AdaptiveQualityTierResolver.resolve(
            DeviceTelemetrySnapshot(
                availableRamMb = 700,
                lowMemoryFlag = true,
                batterySaverEnabled = true,
                thermalState = ThermalStateLevel.SEVERE,
                isMeteredNetwork = true,
            ),
            previousTier = QualityTier.HIGH,
        )
        assertEquals(QualityTier.CONSERVATIVE, constrained.tier)
        assertTrue(constrained.maxImageDimensionPx < flagship.maxImageDimensionPx)
        assertTrue(constrained.maxConcurrentJobs < flagship.maxConcurrentJobs)
        assertNotNull(constrained.transitionNotice)
    }
}
