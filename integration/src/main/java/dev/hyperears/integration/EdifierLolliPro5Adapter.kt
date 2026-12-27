package dev.hyperears.integration

/**
 * Edifier Lolli Pro 5 (official catalog id 479).
 *
 * Catalog facts (Edifier Connect product catalog, via edifierpods-coloros):
 * protocol_version 2, encryption_method 0 (plaintext V2 frames), TWS,
 * SPP UUID EDF00000-EDFE-DFED-FEDF-EDFEDFEDFEDF.
 *
 * Unlike the family probe (aggregate 0xD0 battery, two guessed ANC dialects,
 * XOR payloads), this adapter:
 *  - speaks plaintext payloads, as the catalog declares;
 *  - reads component battery (left/right/case) from the 0xF2 device-state
 *    response, falling back to the aggregate 0xD0 value only until a
 *    component snapshot arrives;
 *  - resolves the ANC dialect dynamically from the group index the headset
 *    itself reports in the 0xCC response (see [EdifierAncGroups]), so
 *    noise-mode read/write use the model's real wire indices;
 *  - probes the 0x08 scene/game state and accepts the two-byte
 *    [sceneIndex][groupIndex] response form.
 *
 * Pending real-device verification: exact ANC group, case-battery semantics,
 * exact scene group, and which 0xD8 bits this firmware sets. EQ/LDAC only unlock
 * after the 0xD8 bitmap advertises them; spatial audio additionally works through
 * the identity-confirmed scene trio when 0xD8 does not arrive.
 */
class EdifierLolliPro5Adapter : EdifierGameModeAdapter() {
    /** Pending write confirmations by slot; see [PendingControl]. */
    private val pendingControls = mutableMapOf<String, PendingControl>()

    override val id: String = ID
    override val displayName: String get() = definition.displayName
    override val resolution: AdapterResolution = AdapterResolution.EXACT_MATCH

    // The Edifier SPP control channel serves one paired device at a time;
    // dual-connected to a second phone, whichever side holds it wins and the
    // other side's handshake goes unanswered (real-device log 2026-12-27).
    override val occupiedChannelCoexistence: Boolean = true

    // Never the FitClip game-mode card: before ANC confirmation there is no card
    // extension at all, and once noise control is confirmed the Lolli card (wind +
    // spatial toggles) is the only presentation. The previous game-feature fallback
    // could bind the game-mode presentation when the 0x08 reply landed before the
    // 0xCC confirmation, and the card then showed 游戏模式 instead of 空间音效.
    override val miLinkCardPresentationId: MiLinkCardPresentationId?
        get() = EdifierMiLinkPresentationIds.LOLLI_PRO_5.takeIf {
            effectiveCapabilities().noiseControl
        }

    override val wireConfig: EdifierWireConfig = EdifierWireConfig(
        batteryQueries = listOf(
            EdifierBatteryQuery.DEVICE_STATE,
            EdifierBatteryQuery.BATTERY,
        ),
        batteryProjection = EdifierBatteryProjection.TWS_AGGREGATE,
        ancDialects = listOf(EdifierAncDialects.EVO_PRO),
        gameModeQuery = true,
        plaintextPayloads = true,
        noiseModeReadback = true,
        dynamicAncDialect = true,
        sceneGameMode = true,
        advancedControls = true,
        // Edifier Connect shows the 音乐/游戏/空间音效 scene trio for this model, so
        // spatial audio is identity-confirmed and must not wait for the 0xD8 bitmap.
        sceneSpatialAudioFallback = true,
    )

    override fun controlPolicy(request: ControlRequest): ControlExecutionPolicy =
        super.controlPolicy(request).let { policy ->
            when (request) {
                // Pacing mirrors the EdifierPods-ColorOS reference session:
                // 150 ms between frames (its init-query pacing) and a 250 ms
                // post-SET readback. The previous 120 ms readback could land
                // while the headset was still applying the write / playing its
                // voice prompt, and frames sent that tightly are the ones this
                // firmware occasionally swallows (v0.4 real-device log).
                is StandardControlRequest.SetNoiseMode -> policy.copy(
                    confirmation = ControlConfirmationPolicy.PUBLISH_AFTER_WRITE_THEN_REFRESH,
                    readbackDelayMs = READBACK_DELAY_MS,
                    commandGapMs = COMMAND_GAP_MS,
                )
                is EdifierControlRequest.SetSpatialAudio,
                is EdifierControlRequest.SetGameMode,
                is EdifierControlRequest.SetEqPreset,
                -> policy.copy(
                    readbackDelayMs = READBACK_DELAY_MS,
                    commandGapMs = COMMAND_GAP_MS,
                )
                StandardControlRequest.Refresh -> policy.copy(commandGapMs = COMMAND_GAP_MS)
                else -> policy
            }
        }

    /**
     * One click must stick. A write is confirmed only when a readback report
     * matches it. Until then mismatched reports are held (no card bounce), and
     * each mismatch re-sends the write frame itself before the next readback:
     * the v0.4 log shows this firmware occasionally swallows a write outright
     * (OFF written, four readbacks over ~2.8 s still ANC), which re-querying
     * alone can never fix — the user had to tap a second time. Resends are
     * bounded with backoff; after the last one the authoritative report wins,
     * so a genuinely failed write still rolls back. A newer user request for
     * the same slot supersedes the pending one (its timer slot is replaced and
     * [encodeControlRetry] refuses the stale request).
     *
     * Covered writes: noise mode (incl. wind), scene spatial/game, EQ preset.
     * LDAC is excluded: switching reconnects the headset, so blind resends
     * could fight the reconnect.
     */
    override fun onFeatureReported(
        state: DeviceFeatureState,
        scope: AdapterEventScope,
    ): FeatureReportDecision {
        val pending = pendingControls.values.firstOrNull { it.matches(state) != null }
            ?: return FeatureReportDecision.ACCEPT
        val confirmed = pending.matches(state) == true
        if (confirmed || pending.attempts >= MODE_CONFIRMATION_DELAYS_MS.size) {
            EdifierProtocolDiagnostics.log(
                "edifier confirm slot=${pending.slot} request=${pending.request} " +
                    "reported=$state resends=${pending.attempts} " +
                    if (confirmed) "accepted=true" else "accepted=rollback",
            )
            pendingControls.remove(pending.slot)
            scope.cancelStateRequest(pending.slot)
            return FeatureReportDecision.ACCEPT
        }
        val delayMs = MODE_CONFIRMATION_DELAYS_MS[pending.attempts++]
        EdifierProtocolDiagnostics.log(
            "edifier confirm slot=${pending.slot} request=${pending.request} " +
                "reported=$state held=true resendInMs=$delayMs resend=${pending.attempts}",
        )
        scope.resendControl(pending.slot, pending.request, delayMs)
        return FeatureReportDecision.HOLD
    }

    override fun onControlWritten(
        request: ControlRequest,
        scope: AdapterEventScope,
    ) {
        val pending = PendingControl.forRequest(request) ?: return
        val superseded = pendingControls.put(pending.slot, pending)
        EdifierProtocolDiagnostics.log(
            "edifier write slot=${pending.slot} request=$request pending=true" +
                if (superseded != null && superseded.request != request) {
                    " superseded=${superseded.request}"
                } else {
                    ""
                },
        )
        // Watchdog query if neither the readback nor any report arrives (the
        // readback frame itself can be swallowed); a mismatch report replaces
        // this timer with a write resend on the same slot.
        scope.cancelStateRequest(pending.slot)
        scope.requestState(pending.queryFeatureId, INITIAL_MODE_QUERY_DELAY_MS, pending.slot)
    }

    /** A queued resend only fires while its request is still the pending one for its slot. */
    override fun encodeControlRetry(request: ControlRequest): AdapterControlResult {
        if (pendingControls.values.none { it.request == request }) {
            EdifierProtocolDiagnostics.log("edifier resend skipped superseded request=$request")
            return AdapterControlResult(accepted = false)
        }
        EdifierProtocolDiagnostics.log("edifier resend request=$request")
        return super.encodeControlRetry(request)
    }

    override fun onProtocolReset() {
        super.onProtocolReset()
        pendingControls.clear()
    }

    /**
     * One unconfirmed write. Spatial and game share the scene slot because both
     * write the same 0x09 scene index — a spatial tap must supersede a pending
     * game resend and vice versa — while each is confirmed by its own feature
     * report (a scene reply publishes both, and the irrelevant one is ignored).
     */
    private class PendingControl(
        val slot: String,
        val queryFeatureId: String,
        val request: ControlRequest,
    ) {
        var attempts: Int = 0

        /** True = confirmed, false = mismatched report, null = report is not about this write. */
        fun matches(state: DeviceFeatureState): Boolean? = when (val req = request) {
            is StandardControlRequest.SetNoiseMode ->
                (state as? NoiseModeFeatureState)?.let { it.mode == req.mode }
            is EdifierControlRequest.SetSpatialAudio ->
                (state as? EdifierSpatialAudioFeatureState)?.let { it.enabled == req.enabled }
            is EdifierControlRequest.SetGameMode ->
                (state as? EdifierGameModeFeatureState)?.let { it.enabled == req.enabled }
            is EdifierControlRequest.SetEqPreset ->
                // A null current index (0xD5 answered 0xFF) is no confirmation:
                // it counts as a mismatch so the write is resent, bounded.
                (state as? EdifierEqFeatureState)?.let { it.currentWireIndex == req.wireIndex }
            else -> null
        }

        companion object {
            private const val SCENE_SLOT = "edifier.scene"

            fun forRequest(request: ControlRequest): PendingControl? = when (request) {
                is StandardControlRequest.SetNoiseMode -> PendingControl(
                    NoiseModeFeatureState.FEATURE_ID, NoiseModeFeatureState.FEATURE_ID, request,
                )
                is EdifierControlRequest.SetSpatialAudio -> PendingControl(
                    SCENE_SLOT, EdifierSpatialAudioFeatureState.FEATURE_ID, request,
                )
                is EdifierControlRequest.SetGameMode -> PendingControl(
                    SCENE_SLOT, EdifierGameModeFeatureState.FEATURE_ID, request,
                )
                is EdifierControlRequest.SetEqPreset -> PendingControl(
                    EdifierEqFeatureState.FEATURE_ID, EdifierEqFeatureState.FEATURE_ID, request,
                )
                else -> null
            }
        }
    }

    override fun matches(identity: EarbudIdentity): Boolean = definition.matches(identity)

    companion object {
        const val ID = "edifier-lolli-pro-5"
        internal const val INITIAL_MODE_QUERY_DELAY_MS = 500L

        /** Bounded write-resend backoff after each mismatched readback (first resend early). */
        internal val MODE_CONFIRMATION_DELAYS_MS = longArrayOf(250L, 500L, 800L, 1_000L)

        /** Reference-session pacing: 250 ms post-SET readback, 150 ms frame gap. */
        internal const val READBACK_DELAY_MS = 250L
        internal const val COMMAND_GAP_MS = 150L

        private val MODEL_NAMES = setOf(
            "edifierlollipro5",
            "lollipro5",
            "漫步者lollipro5",
        )

        internal val definition = AdapterDefinition(
            ID, "Edifier Lolli Pro 5", AdapterResolution.EXACT_MATCH, ::EdifierLolliPro5Adapter,
        ) { identity ->
            identity.standardHeadset && !identity.nativeSystemEarbud &&
                identity.normalizedName in MODEL_NAMES
        }
    }
}
