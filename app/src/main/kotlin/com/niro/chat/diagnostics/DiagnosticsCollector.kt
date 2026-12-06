package com.niro.chat.diagnostics

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.niro.chat.NiroApplication
import com.niro.chat.data.backup.AutoBackupStore
import com.niro.chat.data.backup.AutoBackupWorker
import com.niro.chat.lan.KeystoreLanPasswordVault
import com.niro.chat.lan.LanRuntime
import com.niro.chat.security.SecureCredentialStore
import com.niro.data.database.security.CredentialRead
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The only thing a diagnostics bundle asks of the credential store: does a record exist, and is it usable. */
interface CredentialProbe {
    fun state(credentialId: String): CredentialState
}

class SecureCredentialProbe(private val credentials: SecureCredentialStore) : CredentialProbe {
    override fun state(credentialId: String): CredentialState = when (credentials.read(credentialId)) {
        CredentialRead.Absent -> CredentialState.ABSENT
        is CredentialRead.Unreadable -> CredentialState.UNREADABLE
        is CredentialRead.Readable -> CredentialState.READABLE
    }
}

/** Fills the credential map by asking [probe] for a state, never for a value. */
class DiagnosticsCollector(
    private val probe: CredentialProbe,
    private val facts: DiagnosticsFacts,
) {
    fun collect(credentialIds: List<String>): String = DiagnosticsBundle.render(
        facts.copy(credentialStates = credentialIds.distinct().associateWith(probe::state)),
    )
}

/**
 * Collects the real device facts.
 *
 * Nothing here reads a conversation, a file path or a preference value beyond "is this feature on".
 * Provider ids and tool names are identifiers the user already sees on screen.
 */
object AppDiagnostics {

    fun collector(context: Context): DiagnosticsCollector {
        val app = context.applicationContext
        val container = (app as? NiroApplication)?.container
        val backup = AutoBackupStore(File(app.filesDir, AutoBackupWorker.STORE_FILE)).read()
        val lan = runCatching { LanRuntime.controller(app).config.value }.getOrNull()
        val providers = runCatching {
            container?.let { kotlinx.coroutines.runBlocking { it.providerConfigs().map { config -> config.id } } }
                .orEmpty()
        }.getOrDefault(emptyList())
        val tools = runCatching { container?.toolRegistry?.names().orEmpty() }.getOrDefault(emptyList())
        val facts = DiagnosticsFacts(
            generatedAtEpochMs = System.currentTimeMillis(),
            appVersionName = versionName(app),
            appVersionCode = versionCode(app),
            androidSdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE ?: "unknown",
            deviceModel = Build.MODEL ?: "unknown",
            databaseVersion = runCatching { container?.database?.openHelper?.readableDatabase?.version ?: 0 }
                .getOrDefault(0),
            providerIds = providers,
            toolNames = tools,
            lanEnabled = lan?.enabled == true,
            lanPort = lan?.port,
            autoBackupEnabled = backup.enabled,
        )
        val probe = container?.let { SecureCredentialProbe(it.credentials) }
        return DiagnosticsCollector(probe ?: object : CredentialProbe {
            override fun state(credentialId: String): CredentialState = CredentialState.ABSENT
        }, facts)
    }

    /** Credential slots worth reporting as a state hint: provider keys and the LAN password. */
    fun credentialIds(context: Context): List<String> {
        val container = (context.applicationContext as? NiroApplication)?.container
        val providers = runCatching {
            container?.let { kotlinx.coroutines.runBlocking { it.providerConfigs().map { config -> config.id } } }
                .orEmpty()
        }.getOrDefault(emptyList())
        return providers + KeystoreLanPasswordVault.DEFAULT_CREDENTIAL_ID
    }

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    }.getOrDefault("0")

    private fun versionCode(context: Context): Int = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
    }.getOrDefault(0)
}

/** Writes one JSON file into a SAF tree. Same platform calls as the backup writer, no dependency. */
class DiagnosticsExporter(private val resolver: ContentResolver) {

    fun export(treeUri: Uri, text: String): Result<Uri> = runCatching {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val name = "niro-diagnostics-${fileNameStamp()}.json"
        val document = DocumentsContract.createDocument(resolver, children, "application/json", name)
            ?: error("The chosen folder refused to create the bundle.")
        val stream = resolver.openOutputStream(document, "wt")
            ?: error("The chosen folder refused to open the bundle for writing.")
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        document
    }

    private fun fileNameStamp(): String {
        val format = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return format.format(Date(System.currentTimeMillis()))
    }
}
