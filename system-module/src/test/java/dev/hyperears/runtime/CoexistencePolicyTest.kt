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
