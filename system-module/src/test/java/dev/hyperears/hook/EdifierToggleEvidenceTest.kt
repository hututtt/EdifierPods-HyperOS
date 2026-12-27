package dev.hyperears.hook

import dev.hyperears.integration.DeviceLifecycle
import dev.hyperears.integration.EarbudAdapter
import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.EdifierControlRequest
import dev.hyperears.integration.EdifierFitBudsTurboAdapter
import dev.hyperears.integration.EdifierLolliPro5Adapter
import dev.hyperears.integration.EdifierSpatialAudioFeatureState
import dev.hyperears.integration.NoiseMode
import dev.hyperears.integration.PrivateTransportState
import dev.hyperears.integration.ProtocolHandshakeState
import dev.hyperears.integration.StandardControlRequest
import dev.hyperears.integration.SystemProfileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdifierToggleEvidenceTest {
    @Test
    fun windRemainsAvailableBeforeGameAndGameRemainsUsableOutsideAnc() {
        val adapter = EdifierFitBudsTurboAdapter()
        adapter.receive(reply(0xCC, 0x1B, 1))
        val windOnly = state(adapter)
        assertTrue(WindNoiseToggleSpec.render(windOnly).available)
        assertFalse(EdifierGameModeToggleSpec.render(windOnly).available)
        assertEquals(
            StandardControlRequest.SetNoiseMode(NoiseMode.WIND),
            WindNoiseToggleSpec.request(windOnly, true),
        )

        adapter.receive(reply(0x08, 0))
        adapter.receive(reply(0xCC, 0x1B, 5))
        val transparency = state(adapter)
        assertTrue(WindNoiseToggleSpec.render(transparency).available)
        assertFalse(WindNoiseToggleSpec.render(transparency).enabled)
        assertTrue(EdifierGameModeToggleSpec.render(transparency).enabled)
        assertEquals(EdifierControlRequest.SetGameMode(true), EdifierGameModeToggleSpec.request(transparency, true))

        adapter.resetProtocolSession()
        val cleared = state(adapter)
        assertFalse(WindNoiseToggleSpec.render(cleared).available)
        assertFalse(EdifierGameModeToggleSpec.render(cleared).available)
        assertNull(EdifierGameModeToggleSpec.request(cleared, true))
    }


    @Test
    fun lolliCardShowsWindAndSpatialTogglesWithoutCapabilityBitmap() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // ANC group 36 level 1 = ANC; no 0xD8, no scene reply yet.
        adapter.receive(reply(0xCC, 36, 1))
        val ancOnly = state(adapter)
        assertTrue(EdifierLolliWindNoiseToggleSpec.render(ancOnly).available)
        assertTrue(EdifierLolliWindNoiseToggleSpec.render(ancOnly).enabled)
        assertEquals(
            StandardControlRequest.SetNoiseMode(NoiseMode.WIND),
            EdifierLolliWindNoiseToggleSpec.request(ancOnly, true),
        )
        // Spatial label is present but disabled until the scene state exists.
        assertTrue(EdifierSpatialAudioToggleSpec.render(ancOnly).available)
        assertFalse(EdifierSpatialAudioToggleSpec.render(ancOnly).enabled)
        assertNull(EdifierSpatialAudioToggleSpec.request(ancOnly, true))

        // Scene reply with an unknown group still publishes spatial state (fallback trio).
        adapter.receive(reply(0x08, 0, 99))
        val withScene = state(adapter)
        assertTrue(EdifierSpatialAudioToggleSpec.render(withScene).available)
        assertTrue(EdifierSpatialAudioToggleSpec.render(withScene).enabled)
        assertFalse(EdifierSpatialAudioToggleSpec.render(withScene).checked)
        assertEquals(
            EdifierControlRequest.SetSpatialAudio(true),
            EdifierSpatialAudioToggleSpec.request(withScene, true),
        )
        adapter.receive(reply(0x08, 2, 99))
        assertTrue(EdifierSpatialAudioToggleSpec.render(state(adapter)).checked)
    }

    @Test
    fun lolliWindToggleAvailableEvenWhenWindCapabilityBitMissing() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        adapter.receive(reply(0xCC, 36, 1))
        val snapshot = adapter.snapshot().copy(
            capabilities = adapter.snapshot().capabilities.copy(windNoiseControl = false),
        )
        val degraded = EarbudState(
            adapter = snapshot,
            features = adapter.runtimeState().features,
            lifecycle = DeviceLifecycle(
                SystemProfileState.CONNECTED,
                PrivateTransportState.CONNECTED,
                ProtocolHandshakeState.CONFIRMED,
            ),
        )
        assertTrue(EdifierLolliWindNoiseToggleSpec.render(degraded).available)
        assertTrue(EdifierSpatialAudioToggleSpec.render(degraded).available)
        assertEquals(
            false,
            degraded.features.get<EdifierSpatialAudioFeatureState>()?.enabled ?: false,
        )
    }

    @Test
    fun lolliTogglesStayShownWhenStateSnapshotLags() {
        // Binding identity is decided by presentation selection; a lagging
        // snapshot (no adapter/capabilities republished yet) must not hide
        // one toggle and stretch the other across the row.
        val empty = EarbudState()
        assertTrue(EdifierLolliWindNoiseToggleSpec.render(empty).available)
        assertTrue(EdifierSpatialAudioToggleSpec.render(empty).available)
        assertFalse(EdifierLolliWindNoiseToggleSpec.render(empty).enabled)
        assertFalse(EdifierSpatialAudioToggleSpec.render(empty).enabled)
    }

    private fun state(adapter: EarbudAdapter) = EarbudState(
        adapter = adapter.snapshot(),
        features = adapter.runtimeState().features,
        lifecycle = DeviceLifecycle(
            SystemProfileState.CONNECTED, PrivateTransportState.CONNECTED, ProtocolHandshakeState.CONFIRMED,
        ),
    )

    private fun reply(command: Int, vararg payload: Int): ByteArray {
        val body = byteArrayOf(0xBB.toByte(), 0xEC.toByte(), command.toByte(), 0, payload.size.toByte()) +
            payload.map(Int::toByte).toByteArray()
        return body + body.sumOf { it.toInt() and 0xFF }.toByte()
    }
}
