package com.niro.chat.connectors

class DriveScopedGrantStore(private val catalog: ConnectorCatalogStore) {

    fun grant(fileGrant: DriveFileGrant) {
        if (fileGrant.fileId.isBlank()) return
        catalog.update { current ->
            current.copy(
                driveGrants = current.driveGrants.filterNot { it.fileId == fileGrant.fileId } + fileGrant,
            )
        }
    }

    fun revoke(fileId: String) {
        catalog.update { current ->
            current.copy(driveGrants = current.driveGrants.filterNot { it.fileId == fileId })
        }
        catalog.recordAudit(
            connectorId = CONNECTOR_ID,
            action = "revoke",
            target = fileId,
            allowed = true,
        )
    }

    fun grants(): List<DriveFileGrant> = catalog.read().driveGrants

    fun findGrant(fileId: String): DriveFileGrant? =
        grants().firstOrNull { it.fileId == fileId }

    companion object {
        const val CONNECTOR_ID = "drive"
    }
}

fun interface DriveFileReader {
    suspend fun read(grant: DriveFileGrant): Result<String>
}

class DriveFileConnector(
    private val grantStore: DriveScopedGrantStore,
    private val catalog: ConnectorCatalogStore,
    private val reader: DriveFileReader,
) {

    suspend fun read(fileId: String): Result<String> {
        val grant = grantStore.findGrant(fileId)
        if (grant == null) {
            catalog.recordAudit(
                connectorId = DriveScopedGrantStore.CONNECTOR_ID,
                action = "read",
                target = fileId,
                allowed = false,
                detail = "file not in user-picked Drive grants",
            )
            return Result.failure(ConnectorError.OutOfScope(DriveScopedGrantStore.CONNECTOR_ID, fileId))
        }
        return reader.read(grant).also { outcome ->
            catalog.recordAudit(
                connectorId = DriveScopedGrantStore.CONNECTOR_ID,
                action = "read",
                target = fileId,
                allowed = outcome.isSuccess,
                detail = outcome.exceptionOrNull()?.message ?: grant.displayName,
            )
        }
    }
}
