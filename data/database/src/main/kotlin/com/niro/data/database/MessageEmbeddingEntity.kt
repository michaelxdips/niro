package com.niro.data.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * One stored passage vector for one message.
 *
 * The vector is a BLOB of little-endian IEEE-754 float32 values, `dimension * 4` bytes long.
 * SQLite has no vector type and this build loads no extension, so similarity is computed in Kotlin
 * ([com.niro.chat.data.rag.CosineSimilarity]). [dimension] is stored beside the bytes so a vector
 * written by an older embedder model can be detected and skipped instead of compared against a
 * different space.
 *
 * `(messageId, model)` is the primary key: re-embedding a message with the same model replaces its
 * row, while a second embedder model keeps its own vector. The foreign key cascades from `messages`,
 * so deleting a message cannot leave a vector behind that would point at text nobody can read.
 *
 * [sourceHash] is the digest of the exact text that produced the vector. The indexer compares it to
 * the current message body and skips the network call when they match, which is the only cheap way
 * to keep re-indexing honest.
 */
@Entity(
    tableName = "message_embeddings",
    primaryKeys = ["messageId", "model"],
    indices = [
        // Every retrieval asks for one project's vectors of one model, newest first.
        Index(value = ["projectId", "model"]),
        Index(value = ["conversationId"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MessageEmbeddingEntity(
    val messageId: String,
    /** Embedder model id, for example `text-embedding-3-small`; part of the key on purpose. */
    val model: String,
    /** Project the message belongs to, `NULL` for an unfiled conversation. */
    val projectId: String?,
    val conversationId: String,
    val dimension: Int,
    val vector: ByteArray,
    val sourceHash: String,
    val embeddedAtEpochMs: Long,
) {
    /**
     * ByteArray identity is reference identity in a generated `equals`, which would make two rows
     * with identical bytes compare unequal. Overridden so tests and duplicate checks are honest.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MessageEmbeddingEntity) return false
        return messageId == other.messageId &&
            model == other.model &&
            projectId == other.projectId &&
            conversationId == other.conversationId &&
            dimension == other.dimension &&
            vector.contentEquals(other.vector) &&
            sourceHash == other.sourceHash &&
            embeddedAtEpochMs == other.embeddedAtEpochMs
    }

    override fun hashCode(): Int {
        var result = messageId.hashCode()
        result = 31 * result + model.hashCode()
        result = 31 * result + (projectId?.hashCode() ?: 0)
        result = 31 * result + conversationId.hashCode()
        result = 31 * result + dimension
        result = 31 * result + vector.contentHashCode()
        result = 31 * result + sourceHash.hashCode()
        result = 31 * result + embeddedAtEpochMs.hashCode()
        return result
    }
}

/**
 * The exact DDL the next schema version must run, kept as one constant.
 *
 * The integrator owns `ChatDatabase` and the single `Migration7To8`; this object exists so the
 * statements can be executed by the JVM test harness and by that migration without retyping them.
 * The text matches what Room generates for [MessageEmbeddingEntity] (same column order, same
 * composite primary key, same index names), which is what Room compares when it opens a migrated
 * file.
 *
 * Additive only: one table and two indices, no rebuild of any existing table, so conversations,
 * messages, runs, tool calls, attachments, projects, run events and scheduled tasks are untouched.
 */
object EmbeddingsSchema {

    const val TABLE = "message_embeddings"

    const val CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS `message_embeddings` (
            `messageId` TEXT NOT NULL,
            `model` TEXT NOT NULL,
            `projectId` TEXT,
            `conversationId` TEXT NOT NULL,
            `dimension` INTEGER NOT NULL,
            `vector` BLOB NOT NULL,
            `sourceHash` TEXT NOT NULL,
            `embeddedAtEpochMs` INTEGER NOT NULL,
            PRIMARY KEY(`messageId`, `model`),
            FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`)
                ON UPDATE NO ACTION ON DELETE CASCADE
        )
    """

    const val CREATE_INDEX_PROJECT = "CREATE INDEX IF NOT EXISTS `index_message_embeddings_projectId_model` " +
        "ON `message_embeddings` (`projectId`, `model`)"

    const val CREATE_INDEX_CONVERSATION = "CREATE INDEX IF NOT EXISTS `index_message_embeddings_conversationId` " +
        "ON `message_embeddings` (`conversationId`)"

    /** Executed in this order by the 7 -> 8 migration. */
    val STATEMENTS: List<String> = listOf(
        CREATE_TABLE,
        CREATE_INDEX_PROJECT,
        CREATE_INDEX_CONVERSATION,
    )
}
