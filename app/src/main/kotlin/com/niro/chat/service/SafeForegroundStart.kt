package com.niro.chat.service

/**
 * Schedules a Run when a foreground service start is refused by the platform. Implemented with
 * WorkManager in the composition root; this module only depends on the interface so it compiles and
 * unit-tests without the dependency. The contract is one unique work per Run id, `KEEP` so a
 * duplicate schedule does not restart a resumable turn twice.
 */
fun interface BackgroundRunFallback {
    /** Returns true when the work was actually enqueued. */
    fun schedule(runId: String): Boolean
}

/** Result of asking the platform for a foreground start. */
enum class ForegroundStartOutcome {
    /** The service is running under `startForegroundService`. */
    STARTED,

    /** The platform refused; [BackgroundRunFallback] owns the turn now. */
    DELEGATED,

    /** Refused and no fallback was installed: the caller must tell the user, not retry silently. */
    REFUSED,
}

/**
 * The exact platform exception family. Both classes extend `ServiceStartNotAllowedException`;
 * matching by name keeps the failover policy testable without constructing an Android exception in
 * a JVM test.
 */
object ForegroundStartPolicy {

    private val BACKGROUND_REJECTIONS = setOf(
        "android.app.ForegroundServiceStartNotAllowedException",
        "android.app.ServiceStartNotAllowedException",
    )

    fun shouldFallBack(exceptionClassName: String): Boolean = exceptionClassName in BACKGROUND_REJECTIONS
}

/**
 * Foreground start with a WorkManager hand-off when Android 12+ forbids the service start
 * (background launch, user restriction, or a dataSync quota). Any other runtime failure is rethrown:
 * a broken intent must not be reported as "scheduled".
 */
class SafeForegroundStart(
    private val startService: () -> Unit,
    private val fallback: BackgroundRunFallback,
    private val classify: (String) -> Boolean = ForegroundStartPolicy::shouldFallBack,
) {
    fun start(runId: String): ForegroundStartOutcome {
        try {
            startService()
            return ForegroundStartOutcome.STARTED
        } catch (refused: RuntimeException) {
            if (!classify(refused::class.java.name)) throw refused
            return if (fallback.schedule(runId)) ForegroundStartOutcome.DELEGATED else ForegroundStartOutcome.REFUSED
        }
    }
}
