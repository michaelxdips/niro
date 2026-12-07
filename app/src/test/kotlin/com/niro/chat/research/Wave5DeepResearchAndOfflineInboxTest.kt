package com.niro.chat.research

import com.niro.chat.data.intake.OfflineInboxKind
import com.niro.chat.data.intake.OfflineInboxStatus
import com.niro.chat.data.intake.OfflineShareInboxStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave5DeepResearchAndOfflineInboxTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun deepResearchEnforcesAllowlistCitesPdfAndConflictsDetectsDriftAndSurvivesRestart() = runTest {
        val storeFile = File(folder.root, "research-jobs.json")
        var sourceTwoVersion = "v1: benchmark latency is 42ms"
        val fetchedUrls = mutableListOf<String>()

        val fetcher = ResearchFetcher { target ->
            fetchedUrls += target.locator
            when (target.locator) {
                "https://allowed.example.com/report-a" -> Result.success(
                    FetchedSource(
                        locator = target.locator,
                        title = "Vendor Benchmark A",
                        quote = "benchmark latency is 12ms on flagship",
                        pageOrOffset = "section-2",
                        rawText = "Full text: benchmark latency is 12ms on flagship",
                    ),
                )
                "https://allowed.example.com/report-b" -> Result.success(
                    FetchedSource(
                        locator = target.locator,
                        title = "Independent Audit B",
                        quote = sourceTwoVersion,
                        pageOrOffset = "p.4",
                        rawText = "Audit text: $sourceTwoVersion",
                    ),
                )
                "sandbox://docs/spec.pdf" -> Result.success(
                    FetchedSource(
                        locator = target.locator,
                        title = "spec.pdf",
                        quote = "target p95 is under 15ms",
                        pageOrOffset = "page 7",
                        rawText = "PDF page 7 target p95 is under 15ms",
                    ),
                )
                "https://allowed.example.com/down" -> Result.failure(IllegalStateException("HTTP 504 timeout"))
                else -> Result.failure(IllegalStateException("unexpected target ${target.locator}"))
            }
        }

        val engine1 = DeepResearchEngine(storeFile = storeFile, fetcher = fetcher)
        val created = engine1.createJob(
            plan = ResearchPlan(
                objective = "Verify mobile latency target",
                allowedDomains = listOf("allowed.example.com"),
                selectedFiles = listOf("sandbox://docs/spec.pdf"),
                candidateTargets = listOf(
                    ResearchTarget("https://allowed.example.com/report-a", conflictingGroupId = "latency"),
                    ResearchTarget("https://blocked.evil.com/leak", conflictingGroupId = "latency"),
                ),
                maxSources = 6,
                maxSteps = 4,
            ),
        )

        // Editable plan before execution: add report-b, broken URL, and selected file target.
        val edited = engine1.updatePlan(
            created.jobId,
            created.plan.copy(
                candidateTargets = created.plan.candidateTargets + listOf(
                    ResearchTarget("https://allowed.example.com/report-b", conflictingGroupId = "latency"),
                    ResearchTarget("sandbox://docs/spec.pdf", conflictingGroupId = "latency"),
                    ResearchTarget("https://allowed.example.com/down", conflictingGroupId = "latency"),
                ),
            ),
        ).getOrThrow()
        assertEquals(5, edited.plan.candidateTargets.size)

        val executed = engine1.runJob(created.jobId).getOrThrow()
        assertFalse("Disallowed domain must never be fetched", "https://blocked.evil.com/leak" in fetchedUrls)
        assertTrue(executed.sources.any { it.locator == "https://blocked.evil.com/leak" && it.status == ResearchSourceStatus.BLOCKED_DOMAIN })
        assertTrue(executed.sources.any { it.locator == "https://allowed.example.com/down" && it.status == ResearchSourceStatus.UNREACHABLE })
        assertTrue(executed.sources.any { it.locator == "sandbox://docs/spec.pdf" && it.status == ResearchSourceStatus.VERIFIED })

        val claim = executed.claims.single { it.claimId == "latency" }
        assertEquals(ClaimVerificationStatus.CONFLICTING, claim.status)
        assertEquals(3, claim.evidence.size)
        assertTrue(claim.evidence.any { it.pageOrOffset == "page 7" })

        // Process restart reload preserves job, claims, evidence, and failed source disclosure.
        val engine2 = DeepResearchEngine(storeFile = storeFile, fetcher = fetcher)
        val reloaded = engine2.jobs.value.first { it.jobId == created.jobId }
        assertEquals(executed, reloaded)

        // Markdown export lists citations, page numbers, conflict marker, and unreachable source note.
        val report = engine2.exportMarkdown(created.jobId).getOrThrow()
        assertTrue(report.contains("CONFLICTING"))
        assertTrue(report.contains("page 7"))
        assertTrue(report.contains("UNREACHABLE"))

        // Changing upstream source #2 marks it CHANGED on re-check.
        sourceTwoVersion = "v2: benchmark latency revised to 18ms"
        val rechecked = engine2.recheckSources(created.jobId).getOrThrow()
        assertTrue(rechecked.sources.any { it.locator == "https://allowed.example.com/report-b" && it.status == ResearchSourceStatus.CHANGED })
    }

    @Test
    fun offlineShareInboxDeduplicatesAcrossRestartsAndSubmitsIdempotently() = runTest {
        val inboxFile = File(folder.root, "offline-inbox.json")
        val inbox1 = OfflineShareInboxStore(inboxFile)

        val item1 = inbox1.enqueue(
            kind = OfflineInboxKind.PDF,
            payloadOrUri = "content://media/external/file/101",
            sourceApp = "com.example.reader",
            projectId = "proj-research",
            note = "Review chapter 3",
            nowEpochMs = 1_000L,
        )
        // Duplicate capture of the same payload/project deduplicates cleanly.
        val dup = inbox1.enqueue(
            kind = OfflineInboxKind.PDF,
            payloadOrUri = "content://media/external/file/101",
            sourceApp = "com.example.reader",
            projectId = "proj-research",
            note = "Review chapter 3",
            nowEpochMs = 2_000L,
        )
        assertEquals(item1.itemId, dup.itemId)
        assertEquals(1, inbox1.list().size)

        // Restart reloads the exact pending item with provenance and target project.
        val inbox2 = OfflineShareInboxStore(inboxFile)
        val reloaded = inbox2.list().single()
        assertEquals("proj-research", reloaded.projectId)
        assertEquals("com.example.reader", reloaded.sourceApp)
        assertEquals(OfflineInboxStatus.PENDING, reloaded.status)

        val submissions = AtomicInteger(0)
        val drained1 = inbox2.drainPending { item ->
            submissions.incrementAndGet()
            Result.success("sub-${item.itemId}")
        }
        assertEquals(1, drained1.submittedCount)
        assertEquals(OfflineInboxStatus.SUBMITTED, inbox2.list().single().status)

        // Re-running drainPending when back online never submits an already SUBMITTED item again.
        val drained2 = inbox2.drainPending { item ->
            submissions.incrementAndGet()
            Result.success("sub-${item.itemId}")
        }
        assertEquals(0, drained2.submittedCount)
        assertEquals(1, submissions.get())
    }
}
