package com.niro.chat.remote

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave3RunnerPairingAndAcpTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun pairingPolicyRejectsUnpinnedInvalidOrUnscopedConfigs() {
        val valid = DesktopRunnerConfig(
            id = "runner-1",
            displayName = "Workstation",
            endpointUrl = "http://100.64.0.12:8787",
            pinnedFingerprint = "SHA256:abc123def456",
            credentialId = "cred-runner-1",
            workspaceId = "ws-niro",
            workspaceRoot = "/home/user/projects/niro",
            adapterKind = RunnerAdapterKind.OPENCODE_ACP,
        )
        assertNull(RunnerPairingPolicy.validate(valid))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(pinnedFingerprint = "")))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(pinnedFingerprint = "   ")))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(endpointUrl = "ftp://100.64.0.12:8787")))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(endpointUrl = "not-a-url")))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(workspaceId = "")))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(workspaceRoot = "")))
        assertNotNull(RunnerPairingPolicy.validate(valid.copy(credentialId = "")))
    }

    @Test
    fun capabilityNegotiatorAcceptsV1AdaptersAndRejectsUnsupportedMajor() {
        val openCode = AcpCapabilities(
            adapterId = "opencode-acp",
            adapterVersion = "1.2.0",
            protocolVersion = "1.0",
            supportsPlan = true,
            supportsDiff = true,
            supportsTests = true,
            supportsWorktree = true,
            supportsStop = true,
            supportsCursorReplay = true,
        )
        val miniMax = AcpCapabilities(
            adapterId = "minimax-acp",
            adapterVersion = "0.9.4",
            protocolVersion = "1.1",
            supportsPlan = true,
            supportsDiff = true,
            supportsTests = false,
            supportsWorktree = false,
            supportsStop = true,
            supportsCursorReplay = true,
        )
        val v2 = openCode.copy(protocolVersion = "2.0")

        assertEquals(openCode, AcpCapabilityNegotiator.negotiate(openCode).getOrThrow())
        assertEquals(miniMax, AcpCapabilityNegotiator.negotiate(miniMax).getOrThrow())
        val rejected = AcpCapabilityNegotiator.negotiate(v2).exceptionOrNull()
        assertTrue(rejected is RunnerError.IncompatibleAdapterVersion)
    }

    @Test
    fun httpTransportVerifiesPinnedFingerprintAndSendsBearerAndWorkspaceHeaders() = runTest {
        val expectedFingerprint = "SHA256:9f86d081884c7d659a2feaa0c55ad015"
        var capturedAuth: String? = null
        var capturedWorkspace: String? = null
        var serverFingerprint: String? = expectedFingerprint

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/acp/capabilities") { exchange ->
            capturedAuth = exchange.requestHeaders.getFirst("Authorization")
            capturedWorkspace = exchange.requestHeaders.getFirst("X-Niro-Workspace-Id")
            serverFingerprint?.let { fp ->
                exchange.responseHeaders.add("X-Niro-Host-Fingerprint", fp)
            }
            val payload = json.encodeToString(
                AcpCapabilities(
                    adapterId = "opencode-acp",
                    adapterVersion = "1.4.2",
                    protocolVersion = "1.0",
                    supportsPlan = true,
                    supportsDiff = true,
                    supportsTests = true,
                    supportsWorktree = true,
                    supportsStop = true,
                    supportsCursorReplay = true,
                ),
            ).toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val port = server.address.port
            val runner = DesktopRunnerConfig(
                id = "r1",
                displayName = "Desktop",
                endpointUrl = "http://127.0.0.1:$port",
                pinnedFingerprint = expectedFingerprint,
                credentialId = "cred-r1",
                workspaceId = "ws-alpha",
                workspaceRoot = "C:/repo/niro",
                adapterKind = RunnerAdapterKind.OPENCODE_ACP,
            )
            val transport = HttpRunnerTransport()

            val caps = transport.handshake(runner, "secret-token-xyz").getOrThrow()
            assertEquals("opencode-acp", caps.adapterId)
            assertEquals("1.4.2", caps.adapterVersion)
            assertEquals("Bearer secret-token-xyz", capturedAuth)
            assertEquals("ws-alpha", capturedWorkspace)

            serverFingerprint = "SHA256:tampered"
            val mismatch = transport.handshake(runner, "secret-token-xyz").exceptionOrNull()
            assertTrue("expected FingerprintMismatch, got $mismatch", mismatch is RunnerError.FingerprintMismatch)

            serverFingerprint = null
            val missing = transport.handshake(runner, "secret-token-xyz").exceptionOrNull()
            assertTrue("expected FingerprintMismatch, got $missing", missing is RunnerError.FingerprintMismatch)
        } finally {
            server.stop(0)
        }
    }
}
