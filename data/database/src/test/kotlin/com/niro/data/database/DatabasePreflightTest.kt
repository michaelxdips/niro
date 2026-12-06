package com.niro.data.database

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pre-open gate. [DatabasePreflight.classify] is pure, so it is tested directly; the identity hash
 * it expects is pinned to the committed schema file, which means a schema change that forgets to update
 * the constant fails here instead of shipping a preflight that rejects the app's own database.
 */
class DatabasePreflightTest {

    @Test
    fun missingOrEmptyDatabaseIsCreatedNormally() {
        assertEquals(DatabaseCompatibility.Missing, DatabasePreflight.classify(storedVersion = null, storedIdentity = null))
        assertEquals(DatabaseCompatibility.Missing, DatabasePreflight.classify(storedVersion = 0, storedIdentity = null))
    }

    @Test
    fun previousVersionIsSupportedThroughMigration() {
        assertEquals(
            DatabaseCompatibility.Supported(storedVersion = 1, needsMigration = true),
            DatabasePreflight.classify(storedVersion = 1, storedIdentity = "anything"),
        )
    }

    @Test
    fun currentVersionWithMatchingIdentityIsSupported() {
        assertEquals(
            DatabaseCompatibility.Supported(storedVersion = ChatDatabase.VERSION, needsMigration = false),
            DatabasePreflight.classify(storedVersion = ChatDatabase.VERSION, storedIdentity = DatabasePreflight.EXPECTED_IDENTITY_HASH),
        )
    }

    @Test
    fun newerSchemaIsRefusedInsteadOfOpened() {
        assertEquals(
            DatabaseCompatibility.FutureVersion(storedVersion = ChatDatabase.VERSION + 1, supportedVersion = ChatDatabase.VERSION),
            DatabasePreflight.classify(storedVersion = ChatDatabase.VERSION + 1, storedIdentity = "whatever"),
        )
    }

    @Test
    fun foreignOrIdentityLessFileIsUnreadable() {
        assertTrue(DatabasePreflight.classify(ChatDatabase.VERSION, "not-our-hash") is DatabaseCompatibility.Unreadable)
        assertTrue(DatabasePreflight.classify(ChatDatabase.VERSION, null) is DatabaseCompatibility.Unreadable)
    }

    @Test
    fun expectedIdentityMatchesTheCommittedSchema() {
        val schema = SchemaJson.load(ChatDatabase.VERSION)
        assertEquals(ChatDatabase.VERSION, schema.version)
        assertEquals(
            "DatabasePreflight.EXPECTED_IDENTITY_HASH must equal schemas/<version>.json identityHash",
            schema.identityHash,
            DatabasePreflight.EXPECTED_IDENTITY_HASH,
        )
    }

    @Test
    fun inspectReportsMissingWithoutTouchingAnAndroidApi() {
        assertEquals(DatabaseCompatibility.Missing, DatabasePreflight.inspect(File("does-not-exist.db")))
        assertEquals(DatabaseCompatibility.Missing, DatabasePreflight.inspect(File("")))
        assertEquals(DatabaseCompatibility.Missing, DatabasePreflight.requireOpenable(File("does-not-exist.db")))
    }

    @Test
    fun refusalMessagesNameTheVersionsAndTheDecision() {
        val future = DatabaseCompatibility.FutureVersion(storedVersion = ChatDatabase.VERSION + 3, supportedVersion = ChatDatabase.VERSION)
        val futureMessage = DatabasePreflight.futureVersionMessage(future)
        assertTrue(futureMessage.contains("${ChatDatabase.VERSION + 3}"))
        assertTrue(futureMessage.contains("supports ${ChatDatabase.VERSION}"))
        assertTrue(futureMessage.contains("Refusing") || futureMessage.contains("would lose data"))

        val unreadable = DatabaseCompatibility.Unreadable(storedVersion = ChatDatabase.VERSION, reason = "identity mismatch")
        assertTrue(DatabasePreflight.unreadableMessage(unreadable).contains("identity mismatch"))
    }
}
