package dev.hyperears.runtime

/**
 * Dual-device control-channel coexistence rules for single-owner vendor
 * channels (Edifier SPP). Manual operation has the highest priority:
 * whichever side the user taps takes control within seconds, even while
 * the other side is playing. Playback owns only when nobody has operated
 * manually recently; the idle side yields instead of fighting.
 *
 * Mechanism (parameters must match on both forks):
 * - The holder voluntarily releases the SPP channel for a short
 *   yield-window after every [YIELD_WINDOW_HOLD_MS] of holding, then
 *   reclaims it if nobody took over. Rendering stays on cached evidence
 *   during the window, so the card does not flicker.
 * - The tapping side force-takes-over: the intent is queued
 *   ([QUEUED_INTENT_TTL_MS]) and the SPP handshake is rebuilt every
 *   [FORCE_TAKEOVER_RETRY_MS] for [FORCE_TAKEOVER_WINDOW_MS] to catch a
 *   yield-window; after that it falls back to the restrained re-probe.
 * - A manual tap overrides for [MANUAL_OVERRIDE_MS]: windows still open,
 *   but the other side's playback must not steal control back. The
 *   holder therefore force-reclaims once after losing a window while its
 *   manual override is armed.
 * - Anti-ping-pong: losing the channel inside a yield-window with no
 *   manual tap in the last [MANUAL_OVERRIDE_MS] means the peer took over
 *   manually, so local playback takeover is suppressed for
 *   [PLAYBACK_SUPPRESSION_MS]. A local tap breaks the suppression.
 *
 * Pure timing decisions only — the session owns sockets and clocks.
 */
internal object CoexistencePolicy {
    /** Restrained re-probe while the other device owns the channel. */
    private val reprobeDelaysMs = longArrayOf(15_000, 30_000, 60_000)

    /** Hold the channel this long, then open a yield-window. */
    const val YIELD_WINDOW_HOLD_MS = 12_000L

    /** Voluntary release length; reclaim afterwards if nobody took over. */
    const val YIELD_WINDOW_MS = 3_000L

    /** Do not open a window right after a tap; let write/readback settle. */
    const val YIELD_WINDOW_MANUAL_DEFER_MS = 4_000L

    /** Force-takeover: rebuild the SPP handshake at this cadence… */
    const val FORCE_TAKEOVER_RETRY_MS = 1_000L

    /** …for this long, then fall back to the restrained re-probe. */
    const val FORCE_TAKEOVER_WINDOW_MS = 30_000L

    /** Short handshake deadline while force-probing, so a probe whose
     * queries landed just before a yield-window retries inside it. */
    const val FORCE_HANDSHAKE_TIMEOUT_MS = 1_000L

    /** Reclaim deadline: longer, a false reclaim failure would wrongly
     * infer a peer takeover and suppress playback. */
    const val RECLAIM_HANDSHAKE_TIMEOUT_MS = 2_000L

    /** Own the channel this long without local playback before yielding. */
    const val IDLE_YIELD_AFTER_MS = 180_000L

    /** A manual tap keeps highest priority at least this long. */
    const val MANUAL_OVERRIDE_MS = 300_000L

    /** Playback takeover suppression after an inferred peer manual takeover. */
    const val PLAYBACK_SUPPRESSION_MS = 300_000L

    /** Queued user intent expires instead of firing surprisingly late. */
    const val QUEUED_INTENT_TTL_MS = 600_000L

    /** Playback/idle/window monitor cadence while a coexistence session is active. */
    const val MONITOR_INTERVAL_MS = 1_000L

    /** Queued intent executes this soon after takeover confirms (was 1.5s;
     * the holder's armed reclaim can retake inside that gap). Encode retries
     * cover the ANC dialect not having landed yet. */
    const val QUEUED_INTENT_SETTLE_MS = 300L

    /** Retry cadence / bound for dispatching a queued intent after takeover. */
    const val QUEUED_INTENT_RETRY_MS = 400L
    const val QUEUED_INTENT_MAX_DISPATCH_ATTEMPTS = 8

    /** A dispatched manual intent with no confirming frame for this long
     * means the peer retook the channel under a stale socket: declare
     * occupied and force-take-over again instead of losing the intent. */
    const val INTENT_CONFIRM_TIMEOUT_MS = 2_500L

    /** Tighter initial-query pacing while force-probing, so one attempt
     * fits the 1s cadence instead of stretching past the yield-window. */
    const val FORCE_INITIAL_COMMAND_GAP_MS = 50L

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

    /** A yield-window is due after holding, unless a tap just happened. */
    fun yieldWindowDue(
        nowMs: Long,
        windowBaseAtMs: Long,
        lastManualControlAtMs: Long,
    ): Boolean =
        nowMs - windowBaseAtMs >= YIELD_WINDOW_HOLD_MS &&
            nowMs - lastManualControlAtMs >= YIELD_WINDOW_MANUAL_DEFER_MS

    fun manualOverrideActive(nowMs: Long, lastManualControlAtMs: Long): Boolean =
        nowMs - lastManualControlAtMs < MANUAL_OVERRIDE_MS

    fun forceTakeoverActive(nowMs: Long, forceTakeoverUntilMs: Long): Boolean =
        nowMs < forceTakeoverUntilMs

    fun playbackSuppressed(nowMs: Long, suppressedUntilMs: Long): Boolean =
        nowMs < suppressedUntilMs

    /**
     * Losing the channel inside our own yield-window with no recent manual
     * tap (or with the one armed manual reclaim already spent) means the
     * peer took over manually: suppress local playback takeover so the
     * manual side keeps control. A local tap breaks the suppression.
     */
    fun inferPeerManualTakeover(
        nowMs: Long,
        lastManualControlAtMs: Long,
        manualReclaimArmed: Boolean,
    ): Boolean = !manualOverrideActive(nowMs, lastManualControlAtMs) || !manualReclaimArmed

    /**
     * While playback suppression runs and nobody here has a pending manual
     * intent, park instead of re-probing: a restrained re-probe landing in
     * the holder's yield-window steals control unintentionally, the
     * holder's armed reclaim then steals it back, and the card flip-flops.
     * A local tap (force-takeover) or suppression expiry ends the park.
     */
    fun shouldParkWhileSuppressed(
        nowMs: Long,
        suppressedUntilMs: Long,
        forceTakeoverUntilMs: Long,
        hasPendingIntent: Boolean,
    ): Boolean = playbackSuppressed(nowMs, suppressedUntilMs) &&
        !forceTakeoverActive(nowMs, forceTakeoverUntilMs) && !hasPendingIntent

    /** An unexpired manual intent keeps force-takeover alive across losses. */
    fun intentKeepsForcing(nowMs: Long, queuedAtMs: Long?): Boolean =
        queuedAtMs != null && !queuedIntentExpired(nowMs, queuedAtMs)

    /** Dispatched but unconfirmed and the channel has gone silent. */
    fun intentConfirmTimedOut(
        nowMs: Long,
        dispatchedAtMs: Long,
        lastFrameAtMs: Long,
    ): Boolean = dispatchedAtMs != 0L &&
        nowMs - dispatchedAtMs >= INTENT_CONFIRM_TIMEOUT_MS &&
        nowMs - lastFrameAtMs >= INTENT_CONFIRM_TIMEOUT_MS

    /** Manual holder losing a window force-reclaims once per tap. */
    fun shouldForceReclaim(
        nowMs: Long,
        lastManualControlAtMs: Long,
        manualReclaimArmed: Boolean,
    ): Boolean = manualOverrideActive(nowMs, lastManualControlAtMs) && manualReclaimArmed
}
