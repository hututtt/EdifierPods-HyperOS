package dev.hyperears.runtime

import dev.hyperears.integration.EarbudCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoexistencePolicyTest {
    @Test
    fun reprobeBackoffIsRestrainedAndCapped() {
        assertEquals(15_000L, CoexistencePolicy.reprobeDelayMs(0))
        assertEquals(30_000L, CoexistencePolicy.reprobeDelayMs(1))
        assertEquals(60_000L, CoexistencePolicy.reprobeDelayMs(2))
        assertEquals(60_000L, CoexistencePolicy.reprobeDelayMs(50))
    }

    @Test
    fun yieldOnlyWhenIdleWithoutPlaybackOrRecentManualControl() {
        val now = 10_000_000L
        assertTrue(
            CoexistencePolicy.shouldYield(
                now, now - 200_000, now - 400_000, playbackActive = false,
            ),
        )
        assertFalse(
            CoexistencePolicy.shouldYield(
                now, now - 200_000, now - 400_000, playbackActive = true,
            ),
        )
        assertFalse(
            CoexistencePolicy.shouldYield(
                now, now - 60_000, now - 400_000, playbackActive = false,
            ),
        )
        assertFalse(
            CoexistencePolicy.shouldYield(
                now, now - 200_000, now - 60_000, playbackActive = false,
            ),
        )
    }

    @Test
    fun queuedIntentExpires() {
        assertFalse(CoexistencePolicy.queuedIntentExpired(1_000, 0))
        assertTrue(
            CoexistencePolicy.queuedIntentExpired(
                CoexistencePolicy.QUEUED_INTENT_TTL_MS + 1, 0,
            ),
        )
    }

    @Test
    fun manualTapLeaseParametersMatchSharedMechanism() {
        // Shared with the OnePlus fork (v1.2.0): hold 3s + release 7s
        // (10s cycle), long-lived 2.5s probe socket re-sending the
        // query, immediate next attempt, until intent confirm / TTL.
        assertEquals(3_000L, CoexistencePolicy.YIELD_WINDOW_HOLD_MS)
        assertEquals(7_000L, CoexistencePolicy.YIELD_WINDOW_MS)
        assertEquals(250L, CoexistencePolicy.FORCE_PROBE_MIN_PERIOD_MS)
        assertEquals(2_500L, CoexistencePolicy.FORCE_HANDSHAKE_TIMEOUT_MS)
        assertEquals(250L, CoexistencePolicy.PROBE_QUERY_REPEAT_MS)
        assertEquals(800L, CoexistencePolicy.RECLAIM_HANDSHAKE_TIMEOUT_MS)
        assertEquals(800L, CoexistencePolicy.FORCE_CONNECT_TIMEOUT_MS)
        assertEquals(
            CoexistencePolicy.QUEUED_INTENT_TTL_MS,
            CoexistencePolicy.FORCE_TAKEOVER_WINDOW_MS,
        )
        assertEquals(300_000L, CoexistencePolicy.MANUAL_OVERRIDE_MS)
        assertEquals(300_000L, CoexistencePolicy.PLAYBACK_SUPPRESSION_MS)
        assertEquals(600_000L, CoexistencePolicy.QUEUED_INTENT_TTL_MS)
        assertEquals(180_000L, CoexistencePolicy.IDLE_YIELD_AFTER_MS)
    }

    @Test
    fun yieldWindowDueAfterHoldButDeferredRightAfterTap() {
        val base = 1_000_000L
        assertFalse(CoexistencePolicy.yieldWindowDue(base + 2_999, base, base - 400_000))
        assertTrue(CoexistencePolicy.yieldWindowDue(base + 3_000, base, base - 400_000))
        // Window still opens during manual override, just not on top of
        // the tap's write/readback (4s manual defer).
        assertFalse(CoexistencePolicy.yieldWindowDue(base + 3_000, base, base + 1_000))
        assertTrue(CoexistencePolicy.yieldWindowDue(base + 5_000, base, base + 1_000))
    }

    @Test
    fun windowLossInferenceAndManualReclaim() {
        val now = 10_000_000L
        // No manual tap in 300s: peer manual takeover, suppress playback.
        assertTrue(CoexistencePolicy.inferPeerManualTakeover(now, now - 300_000, true))
        assertFalse(CoexistencePolicy.shouldForceReclaim(now, now - 300_000, true))
        // Recent tap, reclaim armed: force-reclaim, no suppression.
        assertTrue(CoexistencePolicy.shouldForceReclaim(now, now - 60_000, true))
        assertFalse(CoexistencePolicy.inferPeerManualTakeover(now, now - 60_000, true))
        // Recent tap but the one reclaim already spent: peer's later tap
        // wins, suppress instead of ping-ponging.
        assertFalse(CoexistencePolicy.shouldForceReclaim(now, now - 60_000, false))
        assertTrue(CoexistencePolicy.inferPeerManualTakeover(now, now - 60_000, false))
    }

    @Test
    fun forceAndSuppressionWindowsExpire() {
        assertTrue(CoexistencePolicy.forceTakeoverActive(999, 1_000))
        assertFalse(CoexistencePolicy.forceTakeoverActive(1_000, 1_000))
        assertTrue(CoexistencePolicy.playbackSuppressed(999, 1_000))
        assertFalse(CoexistencePolicy.playbackSuppressed(1_000, 1_000))
        assertTrue(CoexistencePolicy.manualOverrideActive(299_999, 0))
        assertFalse(CoexistencePolicy.manualOverrideActive(300_000, 0))
    }

    @Test
    fun suppressedNonOwnerParksUnlessTapOrIntent() {
        val now = 10_000_000L
        val suppressedUntil = now + 60_000
        // No intent, no force: park instead of stealing the holder window.
        assertTrue(
            CoexistencePolicy.shouldParkWhileSuppressed(
                now, suppressedUntil, forceTakeoverUntilMs = 0, hasPendingIntent = false,
            ),
        )
        // A local tap (force active) or a pending intent breaks the park:
        // manual operation is never blocked by playback suppression.
        assertFalse(
            CoexistencePolicy.shouldParkWhileSuppressed(
                now, suppressedUntil, now + 30_000, hasPendingIntent = false,
            ),
        )
        assertFalse(
            CoexistencePolicy.shouldParkWhileSuppressed(
                now, suppressedUntil, forceTakeoverUntilMs = 0, hasPendingIntent = true,
            ),
        )
        assertFalse(
            CoexistencePolicy.shouldParkWhileSuppressed(
                suppressedUntil, suppressedUntil, 0, hasPendingIntent = false,
            ),
        )
    }

    @Test
    fun pendingIntentKeepsForcingUntilTtlAndConfirmTimeout() {
        val now = 10_000_000L
        assertTrue(CoexistencePolicy.intentKeepsForcing(now, now - 1_000))
        assertFalse(CoexistencePolicy.intentKeepsForcing(now, null))
        assertFalse(
            CoexistencePolicy.intentKeepsForcing(
                now, now - CoexistencePolicy.QUEUED_INTENT_TTL_MS - 1,
            ),
        )
        // Dispatched + silent past the confirm timeout: presumed retaken.
        assertTrue(
            CoexistencePolicy.intentConfirmTimedOut(
                now, now - 2_500, now - 2_500,
            ),
        )
        // Frames still flowing, or not dispatched yet: no timeout.
        assertFalse(
            CoexistencePolicy.intentConfirmTimedOut(now, now - 5_000, now - 100),
        )
        assertFalse(CoexistencePolicy.intentConfirmTimedOut(now, 0, 0))
        assertEquals(300L, CoexistencePolicy.QUEUED_INTENT_SETTLE_MS)
    }

    @Test
    fun intentGraceLogGateAndProbeCadence() {
        val queuedAt = 1_000_000L
        val ttlEnd = queuedAt + CoexistencePolicy.QUEUED_INTENT_TTL_MS
        // Expired at TTL, but dispatchable through the takeover grace.
        assertTrue(CoexistencePolicy.queuedIntentExpired(ttlEnd + 1, queuedAt))
        assertFalse(CoexistencePolicy.queuedIntentExpiredBeyondGrace(ttlEnd + 1, queuedAt))
        assertFalse(
            CoexistencePolicy.queuedIntentExpiredBeyondGrace(
                ttlEnd + CoexistencePolicy.QUEUED_INTENT_TAKEOVER_GRACE_MS, queuedAt,
            ),
        )
        assertTrue(
            CoexistencePolicy.queuedIntentExpiredBeyondGrace(
                ttlEnd + CoexistencePolicy.QUEUED_INTENT_TAKEOVER_GRACE_MS + 1, queuedAt,
            ),
        )
        // First coexistence log must print (null last-logged), then rate-limit.
        assertTrue(CoexistencePolicy.shouldLogCoexistence(10_000, null, 30_000))
        assertFalse(CoexistencePolicy.shouldLogCoexistence(10_000, 9_000, 30_000))
        assertTrue(CoexistencePolicy.shouldLogCoexistence(40_000, 10_000, 30_000))
        // Next probe starts immediately after a normal (long-lived)
        // attempt; only instant failures hit the spin floor.
        assertEquals(150L, CoexistencePolicy.forceProbeWaitMs(1_000, 1_100))
        assertEquals(0L, CoexistencePolicy.forceProbeWaitMs(1_000, 1_250))
        assertEquals(0L, CoexistencePolicy.forceProbeWaitMs(1_000, 3_700))
    }

    @Test
    fun capabilityCacheRoundTrips() {
        val caps = EarbudCapabilities(
            battery = true, noiseControl = true, windNoiseControl = true,
            spatialAudio = true,
        )
        assertEquals(
            caps,
            DeviceEvidenceCache.decodeCapabilities(
                DeviceEvidenceCache.encodeCapabilities(caps),
            ),
        )
        assertNull(DeviceEvidenceCache.decodeCapabilities("1,0"))
        assertNull(DeviceEvidenceCache.decodeCapabilities("x,0,0,0,0,0,0"))
    }
}
