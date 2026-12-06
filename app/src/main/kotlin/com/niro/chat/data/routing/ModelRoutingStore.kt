package com.niro.chat.data.routing

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.serialization.json.Json

/**
 * Persists [RoutingPolicy] as one JSON document next to the other app stores.
 *
 * The rules are configuration, not secrets: nothing here can hold a key or a password. Reads fail
 * closed, a missing or corrupt file loads an empty policy, which means routing falls back to
 * "no route", and the caller keeps the model the user already picked. Writes are atomic and invalid
 * policies are refused before the file is touched, so a typo in a rule cannot silently replace a
 * working policy with nothing.
 */
class ModelRoutingStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    fun load(): RoutingPolicy {
        if (!file.exists()) return RoutingPolicy()
        val raw = runCatching { file.readText() }.getOrNull() ?: return RoutingPolicy()
        return runCatching { json.decodeFromString(RoutingPolicy.serializer(), raw) }
            .getOrDefault(RoutingPolicy())
    }

    /** Returns false and writes nothing when [policy] does not validate. */
    @Synchronized
    fun save(policy: RoutingPolicy): Boolean {
        if (ModelRouter.validationErrors(policy).isNotEmpty()) return false
        val part = File(file.parentFile, "${file.name}.part")
        return runCatching {
            file.parentFile?.mkdirs()
            part.writeText(json.encodeToString(RoutingPolicy.serializer(), policy))
            Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun clear(): Boolean {
        File(file.parentFile, "${file.name}.part").delete()
        return !file.exists() || file.delete()
    }
}
