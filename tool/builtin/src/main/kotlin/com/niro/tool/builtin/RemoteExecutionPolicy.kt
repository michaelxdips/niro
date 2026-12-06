package com.niro.tool.builtin

import java.security.MessageDigest
import java.util.Base64

/** Where a command would run. Both are opt-in and both are refused while local execution is off. */
enum class RemoteChannel(val id: String) {
    /** `RUN_COMMAND` on the Termux app installed on this device. */
    TERMUX("termux"),

    /** An SSH server reached over the network. */
    SSH("ssh"),
}

/** One SSH target. Validated once, then carried as fields, never pasted into a shell string. */
data class RemoteHost(val user: String, val host: String, val port: Int = 22) {

    /** Null when the target is not safe to connect to, with the reason instead of a bool. */
    fun validate(): String? = when {
        !USER.matches(user) -> "the user name contains characters an SSH client would split on"
        host.isBlank() || !HOST.matches(host) -> "the host is not a plain DNS name or IP address"
        port !in 1..65535 -> "the port must be between 1 and 65535"
        else -> null
    }

    private companion object {
        val USER = Regex("[A-Za-z0-9._-]{1,32}")
        val HOST = Regex("[A-Za-z0-9](?:[A-Za-z0-9._-]{0,252})")
    }
}

sealed interface RemoteDecision {
    data class Allowed(val command: String) : RemoteDecision

    data class Refused(val reason: String) : RemoteDecision
}

/**
 * The deny-first floor for Layer 2 execution. One value decides every question, because a floor
 * spread across a settings screen, a receiver and two runners is three floors that will disagree.
 *
 * The order is the invariant:
 *
 * 1. **Off means off.** Disabled returns Refused for every channel and an empty picker list, so
 *    nothing can be loaded, no socket opens and no intent is built.
 * 2. **One command, no composition.** Newline, `;`, `&&`, `||`, `|`, backtick, `$(`, `>>` and `<`
 *    are refused outright. That is what makes the rest of the list meaningful: a denylist you can
 *    chain around is decoration.
 * 3. **The static denylist**, plus the user's own deny globs, matched against the whole command. A
 *    false positive costs one refused command; a false negative costs the device.
 * 4. **SSH needs a pinned host key**, and a key that does not match the pin is refused. There is no
 *    "trust on first use" branch and no `StrictHostKeyChecking=no` equivalent anywhere in this code.
 *
 * It never returns Allowed for a channel while the setting is off, and it never rewrites a command:
 * what was refused stays refused, it is not sanitised into something that runs.
 */
class RemoteExecutionPolicy(
    private val enabled: Boolean,
    private val denyGlobs: List<String> = emptyList(),
    private val hostKeyPins: Map<String, String> = emptyMap(),
) {

    /** The channels a picker may show. Empty while the setting is off. */
    fun channels(): List<RemoteChannel> =
        if (enabled) RemoteChannel.entries.filter { it != RemoteChannel.SSH || hostKeyPins.isNotEmpty() } else emptyList()

    fun authorize(channel: RemoteChannel, command: String, host: RemoteHost? = null): RemoteDecision {
        if (!enabled) return RemoteDecision.Refused(OFF_MESSAGE)
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return RemoteDecision.Refused("the command is empty")
        if (trimmed.length > MAX_COMMAND_CHARS) {
            return RemoteDecision.Refused("the command is longer than $MAX_COMMAND_CHARS characters")
        }
        COMPOSITION.firstOrNull { it.containsMatchIn(trimmed) }?.let { pattern ->
            return RemoteDecision.Refused(
                "shell composition is not allowed (found \"${pattern.pattern}\"); run one command with no pipes, redirects or chains",
            )
        }
        val lower = trimmed.lowercase()
        // The refused word is the program being started, not a word that appears mid-line, so a
        // command such as `head -n 1 rm.txt` still runs while `mkfs.ext4` cannot hide behind a dot.
        val binary = lower.substringBefore(' ').substringBefore('\t')
        val denied = DENIED_PREFIXES.firstOrNull { binary == it || binary.startsWith("$it.") }
            ?: DENIED_SUBSTRINGS.firstOrNull { it in lower }
        if (denied != null) return RemoteDecision.Refused("this command is refused by the execution floor")
        val userRule = denyGlobs.filter { it.isNotBlank() }
            .map { PermissionGlob(it) }
            .firstOrNull { it.matches(lower) }
        if (userRule != null) return RemoteDecision.Refused("this command is blocked by your deny list")
        return when (channel) {
            RemoteChannel.TERMUX -> RemoteDecision.Allowed(trimmed)
            RemoteChannel.SSH -> {
                if (host == null) return RemoteDecision.Refused("an SSH command needs a target host")
                host.validate()?.let { return RemoteDecision.Refused(it) }
                if (hostKeyPins[host.host] == null) {
                    return RemoteDecision.Refused("no pinned host key for ${host.host}; add its fingerprint before connecting")
                }
                RemoteDecision.Allowed(trimmed)
            }
        }
    }

    /**
     * Verifies a key the server actually presented. Returns null when it matches the pin, or the
     * refusal reason. Refuses when the host was never pinned or when the presented key differs: a
     * changed key is treated as an attack, not a rotation.
     */
    fun verifyHostKey(host: RemoteHost, presentedKeyBase64: String): String? {
        if (!enabled) return OFF_MESSAGE
        val pinned = hostKeyPins[host.host] ?: return "no pinned host key for ${host.host}"
        val presented = SshHostKey.fingerprint(presentedKeyBase64)
            ?: return "the presented host key is not valid base64"
        return if (presented == pinned) {
            null
        } else {
            "the host key for ${host.host} does not match the pin; the connection was refused"
        }
    }

    private companion object {
        const val OFF_MESSAGE = "execution on this device is off in Settings"
        const val MAX_COMMAND_CHARS = 4_000

        /** Any of these means the text is more than one command, whatever the denylist says. */
        val COMPOSITION = listOf(
            Regex("\n"),
            Regex("\r"),
            Regex(";"),
            Regex("&&"),
            Regex("\\|\\|"),
            Regex("\\|"),
            Regex("`"),
            Regex("\\$\\("),
            Regex(">"),
            Regex("<"),
            Regex("&"),
        )

        /** First word of the command. These are refused even when every other rule would allow it. */
        val DENIED_PREFIXES = listOf(
            "rm", "rmdir", "mv", "dd", "mkfs", "fdisk", "parted", "mke2fs",
            "shutdown", "reboot", "poweroff", "halt",
            "su", "sudo", "doas",
            "pm", "am", "settings", "input", "wm", "svc",
            "mount", "umount", "chmod", "chown", "chroot",
            "insmod", "rmmod", "modprobe",
            "kill", "pkill", "killall",
            "eval", "exec", "source", "setprop",
            "ssh", "scp", "sftp", "nc", "ncat", "netcat",
            "curl", "wget", "systemctl", "service",
            "termux-reload-settings", "termux-setup-storage",
        )

        /** Refused wherever they appear, because they hand the rest of the line to another shell. */
        val DENIED_SUBSTRINGS = listOf(
            "bash -c", "sh -c", "zsh -c", "busybox sh", "xargs sh",
            "> /dev", "chmod 777", ":(){", "forkbomb", "/system/", "/data/data/",
        )
    }
}

/** Case-insensitive glob over the whole command, using the same dialect as the permission rules. */
private class PermissionGlob(pattern: String) {
    private val regex: Regex = run {
        val out = StringBuilder("^")
        for (c in pattern.trim().lowercase()) {
            when (c) {
                '*' -> out.append(".*")
                '?' -> out.append('.')
                in ".()+|^$@%[]{}\\".toCharArray() -> out.append('\\').append(c)
                else -> out.append(c)
            }
        }
        Regex(out.append('$').toString())
    }

    fun matches(subject: String): Boolean = regex.matches(subject)
}

/**
 * OpenSSH host key pinning.
 *
 * A pin is the SHA-256 fingerprint of the raw key blob, calculated the same way `ssh-keygen -lf`
 * does, so a user can paste a value they can verify by hand. Pins are compared as strings: a key
 * that is merely "also valid" is still a different key and is refused.
 */
object SshHostKey {

    private const val BASE64_ALGORITHM = "SHA-256"

    /** `SHA256:...` for a base64 key blob, or null when the blob is not valid base64. */
    fun fingerprint(keyBase64: String): String? {
        val raw = runCatching { Base64.getDecoder().decode(keyBase64.trim()) }.getOrNull() ?: return null
        if (raw.isEmpty()) return null
        val digest = MessageDigest.getInstance(BASE64_ALGORITHM).digest(raw)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /**
     * One line of an OpenSSH `known_hosts` file: `host[,alias] keytype base64blob`, an optional
     * leading `@cert-authority` / `@revoked` marker, and `#` comments are all handled. A hashed entry
     * (`|1|salt|hash`) is reported as null: it cannot be matched without the HMAC, and pretending it
     * matched would be worse than asking the user for a plain line.
     */
    fun parseKnownHostsLine(line: String): PinnedHostKey? {
        val text = line.trim()
        if (text.isEmpty() || text.startsWith("#")) return null
        val parts = text.split(Regex("\\s+"))
        if (parts.size < 3) return null
        val (hostsPart, keyType, blob) = parts
        if (hostsPart.startsWith("|") || hostsPart.startsWith("@")) return null
        if (!keyType.startsWith("ssh-") && !keyType.startsWith("ecdsa-")) return null
        val pin = fingerprint(blob) ?: return null
        return PinnedHostKey(
            hosts = hostsPart.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            keyType = keyType,
            fingerprint = pin,
        )
    }

    data class PinnedHostKey(val hosts: List<String>, val keyType: String, val fingerprint: String)
}
