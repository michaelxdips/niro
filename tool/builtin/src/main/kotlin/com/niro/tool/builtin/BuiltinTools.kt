package com.niro.tool.builtin

import com.niro.core.contracts.ClarificationGateway
import com.niro.core.contracts.SessionSearchPort
import com.niro.core.tools.TieredToolset
import com.niro.core.tools.ToolAuthorization
import com.niro.core.tools.ToolRegistry
import com.niro.core.tools.PermissionEffect
import com.niro.core.tools.PermissionRule
import com.niro.core.tools.ToolTier
import java.io.File

/**
 * Host services the agent tools need but cannot construct themselves.
 *
 * Everything optional: a missing host makes its tool refuse with a precise message instead of
 * silently doing nothing. That keeps the registry shape stable (one tool, one tier) whether the app
 * wired the service or a test did not.
 */
data class BuiltinHosts(
    val clarifications: ClarificationGateway? = null,
    val sessions: SessionSearchPort? = null,
    val deviceFacts: DeviceInfoSource = UnavailableDeviceInfoSource,
    val context: ContextSupplier? = null,
    val subagents: SubagentRuntime? = null,
    /**
     * On-device OCR engine. Null means this host has none, and `image_ocr` is not registered at all
     * rather than advertised as a tool that can only fail.
     */
    val ocr: OcrEngine? = null,
    /**
     * Shared with `file_read` and the edit tools. The composition root calls [FileReadJournal.clear]
     * when a run starts so a read from an earlier run cannot authorise a write in this one.
     */
    val readJournal: FileReadJournal = FileReadJournal(),
    /**
     * Scheduled-task storage and arming, owned by the app. Null means the build has no scheduler, and
     * `task_create` / `task_control` say so instead of pretending a task was stored.
     */
    val scheduledTasks: ScheduledTaskPort? = null,
    /**
     * Layer 1 JavaScript runtime. Null means this build has none, and `execute_code` is not
     * registered at all rather than advertised as a tool that can only answer "unavailable".
     */
    val scriptEngine: ScriptEngine? = null,
    /**
     * Cloud BYOK image generation port. Null omits `image_generate` from registration.
     */
    val imageGenerator: ImageGenerator? = null,
)

/**
 * The builtin toolset in one place, so the app wires tools with a single call instead of assembling
 * a registry by hand and hoping every tier was remembered.
 *
 * Tiers follow the same rule everywhere: anything that can destroy or replace data asks first.
 * Reading, listing, searching, extracting and fetching are unattended, and `web_fetch` earns that
 * only because [DnsTargetPolicy] refuses private, loopback and reserved targets before a socket opens.
 * `web_search` is read-only for the same reason: the keyless fallback checks its own endpoint with
 * that policy, and the model never supplies a URL to it.
 *
 * `clarify` blocks until a human answers, which is not a mutation, so it stays READ_ONLY. `delegate_task`
 * is READ_ONLY too because its subagent can only reach the read-only allowlist in [SubagentRuntime].
 */
object BuiltinTools {

    const val READ_FILE: String = "file_read"
    const val WRITE_FILE: String = "file_write"
    const val EDIT_FILE: String = "file_edit"
    const val MULTI_EDIT_FILE: String = "file_multi_edit"
    const val FILE_SNAPSHOT: String = "file_snapshot"
    const val LIST_FILES: String = "file_list"
    const val GLOB_FILES: String = "file_glob"
    const val GREP_FILES: String = "file_grep"
    const val DELETE_FILE: String = "file_delete"
    const val MOVE_FILE: String = "file_move"
    const val FILE_INFO: String = "file_info"
    const val WEB_FETCH: String = "web_fetch"
    const val WEB_SEARCH: String = "web_search"
    const val ZIP: String = "archive_zip"
    const val UNZIP: String = "archive_unzip"
    const val CSV_READ: String = "csv_read"
    const val PDF_CREATE: String = "pdf_create"
    const val PDF_EXTRACT: String = "pdf_extract_text"
    const val DOCX_READ: String = "docx_read"
    const val MEMORY_SEARCH: String = "memory_search"
    const val MEMORY_WRITE: String = "memory_write"
    const val TODO_LIST: String = "todo_list"
    const val TODO_UPDATE: String = "todo_update"
    const val XLSX_READ: String = "xlsx_read"
    const val FILE_COPY: String = "file_copy"
    const val CLARIFY: String = "clarify"
    const val DEVICE_INFO: String = "device_info"
    const val SESSION_SEARCH: String = "session_search"
    const val CONTEXT_COMPACT: String = "context_compact"
    const val DELEGATE_TASK: String = "delegate_task"
    const val TASK_CREATE: String = "task_create"
    const val TASK_CONTROL: String = "task_control"
    const val IMAGE_OCR: String = "image_ocr"
    const val EXECUTE_CODE: String = "execute_code"
    const val IMAGE_GENERATE: String = "image_generate"

    val tiers: Map<String, ToolTier> = mapOf(
        READ_FILE to ToolTier.READ_ONLY,
        LIST_FILES to ToolTier.READ_ONLY,
        GLOB_FILES to ToolTier.READ_ONLY,
        GREP_FILES to ToolTier.READ_ONLY,
        FILE_INFO to ToolTier.READ_ONLY,
        FILE_SNAPSHOT to ToolTier.CONFIRM,
        WEB_FETCH to ToolTier.READ_ONLY,
        WEB_SEARCH to ToolTier.READ_ONLY,
        CSV_READ to ToolTier.READ_ONLY,
        PDF_EXTRACT to ToolTier.READ_ONLY,
        DOCX_READ to ToolTier.READ_ONLY,
        MEMORY_SEARCH to ToolTier.READ_ONLY,
        TODO_LIST to ToolTier.READ_ONLY,
        CLARIFY to ToolTier.READ_ONLY,
        DEVICE_INFO to ToolTier.READ_ONLY,
        SESSION_SEARCH to ToolTier.READ_ONLY,
        CONTEXT_COMPACT to ToolTier.READ_ONLY,
        DELEGATE_TASK to ToolTier.READ_ONLY,
        WRITE_FILE to ToolTier.CONFIRM,
        EDIT_FILE to ToolTier.CONFIRM,
        MULTI_EDIT_FILE to ToolTier.CONFIRM,
        DELETE_FILE to ToolTier.CONFIRM,
        MOVE_FILE to ToolTier.CONFIRM,
        ZIP to ToolTier.CONFIRM,
        UNZIP to ToolTier.CONFIRM,
        PDF_CREATE to ToolTier.CONFIRM,
        MEMORY_WRITE to ToolTier.CONFIRM,
        TODO_UPDATE to ToolTier.CONFIRM,
        FILE_COPY to ToolTier.CONFIRM,
        XLSX_READ to ToolTier.READ_ONLY,
        // Both change what the clock will do later, so they are confirmed while the user is present.
        TASK_CREATE to ToolTier.CONFIRM,
        TASK_CONTROL to ToolTier.CONFIRM,
    )

    /**
     * Tier map for the tools actually registered on this host. `image_ocr` and `execute_code`
     * appear only when their engine exists, mirroring [register]; a tool that is not advertised
     * needs no policy row.
     *
     * `execute_code` asks first: the snippet cannot touch files or the network, but it is still
     * model-authored code running on the device, which is not a read-only operation.
     */
    fun tiersFor(
        ocr: OcrEngine? = null,
        scriptEngine: ScriptEngine? = null,
        imageGenerator: ImageGenerator? = null,
    ): Map<String, ToolTier> = tiers +
        (if (ocr == null) emptyMap() else mapOf(IMAGE_OCR to ToolTier.READ_ONLY)) +
        (if (scriptEngine == null) emptyMap() else mapOf(EXECUTE_CODE to ToolTier.CONFIRM)) +
        (if (imageGenerator == null) emptyMap() else mapOf(IMAGE_GENERATE to ToolTier.CONFIRM))

    fun authorization(
        ocr: OcrEngine? = null,
        scriptEngine: ScriptEngine? = null,
        imageGenerator: ImageGenerator? = null,
    ): ToolAuthorization = TieredToolset.of(tiersFor(ocr, scriptEngine, imageGenerator))

    /**
     * The tier map expressed as ordered rules, so a policy can be extended by the user with deny
     * patterns without editing code. Deny rules always win over these allow rules.
     */
    fun rules(
        ocr: OcrEngine? = null,
        scriptEngine: ScriptEngine? = null,
        imageGenerator: ImageGenerator? = null,
    ): List<PermissionRule> =
        tiersFor(ocr, scriptEngine, imageGenerator).mapNotNull { (tool, tier) ->
            when (tier) {
                ToolTier.READ_ONLY -> PermissionRule(tool, PermissionEffect.ALLOW)
                ToolTier.DENIED -> PermissionRule(tool, PermissionEffect.DENY)
                // CONFIRM needs no rule: it is the fallback, so it stays true even for new tools.
                ToolTier.CONFIRM -> null
            }
        }

    /** Registers every builtin tool over [base], creating the sandbox under it. */
    fun register(
        registry: ToolRegistry,
        base: File,
        limits: OutputLimits = OutputLimits(),
        policy: TargetPolicy = DnsTargetPolicy(),
        searchApiKey: (() -> String?)? = null,
        hosts: BuiltinHosts = BuiltinHosts(),
    ): Sandbox {
        val sandbox = Sandbox.under(base)
        val journal = hosts.readJournal
        val snapshots = FileSnapshotStore(File(base, "tool-snapshots"))
        registry.register(FileReadTool(sandbox, limits, journal))
        registry.register(FileWriteTool(sandbox, limits))
        registry.register(FileEditTool(sandbox, journal, snapshots))
        registry.register(FileMultiEditTool(sandbox, journal, snapshots))
        registry.register(FileSnapshotTool(sandbox, journal, snapshots))
        registry.register(FileListTool(sandbox, limits))
        registry.register(FileGlobTool(sandbox, limits))
        registry.register(FileGrepTool(sandbox, limits))
        registry.register(FileInfoTool(sandbox))
        registry.register(FileDeleteTool(sandbox))
        registry.register(FileMoveTool(sandbox))
        registry.register(WebFetchTool(policy, limits))
        registry.register(WebSearchTool(SearchProvider.from(searchApiKey, policy = policy), limits))
        registry.register(ArchiveZipTool(sandbox, limits))
        registry.register(ArchiveUnzipTool(sandbox, limits))
        registry.register(CsvReadTool(sandbox, limits))
        registry.register(PdfCreateTool(sandbox))
        registry.register(PdfExtractTextTool(sandbox, limits))
        registry.register(DocxReadTool(sandbox, limits))
        registry.register(MemoryTools(sandbox, limits))
        registry.register(MemoryTools.Write(sandbox))
        registry.register(TodoListTool(sandbox, limits))
        registry.register(TodoUpdateTool(sandbox))
        registry.register(XlsxReadTool(sandbox, limits))
        registry.register(FileCopyTool(sandbox))
        registry.register(ClarifyTool(hosts.clarifications))
        registry.register(DeviceInfoTool(hosts.deviceFacts))
        registry.register(SessionSearchTool(hosts.sessions, limits))
        registry.register(ContextCompactTool(hosts.context, limits = limits))
        registry.register(DelegateTaskTool(hosts.subagents, limits))
        registry.register(TaskCreateTool(hosts.scheduledTasks, limits))
        registry.register(TaskControlTool(hosts.scheduledTasks, limits))
        hosts.ocr?.let { registry.register(ImageOcrTool(sandbox, it, limits)) }
        hosts.scriptEngine?.let { registry.register(ExecuteCodeTool(sandbox, it, limits)) }
        hosts.imageGenerator?.let { registry.register(ImageGenerateTool(sandbox, it, limits)) }
        return sandbox
    }
}
