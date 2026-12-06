package com.niro.data.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One project: a named bundle of standing instructions that chats can be filed under.
 *
 * A project owns no messages. Chats reference it through `conversations.projectId` (nullable, see
 * [ProjectSql.ADD_PROJECT_ID_TO_CONVERSATIONS]), so deleting a project never deletes history; the
 * reference is cleared in the same transaction that removes the row ([ProjectDao.deleteProject]).
 *
 * [systemInstructions] is plain text that the composition root prepends to the model's system
 * prompt for chats in this project. It is not a secret and holds no credential, so it lives here and
 * not in the Keystore store.
 *
 * [updatedAtEpochMs] is bumped by every edit and is the list's sort key, so the project touched last
 * is the one shown first. The index exists for that ordering, not for a lookup.
 */
@Entity(
    tableName = "projects",
    indices = [Index(value = ["updatedAtEpochMs"])],
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val systemInstructions: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)
