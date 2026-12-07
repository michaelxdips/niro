package com.niro.chat.remote

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.niro.tool.builtin.RemoteChannel
import com.niro.tool.builtin.RemoteExecutionPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One pinned SSH target. The pin is a `SHA256:...` fingerprint, never a key or a password. */
@Serializable
data class SshTargetConfig(
    val user: String,
    val host: String,
    val port: Int = 22,
    /** `ssh-keygen -lf` style fingerprint. Empty means the target is not usable at all. */
    val pinnedFingerprint: String = "",
    /** SecureCredentialStore id holding the private key. The key itself is never in this file. */
    val credentialId: String = "",
)

/**
 * Layer 2 settings. Everything here is off until the user turns it on, and the defaults say so:
 * [enabled] and [termuxEnabled] both default to `false`, so a fresh install cannot execute anything
 * on the device and no entry appears in any picker.
 */
@Serializable
data class Layer2Settings(
    /** Master switch. Off means: no channel listed, no binary probed, no intent built. */
    val enabled: Boolean = false,
    /** Second consent, specific to running commands through Termux on this device. */
    val termuxEnabled: Boolean = false,
    val sshTargets: List<SshTargetConfig> = emptyList(),
    /** Paired opt-in desktop runners; empty by default and ignored while [enabled] is false. */
    val runners: List<DesktopRunnerConfig> = emptyList(),
    /** Extra deny globs on top of the built-in floor. Never a way to allow something. */
    val denyGlobs: List<String> = emptyList(),
) {
    /** The channels a picker may offer. Empty while the master switch is off. */
    fun channels(transportAvailable: Boolean): List<RemoteChannel> = when {
        !enabled -> emptyList()
        else -> buildList {
            if (termuxEnabled) add(RemoteChannel.TERMUX)
            if (sshTargets.any { it.pinnedFingerprint.isNotBlank() } && transportAvailable) add(RemoteChannel.SSH)
        }
    }

    /** The same value the runners enforce. Hosts without a pin are simply absent, so they refuse. */
    fun policy(): RemoteExecutionPolicy = RemoteExecutionPolicy(
        enabled = enabled,
        denyGlobs = denyGlobs,
        hostKeyPins = sshTargets
            .filter { it.pinnedFingerprint.isNotBlank() }
            .associate { it.host to it.pinnedFingerprint },
    )
}

private val Context.layer2DataStore: DataStore<Preferences> by preferencesDataStore(name = "niro_layer2")

/**
 * Storage for the Layer 2 switch and its pins.
 *
 * Kept apart from [com.niro.chat.data.SettingsStore] on purpose: this file is the only thing that
 * decides whether execution is enabled, and a single small document is easier to audit than a field
 * inside the appearance settings. Nothing here is a secret; the SSH key lives in
 * [com.niro.chat.security.SecureCredentialStore] and only its id is written here.
 */
class Layer2SettingsStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object Keys {
        val SETTINGS = stringPreferencesKey("layer2_settings")
    }

    val settings: Flow<Layer2Settings> = context.layer2DataStore.data.map { preferences ->
        preferences[Keys.SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<Layer2Settings>(raw) }.getOrNull()
        } ?: Layer2Settings()
    }

    suspend fun update(transform: (Layer2Settings) -> Layer2Settings) {
        context.layer2DataStore.edit { preferences ->
            val current = preferences[Keys.SETTINGS]?.let { raw ->
                runCatching { json.decodeFromString<Layer2Settings>(raw) }.getOrNull()
            } ?: Layer2Settings()
            preferences[Keys.SETTINGS] = json.encodeToString(Layer2Settings.serializer(), transform(current))
        }
    }

    /** Adds or replaces one pinned target. A target without a pin is refused here, not at connect time. */
    suspend fun putSshTarget(target: SshTargetConfig) {
        if (target.pinnedFingerprint.isBlank()) return
        if (target.host.isBlank() || target.user.isBlank()) return
        update { current ->
            current.copy(
                sshTargets = current.sshTargets.filterNot { it.host == target.host } + target,
            )
        }
    }

    suspend fun removeSshTarget(host: String) {
        update { current -> current.copy(sshTargets = current.sshTargets.filterNot { it.host == host }) }
    }

    /** Adds or replaces one pinned runner; invalid or unpinned configs are refused here. */
    suspend fun putRunner(config: DesktopRunnerConfig): Result<Unit> {
        RunnerPairingPolicy.validate(config)?.let { reason ->
            return Result.failure(IllegalArgumentException(reason))
        }
        update { current ->
            current.copy(
                runners = current.runners.filterNot { it.id == config.id } + config,
            )
        }
        return Result.success(Unit)
    }

    suspend fun revokeRunner(runnerId: String) {
        update { current ->
            current.copy(
                runners = current.runners.map { runner ->
                    if (runner.id == runnerId) runner.copy(revoked = true) else runner
                },
            )
        }
    }

    suspend fun removeRunner(runnerId: String) {
        update { current -> current.copy(runners = current.runners.filterNot { it.id == runnerId }) }
    }
}
