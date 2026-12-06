package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One replacement of [FileMultiEditTool]. Parsed from the model's JSON, never trusted as a regex. */
private data class Patch(
    val oldString: String,
    val newString: String,
    val replaceAll: Boolean,
)

/**
 * Replaces one exact string in a text file.
 *
 * Two fences, both mandatory. Read-before-write: the path must be in [FileReadJournal], and the digest
 * recorded there must still be what is on disk. Content addressed compare-and-swap: when the model
 * passes `expected_sha256`, a different digest means somebody else changed the file and the edit is
 * refused instead of overwriting their work. Every overwrite is snapshotted first.
 */
class FileEditTool(
    sandbox: Sandbox,
    private val journal: FileReadJournal,
    private val snapshots: FileSnapshotStore? = null,
) : SandboxedTool(sandbox) {

    override val name: String = "file_edit"

    override val description: String =
        "Replace one exact string in a text file. Read the file with file_read first; an edit to a " +
            "file not read in this run is refused. Pass expected_sha256 to reject a concurrent change."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."},
          "old_string":{"type":"string","description":"Exact text to replace. Must be unambiguous."},
          "new_string":{"type":"string","description":"Replacement text. Empty deletes the match."},
          "replace_all":{"type":"boolean","description":"Replace every match. Default false."},
          "expected_sha256":{"type":"string","description":"Optional digest of the content the model read."}
        },"required":["path","old_string","new_string"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val target = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(target.message)
            is Target.Ok -> target.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val oldString = args.text("old_string") ?: return ToolResult.Failure("missing required argument: old_string")
        val newString = args.text("new_string") ?: return ToolResult.Failure("missing required argument: new_string")
        if (oldString.isEmpty()) return ToolResult.Failure("old_string is empty; refusing a match everything edit")
        if (oldString == newString) return ToolResult.Failure("old_string and new_string are identical; nothing to do")

        val current = runCatching { file.readBytes() }.getOrElse {
            return ToolResult.Failure("read failed: ${it.message ?: it::class.simpleName}")
        }
        if (current.size > MAX_CONTENT_BYTES) {
            return ToolResult.Failure("file is ${current.size} bytes, larger than the ${MAX_CONTENT_BYTES}-byte edit cap")
        }
        guard(file, current, args.text("expected_sha256"))?.let { return ToolResult.Failure(it) }

        val text = String(current, Charsets.UTF_8)
        val occurrences = countOccurrences(text, oldString)
        if (occurrences == 0) {
            return ToolResult.Failure("old_string not found in ${sandbox.displayName(file)}; nothing changed")
        }
        val replaceAll = args.flag("replace_all") ?: false
        if (!replaceAll && occurrences > 1) {
            return ToolResult.Failure(
                "old_string appears $occurrences times in ${sandbox.displayName(file)}; " +
                    "pass replace_all=true or a longer unique old_string. Nothing changed.",
            )
        }
        val replaced = if (replaceAll) text.replace(oldString, newString) else replaceOnce(text, oldString, newString)
        val bytes = replaced.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_CONTENT_BYTES) {
            return ToolResult.Failure("result is ${bytes.size} bytes, larger than the ${MAX_CONTENT_BYTES}-byte cap")
        }
        snapshots?.snapshot(sandbox.displayName(file), current)
        if (!writeFileAtomically(file, bytes)) return ToolResult.Failure("could not replace ${sandbox.displayName(file)}")
        val digest = sha256Hex(bytes)
        journal.recordDigest(file, digest)
        val replacedCount = if (replaceAll) occurrences else 1
        return ToolResult.Success(
            "edited ${sandbox.displayName(file)}: $replacedCount replacement(s), " +
                "${current.size} -> ${bytes.size} bytes, sha256 $digest",
        )
    }

    private fun guard(file: File, current: ByteArray, expectedSha256: String?): String? {
        val readDigest = journal.digestOf(file)
            ?: return "refusing to edit ${sandbox.displayName(file)}: read it with file_read first"
        val diskDigest = sha256Hex(current)
        if (readDigest != diskDigest) {
            return "${sandbox.displayName(file)} changed since it was read; re-read it before editing"
        }
        if (expectedSha256 != null && expectedSha256.lowercase() != diskDigest) {
            return "expected_sha256 does not match the current content of ${sandbox.displayName(file)}; " +
                "a concurrent change was rejected. Re-read the file."
        }
        return null
    }

    private companion object {
        const val MAX_CONTENT_BYTES: Int = 4 * 1024 * 1024
    }
}

/**
 * Applies several replacements as one transaction.
 *
 * The patches are applied to an in-memory copy first; if any patch does not find its text the whole
 * call fails and the file on disk is untouched. Only a fully applied result is snapshotted and
 * written, once, which is what makes "all or nothing" true rather than best effort.
 */
class FileMultiEditTool(
    sandbox: Sandbox,
    private val journal: FileReadJournal,
    private val snapshots: FileSnapshotStore? = null,
) : SandboxedTool(sandbox) {

    override val name: String = "file_multi_edit"

    override val description: String =
        "Apply several exact string replacements to one text file atomically. If any patch fails, " +
            "nothing is written. Read the file with file_read first."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."},
          "patches":{"type":"array","description":"Replacements applied in order.",
            "items":{"type":"object","properties":{
              "old_string":{"type":"string"},
              "new_string":{"type":"string"},
              "replace_all":{"type":"boolean"}
            },"required":["old_string","new_string"]}},
          "expected_sha256":{"type":"string","description":"Optional digest of the content the model read."}
        },"required":["path","patches"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val target = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(target.message)
            is Target.Ok -> target.file
        }
        if (!file.isFile) return ToolResult.Failure("no such file: ${sandbox.displayName(file)}")
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val patches = parsePatches(args) ?: return ToolResult.Failure(
            "patches must be a non-empty JSON array of {old_string,new_string} objects",
        )
        if (patches.size > MAX_PATCHES) {
            return ToolResult.Failure("${patches.size} patches exceed the $MAX_PATCHES-patch cap")
        }

        val current = runCatching { file.readBytes() }.getOrElse {
            return ToolResult.Failure("read failed: ${it.message ?: it::class.simpleName}")
        }
        if (current.size > MAX_CONTENT_BYTES) {
            return ToolResult.Failure("file is ${current.size} bytes, larger than the ${MAX_CONTENT_BYTES}-byte edit cap")
        }
        val readDigest = journal.digestOf(file)
            ?: return ToolResult.Failure("refusing to edit ${sandbox.displayName(file)}: read it with file_read first")
        val diskDigest = sha256Hex(current)
        if (readDigest != diskDigest) {
            return ToolResult.Failure("${sandbox.displayName(file)} changed since it was read; re-read it before editing")
        }
        val expected = args.text("expected_sha256")
        if (expected != null && expected.lowercase() != diskDigest) {
            return ToolResult.Failure(
                "expected_sha256 does not match the current content of ${sandbox.displayName(file)}; " +
                    "a concurrent change was rejected. Re-read the file.",
            )
        }

        val counts = IntArray(patches.size)
        var working = String(current, Charsets.UTF_8)
        for ((index, patch) in patches.withIndex()) {
            if (patch.oldString.isEmpty()) {
                return ToolResult.Failure("patch ${index + 1}: old_string is empty; nothing was written")
            }
            if (patch.oldString == patch.newString) {
                return ToolResult.Failure("patch ${index + 1}: old_string and new_string are identical; nothing was written")
            }
            val occurrences = countOccurrences(working, patch.oldString)
            if (occurrences == 0) {
                return ToolResult.Failure(
                    "patch ${index + 1}: old_string not found; nothing was written",
                )
            }
            if (!patch.replaceAll && occurrences > 1) {
                return ToolResult.Failure(
                    "patch ${index + 1}: old_string appears $occurrences times; pass replace_all=true " +
                        "or a longer unique string. Nothing was written.",
                )
            }
            counts[index] = if (patch.replaceAll) occurrences else 1
            working = if (patch.replaceAll) {
                working.replace(patch.oldString, patch.newString)
            } else {
                replaceOnce(working, patch.oldString, patch.newString)
            }
        }

        val bytes = working.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_CONTENT_BYTES) {
            return ToolResult.Failure("result is ${bytes.size} bytes, larger than the ${MAX_CONTENT_BYTES}-byte cap")
        }
        snapshots?.snapshot(sandbox.displayName(file), current)
        if (!writeFileAtomically(file, bytes)) {
            return ToolResult.Failure("could not replace ${sandbox.displayName(file)}; nothing changed")
        }
        val digest = sha256Hex(bytes)
        journal.recordDigest(file, digest)
        val summary = counts.withIndex().joinToString(", ") { (index, count) -> "${index + 1}:$count" }
        return ToolResult.Success(
            "applied ${patches.size} patch(es) to ${sandbox.displayName(file)} (replacements $summary), " +
                "${current.size} -> ${bytes.size} bytes, sha256 $digest",
        )
    }

    private fun parsePatches(args: JsonObject): List<Patch>? {
        val array = args["patches"] as? JsonArray ?: return null
        if (array.isEmpty()) return null
        return array.mapNotNull { element ->
            val objectElement = element as? JsonObject ?: return@mapNotNull null
            val oldString = objectElement.text("old_string") ?: return@mapNotNull null
            val newString = objectElement.text("new_string") ?: return@mapNotNull null
            Patch(oldString, newString, objectElement.flag("replace_all") ?: false)
        }.takeIf { it.size == array.size }
    }

    private companion object {
        const val MAX_CONTENT_BYTES: Int = 4 * 1024 * 1024
        const val MAX_PATCHES: Int = 40
    }
}

/**
 * Lists and restores snapshots taken by the edit tools.
 *
 * Restoring is a write, so the same read-before-write fence applies when the target still exists:
 * a snapshot can undo an edit, it cannot clobber a file the model never looked at.
 */
class FileSnapshotTool(
    sandbox: Sandbox,
    private val journal: FileReadJournal,
    private val snapshots: FileSnapshotStore? = null,
) : SandboxedTool(sandbox) {

    override val name: String = "file_snapshot"

    override val description: String =
        "List or restore earlier versions of a sandbox file. History keeps the newest 20 versions."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "path":{"type":"string","description":"Path relative to the sandbox root."},
          "action":{"type":"string","enum":["list","restore"],"description":"Default list."},
          "snapshot":{"type":"string","description":"Snapshot id to restore. Required for restore."}
        },"required":["path"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val file = when (val target = target(argumentsJson)) {
            is Target.No -> return ToolResult.Failure(target.message)
            is Target.Ok -> target.file
        }
        val store = snapshots
            ?: return ToolResult.Failure("snapshot history is not configured in this build")
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val display = sandbox.displayName(file)
        return when (args.text("action")?.lowercase() ?: "list") {
            "list" -> {
                val versions = store.versions(display)
                if (versions.isEmpty()) return ToolResult.Success("no snapshots for $display")
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                val body = versions.withIndex().joinToString("\n") { (index, version) ->
                    "$index ${version.id} ${stamp.format(Date(version.createdAtEpochMs))} ${version.byteSize} bytes"
                }
                ToolResult.Success("${versions.size} snapshot(s) for $display (newest last)\n$body")
            }
            "restore" -> {
                val id = args.text("snapshot") ?: return ToolResult.Failure("missing required argument: snapshot")
                if (store.versions(display).none { it.id == id }) {
                    return ToolResult.Failure("no snapshot $id for $display")
                }
                if (file.exists()) {
                    val current = runCatching { file.readBytes() }.getOrElse {
                        return ToolResult.Failure("read failed: ${it.message ?: it::class.simpleName}")
                    }
                    val readDigest = journal.digestOf(file)
                        ?: return ToolResult.Failure("refusing to restore $display: read it with file_read first")
                    if (readDigest != sha256Hex(current)) {
                        return ToolResult.Failure("$display changed since it was read; re-read it before restoring")
                    }
                }
                val bytes = store.content(id) ?: return ToolResult.Failure("snapshot $id is no longer stored")
                if (!store.restore(display, id, file)) {
                    return ToolResult.Failure("could not restore $display from $id")
                }
                journal.recordDigest(file, sha256Hex(bytes))
                ToolResult.Success("restored $display from snapshot $id (${bytes.size} bytes)")
            }
            else -> ToolResult.Failure("action must be list or restore")
        }
    }
}

internal fun countOccurrences(text: String, needle: String): Int {
    if (needle.isEmpty()) return 0
    var count = 0
    var index = text.indexOf(needle)
    while (index >= 0) {
        count++
        index = text.indexOf(needle, index + needle.length)
    }
    return count
}

internal fun replaceOnce(text: String, needle: String, replacement: String): String {
    val index = text.indexOf(needle)
    if (index < 0) return text
    return text.substring(0, index) + replacement + text.substring(index + needle.length)
}
