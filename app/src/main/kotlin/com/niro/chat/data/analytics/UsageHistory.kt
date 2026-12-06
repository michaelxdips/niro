package com.niro.chat.data.analytics

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One received provider usage event, with whatever attribution was known when it arrived.
 *
 * The counts are exactly what the provider reported. [providerId], [modelId], and [runId] are
 * nullable because legacy callers may not supply them; an unattributed record is still a real
 * token count, it just cannot be priced.
 */
@Serializable
data class UsageRecord(
    val atEpochMs: Long,
    val inputTokens: Int,
    val outputTokens: Int,
    val providerId: String? = null,
    val modelId: String? = null,
    val runId: String? = null,
) {
    val totalTokens: Int get() = inputTokens + outputTokens
}

/**
 * The sink [com.niro.chat.data.usage.UsageLedger] appends to. Synchronous and exception free: a
 * ledger must never fail a stream because the history file is busy.
 */
fun interface UsageHistorySink {
    fun record(
        inputTokens: Int,
        outputTokens: Int,
        atEpochMs: Long,
        providerId: String?,
        modelId: String?,
    )

    fun recordForRun(
        runId: String?,
        inputTokens: Int,
        outputTokens: Int,
        atEpochMs: Long,
        providerId: String?,
        modelId: String?,
    ) = record(inputTokens, outputTokens, atEpochMs, providerId, modelId)
}

/**
 * Append-only JSON Lines usage history.
 *
 * Room has no usage table and this milestone does not add one, so the history lives in one file next
 * to the other non-secret stores. A line is written per received usage event, the file is bounded
 * (when it grows past [MAX_BYTES] the oldest half is dropped by rewriting a `.part` file), and a
 * malformed line is skipped instead of failing the read: a partial write must not hide the rest.
 */
class UsageHistoryStore(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxRecords: Int = MAX_RECORDS,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {

    @Synchronized
    fun append(record: UsageRecord) {
        file.parentFile?.mkdirs()
        file.appendText(json.encodeToString(UsageRecord.serializer(), record) + "\n")
        if (file.length() > MAX_BYTES) trim()
    }

    fun append(
        inputTokens: Int,
        outputTokens: Int,
        providerId: String? = null,
        modelId: String? = null,
        runId: String? = null,
    ) {
        append(UsageRecord(clock(), inputTokens, outputTokens, providerId, modelId, runId))
    }

    @Synchronized
    fun records(): List<UsageRecord> {
        if (!file.exists()) return emptyList()
        return runCatching { file.readLines() }.getOrDefault(emptyList()).mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            runCatching { json.decodeFromString(UsageRecord.serializer(), trimmed) }.getOrNull()
        }
    }

    /** Sink for [com.niro.chat.data.usage.UsageLedger]; attribution comes from the ledger call. */
    fun asSink(): UsageHistorySink = object : UsageHistorySink {
        override fun record(
            inputTokens: Int,
            outputTokens: Int,
            atEpochMs: Long,
            providerId: String?,
            modelId: String?,
        ) {
            runCatching { append(UsageRecord(atEpochMs, inputTokens, outputTokens, providerId, modelId)) }
        }

        override fun recordForRun(
            runId: String?,
            inputTokens: Int,
            outputTokens: Int,
            atEpochMs: Long,
            providerId: String?,
            modelId: String?,
        ) {
            runCatching { append(UsageRecord(atEpochMs, inputTokens, outputTokens, providerId, modelId, runId)) }
        }
    }

    /** Atomic rewrite that keeps the newest [maxRecords] lines. */
    private fun trim() {
        val kept = records().takeLast(maxRecords)
        val part = File(file.parentFile, file.name + ".part")
        part.writeText(kept.joinToString("") { json.encodeToString(UsageRecord.serializer(), it) + "\n" })
        if (file.exists() && !file.delete()) {
            part.delete()
            return
        }
        part.renameTo(file)
    }

    companion object {
        const val MAX_RECORDS = 20_000
        const val MAX_BYTES = 4L * 1024L * 1024L
    }
}
