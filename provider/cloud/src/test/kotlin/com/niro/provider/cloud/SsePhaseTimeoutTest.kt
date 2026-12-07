package com.niro.provider.cloud

import com.niro.core.contracts.GenerationError
import com.niro.core.contracts.GenerationRequest
import com.niro.core.contracts.ProviderCredential
import com.niro.core.contracts.StreamEvent
import com.niro.core.contracts.TimeoutPhase
import com.niro.core.model.BranchId
import com.niro.core.model.ConversationId
import com.niro.core.model.Message
import com.niro.core.model.MessageId
import com.niro.core.model.MessageRole
import com.niro.core.model.ModelId
import com.niro.core.model.ProviderId
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SsePhaseTimeoutTest {

    private fun sampleRequest(url: String) = GenerationRequest(
        modelId = ModelId("model-a"),
        messages = listOf(
            Message(
                id = MessageId("u1"),
                conversationId = ConversationId("c1"),
                parentMessageId = null,
                branchId = BranchId("main"),
                role = MessageRole.USER,
                content = "hello",
                createdAtEpochMs = 1L,
            ),
        ),
        systemPrompt = null,
        temperature = null,
        maxOutputTokens = null,
    )

    @Test
    fun `first response timeout fires when server accepts socket but sends no headers`() = runBlocking {
        ServerSocket(0).use { server ->
            val accepted = CountDownLatch(1)
            val hold = CountDownLatch(1)
            val acceptThread = Thread {
                runCatching {
                    server.accept().use {
                        accepted.countDown()
                        hold.await(5, TimeUnit.SECONDS)
                    }
                }
            }.apply { start() }

            try {
                val transport = OkHttpSseTransport(
                    firstResponseTimeoutMs = 200L,
                    idleStreamTimeoutMs = 2_000L,
                )
                val provider = OpenAiCompatibleProvider(
                    id = ProviderId("custom"),
                    baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                    transport = transport,
                )
                val events = provider.stream(sampleRequest("http://127.0.0.1:${server.localPort}/v1"), ProviderCredential("k")).toList()
                val failed = events.filterIsInstance<StreamEvent.Failed>().single()
                assertTrue("expected Timeout error, got ${failed.error}", failed.error is GenerationError.Timeout)
                assertEquals(TimeoutPhase.FIRST_RESPONSE, (failed.error as GenerationError.Timeout).phase)
            } finally {
                hold.countDown()
                acceptThread.join(1_000)
            }
        }
    }

    @Test
    fun `mid stream idle timeout preserves partial deltas and reports MID_STREAM_IDLE phase`() = runBlocking {
        ServerSocket(0).use { server ->
            val hold = CountDownLatch(1)
            val serverThread = Thread {
                runCatching {
                    server.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write("data: {\"choices\":[{\"delta\":{\"content\":\"partial \"}}]}\n\n".toByteArray())
                        out.flush()
                        hold.await(5, TimeUnit.SECONDS)
                    }
                }
            }.apply { start() }

            try {
                val transport = OkHttpSseTransport(
                    firstResponseTimeoutMs = 2_000L,
                    idleStreamTimeoutMs = 250L,
                )
                val provider = OpenAiCompatibleProvider(
                    id = ProviderId("custom"),
                    baseUrl = "http://127.0.0.1:${server.localPort}/v1",
                    transport = transport,
                )
                val events = provider.stream(sampleRequest("http://127.0.0.1:${server.localPort}/v1"), ProviderCredential("k")).toList()
                val texts = events.filterIsInstance<StreamEvent.TextDelta>().joinToString("") { it.text }
                assertEquals("partial ", texts)
                val failed = events.filterIsInstance<StreamEvent.Failed>().single()
                assertTrue("expected Timeout error, got ${failed.error}", failed.error is GenerationError.Timeout)
                assertEquals(TimeoutPhase.MID_STREAM_IDLE, (failed.error as GenerationError.Timeout).phase)
            } finally {
                hold.countDown()
                serverThread.join(1_000)
            }
        }
    }

    @Test
    fun `cancelling slow or stalled SSE stream stops immediately without waiting for timeout`() = runBlocking {
        ServerSocket(0).use { server ->
            val socketClosed = CountDownLatch(1)
            val serverThread = Thread {
                runCatching {
                    server.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n".toByteArray())
                        out.flush()
                        // Block reading until peer closes via Stop/cancel.
                        while (reader.read() != -1) Unit
                        socketClosed.countDown()
                    }
                }
            }.apply { start() }

            val transport = OkHttpSseTransport(
                firstResponseTimeoutMs = 30_000L,
                idleStreamTimeoutMs = 30_000L,
            )
            val job = async {
                transport.stream(
                    SseRequest(
                        url = "http://127.0.0.1:${server.localPort}/v1/chat/completions",
                        headers = emptyMap(),
                        body = "{}",
                    ),
                ).toList()
            }
            delay(80)
            val startCancel = System.currentTimeMillis()
            job.cancel()
            job.join()
            val elapsed = System.currentTimeMillis() - startCancel
            assertTrue("cancelling stalled SSE took too long: ${elapsed}ms", elapsed < 2_000)
            assertTrue(socketClosed.await(2, TimeUnit.SECONDS))
            serverThread.join(1_000)
        }
    }
}
