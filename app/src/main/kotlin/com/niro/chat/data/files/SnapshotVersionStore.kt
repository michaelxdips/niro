package com.niro.chat.data.files

import com.niro.tool.builtin.FileSnapshotStore

/**
 * Binds the Files explorer to the content-addressed snapshot store the tools already write.
 *
 * The store owns bytes and ids; this adapter only translates its vocabulary, so a file the agent
 * edited has the same history the explorer shows and the same bytes Revert restores. The key format
 * (`<source>:<relativePath>`) keeps the sandbox and the mounted workspace from sharing one history.
 *
 * Nothing here writes to a user path: [revert] returns bytes and the caller writes them, because a
 * SAF document can only be written through its tree URI.
 */
class SnapshotVersionStore(private val store: FileSnapshotStore) : FileVersionStore {

    override suspend fun versions(key: String): List<FileVersion> =
        store.versions(key).asReversed().map { version ->
            FileVersion(
                id = version.id,
                createdAtEpochMs = version.createdAtEpochMs,
                sizeBytes = version.byteSize.toLong(),
            )
        }

    override suspend fun snapshot(key: String, content: ByteArray): FileVersion? = runCatching {
        val version = store.snapshot(key, content)
        FileVersion(
            id = version.id,
            createdAtEpochMs = version.createdAtEpochMs,
            sizeBytes = version.byteSize.toLong(),
        )
    }.getOrNull()

    override suspend fun revert(key: String, versionId: String): ByteArray? =
        store.versions(key)
            .firstOrNull { version -> version.id == versionId }
            ?.let { store.content(versionId) }
}
