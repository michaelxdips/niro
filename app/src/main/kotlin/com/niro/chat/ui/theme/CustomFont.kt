package com.niro.chat.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.text.font.FontFamily
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** Validates and atomically publishes a new font without overwriting any previously selected path. */
object CustomFont {
    const val MAX_MEGABYTES = 8
    const val MAX_BYTES = MAX_MEGABYTES * 1024 * 1024

    enum class Error { UNREADABLE, EMPTY, TOO_LARGE, UNSUPPORTED, INVALID, INSTALL_FAILED }

    sealed interface Import {
        data class Loaded(val path: String, val label: String?) : Import
        data class Rejected(val reason: Error) : Import
    }

    /** True for a bare TrueType file, an OpenType/CFF file, an Apple `true`/`typ1` file or a collection. */
    fun isSupported(bytes: ByteArray): Boolean {
        if (bytes.size < 12 || bytes.size > MAX_BYTES) return false
        if (bytes[0] == 0x00.toByte() && bytes[1] == 0x01.toByte() && bytes[2] == 0x00.toByte() && bytes[3] == 0x00.toByte()) {
            return true
        }
        val tag = String(bytes, 0, 4, Charsets.US_ASCII)
        return tag == "OTTO" || tag == "true" || tag == "typ1" || tag == "ttcf"
    }

    /** Null when the file is missing or unreadable, which is the rollback to the default font. */
    fun family(path: String?): FontFamily? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        val typeface = runCatching { Typeface.Builder(file).build() }.getOrNull() ?: return null
        return FontFamily(typeface)
    }

    fun install(context: Context, uri: Uri): Import = install(
        directory = File(context.filesDir, "fonts"),
        label = displayName(context, uri),
        open = { context.contentResolver.openInputStream(uri) },
        loadable = { Typeface.Builder(it).build() != null },
    )

    internal fun install(
        directory: File,
        label: String?,
        open: () -> InputStream?,
        loadable: (File) -> Boolean,
        publish: (File, File) -> Unit = { staging, target ->
            Files.move(staging.toPath(), target.toPath(), ATOMIC_MOVE)
        },
    ): Import {
        val bytes = runCatching { open()?.use(::readBounded) }.getOrNull()
            ?: return Import.Rejected(Error.UNREADABLE)
        if (bytes.isEmpty()) return Import.Rejected(Error.EMPTY)
        if (bytes.size > MAX_BYTES) return Import.Rejected(Error.TOO_LARGE)
        if (!isSupported(bytes)) return Import.Rejected(Error.UNSUPPORTED)

        val staging = runCatching {
            directory.mkdirs()
            File.createTempFile("custom-font-", ".staging", directory)
        }.getOrNull() ?: return Import.Rejected(Error.INSTALL_FAILED)
        try {
            if (runCatching { staging.writeBytes(bytes) }.isFailure) return Import.Rejected(Error.INSTALL_FAILED)
            if (runCatching { loadable(staging) }.getOrDefault(false).not()) return Import.Rejected(Error.INVALID)

            // A new name invalidates Compose's font cache. The previous path may still be persisted.
            val target = File(directory, "${staging.nameWithoutExtension}.ttf")
            if (target.exists() || runCatching { publish(staging, target) }.isFailure) {
                return Import.Rejected(Error.INSTALL_FAILED)
            }
            return Import.Loaded(target.absolutePath, label?.takeIf { it.isNotBlank() })
        } finally {
            staging.delete()
        }
    }

    private fun readBounded(stream: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (out.size() <= MAX_BYTES) {
            val read = stream.read(chunk, 0, minOf(chunk.size, MAX_BYTES + 1 - out.size()))
            if (read < 0) break
            out.write(chunk, 0, read)
        }
        return out.toByteArray()
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}
