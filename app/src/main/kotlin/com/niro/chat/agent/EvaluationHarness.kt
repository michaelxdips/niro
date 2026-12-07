package com.niro.chat.agent

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class EvalSuiteCase(
    val caseId: String,
    val prompt: String,
    val expectedSubstring: String,
)

@Serializable
data class EvalRunRecord(
    val runId: String,
    val suiteId: String,
    val providerId: String,
    val modelId: String,
    val results: Map<String, String>,
    val latencyMs: Long,
    val totalTokens: Int,
    val costUsd: Double,
)

data class EvalComparisonSummary(
    val runA: String,
    val runB: String,
    val passRateA: Double,
    val passRateB: Double,
    val latencyDeltaMs: Long,
    val costDeltaUsd: Double,
)

/**
 * Repeatable model evaluation harness with secret-redacted report export (`GAP-033`, `TOOL-024`).
 */
class EvaluationHarness(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private var runs: List<EvalRunRecord> = load()

    fun recordRun(record: EvalRunRecord) = synchronized(lock) {
        runs = (runs.filterNot { it.runId == record.runId } + record).takeLast(MAX_RUNS)
        save()
    }

    fun compare(runIdA: String, runIdB: String, suite: List<EvalSuiteCase>): EvalComparisonSummary {
        val a = runs.firstOrNull { it.runId == runIdA } ?: throw IllegalArgumentException("Unknown eval run '$runIdA'.")
        val b = runs.firstOrNull { it.runId == runIdB } ?: throw IllegalArgumentException("Unknown eval run '$runIdB'.")
        val count = suite.size.coerceAtLeast(1).toDouble()
        val passA = suite.count { case -> a.results[case.caseId].orEmpty().contains(case.expectedSubstring) } / count
        val passB = suite.count { case -> b.results[case.caseId].orEmpty().contains(case.expectedSubstring) } / count
        return EvalComparisonSummary(
            runA = a.runId,
            runB = b.runId,
            passRateA = passA,
            passRateB = passB,
            latencyDeltaMs = a.latencyMs - b.latencyMs,
            costDeltaUsd = a.costUsd - b.costUsd,
        )
    }

    fun exportRedactedReport(runId: String): String {
        val run = runs.firstOrNull { it.runId == runId } ?: throw IllegalArgumentException("Unknown eval run '$runId'.")
        return buildString {
            appendLine("# Eval Report ${run.runId}")
            appendLine("suite: ${run.suiteId}, provider: ${run.providerId}, model: ${run.modelId}")
            appendLine("latencyMs: ${run.latencyMs}, tokens: ${run.totalTokens}, costUsd: ${run.costUsd}")
            run.results.forEach { (caseId, output) ->
                appendLine("- $caseId: ${redactSecrets(output)}")
            }
        }.trimEnd()
    }

    private fun redactSecrets(text: String): String =
        text.replace(Regex("(?i)(bearer\\s+|sk-|ghp_|xoxb-)[a-z0-9._-]+"), "[REDACTED]")

    private fun load(): List<EvalRunRecord> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(EvalRunRecord.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(EvalRunRecord.serializer()), runs), Charsets.UTF_8)
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    companion object {
        private const val MAX_RUNS = 50
    }
}
