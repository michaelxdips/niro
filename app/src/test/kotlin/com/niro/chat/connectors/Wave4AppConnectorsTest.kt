package com.niro.chat.connectors

import com.niro.core.tools.ToolRegistry
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave4AppConnectorsTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun intentDraftValidatorRejectsInvalidDraftsAndAcceptsCompleteSpecs() {
        val validCalendar = IntentDraftSpec.CalendarEvent(
            title = "Design Review",
            startEpochMs = 1_700_000_000_000L,
            endEpochMs = 1_700_003_600_000L,
            description = "Wave 4 review",
            location = "Meet",
        )
        assertNull(IntentDraftValidator.validate(validCalendar))
        assertNotNull(IntentDraftValidator.validate(validCalendar.copy(title = "")))
        assertNotNull(IntentDraftValidator.validate(validCalendar.copy(endEpochMs = validCalendar.startEpochMs - 1L)))

        val validEmail = IntentDraftSpec.EmailDraft(
            to = listOf("team@example.com"),
            subject = "Status update",
            body = "Ready for review.",
        )
        assertNull(IntentDraftValidator.validate(validEmail))
        assertNotNull(IntentDraftValidator.validate(validEmail.copy(to = emptyList())))
        assertNotNull(IntentDraftValidator.validate(validEmail.copy(subject = "  ")))

        val validMap = IntentDraftSpec.MapLocation(query = "Monas Jakarta")
        assertNull(IntentDraftValidator.validate(validMap))
        assertNotNull(IntentDraftValidator.validate(IntentDraftSpec.MapLocation(query = "")))
    }

    @Test
    fun driveScopedConnectorRestrictsReadsToGrantedFileIdsAndHonorsRevocation() = runTest {
        val catalogFile = File(folder.root, "connector-catalog.json")
        val catalog = ConnectorCatalogStore(catalogFile)
        val grantStore = DriveScopedGrantStore(catalog)
        val connector = DriveFileConnector(
            grantStore = grantStore,
            catalog = catalog,
            reader = { grant -> Result.success("Drive content of ${grant.displayName}") },
        )

        val grant = DriveFileGrant(
            fileId = "drive-file-1",
            displayName = "Architecture.pdf",
            mimeType = "application/pdf",
            accountHint = "user@example.com",
            grantedAtEpochMs = 100L,
        )
        grantStore.grant(grant)

        val content = connector.read("drive-file-1").getOrThrow()
        assertEquals("Drive content of Architecture.pdf", content)

        val outOfScope = connector.read("drive-file-other").exceptionOrNull()
        assertTrue("Expected OutOfScope, got $outOfScope", outOfScope is ConnectorError.OutOfScope)

        grantStore.revoke("drive-file-1")
        val afterRevoke = connector.read("drive-file-1").exceptionOrNull()
        assertTrue("Expected OutOfScope or Revoked, got $afterRevoke", afterRevoke is ConnectorError.OutOfScope || afterRevoke is ConnectorError.Revoked)

        val audit = catalog.readAuditLog()
        assertTrue(audit.any { it.connectorId == "drive" && it.allowed })
        assertTrue(audit.any { it.connectorId == "drive" && !it.allowed })
    }

    @Test
    fun githubDeviceFlowStoresTokenOnlyInCallbackEnforcesRepoScopeAndRevokesCleanly() = runTest {
        val catalogFile = File(folder.root, "gh-catalog.json")
        val catalog = ConnectorCatalogStore(catalogFile)
        val keystore = mutableMapOf<String, String>()
        var pollCount = 0

        val http = object : GitHubHttpPort {
            override suspend fun requestDeviceCode(clientId: String, scope: String): Result<GitHubDeviceCodeResponse> =
                Result.success(
                    GitHubDeviceCodeResponse(
                        deviceCode = "dev-code-1",
                        userCode = "ABCD-1234",
                        verificationUri = "https://github.com/login/device",
                        expiresInSeconds = 900,
                        intervalSeconds = 5,
                    ),
                )

            override suspend fun pollDeviceToken(clientId: String, deviceCode: String): Result<GitHubPollOutcome> {
                pollCount++
                return when (pollCount) {
                    1 -> Result.success(GitHubPollOutcome.Pending)
                    2 -> Result.success(GitHubPollOutcome.SlowDown(10))
                    else -> Result.success(GitHubPollOutcome.Authorized("ghu_secret_token_999"))
                }
            }

            override suspend fun getRepoFile(token: String, repo: String, path: String): Result<String> =
                Result.success("content of $repo/$path using bearer")
        }

        val connector = GitHubDeviceFlowConnector(
            clientId = "gh-client-id",
            catalog = catalog,
            readToken = { keystore[it] },
            saveToken = { id, token -> keystore[id] = token },
            deleteToken = { keystore.remove(it) },
            http = http,
        )

        val device = connector.startDeviceFlow(allowedRepos = setOf("michaelxdips/niro")).getOrThrow()
        assertEquals("ABCD-1234", device.userCode)
        assertTrue(connector.pollOnce(device.deviceCode).getOrThrow() is GitHubPollOutcome.Pending)
        assertTrue(connector.pollOnce(device.deviceCode).getOrThrow() is GitHubPollOutcome.SlowDown)
        val authOutcome = connector.pollOnce(device.deviceCode).getOrThrow()
        assertTrue(authOutcome is GitHubPollOutcome.Authorized)

        // Token lives strictly in keystore callback and NEVER inside connector-catalog.json.
        assertEquals("ghu_secret_token_999", keystore[GitHubDeviceFlowConnector.CREDENTIAL_ID])
        assertFalse(catalogFile.readText().contains("ghu_secret_token_999"))

        // Allowed repo succeeds; other repo fails closed.
        val readme = connector.readRepoFile("michaelxdips/niro", "README.md").getOrThrow()
        assertEquals("content of michaelxdips/niro/README.md using bearer", readme)

        val blocked = connector.readRepoFile("other/private-repo", "secrets.txt").exceptionOrNull()
        assertTrue("Expected OutOfScope, got $blocked", blocked is ConnectorError.OutOfScope)

        val draft = connector.proposeIssueDraft("michaelxdips/niro", "Add OAuth", "Body").getOrThrow()
        assertTrue(draft.requiresUserConfirmation)
        assertEquals("michaelxdips/niro", draft.repo)

        // Revocation deletes token and refuses further reads.
        connector.revoke()
        assertFalse(keystore.containsKey(GitHubDeviceFlowConnector.CREDENTIAL_ID))
        val afterRevoke = connector.readRepoFile("michaelxdips/niro", "README.md").exceptionOrNull()
        assertTrue(afterRevoke is ConnectorError.Revoked || afterRevoke is ConnectorError.NotAuthorized)
    }

    @Test
    fun connectorToolSyncRegistersScopedToolsAndRemovesOnRevoke() = runTest {
        val catalogFile = File(folder.root, "sync-catalog.json")
        val catalog = ConnectorCatalogStore(catalogFile)
        val driveStore = DriveScopedGrantStore(catalog)
        val driveConnector = DriveFileConnector(
            grantStore = driveStore,
            catalog = catalog,
            reader = { grant -> Result.success("body:${grant.fileId}") },
        )
        val registry = ToolRegistry()
        val sync = ConnectorToolSync(
            registry = registry,
            catalog = catalog,
            intentLauncher = { spec -> Result.success("Prepared intent: ${spec::class.simpleName}") },
            driveConnector = driveConnector,
            githubConnector = null,
        )

        sync.sync()
        assertTrue(registry.names().contains(ConnectorToolSync.TOOL_INTENT_DRAFT))
        assertFalse(registry.names().contains(ConnectorToolSync.TOOL_DRIVE_READ))

        driveStore.grant(DriveFileGrant("f1", "Spec.md", "text/markdown", "u@e.com", 10L))
        sync.sync()
        assertTrue(registry.names().contains(ConnectorToolSync.TOOL_DRIVE_READ))

        driveStore.revoke("f1")
        sync.sync()
        assertFalse(registry.names().contains(ConnectorToolSync.TOOL_DRIVE_READ))
    }
}
