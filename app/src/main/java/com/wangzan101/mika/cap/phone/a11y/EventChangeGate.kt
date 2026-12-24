package com.wangzan101.mika.cap.phone.a11y

import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Event-driven change gate that replaces blind fixed polling.
 * Waits for [TYPE_WINDOW_STATE_CHANGED] / [TYPE_WINDOW_CONTENT_CHANGED], debounces animations
 * (default 300ms quiet window), and tracks the last seen screen tree hash so unchanged screens are skipped.
 */
class EventChangeGate(
    private val debounceMs: Long = 300L,
    private val maxWaitMs: Long = 2_000L,
) {
    @Volatile private var lastTreeHash: Int? = null

    /** Returns true if [newHash] differs from the previously processed screen hash. */
    fun hasChanged(newHash: Int): Boolean {
        val prev = lastTreeHash
        lastTreeHash = newHash
        return prev == null || prev != newHash
    }

    /** Clears the remembered hash (e.g. at the start of a new task or after launching an app). */
    fun reset() {
        lastTreeHash = null
    }

    /**
     * Suspends until a UI event arrives and settles for [debounceMs] of quiet time, or [maxWaitMs] elapses.
     * Returns true if at least one UI change event was observed before settling.
     */
    suspend fun awaitSettled(service: ScreenAccessibility, displayId: Int = Display.DEFAULT_DISPLAY): Boolean {
        val deadline = SystemClock.uptimeMillis() + maxWaitMs
        var sawEvent = false
        while (SystemClock.uptimeMillis() < deadline) {
            val remaining = deadline - SystemClock.uptimeMillis()
            val window = if (sawEvent) debounceMs.coerceAtMost(remaining) else remaining
            if (window <= 0L) break
            val event = withTimeoutOrNull(window) {
                service.eventsFor(displayId).firstOrNull {
                    it.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                        it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                        it.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                }
            }
            if (event == null) return sawEvent
            sawEvent = true
        }
        return sawEvent
    }
}
