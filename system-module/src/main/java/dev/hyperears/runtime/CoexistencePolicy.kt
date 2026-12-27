package dev.hyperears.runtime

/**
 * Dual-device control-channel coexistence rules for single-owner vendor
 * channels (Edifier SPP). Manual operation has the highest priority:
 * whichever side the user taps takes control within seconds, even while
 * the other side is playing. Playback owns only when nobody has operated
 * manually recently; the idle side yields instead of fighting.
 *
 * Mechanism (parameters must match on both forks):
 * - The holder voluntarily releases the SPP channel for a long
 *   yield-window after every [YIELD_WINDOW_HOLD_MS] of holding
 *   (hold 3s + release 7s = 10s cycle, also while playing / in manual
 *   override), then reclaims it if nobody took over. Rendering stays on
 *   cached evidence during the window, so the card does not flicker.
 *   The release is deliberately the long half of the cycle: with the
 *   old 6s/4s split the tapping side's ~1s socket churn (connect
 *   ~200ms + 800ms handshake timeout, fresh socket every attempt,
 *   zero frames for minutes — real-device log 2026-12-28 02:02-02:05)
 *   apparently saturated the headset SPP service / kept missing the
 *   release instant, so a 7s release plus a long-lived probe socket
 *   (below) gives the tapper a wide, quiet target.
 * - The tapping side force-takes-over: the intent is queued
 *   ([QUEUED_INTENT_TTL_MS]) and an SPP probe (primary endpoint only)
 *   is kept alive for [FORCE_HANDSHAKE_TIMEOUT_MS] with the probe
 *   query re-sent every [PROBE_QUERY_REPEAT_MS] inside the attempt, so
 *   one socket spans the holder's release instant instead of a fresh
 *   connect/disconnect every second. The next attempt starts
 *   immediately when one ends, for as long as the intent is
 *   unconfirmed, until it confirms or the TTL expires. There is no
 *   sparse 15/30/60s fallback while an intent is pending: sparse
 *   probes kept phase-missing the holder's window (real-device log
 *   2026-12-28, dual-endpoint attempts of ~4.5s against a 3s window).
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
    const val YIELD_WINDOW_HOLD_MS = 3_000L

    /** Voluntary release length; reclaim afterwards if nobody took over. */
    const val YIELD_WINDOW_MS = 7_000L

    /** Do not open a window right after a tap; let write/readback settle. */
    const val YIELD_WINDOW_MANUAL_DEFER_MS = 4_000L

    /** Force-takeover: the next probe starts immediately when an
     * attempt ends. This floor only bounds instant-failure spin
     * (socket creation/connect throwing immediately); a normal
     * attempt (connect + [FORCE_HANDSHAKE_TIMEOUT_MS] wait) is far
     * longer, so it never delays the next round. */
    const val FORCE_PROBE_MIN_PERIOD_MS = 250L

    /** Force probing runs until the intent confirms or its TTL expires;
     * the force window therefore spans the whole intent TTL instead of
     * lapsing into the sparse re-probe after 30s. */
    const val FORCE_TAKEOVER_WINDOW_MS = 600_000L // == QUEUED_INTENT_TTL_MS below

    /** Handshake deadline while force-probing / occupied re-probing:
     * keep one socket alive across the holder's release instant,
     * re-sending the probe query every [PROBE_QUERY_REPEAT_MS], instead
     * of churning a fresh socket every ~1s (connect ~200ms + old 800ms
     * deadline), which saturated/missed the release for minutes on a
     * real device (2026-12-28 02:02-02:05, zero frames). */
    const val FORCE_HANDSHAKE_TIMEOUT_MS = 2_500L

    /** Reclaim keeps the short deadline, unlike force probing: the
     * first reply after a query is normally tens of ms, so 800ms of
     * silence is already evidence the peer took the window, and a
     * long-lived reclaim socket re-sending queries could catch the
     * new holder's release and steal back unintentionally. */
    const val RECLAIM_HANDSHAKE_TIMEOUT_MS = 800L

    /** RFCOMM connect deadline while probing. The deadline closes the
     * socket, which is what actually unblocks a stuck BluetoothSocket
     * connect; coroutine cancellation/interrupt alone does not. */
    const val FORCE_CONNECT_TIMEOUT_MS = 800L

    /** Re-send the probe query this often inside one handshake wait, so
     * a window opening mid-attempt still sees a fresh query on the
     * already-connected socket. A fresh socket is still built for the
     * next attempt in case only a new connection can become owner. */
    const val PROBE_QUERY_REPEAT_MS = 250L

    /** Own the channel this long without local playback before yielding. */
    const val IDLE_YIELD_AFTER_MS = 180_000L

    /** A manual tap keeps highest priority at least this long. */
    const val MANUAL_OVERRIDE_MS = 300_000L

    /** Playback takeover suppression after an inferred peer manual takeover. */
    const val PLAYBACK_SUPPRESSION_MS = 300_000L

    /** Queued user intent expires instead of firing surprisingly late.
     * Every new tap refreshes this clock. */
    const val QUEUED_INTENT_TTL_MS = 600_000L

    /** Takeover landing just after the TTL still executes the intent:
     * the user waited the whole TTL for this channel, and expiring at
     * the dispatch check after a successful takeover (real-device log
     * 2026-12-28 01:13:20 taken over, 01:13:21 intent expired) throws
     * away exactly the tap the probing was for. */
    const val QUEUED_INTENT_TAKEOVER_GRACE_MS = 120_000L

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

    /** Tighter initial-query pacing while force-probing, so the full
     * state fetch after a probe reply lands quickly. */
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

    /** Expired beyond the post-takeover dispatch grace. */
    fun queuedIntentExpiredBeyondGrace(nowMs: Long, queuedAtMs: Long): Boolean =
        nowMs - queuedAtMs > QUEUED_INTENT_TTL_MS + QUEUED_INTENT_TAKEOVER_GRACE_MS

    /**
     * Rate-limit gate for coexistence logs. A null last-logged time must
     * log immediately; the previous `now - Long.MIN_VALUE` arithmetic
     * overflowed negative, so window/force logs never printed at all.
     */
    fun shouldLogCoexistence(
        nowMs: Long,
        lastLoggedAtMs: Long?,
        minIntervalMs: Long,
    ): Boolean = lastLoggedAtMs == null || nowMs - lastLoggedAtMs >= minIntervalMs

    /** Wait before the next force probe: zero after a normal attempt
     * (immediate next round); only an instant failure is held to the
     * [FORCE_PROBE_MIN_PERIOD_MS] floor so it cannot spin. */
    fun forceProbeWaitMs(attemptStartedAtMs: Long, nowMs: Long): Long =
        (FORCE_PROBE_MIN_PERIOD_MS - (nowMs - attemptStartedAtMs)).coerceAtLeast(0L)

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
