package com.buberlo.astraagent.service

/** Use monotonic elapsed milliseconds. Rejected Termux launches also consume the budget. */
class WatchdogPolicy {
    companion object {
        const val CHECK_INTERVAL_MS = 45_000L
        const val MISS_THRESHOLD = 2
        const val MAX_BACKOFF_MS = 300_000L
        const val WINDOW_MS = 30 * 60_000L
        const val MAX_RESTARTS = 5
    }

    private val attempts = ArrayDeque<Long>()
    private var misses = 0
    private var cooldownMs = CHECK_INTERVAL_MS
    private var nextDelayMs = CHECK_INTERVAL_MS

    @Synchronized
    fun healthy() {
        misses = 0
        cooldownMs = CHECK_INTERVAL_MS
        nextDelayMs = CHECK_INTERVAL_MS
        // Preserve the rolling budget and minimum cooldown across flapping health.
    }

    @Synchronized
    fun missed(nowMs: Long, provisioned: Boolean): Boolean {
        if (!provisioned) {
            misses = 0
            return false
        }
        misses = (misses + 1).coerceAtMost(MISS_THRESHOLD)
        return misses >= MISS_THRESHOLD && reserveRestart(nowMs)
    }

    /** Boot probes already retried health and share the same restart limits. */
    @Synchronized
    fun reserveRestart(nowMs: Long): Boolean {
        while (attempts.isNotEmpty() && nowMs - attempts.first() >= WINDOW_MS) {
            attempts.removeFirst()
        }
        if (attempts.size >= MAX_RESTARTS) return false
        if (attempts.isNotEmpty() && nowMs - attempts.last() < cooldownMs) return false
        attempts.addLast(nowMs)
        cooldownMs = nextDelayMs
        nextDelayMs = (nextDelayMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        return true
    }
}
