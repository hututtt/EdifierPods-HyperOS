package dev.hyperears.runtime

/**
 * Dual-device control-channel coexistence rules for single-owner vendor
 * channels (Edifier SPP): whichever side the user operates or plays audio on
 * owns control; the idle side yields instead of fighting.
 *
 * Pure timing decisions only — the session owns sockets and clocks.
 */
internal object CoexistencePolicy {
    /** Restrained re-probe while the other device owns the channel. */
    private val reprobeDelaysMs = longArrayOf(15_000, 30_000, 60_000)

    /** Short retry burst after an explicit user takeover request. */
    const val TAKEOVER_RETRY_DELAY_MS = 1_500L
    const val TAKEOVER_ATTEMPTS = 3

    /** Own the channel this long without local playback before yielding. */
    const val IDLE_YIELD_AFTER_MS = 180_000L

    /** A manual control keeps ownership at least this long. */
    const val MANUAL_OVERRIDE_MS = 300_000L

    /** Queued user intent expires instead of firing surprisingly late. */
    const val QUEUED_INTENT_TTL_MS = 600_000L

    /** Playback/idle monitor cadence while a coexistence session is active. */
    const val MONITOR_INTERVAL_MS = 10_000L

    fun reprobeDelayMs(consecutiveFailures: Int): Long =
        reprobeDelaysMs[minOf(consecutiveFailures, reprobeDelaysMs.lastIndex).coerceAtLeast(0)]

    /**
     * Yield only when truly idle: no local playback for [IDLE_YIELD_AFTER_MS]
     * and no manual control inside the override window.
     */
    fun shouldYield(
        nowMs: Long,
        lastPlaybackActiveAtMs: Long,
        lastManualControlAtMs: Long,
        playbackActive: Boolean,
    ): Boolean {
        if (playbackActive) return false
        if (nowMs - lastManualControlAtMs < MANUAL_OVERRIDE_MS) return false
        return nowMs - lastPlaybackActiveAtMs >= IDLE_YIELD_AFTER_MS
    }

    fun queuedIntentExpired(nowMs: Long, queuedAtMs: Long): Boolean =
        nowMs - queuedAtMs > QUEUED_INTENT_TTL_MS
}
