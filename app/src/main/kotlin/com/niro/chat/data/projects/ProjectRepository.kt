package com.niro.chat.data.projects

import com.niro.data.database.ConversationEntity
import com.niro.data.database.ProjectDao
import com.niro.data.database.ProjectEntity
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * The project surface the UI needs, kept as an interface so the screen can be exercised without a
 * Room database, and so the integrator has exactly one place to bind when `ChatDatabase` gains
 * `projectDao()`.
 */
interface ProjectRepository {
    fun projects(): Flow<List<ProjectEntity>>
    fun conversationsInProject(projectId: String): Flow<List<ConversationEntity>>
    suspend fun project(projectId: String): ProjectEntity?
    suspend fun projectForConversation(conversationId: String): ProjectEntity?
    suspend fun conversationCount(projectId: String): Int
    suspend fun createProject(name: String, systemInstructions: String, nowEpochMs: Long): ProjectEntity
    suspend fun renameProject(projectId: String, name: String, nowEpochMs: Long)
    suspend fun setSystemInstructions(projectId: String, systemInstructions: String, nowEpochMs: Long)
    suspend fun deleteProject(projectId: String)
    suspend fun assignConversation(conversationId: String, projectId: String?)
    suspend fun systemInstructionsForConversation(conversationId: String): String?
}

/** The only implementation in the app: every call lands on [ProjectDao]. */
class RoomProjectRepository(private val dao: ProjectDao) : ProjectRepository {

    override fun projects(): Flow<List<ProjectEntity>> = dao.projects()

    override fun conversationsInProject(projectId: String): Flow<List<ConversationEntity>> =
        dao.conversationsInProject(projectId)

    override suspend fun project(projectId: String): ProjectEntity? = dao.project(projectId)

    override suspend fun projectForConversation(conversationId: String): ProjectEntity? =
        dao.projectForConversation(conversationId)

    override suspend fun conversationCount(projectId: String): Int = dao.conversationCount(projectId)

    override suspend fun createProject(name: String, systemInstructions: String, nowEpochMs: Long): ProjectEntity {
        val project = ProjectEntity(
            id = "project-" + UUID.randomUUID(),
            name = name,
            systemInstructions = systemInstructions,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
        )
        dao.insert(
            id = project.id,
            name = project.name,
            systemInstructions = project.systemInstructions,
            createdAtEpochMs = project.createdAtEpochMs,
            updatedAtEpochMs = project.updatedAtEpochMs,
        )
        return project
    }

    /** A rename that hits no row is a bug, not a user state: fail loudly instead of showing "Saved". */
    override suspend fun renameProject(projectId: String, name: String, nowEpochMs: Long) {
        check(dao.rename(projectId, name, nowEpochMs) == 1) { "project $projectId does not exist" }
    }

    override suspend fun setSystemInstructions(projectId: String, systemInstructions: String, nowEpochMs: Long) {
        check(dao.setSystemInstructions(projectId, systemInstructions, nowEpochMs) == 1) {
            "project $projectId does not exist"
        }
    }

    override suspend fun deleteProject(projectId: String) = dao.deleteProject(projectId)

    override suspend fun assignConversation(conversationId: String, projectId: String?) {
        dao.assignConversation(conversationId, projectId)
    }

    override suspend fun systemInstructionsForConversation(conversationId: String): String? =
        dao.systemInstructionsForConversation(conversationId)
}
