package com.niro.chat.ui.canvas

import com.niro.chat.data.artifact.Artifact
import com.niro.chat.data.artifact.ArtifactContent
import com.niro.chat.data.artifact.ArtifactKind
import com.niro.chat.data.artifact.ArtifactSandbox
import com.niro.chat.data.canvas.CanvasStore
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * "Open in Canvas" has to answer three questions honestly: can this kind be revised, does the
 * derived id satisfy the store's grammar, and does reopening an artifact avoid a duplicate v1.
 */
class CanvasArtifactEntryTest {

    private lateinit var base: File
    private lateinit var store: CanvasStore

    @Before
    fun setUp() {
        base = Files.createTempDirectory("canvas-entry").toFile()
        store = CanvasStore(ArtifactSandbox(base))
    }

    @After
    fun tearDown() {
        base.deleteRecursively()
    }

    private fun inline(
        kind: ArtifactKind,
        name: String,
        body: String = "body",
    ) = Artifact(
        kind = kind,
        path = "inline/$name",
        displayName = name,
        byteSize = body.toByteArray().size.toLong(),
        mimeType = "text/plain",
        content = ArtifactContent.Inline(body = body, language = "text"),
        toolName = "write_file",
    )

    @Test
    fun onlyTextBearingKindsOfferTheCanvas() {
        listOf(ArtifactKind.CODE, ArtifactKind.MARKDOWN, ArtifactKind.HTML).forEach { kind ->
            assertTrue("$kind should open in the canvas", artifactSupportsCanvas(inline(kind, "file.txt")))
        }
        listOf(
            ArtifactKind.PDF,
            ArtifactKind.IMAGE,
            ArtifactKind.SVG,
            ArtifactKind.CSV,
            ArtifactKind.ARCHIVE,
            ArtifactKind.OTHER,
        ).forEach { kind ->
            assertFalse("$kind has no text to revise", artifactSupportsCanvas(inline(kind, "file.bin")))
            assertNull(canvasDocumentIdFor(inline(kind, "file.bin")))
        }
    }

    @Test
    fun theDocumentIdFollowsTheStoreGrammar() {
        val grammar = Regex("[a-z0-9][a-z0-9-]{0,62}")
        listOf(
            "My Notes (v2).md",
            "  Report.Final.HTML  ",
            ".hidden",
            "Ünïcode Títle.md",
            "a".repeat(120) + ".md",
        ).forEach { name ->
            val id = canvasDocumentIdFor(inline(ArtifactKind.MARKDOWN, name))
            assertNotNull("no id for $name", id)
            assertTrue("id $id does not match the grammar", grammar.matches(id!!))
            assertTrue("id $id is too long", id.length <= 63)
        }
    }

    @Test
    fun theIdIsStableAndReadable() {
        val cases = listOf("My Notes (v2).md" to "my-notes-v2-", ".hidden" to "doc-", "README.md" to "readme-")
        cases.forEach { (name, prefix) ->
            val artifact = inline(ArtifactKind.MARKDOWN, name)
            val id = canvasDocumentIdFor(artifact)!!
            assertTrue(id.startsWith(prefix))
            assertEquals(id, canvasDocumentIdFor(artifact.copy(displayName = "Renamed.md")))
        }
    }

    @Test
    fun seedingCreatesV1WithTheInlineBody() {
        val artifact = inline(ArtifactKind.MARKDOWN, "Plan.md", "# Plan\nstep 1")
        val ready = seedCanvasFromArtifact(store, artifact) as CanvasSeedResult.Ready

        assertEquals(canvasDocumentIdFor(artifact), ready.documentId)
        assertEquals(1, ready.createdVersion)
        assertEquals("# Plan\nstep 1", store.read(ready.documentId, 1)!!.text)
    }

    @Test
    fun reopeningTheSameArtifactDoesNotAppendADuplicateVersion() {
        val artifact = inline(ArtifactKind.CODE, "notes.txt", "first")
        val first = seedCanvasFromArtifact(store, artifact) as CanvasSeedResult.Ready
        store.save(first.documentId, "canvas edit")
        val second = seedCanvasFromArtifact(store, artifact.copy()) as CanvasSeedResult.Ready

        assertEquals(1, first.createdVersion)
        assertEquals(first.documentId, second.documentId)
        assertNull(second.createdVersion)
        assertEquals(listOf(1, 2), store.versions(first.documentId))
        assertEquals("canvas edit", store.read(second.documentId, 2)!!.text)
    }

    @Test
    fun aFileBackedTextArtifactIsReadFromDisk() {
        val file = File(base, "sample.md").apply { writeText("# From disk") }
        val artifact = Artifact(
            kind = ArtifactKind.MARKDOWN,
            path = "sample.md",
            displayName = "sample.md",
            byteSize = file.length(),
            mimeType = "text/markdown",
            content = ArtifactContent.File(file.absolutePath),
            toolName = "write_file",
        )

        val seed = seedCanvasFromArtifact(store, artifact) as CanvasSeedResult.Ready
        assertEquals("# From disk", store.read(seed.documentId, 1)!!.text)
        file.writeText("# Updated on disk")
        val reopened = seedCanvasFromArtifact(store, artifact.copy(byteSize = file.length()), "another-message")
        assertEquals(CanvasSeedResult.Ready(seed.documentId, null), reopened)
        assertEquals(listOf(1), store.versions(seed.documentId))
        assertEquals("# From disk", store.read(seed.documentId, 1)!!.text)
    }

    @Test
    fun sameNameInlineBlocksInDifferentMessagesGetSeparateDocuments() {
        val artifact = inline(ArtifactKind.HTML, "block-1.html", "<p>same body</p>")
        val first = seedCanvasFromArtifact(store, artifact, "message-1") as CanvasSeedResult.Ready
        val second = seedCanvasFromArtifact(store, artifact, "message-2") as CanvasSeedResult.Ready
        val reopened = seedCanvasFromArtifact(store, artifact.copy(), "message-1")

        assertNotEquals(first.documentId, second.documentId)
        assertEquals(listOf(1), store.versions(first.documentId))
        assertEquals(listOf(1), store.versions(second.documentId))
        assertEquals(CanvasSeedResult.Ready(first.documentId, null), reopened)
        assertNotEquals(
            canvasDocumentIdFor(artifact),
            canvasDocumentIdFor(artifact.copy(content = ArtifactContent.Inline("different body", "text"))),
        )
    }

    @Test
    fun filesInDifferentDirectoriesAndAnInlineBlockWithTheSameNameDoNotShareVersions() {
        fun fileArtifact(path: String, text: String): Artifact {
            val file = File(base, path).apply { parentFile.mkdirs(); writeText(text) }
            return inline(ArtifactKind.CODE, "notes.txt", text).copy(
                path = path,
                content = ArtifactContent.File(file.absolutePath),
            )
        }
        val sources = listOf(
            fileArtifact("inline/notes.txt", "first file") to "first file",
            fileArtifact("another/notes.txt", "second file") to "second file",
            inline(ArtifactKind.CODE, "notes.txt", "inline text") to "inline text",
        )
        val ids = sources.map { (artifact, expected) ->
            val seed = seedCanvasFromArtifact(store, artifact) as CanvasSeedResult.Ready
            assertEquals(1, seed.createdVersion)
            assertEquals(expected, store.read(seed.documentId, 1)!!.text)
            seed.documentId
        }
        assertEquals(sources.size, ids.toSet().size)
    }

    @Test
    fun anUnsupportedKindIsRefusedWithAReason() {
        val result = seedCanvasFromArtifact(store, inline(ArtifactKind.PDF, "manual.pdf"))
        assertTrue(result is CanvasSeedResult.Unsupported)
        assertTrue((result as CanvasSeedResult.Unsupported).reason.contains("pdf"))
    }

    @Test
    fun anOversizedFileIsRefusedRatherThanTruncated() {
        val big = File(base, "big.md").apply { writeBytes(ByteArray(CanvasStore.MAX_BYTES + 1) { 'a'.code.toByte() }) }
        val artifact = Artifact(
            kind = ArtifactKind.MARKDOWN,
            path = "big.md",
            displayName = "big.md",
            byteSize = big.length(),
            mimeType = "text/markdown",
            content = ArtifactContent.File(big.absolutePath),
            toolName = "write_file",
        )

        val result = seedCanvasFromArtifact(store, artifact)
        assertTrue(result is CanvasSeedResult.Unsupported)
        assertEquals(emptyList<Int>(), store.versions(canvasDocumentIdFor(artifact)!!))
        assertTrue(store.documentIds().isEmpty())
    }
}
