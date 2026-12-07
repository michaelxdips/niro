package com.niro.chat.research

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class DriftSeverity {
    NONE,
    MINOR,
    MATERIAL,
}

@Serializable
data class SourceMonitorSubscription(
    val subId: String,
    val url: String,
    val linkedClaimIds: List<String>,
    val baselineNormalized: String,
    val lastHash: String,
    val maxBudgetUsd: Double,
    val spentUsd: Double = 0.0,
    val active: Boolean = true,
    val lastDrift: DriftSeverity = DriftSeverity.NONE,
    val impactedClaimIds: List<String> = emptyList(),
)

/**
 * Monitors subscribed URLs for content drift, distinguishes minor whitespace/punctuation churn from
 * material changes impacting claims, enforces cost caps, and supports clean opt-out (`GAP-039`).
 */
class SourceMonitorEngine(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private var subscriptions: List<SourceMonitorSubscription> = load()

    fun subscribe(
        url: String,
        linkedClaimIds: List<String>,
        baselineText: String,
        maxBudgetUsd: Double,
    ): SourceMonitorSubscription = synchronized(lock) {
        val norm = normalizeMinor(baselineText)
        val record = SourceMonitorSubscription(
            subId = "mon-" + UUID.randomUUID().toString().take(8),
            url = url.trim(),
            linkedClaimIds = linkedClaimIds,
            baselineNormalized = norm,
            lastHash = sha256(baselineText),
            maxBudgetUsd = maxBudgetUsd.coerceAtLeast(0.0),
        )
        upsert(record)
        record
    }

    fun get(subId: String): SourceMonitorSubscription? = subscriptions.firstOrNull { it.subId == subId }

    fun recordCheck(
        subId: String,
        newText: String,
        checkCostUsd: Double,
    ): Result<SourceMonitorSubscription> = synchronized(lock) {
        val current = get(subId)
            ?: return@synchronized Result.failure(IllegalArgumentException("Unknown monitor subscription '$subId'."))
        if (!current.active) {
            return@synchronized Result.failure(IllegalStateException("Subscription '$subId' is unsubscribed."))
        }
        val nextSpent = current.spentUsd + checkCostUsd.coerceAtLeast(0.0)
        if (nextSpent > current.maxBudgetUsd + 1e-9) {
            return@synchronized Result.failure(IllegalStateException("Source monitor budget exceeded for '$subId'."))
        }

        val nextHash = sha256(newText)
        val nextNorm = normalizeMinor(newText)
        val drift = when {
            nextHash == current.lastHash -> DriftSeverity.NONE
            nextNorm == current.baselineNormalized -> DriftSeverity.MINOR
            else -> DriftSeverity.MATERIAL
        }
        val impacted = if (drift == DriftSeverity.MATERIAL) current.linkedClaimIds else emptyList()
        val updated = current.copy(
            lastHash = nextHash,
            spentUsd = nextSpent,
            lastDrift = drift,
            impactedClaimIds = impacted,
        )
        upsert(updated)
        Result.success(updated)
    }

    fun unsubscribe(subId: String) = synchronized(lock) {
        val current = get(subId) ?: return@synchronized
        upsert(current.copy(active = false))
    }

    private fun normalizeMinor(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun upsert(sub: SourceMonitorSubscription) {
        subscriptions = (subscriptions.filterNot { it.subId == sub.subId } + sub).takeLast(MAX_SUBS)
        save()
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun load(): List<SourceMonitorSubscription> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(SourceMonitorSubscription.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(ListSerializer(SourceMonitorSubscription.serializer()), subscriptions), Charsets.UTF_8)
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
        private const val MAX_SUBS = 100
    }
}
