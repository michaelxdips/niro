package com.niro.chat.voice

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class VoiceDraftSegment(
    val segmentId: String,
    val text: String,
    val durationMs: Long,
    val localeTag: String,
)

@Serializable
data class VoiceDraftSessionState(
    val activeLocaleTag: String = "en-US",
    val segments: List<VoiceDraftSegment> = emptyList(),
)

/**
 * Restart-safe segmented voice draft store supporting locale switching, inline pre-send transcript
 * edits, and bounded audio duration limits (`GAP-054`).
 */
class VoiceSegmentDraftStore(
    private val file: File,
    private val maxTotalDurationMs: Long = DEFAULT_MAX_DURATION_MS,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val lock = Any()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<VoiceDraftSessionState> = _state.asStateFlow()

    fun setLocale(localeTag: String) = synchronized(lock) {
        val clean = localeTag.trim().ifEmpty { "en-US" }
        _state.value = _state.value.copy(activeLocaleTag = clean)
        save(_state.value)
    }

    fun appendSegment(
        text: String,
        durationMs: Long,
        localeTag: String = _state.value.activeLocaleTag,
    ): Result<VoiceDraftSegment> = synchronized(lock) {
        val current = _state.value
        val usedMs = current.segments.sumOf { it.durationMs }
        val safeDuration = durationMs.coerceAtLeast(0L)
        if (usedMs + safeDuration > maxTotalDurationMs) {
            return@synchronized Result.failure(
                IllegalArgumentException("Voice draft duration cap exceeded (${usedMs + safeDuration}ms > ${maxTotalDurationMs}ms)."),
            )
        }
        val segment = VoiceDraftSegment(
            segmentId = "vox-" + UUID.randomUUID().toString().take(8),
            text = text.trim(),
            durationMs = safeDuration,
            localeTag = localeTag.trim(),
        )
        val next = current.copy(segments = current.segments + segment)
        _state.value = next
        save(next)
        Result.success(segment)
    }

    fun editSegment(segmentId: String, updatedText: String): Boolean = synchronized(lock) {
        val current = _state.value
        if (current.segments.none { it.segmentId == segmentId }) return@synchronized false
        val next = current.copy(
            segments = current.segments.map { if (it.segmentId == segmentId) it.copy(text = updatedText.trim()) else it },
        )
        _state.value = next
        save(next)
        true
    }

    fun clear() = synchronized(lock) {
        val next = VoiceDraftSessionState(activeLocaleTag = _state.value.activeLocaleTag)
        _state.value = next
        save(next)
    }

    private fun load(): VoiceDraftSessionState {
        if (!file.exists()) return VoiceDraftSessionState()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return VoiceDraftSessionState()
        return runCatching { json.decodeFromString(VoiceDraftSessionState.serializer(), raw) }
            .getOrDefault(VoiceDraftSessionState())
    }

    private fun save(value: VoiceDraftSessionState) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(VoiceDraftSessionState.serializer(), value), Charsets.UTF_8)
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
        const val DEFAULT_MAX_DURATION_MS = 10 * 60_000L
    }
}
