package com.niro.data.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The version gate, proven against a real SQLite file instead of a stubbed version number: a database
 * written by a newer build, a foreign file and a file whose identity row was lost must each be
 * classified *before* any schema work, and the decision must not modify the file.
 */
class VersionGateTest {

    @Test
    fun aNewerUserVersionIsClassifiedFutureAndItsFileIsLeftAlone() {
        val futureVersion = ChatDatabase.VERSION + 1
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.exec(connection, "PRAGMA user_version = $futureVersion")
            val storedVersion = (SqliteTestSupport.scalar(connection, "PRAGMA user_version") as Number).toInt()
            val identity = SqliteTestSupport.scalar(connection, "SELECT identity_hash FROM room_master_table WHERE id = 42") as String

            val compatibility = DatabasePreflight.classify(storedVersion, identity)

            assertTrue(
                "a v$futureVersion file must not be treated as v${ChatDatabase.VERSION}",
                compatibility is DatabaseCompatibility.FutureVersion,
            )
            compatibility as DatabaseCompatibility.FutureVersion
            assertEquals(futureVersion, compatibility.storedVersion)
            assertEquals(ChatDatabase.VERSION, compatibility.supportedVersion)
            assertEquals(futureVersion, (SqliteTestSupport.scalar(connection, "PRAGMA user_version") as Number).toInt())
            assertEquals(0, (SqliteTestSupport.scalar(connection, PortableSql.COUNT_CONVERSATIONS) as Number).toInt())
        }
    }

    @Test
    fun aForeignFileWithTheWrongIdentityIsClassifiedUnreadable() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.exec(
                connection,
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'not-the-schema-you-think')",
            )
            val identity = SqliteTestSupport.scalar(connection, "SELECT identity_hash FROM room_master_table WHERE id = 42") as String

            val compatibility = DatabasePreflight.classify(ChatDatabase.VERSION, identity)

            assertTrue(compatibility is DatabaseCompatibility.Unreadable)
            assertTrue(
                (compatibility as DatabaseCompatibility.Unreadable).reason.contains("does not match"),
            )
            // Classification is a read: the identity row must still be there afterwards.
            assertEquals(
                "not-the-schema-you-think",
                SqliteTestSupport.scalar(connection, "SELECT identity_hash FROM room_master_table WHERE id = 42"),
            )
        }
    }

    @Test
    fun aFileWhoseIdentityRowWasLostIsClassifiedUnreadable() {
        SqliteTestSupport.openV2().use { connection ->
            SqliteTestSupport.exec(connection, "DROP TABLE room_master_table")

            val compatibility = DatabasePreflight.classify(ChatDatabase.VERSION, null)

            assertTrue("a schema without Room's identity cannot be validated", compatibility is DatabaseCompatibility.Unreadable)
            assertTrue((compatibility as DatabaseCompatibility.Unreadable).reason.contains("identity is missing"))
        }
    }

    @Test
    fun anEmptyFileIsClassifiedMissingSoRoomMayCreateTheSchema() {
        SqliteTestSupport.open().use { connection ->
            val storedVersion = (SqliteTestSupport.scalar(connection, "PRAGMA user_version") as Number).toInt()
            assertEquals(0, storedVersion)
            assertEquals(DatabaseCompatibility.Missing, DatabasePreflight.classify(storedVersion, null))
        }
    }
}
