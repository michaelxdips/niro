package com.niro.chat.data.backup

import androidx.work.WorkInfo
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Scheduled backup preference.
 *
 * The folder is a SAF tree URI the user picked; Niro never guesses a path and never writes outside
 * that grant. [enabled] defaults to false, and [canSchedule] is the single predicate the scheduler
 * and the worker both read, so they cannot disagree about whether a backup should run.
 */
@Serializable
data class AutoBackupSettings(
    val enabled: Boolean = false,
    val treeUri: String? = null,
    val intervalHours: Int = 24,
    val keepCopies: Int = 5,
    val lastBackupAtEpochMs: Long? = null,
    val lastError: String? = null,
) {
    fun validationError(): String? = when {
        intervalHours !in MIN_INTERVAL_HOURS..MAX_INTERVAL_HOURS ->
            "Backup interval must be between $MIN_INTERVAL_HOURS and $MAX_INTERVAL_HOURS hours."
        keepCopies !in MIN_COPIES..MAX_COPIES -> "Keep between $MIN_COPIES and $MAX_COPIES copies."
        else -> null
    }

    fun canSchedule(): Boolean = enabled && !treeUri.isNullOrBlank() && validationError() == null

    companion object {
        const val MIN_INTERVAL_HOURS = 6
        const val MAX_INTERVAL_HOURS = 168
        const val MIN_COPIES = 1
        const val MAX_COPIES = 20
    }
}

/** One JSON file for non-secret settings, atomic through a `.part` rename. */
class AutoBackupStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true },
) {

    fun read(): AutoBackupSettings = synchronized(lock) { readLocked() }

    fun write(settings: AutoBackupSettings) = synchronized(lock) { writeLocked(settings) }

    fun update(transform: (AutoBackupSettings) -> AutoBackupSettings): AutoBackupSettings = synchronized(lock) {
        val next = transform(readLocked())
        writeLocked(next)
        next
    }

    fun recordBackupSuccess(completedAtEpochMs: Long): AutoBackupSettings =
        update { it.copy(lastBackupAtEpochMs = completedAtEpochMs, lastError = null) }

    fun recordBackupFailure(error: String): AutoBackupSettings =
        update { it.copy(lastError = error) }

    private fun readLocked(): AutoBackupSettings {
        if (!file.exists()) return AutoBackupSettings()
        val raw = runCatching { file.readText() }.getOrNull() ?: return AutoBackupSettings()
        return runCatching { json.decodeFromString<AutoBackupSettings>(raw) }.getOrElse { AutoBackupSettings() }
    }

    private fun writeLocked(settings: AutoBackupSettings) {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            part.writeText(json.encodeToString(AutoBackupSettings.serializer(), settings))
            try {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            part.delete()
        }
    }

    private companion object {
        val lock = Any()
    }
}

enum class BackupWorkPhase { IDLE, ENQUEUED, RUNNING, SUCCEEDED, FAILED, BLOCKED, CANCELLED }

data class BackupWorkSnapshot(
    val state: WorkInfo.State,
    val error: String? = null,
)

data class BackupWorkStatus(
    val phase: BackupWorkPhase,
    val error: String? = null,
)

fun summarizeBackupWork(
    manual: List<BackupWorkSnapshot>,
    periodic: List<BackupWorkSnapshot>,
): BackupWorkStatus {
    val all = manual + periodic
    if (all.any { it.state == WorkInfo.State.RUNNING }) {
        return BackupWorkStatus(BackupWorkPhase.RUNNING)
    }
    manual.firstOrNull { it.state == WorkInfo.State.FAILED }?.let { failed ->
        return BackupWorkStatus(BackupWorkPhase.FAILED, failed.error)
    }
    if (all.any { it.state == WorkInfo.State.ENQUEUED }) {
        return BackupWorkStatus(BackupWorkPhase.ENQUEUED)
    }
    if (all.any { it.state == WorkInfo.State.BLOCKED }) {
        return BackupWorkStatus(BackupWorkPhase.BLOCKED)
    }
    if (manual.any { it.state == WorkInfo.State.SUCCEEDED }) {
        return BackupWorkStatus(BackupWorkPhase.SUCCEEDED)
    }
    if (manual.any { it.state == WorkInfo.State.CANCELLED }) {
        return BackupWorkStatus(BackupWorkPhase.CANCELLED)
    }
    periodic.firstOrNull { it.state == WorkInfo.State.FAILED }?.let { failed ->
        return BackupWorkStatus(BackupWorkPhase.FAILED, failed.error)
    }
    return BackupWorkStatus(BackupWorkPhase.IDLE)
}

/** One file name plus the timestamp used to order it. */
data class BackupFile(val name: String, val lastModifiedMs: Long)

/**
 * Retention and naming for the backup files Niro writes.
 *
 * Only files whose name starts with [PREFIX] are ever considered, so a user folder that also holds
 * photos or documents is not touched. The newest [keepCopies] survive; the rest are candidates for
 * deletion, oldest first.
 */
object BackupRetention {

    const val PREFIX = "niro-backup-"
    const val SUFFIX = ".json"
    private const val MAX_NAME_LENGTH = 120

    fun fileNameFor(epochMs: Long): String {
        val format = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return "$PREFIX${format.format(Date(epochMs))}$SUFFIX"
    }

    fun uniqueFileNameFor(epochMs: Long, discriminator: String): String {
        val format = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val cleanDiscriminator = discriminator.filter { it.isLetterOrDigit() }.take(16).ifEmpty { "1" }
        val maxStampPrefix = MAX_NAME_LENGTH - PREFIX.length - 1 - cleanDiscriminator.length - SUFFIX.length
        val stamp = format.format(Date(epochMs)).take(maxStampPrefix.coerceAtLeast(1))
        return "$PREFIX${stamp}-${cleanDiscriminator}$SUFFIX"
    }

    /** True when [name] is a file this feature created, not a user file that happens to be nearby. */
    fun isOurs(name: String): Boolean =
        name.length <= MAX_NAME_LENGTH &&
            name.startsWith(PREFIX) &&
            name.endsWith(SUFFIX) &&
            name.removePrefix(PREFIX).removeSuffix(SUFFIX).isNotEmpty()

    /**
     * Files to delete, oldest first.
     *
     * Never deletes any file named in [protectedNames] and always keeps at least [keepCopies]
     * surviving backups across protected and newest unprotected files.
     */
    fun expired(
        existing: List<BackupFile>,
        keepCopies: Int,
        protectedNames: Set<String> = emptySet(),
    ): List<BackupFile> {
        val keep = keepCopies.coerceIn(1, AutoBackupSettings.MAX_COPIES)
        val sorted = existing
            .filter { isOurs(it.name) }
            .sortedWith(compareByDescending<BackupFile> { it.lastModifiedMs }.thenByDescending { it.name })
        val protectedCount = sorted.count { it.name in protectedNames }
        var extraToKeep = (keep - protectedCount).coerceAtLeast(0)
        return sorted.filter { file ->
            if (file.name in protectedNames) {
                false
            } else if (extraToKeep > 0) {
                extraToKeep--
                false
            } else {
                true
            }
        }
    }
}
