package com.niro.chat.data.provider

import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Diagnostics are only useful if each step is independently honest: what it did, what it saw, and
 * whether the next step could even run.
 */
class ConnectionDiagnosticsTest {

    private val secret = "sk-diagnostic-7f3a9c1b"

    private class FakeProvider(
        private val models: Result<List<ModelDescriptor>>,
        override val id: ProviderId = ProviderId("fake"),
    ) : LlmProvider {
        override fun knownModels(): List<ModelDescriptor> = emptyList()

        override suspend fun listModels(credential: ProviderCredential): Result<List<ModelDescriptor>> = models

        override fun stream(request: GenerationRequest, credential: ProviderCredential): Flow<StreamEvent> = emptyFlow()
    }

    private fun successModels() = Result.success(listOf(ModelDescriptor(ModelId("m1"), "Model One")))

    @Test
    fun everyStepPassesWhenAdapterKeyEndpointAndModelAgree() = runTest {
        val report = ConnectionDiagnostics(
            providerFor = { FakeProvider(successModels()) },
            credentialFor = { secret },
        ).run("fake", "m1")

        assertEquals(listOf("Provider adapter", "Credential", "Endpoint", "Model"), report.steps.map { it.name })
        assertTrue(report.passed)
        assertTrue(report.steps.all { it.outcome == DiagnosticOutcome.PASS })
        assertTrue(report.steps.first().observation.contains("fake"))
        assertTrue(report.steps[1].observation.contains("${secret.length} characters"))
        assertFalse("the credential value must never be printed", report.steps.any { it.observation.contains(secret) })
    }

    @Test
    fun aStepAlwaysSaysWhatItDidAndWhatItSaw() = runTest {
        val report = ConnectionDiagnostics(
            providerFor = { FakeProvider(successModels()) },
            credentialFor = { secret },
        ).run("fake", "m1")
        report.steps.forEach { step ->
            assertTrue("${step.name} has no action", step.action.isNotBlank())
            assertTrue("${step.name} has no observation", step.observation.isNotBlank())
            assertTrue("${step.name} reported negative elapsed time", step.elapsedMs >= 0)
        }
    }

    @Test
    fun aMissingKeyFailsTheCredentialStepAndSkipsTheNetwork() = runTest {
        var providerCalls = 0
        val report = ConnectionDiagnostics(
            providerFor = {
                providerCalls += 1
                FakeProvider(successModels())
            },
            credentialFor = { "" },
        ).run("fake", "m1")

        assertEquals(1, providerCalls)
        assertFalse(report.passed)
        assertEquals("Credential", report.firstFailure?.name)
        assertEquals(DiagnosticOutcome.SKIPPED, report.steps.first { it.name == "Endpoint" }.outcome)
        assertEquals(DiagnosticOutcome.SKIPPED, report.steps.first { it.name == "Model" }.outcome)
    }

    @Test
    fun aMissingAdapterStopsBeforeTheKeyIsEvenRead() = runTest {
        var credentialReads = 0
        val report = ConnectionDiagnostics(
            providerFor = { null },
            credentialFor = {
                credentialReads += 1
                secret
            },
        ).run("missing", "m1")

        assertEquals(0, credentialReads)
        assertFalse(report.passed)
        assertEquals(DiagnosticOutcome.FAIL, report.steps.first().outcome)
        assertTrue(report.steps.first().observation.contains("No adapter"))
        assertTrue(report.steps.drop(1).all { it.outcome == DiagnosticOutcome.SKIPPED })
    }

    @Test
    fun anEndpointFailureIsReportedAndTheKeyIsRedactedFromIt() = runTest {
        val provider = FakeProvider(Result.failure(IllegalStateException("401 unauthorized for key $secret")))
        val report = ConnectionDiagnostics(
            providerFor = { provider },
            credentialFor = { secret },
        ).run("fake", "m1")

        assertFalse(report.passed)
        val endpoint = report.steps.first { it.name == "Endpoint" }
        assertEquals(DiagnosticOutcome.FAIL, endpoint.outcome)
        assertTrue(endpoint.observation.contains("401"))
        assertFalse("the endpoint text leaked the key", endpoint.observation.contains(secret))
        assertTrue(endpoint.observation.contains("[redacted]"))
        assertEquals(DiagnosticOutcome.SKIPPED, report.steps.first { it.name == "Model" }.outcome)
    }

    @Test
    fun anUnlistedModelIsAWarningNotAFailure() = runTest {
        val report = ConnectionDiagnostics(
            providerFor = { FakeProvider(successModels()) },
            credentialFor = { secret },
        ).run("fake", "m-manual")

        assertTrue("a manual model id must not fail the whole test", report.passed)
        val model = report.steps.first { it.name == "Model" }
        assertEquals(DiagnosticOutcome.WARN, model.outcome)
        assertTrue(model.observation.contains("m-manual"))
    }

    @Test
    fun noSelectedModelSkipsTheModelStepWithTheReason() = runTest {
        val report = ConnectionDiagnostics(
            providerFor = { FakeProvider(successModels()) },
            credentialFor = { secret },
        ).run("fake", null)

        val model = report.steps.first { it.name == "Model" }
        assertEquals(DiagnosticOutcome.SKIPPED, model.outcome)
        assertTrue(model.observation.contains("Pick a model"))
        assertTrue(report.passed)
    }

    @Test
    fun anEmptyModelListWarnsInsteadOfClaimingSuccess() = runTest {
        val report = ConnectionDiagnostics(
            providerFor = { FakeProvider(Result.success(emptyList())) },
            credentialFor = { secret },
        ).run("fake", null)

        assertEquals(DiagnosticOutcome.WARN, report.steps.first { it.name == "Endpoint" }.outcome)
        assertTrue(report.steps.first { it.name == "Endpoint" }.observation.contains("no models"))
    }
}
