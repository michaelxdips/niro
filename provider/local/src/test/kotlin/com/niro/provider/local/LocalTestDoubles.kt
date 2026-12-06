package com.niro.provider.local

import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.delay

/** Bridge double: counts Native calls and replays [tokens] to the sink. */
internal class FakeBridge(
    private val tokens: List<String> = emptyList(),
    private val failureCode: Int = 0,
) : LlamaBridgeApi {
    var loadCalls = 0
        private set
    var generateCalls = 0
        private set
    var lastPrompt: String? = null
        private set
    var lastMaxOutputTokens: Int = 0
        private set
    val cancelled = mutableListOf<Long>()
    val freed = mutableListOf<Long>()

    override fun load(modelPath: String, contextLength: Int, threadCount: Int): Long {
        loadCalls += 1
        return HANDLE
    }

    override fun generate(
        handle: Long,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        sink: (String) -> Boolean,
    ): Int {
        generateCalls += 1
        lastPrompt = prompt
        lastMaxOutputTokens = maxOutputTokens
        var written = 0
        for (token in tokens) {
            if (!sink(token)) break
            written += 1
        }
        return if (failureCode != 0) failureCode else written
    }

    override fun cancel(handle: Long) {
        cancelled += handle
    }

    override fun free(handle: Long) {
        freed += handle
    }

    companion object {
        const val HANDLE = 77L
    }
}

/** Runner double that fails the test if a second model is loaded before the first is freed. */
internal class FakeRunner : ModelRunner {
    private var loadedId: String? = null
    private var nextHandle = 0L
    val transitions = mutableListOf<String>()

    override suspend fun load(model: LocalModel, threadCount: Int): Long {
        check(loadedId == null) { "load(${model.id}) started while $loadedId is still loaded" }
        delay(5)
        loadedId = model.id
        transitions += "load:${model.id}"
        nextHandle += 1
        return nextHandle
    }

    override suspend fun unload(handle: Long) {
        transitions += "unload:$handle"
        loadedId = null
    }
}

internal class FailingRunner(private val reason: String) : ModelRunner {
    override suspend fun load(model: LocalModel, threadCount: Int): Long = throw IllegalStateException(reason)

    override suspend fun unload(handle: Long) = Unit
}

/** Plain in-memory [ModelSource]; records call order so grant-before-open is observable. */
internal class FakeModelSource(
    private val bytes: ByteArray,
    val events: MutableList<String> = mutableListOf(),
) : ModelSource {
    override fun takePersistableRead(uri: String) {
        events += "grant:$uri"
    }

    override fun open(uri: String): InputStream {
        events += "open:$uri"
        return ByteArrayInputStream(bytes)
    }
}

internal fun model(id: String) = LocalModel(
    id = id,
    displayName = "Model $id",
    path = "/models/$id.gguf",
    contextLength = 4096,
    architecture = "llama",
)
