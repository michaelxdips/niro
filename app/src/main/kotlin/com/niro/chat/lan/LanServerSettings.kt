package com.niro.chat.lan

import java.io.File
import java.net.BindException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Persisted opt-in and listener configuration. The password never enters this file. */
@Serializable
data class LanServerConfig(
    val enabled: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val passwordCredentialId: String = KeystoreLanPasswordVault.DEFAULT_CREDENTIAL_ID,
) {
    internal fun isValid(): Boolean = port in PORT_RANGE && passwordCredentialId.isNotBlank()

    companion object {
        const val DEFAULT_PORT = 8443
        val PORT_RANGE = 1024..65535
    }
}

class LanServerSettingsStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {
    @Synchronized
    fun read(): LanServerConfig = runCatching {
        json.decodeFromString<LanServerConfig>(file.readText())
    }.getOrDefault(LanServerConfig())

    @Synchronized
    fun write(config: LanServerConfig) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(LanServerConfig.serializer(), config))
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            part.delete()
        }
    }
}

sealed interface LanServerStatus {
    data object Disabled : LanServerStatus
    data object Stopped : LanServerStatus
    data object Starting : LanServerStatus
    data class Running(val port: Int, val fingerprint: String? = null) : LanServerStatus
    data class Failed(val reason: Failure) : LanServerStatus
    data class Refused(val reason: Refusal) : LanServerStatus

    enum class Failure { FOREGROUND, BIND, LISTENER, SETTINGS }
    enum class Refusal { PASSWORD_REQUIRED, INVALID_CONFIG }
}

/** One runtime shared by the service and settings. Only the service can request a bind. */
class LanServerController(
    private val settings: LanServerSettingsStore,
    private val vault: LanPasswordVault,
    private val chat: LanChatPort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sessions: LanSessionStore = LanSessionStore(clock),
    private val throttle: LanLoginThrottle = LanLoginThrottle(clock = clock),
    private val serverFactory: (LanHttpHandler, Int) -> LanServer = { handler, port ->
        LanHttpsServer(handler = handler, port = port, tls = LanTls.create(sanIpAddresses = LanAddress.localIpv4()))
    },
) {
    private val lock = Any()
    private var server: LanServer? = null
    private var attempt: Any? = null
    private val _config = MutableStateFlow(settings.read())
    val config: StateFlow<LanServerConfig> = _config.asStateFlow()
    private val _status = MutableStateFlow(idleStatus())
    val status: StateFlow<LanServerStatus> = _status.asStateFlow()

    fun hasPassword(): Boolean = vault.hasUsablePassword()

    /** Called only after the service has entered the foreground. */
    internal fun beginStart(): Any? = synchronized(lock) {
        if (server != null || attempt != null) return null
        if (!_config.value.enabled) {
            _status.value = LanServerStatus.Disabled
            return null
        }
        Any().also {
            attempt = it
            _status.value = LanServerStatus.Starting
        }
    }

    internal fun start(ticket: Any): LanServerStatus? {
        var created: LanServer? = null
        try {
            val config = synchronized(lock) {
                if (ticket !== attempt) return null
                val current = _config.value
                if (!current.isValid()) return finishStart(LanServerStatus.Refused(LanServerStatus.Refusal.INVALID_CONFIG))
                if (!vault.hasUsablePassword()) return finishStart(LanServerStatus.Refused(LanServerStatus.Refusal.PASSWORD_REQUIRED))
                current
            }
            val handler = LanHttpHandler(vault, sessions, chat, throttle, clock)
            // Certificate creation is outside the lock. A stop can invalidate the ticket before bind.
            val candidate = serverFactory(handler, config.port)
            created = candidate
            return synchronized(lock) {
                if (ticket !== attempt) {
                    candidate.stop()
                    return null
                }
                val fingerprint = (candidate as? LanHttpsServer)?.tlsFingerprint()
                val port = candidate.start()
                server = candidate
                finishStart(LanServerStatus.Running(port, fingerprint))
            }
        } catch (error: Exception) {
            runCatching { created?.stop() }
            return synchronized(lock) {
                if (ticket !== attempt) return null
                val reason = if (error is BindException) LanServerStatus.Failure.BIND else LanServerStatus.Failure.LISTENER
                finishStart(LanServerStatus.Failed(reason))
            }
        }
    }

    internal fun foregroundStartFailed() = synchronized(lock) {
        if (_config.value.enabled && server == null && attempt == null) {
            _status.value = LanServerStatus.Failed(LanServerStatus.Failure.FOREGROUND)
        }
    }

    internal fun stop(preserveFailure: Boolean = false) = synchronized(lock) {
        closeListener()
        val current = _status.value
        if (!preserveFailure || (current !is LanServerStatus.Failed && current !is LanServerStatus.Refused)) {
            _status.value = idleStatus()
        }
    }

    /** Changes saved consent only; it does not start the listener. Revocation stops it immediately. */
    fun setEnabled(enabled: Boolean): Boolean = synchronized(lock) {
        if (!enabled) closeListener()
        if (enabled && !vault.hasUsablePassword()) {
            closeListener()
            if (_config.value.enabled && !persist(_config.value.copy(enabled = false))) return false
            _status.value = LanServerStatus.Refused(LanServerStatus.Refusal.PASSWORD_REQUIRED)
            return false
        }
        if (!persist(_config.value.copy(enabled = enabled))) return false
        if (server == null && attempt == null) _status.value = idleStatus()
        true
    }

    fun setPassword(password: CharArray): PasswordProblem? = synchronized(lock) {
        val problem = vault.store(password)
        if (problem == null) {
            sessions.revokeAll()
            if (_status.value == LanServerStatus.Refused(LanServerStatus.Refusal.PASSWORD_REQUIRED)) {
                _status.value = idleStatus()
            }
        }
        problem
    }

    fun clearPassword(): Boolean = synchronized(lock) {
        closeListener()
        val saved = persist(_config.value.copy(enabled = false))
        try {
            vault.clear()
        } catch (_: Exception) {
            _status.value = LanServerStatus.Failed(LanServerStatus.Failure.SETTINGS)
            return false
        }
        if (saved) _status.value = idleStatus()
        saved
    }

    /** Do not imply a newly saved port is live. A port edit requires the service to be stopped. */
    fun setPort(port: Int): Boolean = synchronized(lock) {
        if (port !in LanServerConfig.PORT_RANGE || server != null || attempt != null) return false
        if (!persist(_config.value.copy(port = port))) return false
        _status.value = idleStatus()
        true
    }

    private fun finishStart(result: LanServerStatus): LanServerStatus {
        attempt = null
        _status.value = result
        return result
    }

    private fun closeListener() {
        attempt = null
        server?.let { runCatching { it.stop() } }
        server = null
        sessions.revokeAll()
    }

    private fun idleStatus(): LanServerStatus =
        if (_config.value.enabled) LanServerStatus.Stopped else LanServerStatus.Disabled

    private fun persist(config: LanServerConfig): Boolean = try {
        settings.write(config)
        _config.value = config
        true
    } catch (_: Exception) {
        _status.value = LanServerStatus.Failed(LanServerStatus.Failure.SETTINGS)
        false
    }
}
