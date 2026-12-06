package com.niro.provider.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The one model slot. Every transition is published so Settings can render the real state. */
sealed interface LocalModelState {
    data object Unloaded : LocalModelState
    data class Loading(val modelId: String) : LocalModelState
    data class Loaded(val modelId: String, val handle: Long) : LocalModelState
    data class Unloading(val modelId: String) : LocalModelState
    data class Failed(val modelId: String, val reason: String) : LocalModelState
}

/** Native load/free behind the slot. Faked in tests because the .so is absent on this host. */
interface ModelRunner {
    suspend fun load(model: LocalModel, threadCount: Int): Long
    suspend fun unload(handle: Long)
}

/**
 * FIFO slot for local models: one model loaded at a time, and a second model only starts loading
 * after the first is fully unloaded. [Mutex] is fair, so waiters are served in call order.
 */
class LocalModelLifecycle(private val runner: ModelRunner) {

    private val mutex = Mutex()
    private val _state = MutableStateFlow<LocalModelState>(LocalModelState.Unloaded)
    val state: StateFlow<LocalModelState> = _state.asStateFlow()

    suspend fun load(model: LocalModel, threadCount: Int = 4): Result<LocalModelState.Loaded> = mutex.withLock {
        val current = _state.value
        if (current is LocalModelState.Loaded && current.modelId == model.id) {
            return@withLock Result.success(current)
        }
        if (current is LocalModelState.Loaded) {
            _state.value = LocalModelState.Unloading(current.modelId)
            try {
                runner.unload(current.handle)
            } catch (e: CancellationException) {
                _state.value = LocalModelState.Failed(current.modelId, "unload cancelled")
                throw e
            } catch (e: Exception) {
                _state.value = LocalModelState.Failed(current.modelId, "unload failed: ${e.message ?: "runner error"}")
                return@withLock Result.failure(e)
            }
            _state.value = LocalModelState.Unloaded
        }

        _state.value = LocalModelState.Loading(model.id)
        try {
            val handle = runner.load(model, threadCount)
            val loaded = LocalModelState.Loaded(model.id, handle)
            _state.value = loaded
            Result.success(loaded)
        } catch (e: CancellationException) {
            _state.value = LocalModelState.Unloaded
            throw e
        } catch (e: Exception) {
            _state.value = LocalModelState.Failed(model.id, e.message ?: "native load failed")
            Result.failure(e)
        }
    }

    /** Frees the slot. Returns false when nothing was loaded (or the model was already failed). */
    suspend fun unload(): Boolean = mutex.withLock {
        val current = _state.value
        if (current !is LocalModelState.Loaded) {
            if (current is LocalModelState.Failed) _state.value = LocalModelState.Unloaded
            return@withLock false
        }
        _state.value = LocalModelState.Unloading(current.modelId)
        try {
            runner.unload(current.handle)
            _state.value = LocalModelState.Unloaded
            true
        } catch (e: CancellationException) {
            _state.value = LocalModelState.Failed(current.modelId, "unload cancelled")
            throw e
        } catch (e: Exception) {
            _state.value = LocalModelState.Failed(current.modelId, e.message ?: "native free failed")
            false
        }
    }
}

/** Production runner: blocking JNI calls hop to IO so the engine caller never blocks. */
class BridgeModelRunner(private val bridge: LlamaBridgeApi) : ModelRunner {

    override suspend fun load(model: LocalModel, threadCount: Int): Long = withContext(Dispatchers.IO) {
        val handle = bridge.load(model.path, model.contextLength, threadCount)
        if (handle == 0L) throw IllegalStateException("native load returned no handle for ${model.path}")
        handle
    }

    override suspend fun unload(handle: Long) {
        withContext(Dispatchers.IO) { bridge.free(handle) }
    }
}
