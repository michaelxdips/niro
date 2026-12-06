package com.niro.chat.tools

import com.niro.chat.remote.Layer2Settings
import com.niro.chat.remote.SshTargetConfig
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import com.niro.tool.builtin.RemoteChannel
import com.niro.tool.builtin.RemoteDecision
import com.niro.tool.builtin.RemoteExecutionPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteToolSyncTest {

    @Test
    fun `default settings register zero Layer 2 tools and never probe Termux`() {
        val registry = ToolRegistry()
        var probed = false
        val sync = RemoteToolSync(
            registry = registry,
            sshTransportAvailable = true,
            termuxInstalled = {
                probed = true
                true
            },
            runner = { _, _, _ -> Result.success("ok") },
        )

        val registered = sync.apply(Layer2Settings())

        assertTrue(registered.isEmpty())
        assertTrue(registry.names().isEmpty())
        assertFalse("Termux must not be probed when Layer 2 is off", probed)
    }

    @Test
    fun `enabling Termux registers termux_exec only when installed and unregisters when disabled`() = runTest {
        val registry = ToolRegistry()
        var installed = false
        val seen = ArrayList<Triple<RemoteChannel, String, String?>>()
        val sync = RemoteToolSync(
            registry = registry,
            sshTransportAvailable = true,
            termuxInstalled = { installed },
            runner = { channel, command, host ->
                seen += Triple(channel, command, host)
                Result.success("ran $command")
            },
        )

        assertTrue(sync.apply(Layer2Settings(enabled = true, termuxEnabled = true)).isEmpty())
        assertFalse(registry.names().contains(RemoteToolSync.TERMUX_EXEC))

        installed = true
        val registered = sync.apply(Layer2Settings(enabled = true, termuxEnabled = true))
        assertEquals(listOf(RemoteToolSync.TERMUX_EXEC), registered)

        val result = registry.get(RemoteToolSync.TERMUX_EXEC)!!.execute("""{"command":"uname -a"}""")
        assertEquals(ToolResult.Success("ran uname -a"), result)
        assertEquals(listOf(Triple(RemoteChannel.TERMUX, "uname -a", null)), seen)

        assertTrue(sync.apply(Layer2Settings(enabled = false, termuxEnabled = true)).isEmpty())
        assertFalse(registry.names().contains(RemoteToolSync.TERMUX_EXEC))
    }

    @Test
    fun `pinned SSH target registers ssh_exec, forwards host, and respects transport flag`() = runTest {
        val registry = ToolRegistry()
        val seen = ArrayList<Triple<RemoteChannel, String, String?>>()
        val pinnedTarget = SshTargetConfig(
            user = "deploy",
            host = "prod.example.com",
            port = 22,
            pinnedFingerprint = "SHA256:abc123",
            credentialId = "ssh-prod",
        )
        val settings = Layer2Settings(enabled = true, sshTargets = listOf(pinnedTarget))

        val withoutTransport = RemoteToolSync(
            registry = registry,
            sshTransportAvailable = false,
            termuxInstalled = { false },
            runner = { _, _, _ -> Result.success("ok") },
        )
        assertTrue(withoutTransport.apply(settings).isEmpty())

        val withTransport = RemoteToolSync(
            registry = registry,
            sshTransportAvailable = true,
            termuxInstalled = { false },
            runner = { channel, command, host ->
                seen += Triple(channel, command, host)
                Result.success("uptime ok")
            },
        )
        assertEquals(listOf(RemoteToolSync.SSH_EXEC), withTransport.apply(settings))

        val result = registry.get(RemoteToolSync.SSH_EXEC)!!
            .execute("""{"command":"uptime","host":"prod.example.com"}""")
        assertEquals(ToolResult.Success("uptime ok"), result)
        assertEquals(listOf(Triple(RemoteChannel.SSH, "uptime", "prod.example.com")), seen)

        assertTrue(withTransport.apply(Layer2Settings(enabled = true, sshTargets = emptyList())).isEmpty())
        assertTrue(registry.names().isEmpty())
    }

    @Test
    fun `commands refused by RemoteExecutionPolicy surface as ToolResult Failure`() = runTest {
        val registry = ToolRegistry()
        val policy = RemoteExecutionPolicy(enabled = true)
        val sync = RemoteToolSync(
            registry = registry,
            sshTransportAvailable = true,
            termuxInstalled = { true },
            runner = { channel, command, _ ->
                when (val decision = policy.authorize(channel, command)) {
                    is RemoteDecision.Allowed -> Result.success("ok")
                    is RemoteDecision.Refused -> Result.failure(IllegalStateException(decision.reason))
                }
            },
        )
        sync.apply(Layer2Settings(enabled = true, termuxEnabled = true))
        val tool = registry.get(RemoteToolSync.TERMUX_EXEC)!!

        val rmResult = tool.execute("""{"command":"rm -rf /"}""")
        assertTrue(rmResult is ToolResult.Failure)

        val chainResult = tool.execute("""{"command":"ls; id"}""")
        assertTrue(chainResult is ToolResult.Failure)
    }
}
