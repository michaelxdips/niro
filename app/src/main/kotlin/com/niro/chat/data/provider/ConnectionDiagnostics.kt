package com.niro.chat.data.provider

import com.niro.chat.data.portability.PortableRedaction
import com.niro.core.contracts.LlmProvider
import com.niro.core.contracts.ModelDescriptor
import com.niro.core.contracts.ProviderCredential

/** Outcome of one diagnostic step. [WARN] does not fail the run. */
enum class DiagnosticOutcome {
    PASS,
    WARN,
    FAIL,
    SKIPPED,
}

/**
 * One step of a connection test.
 *
 * [action] is what the step did, [observation] is what it actually saw. Keeping both is the point of
 * this design: "failed" alone tells the user nothing, while "no key is stored" and "the endpoint
 * returned 401" are different repairs.
 */
data class DiagnosticStep(
    val name: String,
    val action: String,
    val observation: String,
    val outcome: DiagnosticOutcome,
    val elapsedMs: Long,
)

data class DiagnosticReport(
    val providerId: String,
    val modelId: String?,
    val steps: List<DiagnosticStep>,
) {
    /** A warning is information, not a failure: the run passes unless a step failed. */
    val passed: Boolean get() = steps.none { it.outcome == DiagnosticOutcome.FAIL }

    val firstFailure: DiagnosticStep? get() = steps.firstOrNull { it.outcome == DiagnosticOutcome.FAIL }
}

/**
 * Step-wise Test Connection.
 *
 * Four steps in the order a request actually travels: adapter, credential, endpoint, model. Each
 * step records what it did and what it saw, and a step that cannot run is reported as skipped with
 * the reason instead of being hidden.
 *
 * Secrets: the credential is read through the secure store, its length may be reported, its value is
 * never put into a step. Provider failure text is redacted through [PortableRedaction] before it is
 * shown, because a badly behaved endpoint can echo an authorization header into its error body.
 */
class ConnectionDiagnostics(
    private val providerFor: suspend (String) -> LlmProvider?,
    private val credentialFor: suspend (String) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun run(providerId: String, modelId: String?): DiagnosticReport {
        val steps = mutableListOf<DiagnosticStep>()

        val adapterStart = clock()
        val provider = runCatching { providerFor(providerId) }.getOrNull()
        steps += DiagnosticStep(
            name = "Provider adapter",
            action = "Asked the composition root for the adapter registered as \"$providerId\".",
            observation = if (provider == null) {
                "No adapter in this build can send requests for this provider."
            } else {
                "Adapter ${provider.id.value} is available."
            },
            outcome = if (provider == null) DiagnosticOutcome.FAIL else DiagnosticOutcome.PASS,
            elapsedMs = clock() - adapterStart,
        )
        if (provider == null) {
            steps += skipped("Credential", "Not read", "There is no adapter to authenticate.")
            steps += skipped("Endpoint", "No request sent", "There is no adapter to call.")
            steps += skipped("Model", "Not checked", "No endpoint was reached.")
            return DiagnosticReport(providerId, modelId, steps)
        }

        val credentialStart = clock()
        val secret = runCatching { credentialFor(providerId) }.getOrElse { "" }
        val hasCredential = secret.isNotBlank()
        steps += DiagnosticStep(
            name = "Credential",
            action = "Read the stored key from SecureCredentialStore.",
            observation = if (hasCredential) {
                "Key present, ${secret.length} characters. The value was not printed or logged."
            } else {
                "No key is stored for this provider."
            },
            outcome = if (hasCredential) DiagnosticOutcome.PASS else DiagnosticOutcome.FAIL,
            elapsedMs = clock() - credentialStart,
        )
        if (!hasCredential) {
            steps += skipped("Endpoint", "No request sent", "Saving a key is required before a request can be attempted.")
            steps += skipped("Model", "Not checked", "No endpoint was reached.")
            return DiagnosticReport(providerId, modelId, steps)
        }

        val endpointStart = clock()
        val discovered: Result<List<ModelDescriptor>> = runCatching {
            provider.listModels(ProviderCredential(secret))
        }.getOrElse { failure -> Result.failure(failure) }
        val endpointElapsed = clock() - endpointStart
        var models: List<ModelDescriptor>? = null
        steps += discovered.fold(
            onSuccess = { descriptors ->
                models = descriptors
                DiagnosticStep(
                    name = "Endpoint",
                    action = "Requested the model list from the endpoint.",
                    observation = if (descriptors.isEmpty()) {
                        "The endpoint answered in ${endpointElapsed}ms and listed no models."
                    } else {
                        "The endpoint answered in ${endpointElapsed}ms and listed ${descriptors.size} model(s)."
                    },
                    outcome = if (descriptors.isEmpty()) DiagnosticOutcome.WARN else DiagnosticOutcome.PASS,
                    elapsedMs = endpointElapsed,
                )
            },
            onFailure = { error ->
                DiagnosticStep(
                    name = "Endpoint",
                    action = "Requested the model list from the endpoint.",
                    observation = "The call failed after ${endpointElapsed}ms: ${describe(error, secret)}",
                    outcome = DiagnosticOutcome.FAIL,
                    elapsedMs = endpointElapsed,
                )
            },
        )

        val listed = models
        steps += when {
            listed == null -> skipped(
                "Model",
                "Not checked",
                "No model list was returned, so there is nothing to compare against.",
            )

            modelId.isNullOrBlank() -> skipped(
                "Model",
                "No model id selected",
                "Pick a model in Settings, then run this test again.",
            )

            listed.any { it.modelId.value == modelId } -> DiagnosticStep(
                name = "Model",
                action = "Looked for \"$modelId\" in the endpoint's list.",
                observation = "The endpoint offers this model id.",
                outcome = DiagnosticOutcome.PASS,
                elapsedMs = 0,
            )

            else -> DiagnosticStep(
                name = "Model",
                action = "Looked for \"$modelId\" in the endpoint's list.",
                observation = "\"$modelId\" was not in the ${listed.size} model(s) the endpoint returned. " +
                    "A manually added id can still work; discovery just does not advertise it.",
                outcome = DiagnosticOutcome.WARN,
                elapsedMs = 0,
            )
        }

        return DiagnosticReport(providerId, modelId, steps)
    }

    /** Exception type plus a redacted message. The credential value never passes through here. */
    private fun describe(error: Throwable, secret: String): String {
        val type = error::class.simpleName ?: "error"
        val message = error.message?.takeIf { it.isNotBlank() } ?: "no message"
        return "$type: ${PortableRedaction.redact(message, setOf(secret))}"
    }

    private fun skipped(name: String, action: String, observation: String) =
        DiagnosticStep(name, action, observation, DiagnosticOutcome.SKIPPED, 0)
}
