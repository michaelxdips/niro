package com.niro.chat.data.portability

/**
 * Removes credential-shaped text from anything that leaves the app.
 *
 * The archive model has no credential field, so the only way a key can reach an export is inside text
 * a user or a model typed. Two layers handle that:
 *
 * 1. **Known values.** A caller that holds secrets passes them in; each exact occurrence is replaced.
 * 2. **Known shapes.** Provider key shapes (`sk-`, `sk-ant-`, `AIza`, `ghp_`, `xox`), `Bearer` headers
 *    and `api_key: value` assignments are replaced on sight, whether or not the caller knew the value.
 *
 * The replacement is a fixed token, so a redacted archive is still readable and still valid JSON. The
 * redaction runs **before** serialization and **before** Markdown/HTML rendering, which is what makes
 * "no export format contains the secret" a property of one function instead of three renderers.
 */
object PortableRedaction {

    const val PLACEHOLDER: String = "[redacted]"

    private val shapePatterns: List<Regex> = listOf(
        Regex("""sk-ant-[A-Za-z0-9_-]{8,}"""),
        Regex("""sk-[A-Za-z0-9_-]{8,}"""),
        Regex("""AIza[0-9A-Za-z_-]{20,}"""),
        Regex("""gh[pousr]_[A-Za-z0-9]{20,}"""),
        Regex("""xox[baprs]-[A-Za-z0-9-]{10,}"""),
        Regex("""(?i)bearer\s+[A-Za-z0-9._-]{8,}"""),
    )

    /** `api_key: abc123`, `password=...`, `access token: ...`: keep the label, drop the value. */
    private val assignmentPattern = Regex(
        """(?i)\b(api[_-]?key|access[_-]?token|auth[_-]?token|refresh[_-]?token|secret|password)\b\s*[:=]\s*[^\s"',}]{4,}""",
    )

    fun redact(text: String, knownSecrets: Set<String> = emptySet()): String {
        if (text.isEmpty()) return text
        var result = text
        // Longest first: a short secret that is a prefix of a longer one must not split the longer one.
        knownSecrets.asSequence()
            .filter { it.isNotBlank() }
            .sortedByDescending { it.length }
            .forEach { secret -> result = result.replace(secret, PLACEHOLDER) }
        shapePatterns.forEach { pattern -> result = pattern.replace(result, PLACEHOLDER) }
        result = assignmentPattern.replace(result) { match -> "${match.groupValues[1]} $PLACEHOLDER" }
        return result
    }

    /**
     * Copy of the archive with every free-text field redacted.
     *
     * Ids, timestamps, statuses and branch names are kept: they are app-generated and an import needs
     * them to restore the graph. Titles, message text, reasoning, provider and model ids, error codes
     * and run error codes are free text and are all passed through [redact].
     */
    fun redactArchive(archive: PortableArchive, knownSecrets: Set<String> = emptySet()): PortableArchive = archive.copy(
        appVersionName = redact(archive.appVersionName, knownSecrets),
        conversations = archive.conversations.map { conversation ->
            conversation.copy(
                title = conversation.title?.let { redact(it, knownSecrets) },
                messages = conversation.messages.map { message ->
                    message.copy(
                        content = redact(message.content, knownSecrets),
                        reasoning = message.reasoning?.let { redact(it, knownSecrets) },
                        errorCode = message.errorCode?.let { redact(it, knownSecrets) },
                    )
                },
                runs = conversation.runs.map { run ->
                    run.copy(
                        providerId = redact(run.providerId, knownSecrets),
                        modelId = redact(run.modelId, knownSecrets),
                        errorCode = run.errorCode?.let { redact(it, knownSecrets) },
                    )
                },
            )
        },
    )
}
