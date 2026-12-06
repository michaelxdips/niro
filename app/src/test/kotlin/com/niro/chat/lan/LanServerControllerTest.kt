package com.niro.chat.lan

import java.io.File
import java.io.IOException
import java.net.BindException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanServerControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class FakeVault(initialHash: String? = null) : LanPasswordVault {
        var hash: String? = initialHash

        override fun readHash(): String? = hash

        override fun store(password: CharArray): PasswordProblem? {
            hash = LanPassword.hashWithSalt(password, ByteArray(16) { 5 }, iterations = 1_000)
            return null
        }

        override fun clear() {
            hash = null
        }
    }

    private object EmptyChat : LanChatPort {
        override fun conversations(limit: Int): List<LanConversation> = emptyList()
        override fun transcript(conversationId: String, limit: Int): LanTranscript? = null
        override fun send(conversationId: String, text: String): LanSendResult = LanSendResult.NotWired
        override fun createConversation(): LanConversation? = null
    }

    private class FakeServer(
        private val boundPort: Int = 9443,
        private val failure: Exception? = null,
        private val onCreate: (() -> Unit)? = null,
    ) : LanServer {
        var started = false
        var stopped = false

        init {
            onCreate?.invoke()
        }

        override fun start(): Int {
            failure?.let { throw it }
            started = true
            return boundPort
        }

        override fun stop() {
            stopped = true
        }
    }

    private fun store() = LanServerSettingsStore(File(folder.root, "lan-server.json"))

    private fun validPasswordHash(): String =
        LanPassword.hashWithSalt("correct horse battery".toCharArray(), ByteArray(16) { 7 }, iterations = 1_000)

    @Test
    fun `fresh controller starts disabled off by default and refuses enable without password`() {
        val controller = LanServerController(
            settings = store(),
            vault = FakeVault(null),
            chat = EmptyChat,
        )

        assertFalse(controller.config.value.enabled)
        assertEquals(LanServerStatus.Disabled, controller.status.value)
        assertNull(controller.beginStart())

        assertFalse(controller.setEnabled(true))
        assertFalse(controller.config.value.enabled)
        assertEquals(LanServerStatus.Refused(LanServerStatus.Refusal.PASSWORD_REQUIRED), controller.status.value)
    }

    @Test
    fun `start stop and failure transitions update state flow and revoke sessions`() {
        val sessions = LanSessionStore()
        var nextFailure: Exception? = null
        val created = mutableListOf<FakeServer>()
        val controller = LanServerController(
            settings = store(),
            vault = FakeVault(validPasswordHash()),
            chat = EmptyChat,
            sessions = sessions,
            serverFactory = { _, port ->
                FakeServer(boundPort = port, failure = nextFailure).also { created += it }
            },
        )

        assertTrue(controller.setEnabled(true))
        assertEquals(LanServerStatus.Stopped, controller.status.value)

        val ticket = requireNotNull(controller.beginStart())
        assertEquals(LanServerStatus.Starting, controller.status.value)
        assertFalse(controller.setPort(9555))

        val running = controller.start(ticket)
        assertEquals(LanServerStatus.Running(LanServerConfig.DEFAULT_PORT, null), running)
        assertEquals(running, controller.status.value)
        val sessionToken = sessions.issue()
        assertTrue(sessions.isValid(sessionToken))

        controller.stop()
        assertEquals(LanServerStatus.Stopped, controller.status.value)
        assertTrue(created.single().stopped)
        assertFalse(sessions.isValid(sessionToken))
        assertTrue(controller.setPort(9555))
        assertEquals(9555, controller.config.value.port)

        nextFailure = BindException("in use")
        val bindTicket = requireNotNull(controller.beginStart())
        assertEquals(LanServerStatus.Failed(LanServerStatus.Failure.BIND), controller.start(bindTicket))
        controller.stop(preserveFailure = true)
        assertEquals(LanServerStatus.Failed(LanServerStatus.Failure.BIND), controller.status.value)
        controller.stop(preserveFailure = false)
        assertEquals(LanServerStatus.Stopped, controller.status.value)

        nextFailure = IOException("tls failed")
        val listenerTicket = requireNotNull(controller.beginStart())
        assertEquals(LanServerStatus.Failed(LanServerStatus.Failure.LISTENER), controller.start(listenerTicket))

        controller.stop(preserveFailure = false)
        controller.foregroundStartFailed()
        assertEquals(LanServerStatus.Failed(LanServerStatus.Failure.FOREGROUND), controller.status.value)
    }

    @Test
    fun `disabling or clearing password stops listener and stale ticket is dropped`() {
        val sessions = LanSessionStore()
        lateinit var controller: LanServerController
        var cancelDuringCreate = false
        val created = mutableListOf<FakeServer>()

        controller = LanServerController(
            settings = store(),
            vault = FakeVault(validPasswordHash()),
            chat = EmptyChat,
            sessions = sessions,
            serverFactory = { _, port ->
                FakeServer(
                    boundPort = port,
                    onCreate = {
                        if (cancelDuringCreate) {
                            controller.stop()
                        }
                    },
                ).also { created += it }
            },
        )

        assertTrue(controller.setEnabled(true))
        cancelDuringCreate = true
        val staleTicket = requireNotNull(controller.beginStart())
        assertNull(controller.start(staleTicket))
        assertEquals(LanServerStatus.Stopped, controller.status.value)
        assertTrue(created.single().stopped)
        assertFalse(created.single().started)

        cancelDuringCreate = false
        val liveTicket = requireNotNull(controller.beginStart())
        assertTrue(controller.start(liveTicket) is LanServerStatus.Running)
        val tokenA = sessions.issue()
        assertTrue(controller.setEnabled(false))
        assertEquals(LanServerStatus.Disabled, controller.status.value)
        assertFalse(controller.config.value.enabled)
        assertFalse(sessions.isValid(tokenA))

        assertTrue(controller.setEnabled(true))
        assertNotNull(controller.beginStart()?.let { controller.start(it) })
        val tokenB = sessions.issue()
        assertTrue(controller.clearPassword())
        assertFalse(controller.config.value.enabled)
        assertEquals(LanServerStatus.Disabled, controller.status.value)
        assertFalse(sessions.isValid(tokenB))
    }
}
