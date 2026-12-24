package com.wangzan101.mika.cap.phone.a11y

/**
 * Two-Brain Routing Policy:
 * - **Brain 1 (Fast Decider / Text-Only):** Uses the compact UI tree only (low latency, low tokens).
 * - **Brain 2 (Vision Planner Fallback):** Captures a screenshot and invokes the heavy vision model
 *   only when the UI tree has 0 actionable text nodes (games/WebViews/canvas) OR when Brain 1 fails
 *   twice in a row on the same screen hash.
 */
class TwoBrainPolicy(private val maxStuckAttempts: Int = 2) {
    enum class Brain { FAST_TEXT, VISION_FALLBACK }

    private var lastHash: Int? = null
    private var sameHashFailures: Int = 0

    fun choose(treeHash: Int, actionableNodeCount: Int): Brain {
        if (actionableNodeCount == 0) return Brain.VISION_FALLBACK
        if (lastHash == treeHash && sameHashFailures >= maxStuckAttempts) {
            return Brain.VISION_FALLBACK
        }
        return Brain.FAST_TEXT
    }

    fun recordOutcome(treeHash: Int, succeeded: Boolean) {
        if (succeeded) {
            lastHash = treeHash
            sameHashFailures = 0
        } else {
            if (lastHash == treeHash) sameHashFailures++ else {
                lastHash = treeHash
                sameHashFailures = 1
            }
        }
    }

    fun reset() {
        lastHash = null
        sameHashFailures = 0
    }
}
