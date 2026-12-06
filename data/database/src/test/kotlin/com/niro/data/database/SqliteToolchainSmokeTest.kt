package com.niro.data.database

import java.sql.DriverManager
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proves the JVM SQLite engine used by the rest of this module's tests is actually reachable. */
class SqliteToolchainSmokeTest {

    @Test
    fun sqliteDriverIsAvailable() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT sqlite_version()").use { rows ->
                    assertTrue(rows.next())
                    val version = rows.getString(1)
                    println("sqlite-jdbc engine version = $version")
                    assertTrue("unexpected SQLite version: $version", version.startsWith("3."))
                }
            }
        }
    }
}
