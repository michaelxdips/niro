package com.niro.data.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Project rows and the conversation-to-project relation.
 *
 * Every refusal or cascade rule is SQL, not a Kotlin `if`: deleting a project and detaching its
 * chats is one transaction ([deleteProject]), so a process death between the two statements cannot
 * leave a chat pointing at a project that no longer exists. `conversations.projectId` has no foreign
 * key because `ALTER TABLE` cannot add one to a populated table; this DAO is the enforcement, and
 * [clearConversationReferences] is the only way a reference disappears.
 *
 * This file is deliberately not listed in `ChatDatabase` yet: the integrator adds the entity, this
 * DAO and `MIGRATION_5_6` in one schema change. Until then Room's compiler does not see it, which is
 * why [ProjectPersistenceTest] executes the same SQL constants against a real engine.
 */
@Dao
interface ProjectDao {

    /** Plain `INSERT` (SQLite's default ABORT): a duplicate id fails loudly instead of overwriting. */
    @Query(ProjectSql.INSERT)
    suspend fun insert(
        id: String,
        name: String,
        systemInstructions: String,
        createdAtEpochMs: Long,
        updatedAtEpochMs: Long,
    )

    @Query(ProjectSql.ALL)
    fun projects(): Flow<List<ProjectEntity>>

    @Query(ProjectSql.BY_ID)
    suspend fun project(projectId: String): ProjectEntity?

    /** Renames in place; returns 0 when the id does not exist, which the caller must report. */
    @Query(ProjectSql.RENAME)
    suspend fun rename(projectId: String, name: String, nowEpochMs: Long): Int

    /** Replaces the standing instructions; returns 0 when the id does not exist. */
    @Query(ProjectSql.SET_SYSTEM_INSTRUCTIONS)
    suspend fun setSystemInstructions(projectId: String, systemInstructions: String, nowEpochMs: Long): Int

    @Query(ProjectSql.CLEAR_CONVERSATION_REFERENCES)
    suspend fun clearConversationReferences(projectId: String): Int

    @Query(ProjectSql.DELETE)
    suspend fun delete(projectId: String): Int

    /** Detach first, delete second, one transaction: no chat may outlive its project's row. */
    @Transaction
    suspend fun deleteProject(projectId: String) {
        clearConversationReferences(projectId)
        delete(projectId)
    }

    @Query(ProjectSql.CONVERSATIONS_IN_PROJECT)
    fun conversationsInProject(projectId: String): Flow<List<ConversationEntity>>

    @Query(ProjectSql.CONVERSATION_COUNT)
    suspend fun conversationCount(projectId: String): Int

    /** `projectId = null` files the chat under no project. */
    @Query(ProjectSql.ASSIGN_CONVERSATION)
    suspend fun assignConversation(conversationId: String, projectId: String?): Int

    @Query(ProjectSql.PROJECT_FOR_CONVERSATION)
    suspend fun projectForConversation(conversationId: String): ProjectEntity?

    @Query(ProjectSql.SYSTEM_INSTRUCTIONS_FOR_CONVERSATION)
    suspend fun systemInstructionsForConversation(conversationId: String): String?
}
