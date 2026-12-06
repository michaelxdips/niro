package com.niro.chat.data.usage

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * User-entered prices per provider model, stored as plain JSON because they are not secrets.
 *
 * A price is never shipped or guessed: the HUD shows a cost only for a model the user priced, and
 * the stored file is the single source for it. Keys are `<providerId>|<modelId>`.
 */
class ModelPricingStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    @Serializable
    private data class Document(
        val version: Int = 1,
        val prices: Map<String, ModelPricing> = emptyMap(),
    )

    @Synchronized
    fun all(): Map<String, ModelPricing> = read().prices.toSortedMap()

    @Synchronized
    fun pricingFor(providerId: String?, modelId: String?): ModelPricing? {
        if (providerId.isNullOrBlank() || modelId.isNullOrBlank()) return null
        return read().prices[key(providerId, modelId)]
    }

    /** False when the rates are not a usable price; an invalid price is never written. */
    @Synchronized
    fun save(providerId: String, modelId: String, pricing: ModelPricing): Boolean {
        if (providerId.isBlank() || modelId.isBlank() || !pricing.isValid) return false
        val document = read()
        write(document.copy(prices = document.prices + (key(providerId, modelId) to pricing)))
        return true
    }

    @Synchronized
    fun remove(providerId: String, modelId: String): Boolean {
        val document = read()
        val next = document.prices - key(providerId, modelId)
        if (next.size == document.prices.size) return false
        write(document.copy(prices = next))
        return true
    }

    fun key(providerId: String, modelId: String): String = "$providerId|$modelId"

    private fun read(): Document {
        if (!file.exists()) return Document()
        val raw = runCatching { file.readText() }.getOrNull() ?: return Document()
        return runCatching { json.decodeFromString<Document>(raw) }.getOrElse { Document() }
    }

    private fun write(document: Document) {
        file.parentFile?.mkdirs()
        val encoded = json.encodeToString(
            Document.serializer(),
            document.copy(prices = document.prices.toSortedMap()),
        )
        val part = File(file.parentFile, "${file.name}.part")
        part.writeText(encoded)
        if (file.exists() && !file.delete()) {
            part.delete()
            return
        }
        part.renameTo(file)
    }
}
