package com.niro.core.tools

import java.util.concurrent.atomic.AtomicInteger

/**
 * Steps one turn may take before it has to stop and ask the human to continue.
 *
 * A step is one provider round: the first request counts, and every tool round handed back counts
 * again. The budget is the outer gate; [ToolRoundRunner] still refuses a single runaway round. Kept
 * separate from the error strings in the tool loop so exhaustion is a state the UI can render and a
 * Continue action can extend, not a failure the model has to explain.
 *
 * Thread safe: read-only tools inside one round may run in parallel, and the driver and the engine
 * both ask the same instance whether it is spent.
 */
class IterationBudget(limit: Int = DEFAULT_STEPS) {

    init {
        require(limit > 0) { "an iteration budget needs at least one step, was $limit" }
    }

    private val consumed = AtomicInteger(0)
    private val granted = AtomicInteger(limit)

    /** Steps used so far. */
    val steps: Int get() = consumed.get()

    /** Steps still available; never negative. */
    val remaining: Int get() = (granted.get() - consumed.get()).coerceAtLeast(0)

    val limit: Int get() = granted.get()

    val exhausted: Boolean get() = consumed.get() >= granted.get()

    /** Claims one step. False means the turn must stop before starting another provider round. */
    fun tryConsume(): Boolean {
        while (true) {
            val used = consumed.get()
            if (used >= granted.get()) return false
            if (consumed.compareAndSet(used, used + 1)) return true
        }
    }

    /** Explicit Continue: grants [extra] more steps to the same turn. */
    fun extend(extra: Int = DEFAULT_CONTINUE_STEPS): Int {
        require(extra > 0) { "continuing grants at least one step, was $extra" }
        return granted.addAndGet(extra)
    }

    /** Re-reads the counter after a Continue so a UI snapshot can report the new headroom. */
    fun snapshot(): Snapshot = Snapshot(steps = steps, limit = limit, remaining = remaining)

    data class Snapshot(val steps: Int, val limit: Int, val remaining: Int) {
        val exhausted: Boolean get() = remaining == 0
    }

    companion object {
        /** A normal assistant turn: enough for research, small enough to notice a loop. */
        const val DEFAULT_STEPS: Int = 24

        /** A delegated subagent turn answers and hands its summary back, so it gets fewer rounds. */
        const val SUBAGENT_STEPS: Int = 8

        /** One Continue tap buys another working set instead of an unbounded run. */
        const val DEFAULT_CONTINUE_STEPS: Int = 8

        /** Budget for a delegated turn. */
        fun forSubagent(): IterationBudget = IterationBudget(SUBAGENT_STEPS)
    }
}
