package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.TimeoutPhase
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** One fully-built provider HTTP request. Tests inspect [body] and [headers] without a network. */
data class SseRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: String,
)

/** One complete Server-Sent Event. [event] is the optional `event:` field name. */
data class SseFrame(val event: String?, val data: String)

/**
 * Transport boundary: the only part of an adapter that touches the network. Tests substitute a
 * scripted implementation, which is why every request-shape and stream-mapping assertion is offline.
 */
fun interface SseTransport {
    fun stream(request: SseRequest): Flow<SseFrame>
}

/**
 * Named-event SSE reader. Same framing rules as [SseAccumulator] but keeps the `event:` field for
 * protocols (Anthropic) that dispatch on it.
 */
class SseEventAccumulator {
    private val buffer = StringBuilder()
    private val dataLines = mutableListOf<String>()
    private var eventName: String? = null

    fun feed(chunk: String): List<SseFrame> {
        val frames = mutableListOf<SseFrame>()
        buffer.append(chunk)
        while (true) {
            val newlineIndex = buffer.indexOf('\n')
            if (newlineIndex < 0) break
            var line = buffer.substring(0, newlineIndex)
            buffer.delete(0, newlineIndex + 1)
            if (line.endsWith('\r')) line = line.dropLast(1)
            processLine(line, frames)
        }
        return frames
    }

    /** Flushes an unterminated event at end of socket. */
    fun finish(): List<SseFrame> {
        val frames = mutableListOf<SseFrame>()
        if (buffer.isNotEmpty()) {
            val tail = buffer.toString().trimEnd('\r', '\n')
            buffer.clear()
            processLine(tail, frames)
        }
        processLine("", frames)
        return frames
    }

    private fun processLine(line: String, frames: MutableList<SseFrame>) {
        if (line.isEmpty()) {
            if (dataLines.isNotEmpty()) {
                frames += SseFrame(eventName, dataLines.joinToString("\n"))
                dataLines.clear()
            }
            eventName = null
            return
        }
        when {
            line.startsWith("data:") -> dataLines += line.removePrefix("data:").removePrefix(" ")
            line.startsWith("event:") -> eventName = line.removePrefix("event:").removePrefix(" ").trim()
            // id:, retry:, comments: ignored; no supported protocol needs them.
        }
    }
}

/**
 * Default SSE transport. Streaming reads have no read timeout; cancellation closes the socket.
 *
 * [profile] is the per-provider proxy and extra-header override. The client is derived from the one
 * passed in (`newBuilder`) so timeouts and connection pooling are not rebuilt from scratch, and the
 * request is merged before the adapter's own headers are applied, which keeps auth headers winning.
 */
class OkHttpSseTransport(
    private val client: OkHttpClient = defaultHttpClient(),
    private val profile: ProviderNetworkProfile = ProviderNetworkProfile(),
    private val firstResponseTimeoutMs: Long = DEFAULT_FIRST_RESPONSE_TIMEOUT_MS,
    private val idleStreamTimeoutMs: Long = DEFAULT_IDLE_STREAM_TIMEOUT_MS,
) : SseTransport {

    private val effectiveClient: OkHttpClient by lazy {
        val proxy = profile.proxy?.toJavaProxy() ?: return@lazy client
        client.newBuilder().proxy(proxy).build()
    }

    override fun stream(request: SseRequest): Flow<SseFrame> = callbackFlow {
        val effective = request.withNetworkProfile(profile)
        val httpRequest = Request.Builder()
            .url(effective.url)
            .apply { effective.headers.forEach { (name, value) -> header(name, value) } }
            .post(effective.body.toRequestBody("application/json".toMediaType()))
            .build()
        val call = effectiveClient.newCall(httpRequest)
        val responseStarted = AtomicBoolean(false)
        val lastActivityMs = AtomicLong(System.currentTimeMillis())
        val timedOutPhase = AtomicReference<TimeoutPhase?>(null)

        val watchdog = launch(Dispatchers.Default) {
            val startedAtMs = System.currentTimeMillis()
            while (isActive && timedOutPhase.get() == null) {
                val now = System.currentTimeMillis()
                if (!responseStarted.get()) {
                    val remaining = firstResponseTimeoutMs - (now - startedAtMs)
                    if (remaining <= 0L) {
                        if (timedOutPhase.compareAndSet(null, TimeoutPhase.FIRST_RESPONSE)) {
                            call.cancel()
                            close(
                                GenerationError.Timeout(
                                    "first response timed out after ${firstResponseTimeoutMs}ms",
                                    TimeoutPhase.FIRST_RESPONSE,
                                ),
                            )
                        }
                        break
                    }
                    delay(remaining.coerceIn(10L, 100L))
                } else {
                    val remaining = idleStreamTimeoutMs - (now - lastActivityMs.get())
                    if (remaining <= 0L) {
                        if (timedOutPhase.compareAndSet(null, TimeoutPhase.MID_STREAM_IDLE)) {
                            call.cancel()
                            close(
                                GenerationError.Timeout(
                                    "stream stalled (idle timeout after ${idleStreamTimeoutMs}ms)",
                                    TimeoutPhase.MID_STREAM_IDLE,
                                ),
                            )
                        }
                        break
                    }
                    delay(remaining.coerceIn(10L, 100L))
                }
            }
        }

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                watchdog.cancel()
                if (timedOutPhase.get() != null) return
                if (call.isCanceled()) {
                    close()
                } else {
                    close(GenerationError.Timeout(e.message ?: "connection failed", TimeoutPhase.CONNECT))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                responseStarted.set(true)
                lastActivityMs.set(System.currentTimeMillis())
                response.use { res ->
                    if (!res.isSuccessful) {
                        watchdog.cancel()
                        close(
                            classifyHttpError(
                                status = res.code,
                                body = res.body?.string().orEmpty(),
                                retryAfterSeconds = parseRetryAfter(res.header("Retry-After")),
                            ),
                        )
                        return
                    }
                    val source = res.body?.source() ?: run {
                        watchdog.cancel()
                        close(GenerationError.EmptyResponse())
                        return
                    }
                    val accumulator = SseEventAccumulator()
                    try {
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            lastActivityMs.set(System.currentTimeMillis())
                            accumulator.feed(line + "\n").forEach { trySend(it) }
                        }
                        accumulator.finish().forEach { trySend(it) }
                        watchdog.cancel()
                        close()
                    } catch (e: IOException) {
                        watchdog.cancel()
                        if (timedOutPhase.get() == null && !call.isCanceled()) {
                            close(GenerationError.MalformedStream(e.message ?: "stream read failed"))
                        }
                    }
                }
            }
        })
        awaitClose {
            watchdog.cancel()
            call.cancel()
        }
    }

    companion object {
        const val DEFAULT_FIRST_RESPONSE_TIMEOUT_MS: Long = 45_000L
        const val DEFAULT_IDLE_STREAM_TIMEOUT_MS: Long = 60_000L
    }
}

fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    // No read timeout: a streaming response legitimately idles between chunks.
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .build()

/**
 * The same client with the profile's proxy applied. Discovery and streaming must use the same route,
 * or a provider behind a proxy would resolve models directly and then fail to stream.
 */
fun OkHttpClient.withNetworkProfile(profile: ProviderNetworkProfile): OkHttpClient {
    val proxy = profile.proxy?.toJavaProxy() ?: return this
    return newBuilder().proxy(proxy).build()
}

/**
 * Streaming transport for one provider, with the profile applied.
 *
 * Exposed as a factory so the app module can hand a profile to the adapters without depending on
 * OkHttp, which is an implementation detail of this module.
 */
fun networkSseTransport(profile: ProviderNetworkProfile): SseTransport =
    OkHttpSseTransport(defaultHttpClient().withNetworkProfile(profile), profile)

/** Model discovery on the same route, so a proxied provider can list models too. */
fun networkJsonTransport(profile: ProviderNetworkProfile): JsonHttpTransport =
    OkHttpJsonTransport(defaultHttpClient().withNetworkProfile(profile))
