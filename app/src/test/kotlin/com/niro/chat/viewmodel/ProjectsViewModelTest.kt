package com.niro.chat.viewmodel

import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.projects.ProjectReferenceStore
import com.niro.chat.data.projects.ProjectRepository
import com.niro.data.database.ConversationEntity
import com.niro.data.database.ProjectEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Projects CRUD through the view model: creation from a draft, the blank-name refusal, editing the
 * standing instructions, and a delete that detaches chats but deletes only the project's own files.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectsViewModelTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun references(): ProjectReferenceStore = ProjectReferenceStore(ArtifactSandbox(temporary.root))

    private fun project(id: String = "project-1", name: String = "First", instructions: String = "") = ProjectEntity(
        id = id,
        name = name,
        systemInstructions = instructions,
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = 1_000L,
    )

    private fun viewModel(repository: FakeProjectRepository, references: ProjectReferenceStore = references()) =
        ProjectsViewModel(repository, references, io = dispatcher)

    @Test
    fun `a new project is created trimmed and selected`() = runTest {
        val repository = FakeProjectRepository()
        val viewModel = viewModel(repository)
        assertNull("nothing to select yet", viewModel.state.value.selectedProjectId)

        viewModel.startCreate()
        viewModel.updateDraft { it.copy(name = "  Research  ", systemInstructions = " Cite the files. ") }
        viewModel.saveDraft()

        val project = repository.projectFlow.value.single()
        assertEquals("Research", project.name)
        assertEquals("Cite the files.", project.systemInstructions)
        assertEquals(project.id, viewModel.state.value.selectedProjectId)
        assertNull("the editor closes on save", viewModel.state.value.draft)
        assertEquals(listOf("Research"), viewModel.state.value.projects.map { it.name })
    }

    @Test
    fun `a blank name is refused and nothing is written`() = runTest {
        val repository = FakeProjectRepository()
        val viewModel = viewModel(repository)

        viewModel.startCreate()
        viewModel.updateDraft { it.copy(name = "   ") }
        viewModel.saveDraft()

        assertTrue(repository.projectFlow.value.isEmpty())
        assertEquals("A project needs a name", viewModel.state.value.message)
        assertTrue("the draft stays open so the name can be fixed", viewModel.state.value.draft != null)
    }

    @Test
    fun `editing a project updates its name and standing instructions`() = runTest {
        val repository = FakeProjectRepository().apply { projectFlow.value = listOf(project(instructions = "Old rules.")) }
        val viewModel = viewModel(repository)
        assertEquals("project-1", viewModel.state.value.selectedProjectId)

        viewModel.startEdit("project-1")
        viewModel.updateDraft { it.copy(name = "Renamed", systemInstructions = "New rules.") }
        viewModel.saveDraft()

        val stored = repository.projectFlow.value.single()
        assertEquals("Renamed", stored.name)
        assertEquals("New rules.", stored.systemInstructions)
        assertEquals("Renamed", viewModel.state.value.projects.single().name)
    }

    @Test
    fun `deleting a project detaches it and removes its reference folder`() = runTest {
        val repository = FakeProjectRepository().apply { projectFlow.value = listOf(project()) }
        val references = references()
        references.import("project-1", "notes.txt", "hello".toByteArray())
        assertTrue(references.directory("project-1")!!.isDirectory)
        val viewModel = viewModel(repository, references)

        viewModel.deleteProject("project-1")

        assertEquals(listOf("project-1"), repository.deleted)
        assertTrue(repository.projectFlow.value.isEmpty())
        assertNull(viewModel.state.value.selectedProjectId)
        assertTrue(viewModel.state.value.projects.isEmpty())
        assertFalse("the project folder goes with the project", references.directory("project-1")!!.exists())
    }

    @Test
    fun `chats filed under the selected project are listed`() = runTest {
        val repository = FakeProjectRepository().apply {
            projectFlow.value = listOf(project())
            chats.value = listOf(
                ConversationEntity(
                    id = "c1",
                    title = "Filed chat",
                    createdAtEpochMs = 1_000L,
                    updatedAtEpochMs = 2_000L,
                    selectedBranchId = null,
                ),
            )
        }

        val viewModel = viewModel(repository)

        assertEquals(listOf("c1"), viewModel.state.value.chats.map { it.id })
    }

    private class FakeProjectRepository : ProjectRepository {
        val projectFlow = MutableStateFlow<List<ProjectEntity>>(emptyList())
        val chats = MutableStateFlow<List<ConversationEntity>>(emptyList())
        val deleted = mutableListOf<String>()

        override fun projects(): Flow<List<ProjectEntity>> = projectFlow

        override fun conversationsInProject(projectId: String): Flow<List<ConversationEntity>> = chats

        override suspend fun project(projectId: String): ProjectEntity? =
            projectFlow.value.firstOrNull { it.id == projectId }

        override suspend fun projectForConversation(conversationId: String): ProjectEntity? = null

        override suspend fun conversationCount(projectId: String): Int = chats.value.size

        override suspend fun createProject(name: String, systemInstructions: String, nowEpochMs: Long): ProjectEntity {
            val created = ProjectEntity(
                id = "project-" + (projectFlow.value.size + 1),
                name = name,
                systemInstructions = systemInstructions,
                createdAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs,
            )
            projectFlow.value = projectFlow.value + created
            return created
        }

        override suspend fun renameProject(projectId: String, name: String, nowEpochMs: Long) {
            projectFlow.value = projectFlow.value.map {
                if (it.id == projectId) it.copy(name = name, updatedAtEpochMs = nowEpochMs) else it
            }
        }

        override suspend fun setSystemInstructions(projectId: String, systemInstructions: String, nowEpochMs: Long) {
            projectFlow.value = projectFlow.value.map {
                if (it.id == projectId) it.copy(systemInstructions = systemInstructions, updatedAtEpochMs = nowEpochMs) else it
            }
        }

        override suspend fun deleteProject(projectId: String) {
            deleted += projectId
            projectFlow.value = projectFlow.value.filterNot { it.id == projectId }
        }

        override suspend fun assignConversation(conversationId: String, projectId: String?) = Unit

        override suspend fun systemInstructionsForConversation(conversationId: String): String? = null
    }
}
