package com.niro.chat.viewmodel

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Per-instance startup latch for a ViewModel.
 *
 * `LaunchedEffect(Unit)` in `MainActivity` re-runs on every configuration recreation while the
 * ViewModel survives, so `start()` used to repeat recovery and re-select the conversation (DEF-02:
 * a fresh empty conversation snapped back to the previous long one). The latch makes the first call
 * win, keeps a concurrent second call out, and resets naturally with the ViewModel, a new ViewModel
 * (or a new process) performs startup exactly once again.
 */
class StartupOnce {

    private val begun = AtomicBoolean(false)

    /** True for exactly one caller per instance, false for every later or racing caller. */
    fun tryBegin(): Boolean = begun.compareAndSet(false, true)

    val hasBegun: Boolean get() = begun.get()
}
