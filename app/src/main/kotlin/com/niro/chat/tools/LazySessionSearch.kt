package com.niro.chat.tools

import com.niro.core.contracts.SessionSearchPort
import com.niro.core.contracts.SessionSearchQuery
import com.niro.core.contracts.SessionSearchResult
import com.niro.data.database.ChatDatabase
import com.niro.data.database.RoomSessionSearch

/**
 * Opens the database on the first search instead of at construction.
 *
 * The tool surface is built before any screen runs, and the database deliberately refuses to open
 * when the stored file came from a future build: `AppContainer` reports that through
 * `databaseOpenError` and the UI shows it. Resolving the DAO lazily keeps that error path intact
 * instead of turning a preflight failure into a crash in the application constructor.
 */
class LazySessionSearch(private val database: () -> ChatDatabase) : SessionSearchPort {

    override suspend fun search(query: SessionSearchQuery): SessionSearchResult =
        RoomSessionSearch(database().sessionSearchDao()).search(query)
}
