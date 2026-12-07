package com.niro.chat.research

import java.io.File
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class ResearchSourceStatus {
    VERIFIED,
    UNREACHABLE,
    BLOCKED_DOMAIN,
    CHANGED,
}

@Serializable
enum class ClaimVerificationStatus {
    SUPPORTED,
    CONFLICTING,
    UNVERIFIED,
}

@Serializable
data class ResearchTarget(
    val locator: String,
    val conflictingGroupId: String = "default",
)

@Serializable
data class ResearchPlan(
    val objective: String,
    val allowedDomains: List<String> = emptyList(),
    val selectedFiles: List<String> = emptyList(),
    val candidateTargets: List<ResearchTarget> = emptyList(),
    val maxSources: Int = 12,
    val maxSteps: Int = 8,
)

@Serializable
data class ResearchEvidence(
    val sourceLocator: String,
    val title: String,
    val quote: String,
    val pageOrOffset: String,
    val accessedAtEpochMs: Long,
    val contentHash: String,
)

@Serializable
data class ResearchClaim(
    val claimId: String,
    val statement: String,
    val status: ClaimVerificationStatus,
    val evidence: List<ResearchEvidence>,
)

@Serializable
data class ResearchSourceRecord(
    val locator: String,
    val status: ResearchSourceStatus,
    val title: String = "",
    val pageOrOffset: String = "",
    val contentHash: String = "",
    val accessedAtEpochMs: Long = 0L,
    val errorReason: String? = null,
)

@Serializable
data class ResearchJobRecord(
    val jobId: String,
    val plan: ResearchPlan,
    val sources: List<ResearchSourceRecord> = emptyList(),
    val claims: List<ResearchClaim> = emptyList(),
    val completedSteps: Int = 0,
    val finished: Boolean = false,
)

data class FetchedSource(
    val locator: String,
    val title: String,
    val quote: String,
    val pageOrOffset: String,
    val rawText: String,
)

fun interface ResearchFetcher {
    suspend fun fetch(target: ResearchTarget): Result<FetchedSource>
}

class ResearchJobStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()

    fun load(): List<ResearchJobRecord> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        runCatching { json.decodeFromString(ListSerializer(ResearchJobRecord.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    fun save(records: List<ResearchJobRecord>) = synchronized(lock) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(ResearchJobRecord.serializer()), records))
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }
}

/**
 * Resumable, domain-scoped Deep Research engine (`GAP-034`, `GAP-035`, `GAP-037`).
 * Produces claim -> citation -> page/offset graphs with conflict & broken-source disclosures.
 */
class DeepResearchEngine(
    storeFile: File,
    private val fetcher: ResearchFetcher,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) {
    private val store = ResearchJobStore(storeFile)
    private val mutex = Mutex()
    private val _jobs = MutableStateFlow(store.load())
    val jobs: StateFlow<List<ResearchJobRecord>> = _jobs.asStateFlow()

    suspend fun createJob(plan: ResearchPlan): ResearchJobRecord {
        val record = ResearchJobRecord(
            jobId = "res-" + UUID.randomUUID().toString().take(8),
            plan = plan,
        )
        upsert(record)
        return record
    }

    suspend fun updatePlan(jobId: String, newPlan: ResearchPlan): Result<ResearchJobRecord> {
        val current = _jobs.value.firstOrNull { it.jobId == jobId }
            ?: return Result.failure(IllegalArgumentException("Unknown research job '$jobId'."))
        if (current.finished) {
            return Result.failure(IllegalStateException("Cannot edit plan of finished job '$jobId'."))
        }
        val updated = current.copy(plan = newPlan)
        upsert(updated)
        return Result.success(updated)
    }

    suspend fun runJob(jobId: String): Result<ResearchJobRecord> {
        val current = _jobs.value.firstOrNull { it.jobId == jobId }
            ?: return Result.failure(IllegalArgumentException("Unknown research job '$jobId'."))

        val sources = mutableListOf<ResearchSourceRecord>()
        val evidenceByGroup = linkedMapOf<String, MutableList<ResearchEvidence>>()
        val targets = current.plan.candidateTargets
            .distinctBy { it.locator }
            .take(current.plan.maxSources.coerceAtLeast(1))

        var steps = 0
        for (target in targets) {
            if (!isTargetAllowed(target.locator, current.plan)) {
                sources += ResearchSourceRecord(
                    locator = target.locator,
                    status = ResearchSourceStatus.BLOCKED_DOMAIN,
                    accessedAtEpochMs = nowEpochMs(),
                    errorReason = "Locator blocked by research domain/file allowlist.",
                )
                continue
            }
            if (steps >= current.plan.maxSteps.coerceAtLeast(1)) break
            steps++
            val fetched = try {
                fetcher.fetch(target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            val ts = nowEpochMs()
            fetched.fold(
                onSuccess = { doc ->
                    val hash = sha256(doc.rawText)
                    sources += ResearchSourceRecord(
                        locator = doc.locator,
                        status = ResearchSourceStatus.VERIFIED,
                        title = doc.title,
                        pageOrOffset = doc.pageOrOffset,
                        contentHash = hash,
                        accessedAtEpochMs = ts,
                    )
                    evidenceByGroup.getOrPut(target.conflictingGroupId) { mutableListOf() }.add(
                        ResearchEvidence(
                            sourceLocator = doc.locator,
                            title = doc.title,
                            quote = doc.quote,
                            pageOrOffset = doc.pageOrOffset,
                            accessedAtEpochMs = ts,
                            contentHash = hash,
                        ),
                    )
                },
                onFailure = { error ->
                    sources += ResearchSourceRecord(
                        locator = target.locator,
                        status = ResearchSourceStatus.UNREACHABLE,
                        accessedAtEpochMs = ts,
                        errorReason = error.message ?: "Source unreachable",
                    )
                },
            )
        }

        val claims = evidenceByGroup.entries.map { (groupId, evidenceList) ->
            val distinctQuotes = evidenceList.map { it.quote.trim().lowercase() }.distinct()
            val status = when {
                evidenceList.isEmpty() -> ClaimVerificationStatus.UNVERIFIED
                distinctQuotes.size > 1 -> ClaimVerificationStatus.CONFLICTING
                else -> ClaimVerificationStatus.SUPPORTED
            }
            val statement = if (evidenceList.size == 1) {
                evidenceList.first().quote
            } else {
                evidenceList.joinToString(" | ") { "${it.title}: ${it.quote}" }
            }
            ResearchClaim(
                claimId = groupId,
                statement = statement,
                status = status,
                evidence = evidenceList,
            )
        }

        val updated = current.copy(
            sources = sources,
            claims = claims,
            completedSteps = steps,
            finished = true,
        )
        upsert(updated)
        return Result.success(updated)
    }

    suspend fun recheckSources(jobId: String): Result<ResearchJobRecord> {
        val current = _jobs.value.firstOrNull { it.jobId == jobId }
            ?: return Result.failure(IllegalArgumentException("Unknown research job '$jobId'."))
        val refreshed = current.sources.map { src ->
            if (src.status != ResearchSourceStatus.VERIFIED && src.status != ResearchSourceStatus.CHANGED) {
                src
            } else {
                val target = current.plan.candidateTargets.firstOrNull { it.locator == src.locator }
                    ?: ResearchTarget(src.locator)
                val next = fetcher.fetch(target)
                val ts = nowEpochMs()
                next.fold(
                    onSuccess = { doc ->
                        val newHash = sha256(doc.rawText)
                        val newStatus = if (src.contentHash.isNotEmpty() && newHash != src.contentHash) {
                            ResearchSourceStatus.CHANGED
                        } else {
                            ResearchSourceStatus.VERIFIED
                        }
                        src.copy(status = newStatus, accessedAtEpochMs = ts, contentHash = newHash)
                    },
                    onFailure = { err ->
                        src.copy(
                            status = ResearchSourceStatus.UNREACHABLE,
                            accessedAtEpochMs = ts,
                            errorReason = err.message ?: "Source unreachable",
                        )
                    },
                )
            }
        }
        val updated = current.copy(sources = refreshed)
        upsert(updated)
        return Result.success(updated)
    }

    fun exportMarkdown(jobId: String): Result<String> {
        val job = _jobs.value.firstOrNull { it.jobId == jobId }
            ?: return Result.failure(IllegalArgumentException("Unknown research job '$jobId'."))
        return Result.success(
            buildString {
                appendLine("# Research Report: ${job.plan.objective}")
                appendLine()
                appendLine("## Claims and Citations")
                if (job.claims.isEmpty()) {
                    appendLine("No verified claims recorded.")
                } else {
                    job.claims.forEach { claim ->
                        appendLine("- [${claim.status.name}] ${claim.claimId}: ${claim.statement}")
                        claim.evidence.forEachIndexed { idx, ev ->
                            appendLine("  [${idx + 1}] ${ev.title} (${ev.sourceLocator}, ${ev.pageOrOffset}) hash=${ev.contentHash.take(12)}: \"${ev.quote}\"")
                        }
                    }
                }
                appendLine()
                appendLine("## Source Verification")
                job.sources.forEach { src ->
                    val detail = src.errorReason?.let { " ($it)" } ?: ""
                    appendLine("- ${src.status.name}: ${src.locator}$detail")
                }
            }.trimEnd(),
        )
    }

    private fun isTargetAllowed(locator: String, plan: ResearchPlan): Boolean {
        val trimmed = locator.trim()
        if (trimmed in plan.selectedFiles) return true
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        return plan.allowedDomains.any { allowed ->
            val clean = allowed.trim().lowercase()
            clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
        }
    }

    private suspend fun upsert(record: ResearchJobRecord) {
        mutex.withLock {
            val next = (_jobs.value.filterNot { it.jobId == record.jobId } + record).takeLast(MAX_JOBS)
            _jobs.value = next
            store.save(next)
        }
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_JOBS = 25
    }
}
