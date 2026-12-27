package dev.hyperears.integration

import dev.hyperears.protocol.edifier.EdifierWireCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdifierLolliPro5AdapterTest {
    @Test
    fun exactNamesSelectTheModelWithoutClaimingAdjacentProducts() {
        listOf("EDIFIER Lolli Pro 5", "Lolli Pro 5", "漫步者 Lolli Pro 5").forEach { name ->
            assertEquals(EdifierLolliPro5Adapter.ID, EarbudAdapterRegistry.resolve(identity(name))?.id)
        }
        val adapter = EdifierLolliPro5Adapter()
        listOf("Lolli Pro 3", "Lolli Pro 5S", "EDIFIER Lolli Pro").forEach { name ->
            assertFalse(adapter.matches(identity(name)))
        }
    }

    @Test
    fun plaintextComponentBatteryAndDynamicAncGroupUnlockControls() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()

        // 0xF2 plaintext: left 90, right 80, case 70 not charging.
        adapter.receive(reply(0xF2, 3, 90, 80, 70, 2, 0x11))
        assertEquals(90, adapter.runtimeState().battery.left.percent)
        assertEquals(80, adapter.runtimeState().battery.right.percent)
        assertEquals(70, adapter.runtimeState().battery.case.percent)

        // A late aggregate 0xD0 reply must not flatten the component snapshot.
        adapter.receive(reply(0xD0, 55))
        assertEquals(90, adapter.runtimeState().battery.left.percent)
        assertEquals(80, adapter.runtimeState().battery.right.percent)

        // ANC group 36 (not a preconfigured dialect): 1=ANC 2=ANC 3=ambient 4=wind 5=off.
        adapter.receive(reply(0xCC, 36, 5))
        assertEquals(NoiseMode.entries.toSet(), adapter.snapshot().supportedNoiseModes)
        assertEquals(NoiseMode.OFF, adapter.runtimeState().noiseMode)

        val anc = adapter.executeControl(StandardControlRequest.SetNoiseMode(NoiseMode.ANC))
        assertTrue(anc.accepted)
        assertArrayEquals(
            EdifierWireCodec.packet(0xC1, byteArrayOf(36, 1)),
            anc.commands.single(),
        )
        adapter.receive(reply(0xCC, 36, 1))
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)

        val wind = adapter.executeControl(StandardControlRequest.SetNoiseMode(NoiseMode.WIND))
        assertArrayEquals(
            EdifierWireCodec.packet(0xC1, byteArrayOf(36, 4)),
            wind.commands.single(),
        )
    }

    @Test
    fun sceneGameModeAcceptsTwoByteResponse() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        assertFalse(adapter.supportsControl(EdifierControlRequest.SetGameMode(true)))
        // [sceneIndex=1][groupIndex=2] -> game on.
        adapter.receive(reply(0x08, 1, 2))
        assertTrue(adapter.supportsControl(EdifierControlRequest.SetGameMode(false)))
        assertEquals(true, adapter.runtimeState().features.get<EdifierGameModeFeatureState>()?.enabled)
        adapter.receive(reply(0x08, 0, 2))
        assertEquals(false, adapter.runtimeState().features.get<EdifierGameModeFeatureState>()?.enabled)
    }

    @Test
    fun unknownAncGroupDoesNotUnlockNoiseControl() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        adapter.receive(reply(0xCC, 99, 1))
        assertFalse(adapter.snapshot().capabilities.noiseControl)
        assertNull(adapter.snapshot().presentationId)
    }

    @Test
    fun capabilityBitmapGatesAdvancedControls() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // EQ/LDAC stay locked before the headset advertises capabilities; spatial
        // audio is identity-confirmed via the scene trio and already accepted.
        assertFalse(adapter.supportsControl(EdifierControlRequest.SetEqPreset(1)))
        assertFalse(adapter.supportsControl(EdifierControlRequest.SetLdacMode(1)))
        assertTrue(adapter.supportsControl(EdifierControlRequest.SetSpatialAudio(true)))

        // 0xD8 bitmap: eqGroupIndex=1 (byte 13), LDAC (byte 18 bit 2),
        // spatial audio (byte 20 bit 0).
        val bitmap = IntArray(32)
        bitmap[13] = 1
        bitmap[18] = 1 shl 2
        bitmap[20] = 1
        val result = adapter.receive(reply(0xD8, *bitmap))
        // Gated follow-up queries are queued exactly once.
        assertEquals(
            listOf(0xD5, 0x48, 0x6C),
            result.commands.map { it[2].toInt() and 0xFF },
        )

        adapter.receive(reply(0xD5, 2))
        val eq = adapter.runtimeState().features.get<EdifierEqFeatureState>()
        assertEquals(1, eq?.groupIndex)
        assertEquals(2, eq?.currentWireIndex)
        assertEquals(listOf("经典", "流行", "古典", "摇滚"), eq?.presets?.map { it.labelZh })

        val setEq = adapter.executeControl(EdifierControlRequest.SetEqPreset(3))
        assertTrue(setEq.accepted)
        assertArrayEquals(EdifierWireCodec.packet(0xC4, byteArrayOf(3)), setEq.commands.single())
        assertArrayEquals(EdifierWireCodec.queryEq, setEq.readback.single())
        adapter.receive(reply(0xD5, 3))
        assertEquals(3, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.currentWireIndex)

        adapter.receive(reply(0x48, 2))
        assertEquals(2, adapter.runtimeState().features.get<EdifierLdacFeatureState>()?.mode)
        val setLdac = adapter.executeControl(EdifierControlRequest.SetLdacMode(1))
        assertArrayEquals(EdifierWireCodec.packet(0x49, byteArrayOf(1)), setLdac.commands.single())
        assertArrayEquals(EdifierWireCodec.queryLdac, setLdac.readback.single())
        assertFalse(adapter.supportsControl(EdifierControlRequest.SetLdacMode(3)))

        adapter.receive(reply(0x6C, 1))
        assertEquals(true, adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled)
        val setSpatial = adapter.executeControl(EdifierControlRequest.SetSpatialAudio(false))
        assertArrayEquals(EdifierWireCodec.packet(0x6D, byteArrayOf(0)), setSpatial.commands.single())
    }

    @Test
    fun unadvertisedAdvancedControlsStayLocked() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Bitmap with no EQ group, no LDAC, no spatial audio.
        val result = adapter.receive(reply(0xD8, *IntArray(32)))
        assertTrue(result.commands.isEmpty())
        // Even if state frames arrive, they are not published or unlockable.
        adapter.receive(reply(0xD5, 1))
        adapter.receive(reply(0x48, 1))
        adapter.receive(reply(0x6C, 1))
        assertNull(adapter.runtimeState().features.get<EdifierEqFeatureState>())
        assertNull(adapter.runtimeState().features.get<EdifierLdacFeatureState>())
        assertNull(adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>())
        assertFalse(adapter.supportsControl(EdifierControlRequest.SetEqPreset(1)))
    }

    @Test
    fun advancedRequestsSurviveTransportRoundTrip() {
        listOf(
            EdifierControlRequest.SetEqPreset(2),
            EdifierControlRequest.SetLdacMode(1),
            EdifierControlRequest.SetSpatialAudio(true),
        ).forEach { request ->
            assertEquals(request, ControlRequestTransport.decode(ControlRequestTransport.encode(request)))
        }
        val snapshot = DeviceFeatureSnapshot(
            listOf(
                EdifierEqFeatureState(1, 2, listOf(EdifierEqPreset(2, "古典"))),
                EdifierLdacFeatureState(2),
                EdifierSpatialAudioFeatureState(true),
            ),
        )
        assertEquals(snapshot, FeatureStateTransport.decode(FeatureStateTransport.encode(snapshot)))
    }

    @Test
    fun spatialAudioFallsBackToSceneGroup() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Scene group 9: 0=音乐 1=游戏 2=空间音频. Current scene = music.
        adapter.receive(reply(0x08, 0, 9))
        assertEquals(
            false,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        assertTrue(adapter.supportsControl(EdifierControlRequest.SetSpatialAudio(true)))
        val on = adapter.executeControl(EdifierControlRequest.SetSpatialAudio(true))
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(2)), on.commands.single())
        assertArrayEquals(EdifierWireCodec.queryGameState, on.readback.single())
        adapter.receive(reply(0x08, 2, 9))
        assertEquals(
            true,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        assertEquals(false, adapter.runtimeState().features.get<EdifierGameModeFeatureState>()?.enabled)
        val off = adapter.executeControl(EdifierControlRequest.SetSpatialAudio(false))
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(0)), off.commands.single())
        // Game mode targets the group's game item, not a bare 1.
        val game = adapter.executeControl(EdifierControlRequest.SetGameMode(true))
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(1)), game.commands.single())
    }


    @Test
    fun initialQueriesSendCapabilityBitmapFirst() {
        val adapter = EdifierLolliPro5Adapter()
        val commands = adapter.beginHandshake().commands
        assertEquals(
            listOf(0xD8, 0xF2, 0xD0, 0xCC, 0x08),
            commands.map { it[2].toInt() and 0xFF },
        )
    }

    @Test
    fun shortCapabilityBitmapStillUnlocksEqAndRefreshResends() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // 14-byte bitmap: only up to eqGroupIndex (byte 13) = 31.
        val bitmap = IntArray(14)
        bitmap[13] = 31
        val result = adapter.receive(reply(0xD8, *bitmap))
        assertEquals(listOf(0xD5), result.commands.map { it[2].toInt() and 0xFF })
        adapter.receive(reply(0xD5, 2))
        assertEquals(31, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.groupIndex)
        // Incomplete bitmap: Refresh re-sends 0xD8 first so LDAC/spatial can still load.
        val refresh = adapter.executeControl(StandardControlRequest.Refresh)
        assertEquals(0xD8, refresh.commands.first()[2].toInt() and 0xFF)
        // A full-length reply completes it; Refresh then stops sending 0xD8.
        val full = IntArray(32)
        full[13] = 31
        adapter.receive(reply(0xD8, *full))
        val refreshAfter = adapter.executeControl(StandardControlRequest.Refresh)
        assertFalse(refreshAfter.commands.any { (it[2].toInt() and 0xFF) == 0xD8 })
    }

    @Test
    fun xorEncodedCapabilityBitmapIsDecodedByPlausibility() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        val bitmap = IntArray(32)
        bitmap[13] = 31
        bitmap[18] = 1 shl 2
        bitmap[20] = 1
        val xorBitmap = bitmap.map { it xor 0xA5 }.toIntArray()
        val result = adapter.receive(reply(0xD8, *xorBitmap))
        assertEquals(
            listOf(0xD5, 0x48, 0x6C),
            result.commands.map { it[2].toInt() and 0xFF },
        )
        adapter.receive(reply(0xD5, 2))
        assertEquals(31, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.groupIndex)
    }

    @Test
    fun xorEncodedBitmapWithoutEqStillDecodes() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // No EQ group, LDAC only; XOR-encoded zeroes make the plaintext reading
        // implausible (eqGroup would be 0xA5), so the XOR reading wins.
        val bitmap = IntArray(32)
        bitmap[18] = 1 shl 2
        val xorBitmap = bitmap.map { it xor 0xA5 }.toIntArray()
        val result = adapter.receive(reply(0xD8, *xorBitmap))
        assertEquals(listOf(0x48), result.commands.map { it[2].toInt() and 0xFF })
    }

    @Test
    fun missingCapabilityReplyIsRetriedBoundedAndRefreshResends() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Headset answers battery/ANC/scene but never 0xD8.
        var retryCount = 0
        fun countRetries(commands: List<ByteArray>) {
            retryCount += commands.count { (it[2].toInt() and 0xFF) == 0xD8 }
        }
        countRetries(adapter.receive(reply(0xF2, 3, 90, 80, 70, 2, 0x11)).commands)
        countRetries(adapter.receive(reply(0xCC, 36, 5)).commands)
        countRetries(adapter.receive(reply(0x08, 0, 9)).commands)
        assertEquals(1, retryCount)
        // More frames keep retrying, but only up to the session cap.
        repeat(30) {
            countRetries(adapter.receive(reply(0xF2, 3, 90, 80, 70, 2, 0x11)).commands)
        }
        assertEquals(3, retryCount)
        // Refresh always re-sends 0xD8 while capabilities are unloaded.
        val refresh = adapter.executeControl(StandardControlRequest.Refresh)
        assertEquals(0xD8, refresh.commands.first()[2].toInt() and 0xFF)
    }

    @Test
    fun emptyCapabilityReplyArmsRetry() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        val result = adapter.receive(reply(0xD8))
        assertEquals(listOf(0xD8), result.commands.map { it[2].toInt() and 0xFF })
    }

    @Test
    fun spatialAudioSceneFallbackWithoutCapabilityBitmapOrKnownGroup() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Unknown scene group 99, current scene = music. No 0xD8 ever arrives.
        adapter.receive(reply(0x08, 0, 99))
        assertEquals(
            false,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        assertTrue(adapter.supportsControl(EdifierControlRequest.SetSpatialAudio(true)))
        val on = adapter.executeControl(EdifierControlRequest.SetSpatialAudio(true))
        assertTrue(on.accepted)
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(2)), on.commands.single())
        assertArrayEquals(EdifierWireCodec.queryGameState, on.readback.single())
        adapter.receive(reply(0x08, 2, 99))
        assertEquals(
            true,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        assertEquals(false, adapter.runtimeState().features.get<EdifierGameModeFeatureState>()?.enabled)
        val off = adapter.executeControl(EdifierControlRequest.SetSpatialAudio(false))
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(0)), off.commands.single())
        // A known group without a spatial item (2 = music/game/theater) also falls back.
        adapter.receive(reply(0x08, 2, 2))
        assertEquals(
            true,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        // Single-byte scene reply: 2 = spatial in the fallback trio.
        adapter.receive(reply(0x08, 0))
        assertEquals(
            false,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        adapter.receive(reply(0x08, 2))
        assertEquals(
            true,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
    }

    @Test
    fun spatialAudioRequestAcceptedBeforeFirstSceneReply() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        assertTrue(adapter.supportsControl(EdifierControlRequest.SetSpatialAudio(true)))
        val on = adapter.executeControl(EdifierControlRequest.SetSpatialAudio(true))
        assertTrue(on.accepted)
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(2)), on.commands.single())
    }

    @Test
    fun presentationNeverFallsBackToGameModeCard() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Scene/game evidence before ANC confirmation: no card extension yet,
        // and specifically not the FitClip game-mode presentation.
        adapter.receive(reply(0x08, 1, 9))
        assertNull(adapter.snapshot().presentationId)
        adapter.receive(reply(0xCC, 36, 5))
        assertEquals(
            EdifierMiLinkPresentationIds.LOLLI_PRO_5,
            adapter.snapshot().presentationId,
        )
        assertTrue(adapter.snapshot().capabilities.windNoiseControl)
    }

    @Test
    fun ancDialectResolutionConfirmsModesEvenWhenLevelUnmapped() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        adapter.receive(reply(0xCC, 36, 99))
        assertTrue(adapter.snapshot().capabilities.noiseControl)
        assertTrue(adapter.snapshot().capabilities.windNoiseControl)
        assertEquals(
            EdifierMiLinkPresentationIds.LOLLI_PRO_5,
            adapter.snapshot().presentationId,
        )
        assertNull(adapter.runtimeState().noiseMode)
    }

    @Test
    fun staleAncReadbackEchoDoesNotBounceSelection() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Group 36: 1=ANC 3=transparency 5=off. Start in transparency.
        adapter.receive(reply(0xCC, 36, 3))
        assertEquals(NoiseMode.TRANSPARENCY, adapter.runtimeState().noiseMode)

        val write = adapter.executeControl(StandardControlRequest.SetNoiseMode(NoiseMode.ANC))
        assertTrue(write.accepted)
        // Optimistic publish: one click already shows ANC.
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)
        adapter.controlWritten(StandardControlRequest.SetNoiseMode(NoiseMode.ANC))

        // Immediate readback answers the pre-write mode: held, no bounce.
        adapter.receive(reply(0xCC, 36, 3))
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)
        adapter.receive(reply(0xCC, 36, 3))
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)

        // Headset applies it; matching report confirms and clears pending.
        adapter.receive(reply(0xCC, 36, 1))
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)

        // After confirmation, later authoritative changes are accepted again.
        adapter.receive(reply(0xCC, 36, 5))
        assertEquals(NoiseMode.OFF, adapter.runtimeState().noiseMode)
    }

    @Test
    fun failedAncWriteRollsBackAfterBoundedConfirmationAttempts() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        adapter.receive(reply(0xCC, 36, 3))
        adapter.executeControl(StandardControlRequest.SetNoiseMode(NoiseMode.ANC))
        adapter.controlWritten(StandardControlRequest.SetNoiseMode(NoiseMode.ANC))
        // Headset never applies it: stale reports are held only bounded times,
        // then the authoritative mode wins instead of a permanent false state.
        repeat(EdifierLolliPro5Adapter.MODE_CONFIRMATION_DELAYS_MS.size + 1) {
            adapter.receive(reply(0xCC, 36, 3))
        }
        assertEquals(NoiseMode.TRANSPARENCY, adapter.runtimeState().noiseMode)
    }

    @Test
    fun swallowedAncWriteIsResentAndThenConfirmed() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Group 36: 1=ANC 3=transparency 5=off. Start in transparency.
        adapter.receive(reply(0xCC, 36, 3))
        val request = StandardControlRequest.SetNoiseMode(NoiseMode.ANC)
        adapter.executeControl(request)
        val armed = adapter.controlWritten(request)
        assertEquals(
            listOf(
                AdapterEffect.CancelStateRequest(NoiseModeFeatureState.FEATURE_ID),
                AdapterEffect.RequestState(
                    NoiseModeFeatureState.FEATURE_ID,
                    EdifierLolliPro5Adapter.INITIAL_MODE_QUERY_DELAY_MS,
                ),
            ),
            armed,
        )
        // Readback still transparency: the write frame was swallowed. The
        // pending confirmation must resend the write itself, not just re-query.
        val held = adapter.receive(reply(0xCC, 36, 3))
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)
        assertEquals(
            listOf(
                AdapterEffect.ResendControl(
                    NoiseModeFeatureState.FEATURE_ID,
                    request,
                    EdifierLolliPro5Adapter.MODE_CONFIRMATION_DELAYS_MS[0],
                ),
            ),
            held.effects,
        )
        // Runtime fires the resend: same C1 frame plus CC readback.
        val retry = adapter.encodeControlRetry(request)
        assertTrue(retry.accepted)
        assertArrayEquals(EdifierWireCodec.packet(0xC1, byteArrayOf(36, 1)), retry.commands.single())
        assertArrayEquals(EdifierWireCodec.queryAnc, retry.readback.single())
        // This time the headset applies it; confirmation clears the pending slot.
        val confirmed = adapter.receive(reply(0xCC, 36, 1))
        assertEquals(NoiseMode.ANC, adapter.runtimeState().noiseMode)
        assertEquals(
            listOf(AdapterEffect.CancelStateRequest(NoiseModeFeatureState.FEATURE_ID)),
            confirmed.effects,
        )
        assertFalse(adapter.encodeControlRetry(request).accepted)
    }

    @Test
    fun rapidClickSupersedesPendingAncResend() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        adapter.receive(reply(0xCC, 36, 3))
        val anc = StandardControlRequest.SetNoiseMode(NoiseMode.ANC)
        adapter.executeControl(anc)
        adapter.controlWritten(anc)
        adapter.receive(reply(0xCC, 36, 3)) // mismatch: ANC resend queued
        // User immediately taps OFF instead; the ANC resend must never fire.
        val off = StandardControlRequest.SetNoiseMode(NoiseMode.OFF)
        adapter.executeControl(off)
        adapter.controlWritten(off)
        assertFalse(adapter.encodeControlRetry(anc).accepted)
        val retry = adapter.encodeControlRetry(off)
        assertTrue(retry.accepted)
        assertArrayEquals(EdifierWireCodec.packet(0xC1, byteArrayOf(36, 5)), retry.commands.single())
        // A late ANC report is held against OFF, then OFF confirms.
        adapter.receive(reply(0xCC, 36, 1))
        assertEquals(NoiseMode.OFF, adapter.runtimeState().noiseMode)
        adapter.receive(reply(0xCC, 36, 5))
        assertEquals(NoiseMode.OFF, adapter.runtimeState().noiseMode)
        assertFalse(adapter.encodeControlRetry(off).accepted)
    }

    @Test
    fun swallowedSpatialAndEqWritesAreResentAndConfirmed() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        // Scene group 6 (real device): 0=music 2=spatial. Start in music.
        adapter.receive(reply(0x08, 0, 6))
        val spatial = EdifierControlRequest.SetSpatialAudio(true)
        adapter.executeControl(spatial)
        adapter.controlWritten(spatial)
        // Readback still music: held, spatial write resent on the scene slot.
        val heldScene = adapter.receive(reply(0x08, 0, 6))
        assertEquals(
            false,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        val sceneResend = heldScene.effects.filterIsInstance<AdapterEffect.ResendControl>().single()
        assertEquals(spatial, sceneResend.request)
        val sceneRetry = adapter.encodeControlRetry(spatial)
        assertArrayEquals(EdifierWireCodec.packet(0x09, byteArrayOf(2)), sceneRetry.commands.single())
        assertArrayEquals(EdifierWireCodec.queryGameState, sceneRetry.readback.single())
        adapter.receive(reply(0x08, 2, 6))
        assertEquals(
            true,
            adapter.runtimeState().features.get<EdifierSpatialAudioFeatureState>()?.enabled,
        )
        assertFalse(adapter.encodeControlRetry(spatial).accepted)

        // EQ group 56: 0=纯正 1=动感 2=人声 3=重低音. Current 人声.
        val bitmap = IntArray(27)
        bitmap[13] = 56
        adapter.receive(reply(0xD8, *bitmap))
        adapter.receive(reply(0xD5, 2))
        assertEquals(2, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.currentWireIndex)
        val eq = EdifierControlRequest.SetEqPreset(3)
        adapter.executeControl(eq)
        adapter.controlWritten(eq)
        // Readback still 人声: held (no false selection), EQ write resent.
        val heldEq = adapter.receive(reply(0xD5, 2))
        assertEquals(2, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.currentWireIndex)
        assertEquals(
            eq,
            heldEq.effects.filterIsInstance<AdapterEffect.ResendControl>().single().request,
        )
        val eqRetry = adapter.encodeControlRetry(eq)
        assertArrayEquals(EdifierWireCodec.packet(0xC4, byteArrayOf(3)), eqRetry.commands.single())
        assertArrayEquals(EdifierWireCodec.queryEq, eqRetry.readback.single())
        adapter.receive(reply(0xD5, 3))
        assertEquals(3, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.currentWireIndex)
        assertFalse(adapter.encodeControlRetry(eq).accepted)
    }

    @Test
    fun eqNoCurrentReplyDoesNotOverwriteKnownPreset() {
        val adapter = EdifierLolliPro5Adapter()
        adapter.beginHandshake()
        val bitmap = IntArray(27)
        bitmap[13] = 56
        adapter.receive(reply(0xD8, *bitmap))
        adapter.receive(reply(0xD5, 2))
        assertEquals(2, adapter.runtimeState().features.get<EdifierEqFeatureState>()?.currentWireIndex)
        // 0xFF = no current value: known 人声 survives, never shown as 255.
        adapter.receive(reply(0xD5, 0xFF))
        val eq = adapter.runtimeState().features.get<EdifierEqFeatureState>()
        assertEquals(2, eq?.currentWireIndex)
        assertEquals(listOf("纯正", "动感", "人声", "重低音", "发烧友"), eq?.presets?.map { it.labelZh })

        // With no known value, FF stays unknown (null, nothing selected).
        val fresh = EdifierLolliPro5Adapter()
        fresh.beginHandshake()
        fresh.receive(reply(0xD8, *bitmap))
        fresh.receive(reply(0xD5, 0xFF))
        val freshEq = fresh.runtimeState().features.get<EdifierEqFeatureState>()
        assertNull(freshEq?.currentWireIndex)
        assertEquals(5, freshEq?.presets?.size)
    }

    @Test
    fun lolliControlPacingMatchesReferenceSession() {
        val adapter = EdifierLolliPro5Adapter()
        listOf(
            StandardControlRequest.SetNoiseMode(NoiseMode.WIND),
            EdifierControlRequest.SetSpatialAudio(true),
            EdifierControlRequest.SetGameMode(true),
            EdifierControlRequest.SetEqPreset(2),
        ).forEach { request ->
            val policy = adapter.controlPolicy(request)
            assertEquals(250L, policy.readbackDelayMs)
            assertEquals(150L, policy.commandGapMs)
        }
    }

    private fun identity(name: String) = EarbudIdentity(deviceName = name, standardHeadset = true)

    private fun reply(command: Int, vararg payload: Int): ByteArray {
        val body = byteArrayOf(0xBB.toByte(), 0xEC.toByte(), command.toByte(), 0, payload.size.toByte()) +
            payload.map(Int::toByte).toByteArray()
        return body + body.sumOf { it.toInt() and 0xFF }.toByte()
    }
}
