package com.niro.provider.local

/** Token callback for the native generate loop. Return false to stop early. */
fun interface LlamaTokenSink {
    fun onToken(text: String): Boolean
}

/**
 * The whole JNI surface. The matching `libniro_llama.so` is NOT in this repository; see
 * `ADR-0001-native-runtime-absent.md`. Every call throws UnsatisfiedLinkError on a build without it,
 * which is why nothing reaches this object before the user enables local inference and the library
 * loads.
 *
 * Expected symbols: `Java_com_niro_provider_local_LlamaNative_load`, `_generate`, `_cancel`, `_free`.
 */
object LlamaNative {
    /** Loads a GGUF file and returns an opaque handle, or 0 when the load failed. Blocking. */
    external fun load(modelPath: String, contextLength: Int, threadCount: Int): Long

    /** Emits tokens through [sink] until it returns false or [maxOutputTokens] is reached. Blocking. */
    external fun generate(
        handle: Long,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        sink: LlamaTokenSink,
    ): Int

    /** Asks an in-flight [generate] on [handle] to stop. Safe to call from another thread. */
    external fun cancel(handle: Long)

    /** Frees [handle] and its context. Blocking. */
    external fun free(handle: Long)
}

/** Kotlin-side contract, so the state machine and provider are testable without JNI. */
interface LlamaBridgeApi {
    fun load(modelPath: String, contextLength: Int, threadCount: Int): Long
    fun generate(
        handle: Long,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        sink: (String) -> Boolean,
    ): Int
    fun cancel(handle: Long)
    fun free(handle: Long)
}

/** The only production bridge: every method is one JNI call. */
object JniLlamaBridge : LlamaBridgeApi {

    override fun load(modelPath: String, contextLength: Int, threadCount: Int): Long =
        LlamaNative.load(modelPath, contextLength, threadCount)

    override fun generate(
        handle: Long,
        prompt: String,
        maxOutputTokens: Int,
        temperature: Float,
        sink: (String) -> Boolean,
    ): Int = LlamaNative.generate(handle, prompt, maxOutputTokens, temperature, LlamaTokenSink { sink(it) })

    override fun cancel(handle: Long) = LlamaNative.cancel(handle)

    override fun free(handle: Long) = LlamaNative.free(handle)
}

/** Loads the native runtime. Returns false when the .so is absent instead of killing the app. */
fun interface NativeLibraryLoader {
    fun load(): Boolean

    companion object {
        const val LIBRARY_NAME: String = "niro_llama"
    }
}

/** Production loader: the single place that calls System.loadLibrary. */
object SystemNativeLibraryLoader : NativeLibraryLoader {
    override fun load(): Boolean = try {
        System.loadLibrary(NativeLibraryLoader.LIBRARY_NAME)
        true
    } catch (e: UnsatisfiedLinkError) {
        false
    } catch (e: SecurityException) {
        false
    }
}
