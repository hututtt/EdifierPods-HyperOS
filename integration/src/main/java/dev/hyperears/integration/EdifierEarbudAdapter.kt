package dev.hyperears.integration

import dev.hyperears.protocol.edifier.EdifierWireCodec

/**
 * Shared Edifier (BES/恒玄) headset behavior.
 *
 * Family detection is passive: the Bluetooth name is read from the already-connected system
 * device. The private channel then queries device capabilities and battery through Edifier's
 * proprietary SPP protocol.
 */
open class EdifierEarbudAdapter : StandardEarbudAdapter() {
    override val id: String = ID
    override val displayName: String get() = definition.displayName
    override val resolution: AdapterResolution = AdapterResolution.FAMILY_MATCH
    override val controlApps: List<ControlAppSpec> = listOf(
        ControlAppCatalog.edifierConnect,
        ControlAppCatalog.edifierConnex,
    )
    override val privateProtocolRequired: Boolean = true
    override val transportReadiness: TransportReadiness =
        TransportReadiness.PROTOCOL_HANDSHAKE
    override val miLinkCardPresentationId: MiLinkCardPresentationId?
        get() = EdifierMiLinkPresentationIds.FOUR_MODE.takeIf {
            effectiveCapabilities().windNoiseControl
        }
    protected open val wireConfig: EdifierWireConfig = EdifierWireConfig(
        batteryProjection = EdifierBatteryProjection.TWS_AGGREGATE,
    )
    override val transports: List<EarbudTransportSpec> = listOf(
        RfcommEndpointSpec.ServiceUuid(
            uuid = EDF_SPP_UUID,
            id = "edifier-spp-uuid",
        ),
        RfcommEndpointSpec.Channel(number = 1),
    )

    override fun matches(identity: EarbudIdentity): Boolean = definition.matches(identity)

    override fun createProtocolSession(): ProtocolSession =
        EdifierProtocolSession(wireConfig)

    companion object {
        const val ID = "edifier-family"
        const val EDF_SPP_UUID = "EDF00000-EDFE-DFED-FEDF-EDFEDFEDFEDF"

        private val EDIFIER_NAME_MARKERS = setOf(
            "edifier",
            "漫步者",
            "w860nb",
            "w820nb",
            "w830nb",
            "evopro",
            "花再",
        )

        internal val definition = AdapterDefinition(
            ID, "Edifier headset", AdapterResolution.FAMILY_MATCH, ::EdifierEarbudAdapter,
        ) { identity ->
            if (!identity.standardHeadset || identity.nativeSystemEarbud) return@AdapterDefinition false
            val name = identity.normalizedName
            val advertisedService = identity.serviceUuids.any {
                it.equals(EDF_SPP_UUID, ignoreCase = true)
            }
            advertisedService || EDIFIER_NAME_MARKERS.any(name::contains)
        }
    }
}

/**
 * Edifier over-ear headphones family.
 *
 * The W860NB PRO is a headphones form factor. Bluetooth device class or name markers
 * distinguish headphones from TWS earbuds.
 */
open class EdifierHeadphonesAdapter : EdifierEarbudAdapter() {
    override val id: String = ID
    override val displayName: String get() = definition.displayName
    override val formFactor: HeadsetFormFactor = HeadsetFormFactor.HEADPHONES
    override val wireConfig: EdifierWireConfig = EdifierWireConfig(
        batteryProjection = EdifierBatteryProjection.OVERALL,
    )

    override fun matches(identity: EarbudIdentity): Boolean = definition.matches(identity)

    companion object {
        const val ID = "edifier-headphones-family"

        // android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES
        const val BLUETOOTH_DEVICE_CLASS_HEADPHONES = 0x0418

        private val HEADPHONE_MARKERS = setOf(
            "w860nb",
            "w820nb",
            "w830nb",
            "stax",
        )

        internal val definition = AdapterDefinition(
            ID, "Edifier headphones", AdapterResolution.FAMILY_MATCH, ::EdifierHeadphonesAdapter,
        ) { identity ->
            EdifierEarbudAdapter.definition.matches(identity) && (
                identity.bluetoothDeviceClass == BLUETOOTH_DEVICE_CLASS_HEADPHONES ||
                    identity.normalizedName.let { name ->
                        HEADPHONE_MARKERS.any(name::contains)
                    }
            )
        }
    }
}

/**
 * Concrete model adapter for Edifier W860NB PRO.
 *
 * Selected by exact normalized Bluetooth name match. The private protocol queries
 * device capabilities (D8) and battery level after connection.
 */
class EdifierW860NBProAdapter : EdifierHeadphonesAdapter() {

    override val id: String = ID
    override val displayName: String get() = definition.displayName
    override val resolution: AdapterResolution = AdapterResolution.EXACT_MATCH
    override val wireConfig: EdifierWireConfig = EdifierWireConfig(
        batteryQueries = listOf(EdifierBatteryQuery.BATTERY),
        ancDialects = listOf(EdifierAncDialects.W860_NB_PRO),
        preferredAncIndex = EdifierAncDialects.W860_NB_PRO.index,
    )
    /**
     * The W860NB PRO plays a voice prompt for ~1.9 s after an ANC switch and ignores commands
     * during the prompt. The request policy keeps this pacing at the session boundary.
     */
    override fun controlPolicy(request: ControlRequest): ControlExecutionPolicy =
        super.controlPolicy(request).let { policy ->
            if (request is StandardControlRequest.SetNoiseMode) {
                policy.copy(
                    confirmation = ControlConfirmationPolicy.PUBLISH_AFTER_WRITE,
                    cooldownMs = 1_800L,
                )
            } else {
                policy
            }
        }

    override fun matches(identity: EarbudIdentity): Boolean = definition.matches(identity)

    companion object {
        const val ID = "edifier-w860nb-pro"

        internal val definition = AdapterDefinition(
            ID, "Edifier W860NB PRO", AdapterResolution.EXACT_MATCH, ::EdifierW860NBProAdapter,
        ) { identity ->
            EdifierHeadphonesAdapter.definition.matches(identity) &&
                identity.normalizedName == "edifierw860nbpro"
        }
    }
}

/**
 * Concrete model adapter for Edifier 花再 Evo Pro.
 *
 * Contributor captures confirm the shared BES framing, an independent ANC slot (`0x1B`), the
 * six-value noise-mode dialect, and component TWS battery telemetry delivered by command `0xF2`.
 */
class EdifierEvoProAdapter : EdifierEarbudAdapter() {
    override val id: String = ID
    override val displayName: String get() = definition.displayName
    override val resolution: AdapterResolution = AdapterResolution.EXACT_MATCH
    override val wireConfig: EdifierWireConfig = EdifierWireConfig(
        batteryQueries = listOf(EdifierBatteryQuery.DEVICE_STATE),
        batteryProjection = EdifierBatteryProjection.TWS_AGGREGATE,
        ancDialects = listOf(EdifierAncDialects.EVO_PRO),
        preferredAncIndex = EdifierAncDialects.EVO_PRO.index,
    )
    override fun controlPolicy(request: ControlRequest): ControlExecutionPolicy =
        super.controlPolicy(request).let { policy ->
            if (request is StandardControlRequest.SetNoiseMode) {
                policy.copy(confirmation = ControlConfirmationPolicy.PUBLISH_AFTER_WRITE)
            } else {
                policy
            }
        }

    override fun matches(identity: EarbudIdentity): Boolean = definition.matches(identity)

    companion object {
        const val ID = "edifier-evo-pro"

        internal val definition = AdapterDefinition(
            ID, "Edifier 花再 Evo Pro", AdapterResolution.EXACT_MATCH, ::EdifierEvoProAdapter,
        ) { identity ->
            EdifierEarbudAdapter.definition.matches(identity) &&
                "evopro" in identity.normalizedName
        }
    }
}

/**
 * Concrete model adapter for Edifier FitClip Ultra.
 *
 * FitClip Ultra is an open-ear clip TWS. Live on-device probing (RFCOMM to the shared Edifier
 * BES SPP service `EDF00000-...`) confirms:
 *
 *  - Battery is delivered by the TWS device-state command `0xF2` as independent left/right
 *    levels (the legacy aggregate battery command `0xD0` is not answered).
 *  - The device has no ANC: the `0xCC` ANC-state query is not answered and the headset drops
 *    the RFCOMM channel when probed. The adapter therefore disables ANC discovery entirely so
 *    the handshake never emits `0xCC`.
 */
class EdifierFitClipUltraAdapter : EdifierGameModeAdapter() {
    override val id: String = ID
    override val displayName: String get() = definition.displayName
    override val resolution: AdapterResolution = AdapterResolution.EXACT_MATCH
    override val miLinkCardPresentationId: MiLinkCardPresentationId?
        get() = EdifierMiLinkPresentationIds.GAME_MODE.takeIf {
            runtimeState().features.get<EdifierGameModeFeatureState>() != null
        }
    override val wireConfig: EdifierWireConfig = EdifierWireConfig(
        batteryQueries = listOf(EdifierBatteryQuery.DEVICE_STATE),
        batteryProjection = EdifierBatteryProjection.TWS_AGGREGATE,
        ancDialects = emptyList(),
        gameModeQuery = true,
    )

    override fun matches(identity: EarbudIdentity): Boolean = definition.matches(identity)

    companion object {
        const val ID = "edifier-fitclip-ultra"

        private val MODEL_NAMES = setOf(
            "edifierfitclipultra",
            "fitclipultra",
        )

        internal val definition = AdapterDefinition(
            ID, "Edifier FitClip Ultra", AdapterResolution.EXACT_MATCH, ::EdifierFitClipUltraAdapter,
        ) { identity ->
            if (!identity.standardHeadset || identity.nativeSystemEarbud) return@AdapterDefinition false
            identity.normalizedName in MODEL_NAMES
        }
    }
}

object EdifierMiLinkPresentationIds {
    val FOUR_MODE = MiLinkCardPresentationId("edifier-four-mode")
    val GAME_MODE = MiLinkCardPresentationId("edifier-fitclip-game")

    /** Native ANC with independently confirmed wind and game options. */
    val FITBUDS_TURBO = MiLinkCardPresentationId("edifier-fitbuds-turbo")

    /** Lolli Pro 5: native ANC + wind + spatial-audio toggle (game stays in-module). */
    val LOLLI_PRO_5 = MiLinkCardPresentationId("edifier-lolli-pro-5")
}

enum class EdifierBatteryQuery(val commandIndex: Int) {
    BATTERY(EdifierWireCodec.CMD_BATTERY_QUERY),
    DEVICE_STATE(EdifierWireCodec.CMD_DEVICE_STATE_QUERY),
}

enum class EdifierBatteryProjection {
    /** Headphones and other single-pack devices expose one authoritative battery value. */
    OVERALL,

    /** Legacy TWS aggregate values are mirrored only when the wire response is aggregate. */
    TWS_AGGREGATE,
}

data class EdifierAncDialect(
    val index: Int,
    val readValues: Map<Int, NoiseMode>,
    val writeValues: Map<NoiseMode, Int>,
) {
    val supportedModes: Set<NoiseMode> = writeValues.keys

    init {
        require(index in 0..0xFF)
        require(writeValues.isNotEmpty())
        require(writeValues.keys.all(readValues.values::contains))
    }
}

object EdifierAncDialects {
    val W860_NB_PRO = EdifierAncDialect(
        index = EdifierWireCodec.ANC_INDEX,
        readValues = mapOf(
            1 to NoiseMode.ANC,
            2 to NoiseMode.ANC,
            3 to NoiseMode.WIND,
            4 to NoiseMode.TRANSPARENCY,
            5 to NoiseMode.OFF,
        ),
        writeValues = mapOf(
            NoiseMode.ANC to 1,
            NoiseMode.WIND to 3,
            NoiseMode.TRANSPARENCY to 4,
            NoiseMode.OFF to 5,
        ),
    )

    val EVO_PRO = EdifierAncDialect(
        index = 0x1B,
        readValues = mapOf(
            1 to NoiseMode.ANC,
            2 to NoiseMode.ANC,
            3 to NoiseMode.ANC,
            4 to NoiseMode.WIND,
            5 to NoiseMode.TRANSPARENCY,
            6 to NoiseMode.OFF,
        ),
        writeValues = mapOf(
            NoiseMode.ANC to 1,
            NoiseMode.WIND to 4,
            NoiseMode.TRANSPARENCY to 5,
            NoiseMode.OFF to 6,
        ),
    )
}

/** Wire facts known before a session starts; family candidates probe each known dialect. */
data class EdifierWireConfig(
    val batteryQueries: List<EdifierBatteryQuery> = listOf(
        EdifierBatteryQuery.BATTERY,
    ),
    val batteryProjection: EdifierBatteryProjection = EdifierBatteryProjection.OVERALL,
    val ancDialects: List<EdifierAncDialect> = listOf(
        EdifierAncDialects.W860_NB_PRO,
        EdifierAncDialects.EVO_PRO,
    ),
    val preferredAncIndex: Int? = null,
    val gameModeQuery: Boolean = false,
    /** PR #62 confirms plaintext responses and writes for FitBuds Turbo; other models use XOR. */
    val plaintextPayloads: Boolean = false,
    /** One read-only mode query after a write, for models whose response is not a full state. */
    val noiseModeReadback: Boolean = false,
    /**
     * Resolve the ANC dialect from the group index in the headset's own 0xCC response
     * (see EdifierAncGroups) when it is not one of [ancDialects].
     */
    val dynamicAncDialect: Boolean = false,
    /** Accept the two-byte [sceneIndex][groupIndex] form of the 0x08 game/scene state. */
    val sceneGameMode: Boolean = false,
    /**
     * Capability-gated EQ preset / LDAC / spatial-audio controls. The 0xD8 bitmap
     * decides which queries are sent; nothing is probed speculatively.
     */
    val advancedControls: Boolean = false,
    /**
     * Identity-confirmed music/game/spatial scene trio (Lolli Pro 5, per the Edifier
     * Connect scene page): spatial audio is published from every 0x08 scene reply and
     * written through 0x09 even when the 0xD8 bitmap never arrives or its scene group
     * does not match the table (fallback indices music=0, game=1, spatial=2). The
     * dedicated 0x6C/0x6D channel still wins when 0xD8 advertises it.
     */
    val sceneSpatialAudioFallback: Boolean = false,
) {
    init {
        require(batteryQueries.isNotEmpty())
        require(ancDialects.map(EdifierAncDialect::index).distinct().size == ancDialects.size)
        require(preferredAncIndex == null || ancDialects.any { it.index == preferredAncIndex })
    }

    fun dialect(index: Int): EdifierAncDialect? = ancDialects.firstOrNull { it.index == index }
}

/**
 * Edifier private protocol state machine.
 *
 * Uses the BES/恒玄 SPP framing to query battery, ANC state, and device capabilities.
 * Frame format: [0xBB/0xCC][APP_CODE][CMD][LEN_H][LEN_L][PAYLOAD...][CRC8]
 */
private class EdifierProtocolSession(
    private val configuration: EdifierWireConfig,
) : ProtocolSession {
    private val decoder = EdifierWireCodec.Decoder()
    private var handshakePublished = false
    private var activeAncDialect: EdifierAncDialect? =
        configuration.preferredAncIndex?.let(configuration::dialect)
    private var componentBatterySeen = false
    private var advancedCapabilities: EdifierAdvancedCapabilities? = null
    private var sceneGroupIndex: Int? = null
    private var sceneIndex: Int? = null
    private val immediateCommands = ArrayDeque<ByteArray>()

    // 0xD8 bookkeeping: how many times it was sent, how many automatic retries were
    // queued, and how many non-0xD8 frames arrived since the last send. A missing or
    // empty 0xD8 reply is retried a bounded number of times instead of silently
    // leaving EQ/LDAC/spatial locked for the whole session.
    private var capabilityQueryAttempts = 0
    private var capabilityRetries = 0
    private var framesSinceCapabilityQuery = 0
    private var eqQuerySent = false
    /** Last real EQ preset index; a 0xD5 reply of 0xFF means "no current value". */
    private var lastKnownEqWireIndex: Int? = null
    private var ldacQuerySent = false
    private var spatialQuerySent = false
    private var sceneLogCount = 0
    private var lastLoggedAncGroup: Int? = null

    /**
     * True once a 0xD8 reply long enough to cover the EQ/LDAC/spatial bytes (13/18/20)
     * has been parsed. A shorter reply is still used for what it carries, but does not
     * stop the bounded retry / refresh re-send: it may be a truncated bitmap.
     */
    private fun capabilitiesComplete(): Boolean =
        (advancedCapabilities?.payloadSize ?: 0) >= CAPABILITY_BITMAP_MIN_COMPLETE_SIZE

    /**
     * Scene wire indices for spatial on/off. A matched scene group wins; for
     * identity-confirmed trio models an unknown or unmatched group falls back to the
     * music=0 / spatial=2 order shared by scene groups 3/6/9/10/12.
     */
    private fun spatialSceneIndices(): Pair<Int, Int>? {
        val group = sceneGroupIndex
        val spatial = group?.let(EdifierSceneGroups::spatialItem)
        if (group != null && spatial != null) {
            return spatial.wireIndex to (EdifierSceneGroups.musicItem(group)?.wireIndex ?: 0)
        }
        return if (configuration.sceneSpatialAudioFallback) {
            FALLBACK_SPATIAL_SCENE_INDEX to FALLBACK_MUSIC_SCENE_INDEX
        } else {
            null
        }
    }

    private fun logDiagnostic(message: String) {
        if (configuration.advancedControls) EdifierProtocolDiagnostics.log(message)
    }

    /** Records one 0xD8 send (initial, refresh or retry) for the diagnostic trace. */
    private fun noteCapabilityQuerySent(reason: String) {
        capabilityQueryAttempts++
        framesSinceCapabilityQuery = 0
        logDiagnostic(
            "edifier d8 tx attempt=$capabilityQueryAttempts reason=$reason " +
                "capsLoaded=${capabilitiesComplete()}",
        )
    }

    /**
     * Queues a bounded 0xD8 retry once enough other frames have arrived to show the
     * headset is answering everything except 0xD8. Called for every non-0xD8 frame.
     */
    private fun maybeRetryCapabilityQuery() {
        if (!configuration.advancedControls || capabilitiesComplete()) return
        if (capabilityQueryAttempts == 0) return
        framesSinceCapabilityQuery++
        if (framesSinceCapabilityQuery < CAPABILITY_RETRY_AFTER_FRAMES) return
        if (capabilityRetries >= MAX_CAPABILITY_RETRIES) return
        capabilityRetries++
        immediateCommands.addLast(EdifierWireCodec.queryFunction)
        noteCapabilityQuerySent("retry-$capabilityRetries")
    }

    /** True when this device requires the XOR 0xA5 obfuscation on responses and set commands. */
    private val encryptPayloads: Boolean get() = !configuration.plaintextPayloads

    override fun initialReadCommands(): List<ByteArray> = buildList {
        // Capability bitmap first, mirroring EdifierSession.scheduleInitialQueries in
        // the reference: gated follow-ups can then be queued as soon as it answers,
        // and a headset that only answers the first queries still reports 0xD8.
        add(EdifierWireCodec.queryFunction)
        noteCapabilityQuerySent("initial")
        addAll(configuration.batteryQueries.map { batteryQueryPacket(it) })
        if (configuration.ancDialects.isNotEmpty()) {
            add(EdifierWireCodec.queryAnc)
        }
        if (configuration.gameModeQuery) {
            add(EdifierWireCodec.queryGameState)
        }
    }

    override fun coexistenceProbeCommands(): List<ByteArray> =
        // Single ANC-state query: its reply resolves the dynamic dialect
        // and publishes the handshake, and it is cheap enough to repeat
        // every 250ms inside a probe attempt. Only the coexistence
        // model (advancedControls) probes this way.
        if (configuration.advancedControls && configuration.ancDialects.isNotEmpty()) {
            listOf(EdifierWireCodec.queryAnc)
        } else {
            emptyList()
        }

    override fun encode(request: ControlRequest): List<ByteArray> = when {
        request === StandardControlRequest.Refresh -> buildList {
            if (configuration.advancedControls && !capabilitiesComplete()) {
                add(EdifierWireCodec.queryFunction)
                noteCapabilityQuerySent("refresh")
            }
            addAll(configuration.batteryQueries.map { batteryQueryPacket(it) })
            if (configuration.ancDialects.isNotEmpty()) {
                add(EdifierWireCodec.queryAnc)
            }
            if (configuration.gameModeQuery) {
                add(EdifierWireCodec.queryGameState)
            }
            advancedCapabilities?.let { caps ->
                if (caps.supportsEq) add(EdifierWireCodec.queryEq)
                if (caps.supportsLdac) add(EdifierWireCodec.queryLdac)
                if (caps.supportsSpatialAudio) add(EdifierWireCodec.querySpatialAudio)
            }
        }
        request is StandardControlRequest.SetNoiseMode -> {
            val dialect = activeAncDialect
            val ancValue = dialect?.writeValues?.get(request.mode)
            if (ancValue != null) {
                listOf(
                    EdifierWireCodec.setAnc(
                        ancValue = ancValue,
                        ancIndex = dialect.index,
                        encrypt = encryptPayloads,
                    ),
                )
            } else {
                emptyList()
            }
        }
        request is EdifierControlRequest.SetGameMode -> {
            // Scene-group models: target the group's game item (or first
            // non-game item when disabling), mirroring the reference
            // setGameMode; otherwise the plain 0/1 game byte.
            val items = sceneGroupIndex?.let(EdifierSceneGroups::items).orEmpty()
            val target = if (request.enabled) {
                items.firstOrNull { it.isGameMode }?.wireIndex
            } else {
                items.firstOrNull { !it.isGameMode }?.wireIndex
            }
            if (target != null) {
                listOf(EdifierWireCodec.setScene(target, encrypt = encryptPayloads))
            } else {
                listOf(EdifierWireCodec.setGameMode(request.enabled, encrypt = encryptPayloads))
            }
        }
        request is EdifierControlRequest.SetEqPreset ->
            if (advancedCapabilities?.supportsEq == true) {
                listOf(EdifierWireCodec.setEqPreset(request.wireIndex, encrypt = encryptPayloads))
            } else {
                emptyList()
            }
        request is EdifierControlRequest.SetLdacMode ->
            if (advancedCapabilities?.supportsLdac == true) {
                listOf(EdifierWireCodec.setLdacMode(request.mode, encrypt = encryptPayloads))
            } else {
                emptyList()
            }
        request is EdifierControlRequest.SetSpatialAudio -> when {
            // Dedicated channel first (capability bit), scene fallback second,
            // exactly as EdifierSession.setSpatialAudio in the reference.
            advancedCapabilities?.supportsSpatialAudio == true ->
                listOf(EdifierWireCodec.setSpatialAudio(request.enabled, encrypt = encryptPayloads))
            spatialSceneIndices() != null -> {
                val (spatialIndex, musicIndex) = spatialSceneIndices()!!
                val target = if (request.enabled) spatialIndex else musicIndex
                listOf(EdifierWireCodec.setScene(target, encrypt = encryptPayloads))
            }
            else -> emptyList()
        }

        else -> emptyList()
    }

    override fun readback(request: ControlRequest): List<ByteArray> = when {
        // The W860NB PRO executes ANC writes immediately and reports state via the write
        // acknowledgement. Skip the extra readback round-trip to reduce perceived latency.
        request === StandardControlRequest.Refresh -> emptyList()
        request is StandardControlRequest.SetNoiseMode ->
            listOf(EdifierWireCodec.queryAnc).takeIf { configuration.noiseModeReadback }.orEmpty()
        request is EdifierControlRequest.SetGameMode -> listOf(EdifierWireCodec.queryGameState)
        request is EdifierControlRequest.SetEqPreset -> listOf(EdifierWireCodec.queryEq)
        request is EdifierControlRequest.SetLdacMode -> listOf(EdifierWireCodec.queryLdac)
        request is EdifierControlRequest.SetSpatialAudio ->
            if (advancedCapabilities?.supportsSpatialAudio == true) {
                listOf(EdifierWireCodec.querySpatialAudio)
            } else {
                listOf(EdifierWireCodec.queryGameState)
            }
        else -> emptyList()
    }

    override fun query(request: TelemetryQuery): List<ByteArray> = when (request) {
        TelemetryQuery.RefreshAll -> encode(StandardControlRequest.Refresh)
        is TelemetryQuery.RefreshFeature -> when (request.featureId) {
            NoiseModeFeatureState.FEATURE_ID ->
                listOf(EdifierWireCodec.queryAnc).takeIf {
                    configuration.ancDialects.isNotEmpty()
                }.orEmpty()
            EdifierGameModeFeatureState.FEATURE_ID ->
                listOf(EdifierWireCodec.queryGameState).takeIf {
                    configuration.gameModeQuery
                }.orEmpty()
            EdifierEqFeatureState.FEATURE_ID ->
                listOf(EdifierWireCodec.queryEq).takeIf {
                    advancedCapabilities?.supportsEq == true
                }.orEmpty()
            EdifierLdacFeatureState.FEATURE_ID ->
                listOf(EdifierWireCodec.queryLdac).takeIf {
                    advancedCapabilities?.supportsLdac == true
                }.orEmpty()
            EdifierSpatialAudioFeatureState.FEATURE_ID -> when {
                advancedCapabilities?.supportsSpatialAudio == true ->
                    listOf(EdifierWireCodec.querySpatialAudio)
                spatialSceneIndices() != null -> listOf(EdifierWireCodec.queryGameState)
                else -> emptyList()
            }
            else -> emptyList()
        }
    }

    override fun drainImmediateCommands(): List<ByteArray> =
        immediateCommands.toList().also { immediateCommands.clear() }

    override fun offer(bytes: ByteArray): List<ProtocolEvent> = buildList {
        decoder.offer(bytes).forEach { frame ->
            if (frame.commandIndex != EdifierWireCodec.CMD_FUNCTION_QUERY) {
                maybeRetryCapabilityQuery()
            }
            val acceptsBatteryCommand = configuration.batteryQueries.any {
                it.commandIndex == frame.commandIndex
            }
            EdifierWireCodec.parseBatteryState(frame, encrypted = encryptPayloads)
                ?.takeIf { acceptsBatteryCommand }
                ?.let { battery ->
                    if (battery is EdifierWireCodec.BatteryState.TwsComponents) {
                        componentBatterySeen = true
                    } else if (componentBatterySeen) {
                        // A component snapshot outranks the aggregate value; do not let a
                        // late 0xD0 reply flatten left/right/case back into one number.
                        return@forEach
                    }
                    add(ProtocolEvent.CapabilitiesIdentified(battery = true))
                    add(
                        ProtocolEvent.FeatureStateChanged(
                            BatteryFeatureState(battery.toDomainBattery()),
                        ),
                    )
                    publishHandshakeIfNeeded()
                    return@forEach
                }

            EdifierWireCodec.parseAncState(frame, encrypted = encryptPayloads)?.let { anc ->
                val dialect = configuration.dialect(anc.mode)
                    ?: if (configuration.dynamicAncDialect) {
                        EdifierAncGroups.dialect(anc.mode)
                    } else {
                        null
                    }
                    ?: return@let
                activeAncDialect = dialect
                val mode = anc.level?.let(dialect.readValues::get)
                // With a dynamic dialect, the reported group index resolving in the
                // table is itself the capability evidence: confirm the supported
                // modes even when the current level byte is not in the table,
                // otherwise noiseControl/wind stay unconfirmed (and the card
                // presentation never switches) despite ANC working. Preconfigured
                // dialects still require a mappable level, so a garbage report
                // cannot unlock controls.
                if (mode != null || configuration.dynamicAncDialect) {
                    add(
                        ProtocolEvent.CapabilitiesIdentified(
                            battery = false,
                            noiseModes = dialect.supportedModes,
                        ),
                    )
                }
                if (mode != null) {
                    add(ProtocolEvent.FeatureStateChanged(NoiseModeFeatureState(mode)))
                }
                if (lastLoggedAncGroup != anc.mode) {
                    lastLoggedAncGroup = anc.mode
                    logDiagnostic(
                        "edifier anc rx group=${anc.mode} level=${anc.level} mode=$mode " +
                            "modes=${dialect.supportedModes} " +
                            "wind=${NoiseMode.WIND in dialect.supportedModes}",
                    )
                }
                publishHandshakeIfNeeded()
                return@forEach
            }

            // Function query response (D8) — confirms device capabilities
            if (
                frame.commandIndex == EdifierWireCodec.CMD_FUNCTION_QUERY &&
                EdifierWireCodec.isProtocolResponse(frame)
            ) {
                // This proves the BES command family only. It does not itself prove that a
                // battery or ANC command is implemented by this particular headset.
                if (configuration.advancedControls) {
                    val previous = advancedCapabilities
                    // A longer later reply may refine a short first one; identical or
                    // shorter repeats do not re-run the gated queries.
                    if (previous == null || frame.payload.size > previous.payloadSize) {
                        val parsed = if (encryptPayloads) {
                            EdifierAdvancedCapabilities.parse(
                                EdifierWireCodec.xorEncrypt(
                                    frame.payload,
                                    EdifierWireCodec.RESPONSE_XOR_KEY,
                                ),
                            )?.let {
                                EdifierAdvancedCapabilities.ParseResult(it, true, "xor-configured")
                            }
                        } else {
                            EdifierAdvancedCapabilities.parseAuto(frame.payload)
                        }
                        if (parsed == null) {
                            logDiagnostic(
                                "edifier d8 rx cmd=D8 len=${frame.payload.size} " +
                                    "hex=${frame.payload.hexPrefix()} parsed=none " +
                                    "attempts=$capabilityQueryAttempts retries=$capabilityRetries",
                            )
                            // Empty/unparseable reply: arm the bounded retry so the
                            // next frame re-sends 0xD8 instead of giving up silently.
                            framesSinceCapabilityQuery = CAPABILITY_RETRY_AFTER_FRAMES - 1
                            maybeRetryCapabilityQuery()
                        } else {
                            val caps = parsed.capabilities
                            advancedCapabilities = caps
                            logDiagnostic(
                                "edifier d8 rx cmd=D8 len=${frame.payload.size} " +
                                    "hex=${frame.payload.hexPrefix()} " +
                                    "decoded=${if (parsed.xorDecoded) "xor-a5" else "plain"} " +
                                    "reason=${parsed.reason} eqGroup=${caps.eqGroupIndex} " +
                                    "eq=${caps.supportsEq} ldac=${caps.supportsLdac} " +
                                    "spatial=${caps.supportsSpatialAudio} " +
                                    "scene=${caps.supportsScene} wind=${caps.supportsWindNoise} " +
                                    "ncGroup=${caps.ncGroupIndex} " +
                                    "attempts=$capabilityQueryAttempts",
                            )
                            // Capability-gated follow-up queries, mirroring
                            // EdifierSession.scheduleCapabilityGatedQueries in the
                            // EdifierPods-ColorOS reference. Each is queued once.
                            if (caps.supportsEq && !eqQuerySent) {
                                eqQuerySent = true
                                immediateCommands.addLast(EdifierWireCodec.queryEq)
                            }
                            if (caps.supportsLdac && !ldacQuerySent) {
                                ldacQuerySent = true
                                immediateCommands.addLast(EdifierWireCodec.queryLdac)
                            }
                            if (caps.supportsSpatialAudio && !spatialQuerySent) {
                                spatialQuerySent = true
                                immediateCommands.addLast(EdifierWireCodec.querySpatialAudio)
                            } else if (!caps.supportsSpatialAudio && sceneIndex != null) {
                                // Scene already reported before capabilities: publish
                                // spatial state from it without a dedicated query.
                                spatialSceneIndices()?.let { (spatialIndex, _) ->
                                    add(
                                        ProtocolEvent.FeatureStateChanged(
                                            EdifierSpatialAudioFeatureState(
                                                enabled = sceneIndex == spatialIndex,
                                            ),
                                        ),
                                    )
                                }
                            }
                        }
                    } else {
                        logDiagnostic(
                            "edifier d8 rx cmd=D8 len=${frame.payload.size} " +
                                "hex=${frame.payload.hexPrefix()} parsed=duplicate-ignored",
                        )
                    }
                }
                publishHandshakeIfNeeded()
                return@forEach
            }

            // Advanced control state (EQ 0xD5 / LDAC 0x48 / spatial 0x6C and set ACKs).
            // Only published for capabilities the headset itself advertised in 0xD8.
            if (configuration.advancedControls) {
                val caps = advancedCapabilities
                val value = EdifierWireCodec.parseAdvancedState(frame, encrypted = encryptPayloads)
                if (caps != null && value != null) {
                    when (frame.commandIndex) {
                        EdifierWireCodec.CMD_EQ_QUERY, EdifierWireCodec.CMD_EQ_SET -> {
                            if (caps.supportsEq) {
                                // 0xFF is "no current preset" (seen on Lolli Pro 5:
                                // group 56, current 人声=2, then a 0xD5 reply of FF).
                                // It must not overwrite a known index or surface as
                                // preset 255; unknown stays null (nothing selected).
                                val currentWireIndex = if (value == EQ_NO_CURRENT_INDEX) {
                                    logDiagnostic(
                                        "edifier eq rx value=FF ignored " +
                                            "known=$lastKnownEqWireIndex",
                                    )
                                    lastKnownEqWireIndex
                                } else {
                                    lastKnownEqWireIndex = value
                                    value
                                }
                                add(
                                    ProtocolEvent.FeatureStateChanged(
                                        EdifierEqFeatureState(
                                            groupIndex = caps.eqGroupIndex,
                                            currentWireIndex = currentWireIndex,
                                            presets = EdifierEqGroups.presets(caps.eqGroupIndex).map {
                                                EdifierEqPreset(it.wireIndex, it.labelZh, it.isCustom)
                                            },
                                        ),
                                    ),
                                )
                                publishHandshakeIfNeeded()
                                return@forEach
                            }
                        }
                        EdifierWireCodec.CMD_LDAC_QUERY, EdifierWireCodec.CMD_LDAC_SET -> {
                            if (caps.supportsLdac && value in 0..2) {
                                add(
                                    ProtocolEvent.FeatureStateChanged(
                                        EdifierLdacFeatureState(mode = value),
                                    ),
                                )
                                publishHandshakeIfNeeded()
                                return@forEach
                            }
                        }
                        EdifierWireCodec.CMD_SPATIAL_AUDIO_QUERY,
                        EdifierWireCodec.CMD_SPATIAL_AUDIO_SET,
                        -> {
                            if (caps.supportsSpatialAudio && value in 0..1) {
                                add(
                                    ProtocolEvent.FeatureStateChanged(
                                        EdifierSpatialAudioFeatureState(enabled = value == 1),
                                    ),
                                )
                                publishHandshakeIfNeeded()
                                return@forEach
                            }
                        }
                    }
                }
            }

            // Scene/game state from 0x08 query or 0x09 set response. With a
            // reported scene group, game/spatial truth comes from the group
            // table; without one, the legacy 0/1 game byte applies.
            if (configuration.gameModeQuery) {
                val scene = if (configuration.sceneGameMode) {
                    EdifierWireCodec.parseSceneState(frame, encrypted = encryptPayloads)
                } else {
                    EdifierWireCodec.parseGameModeState(frame, encrypted = encryptPayloads)
                        ?.let { EdifierWireCodec.SceneState(if (it) 1 else 0, null) }
                }
                if (scene != null) {
                    sceneIndex = scene.sceneIndex
                    scene.groupIndex?.takeIf { it > 0 }?.let { sceneGroupIndex = it }
                    val group = sceneGroupIndex
                    val item = group?.let { EdifierSceneGroups.item(it, scene.sceneIndex) }
                    val gameEnabled = item?.isGameMode ?: (scene.sceneIndex == 1)
                    if (item != null || scene.sceneIndex in 0..1 ||
                        (configuration.sceneSpatialAudioFallback && scene.sceneIndex in 0..2)
                    ) {
                        add(
                            ProtocolEvent.FeatureStateChanged(
                                EdifierGameModeFeatureState(gameEnabled),
                            ),
                        )
                    }
                    // Spatial audio from the scene reply is the default path for
                    // trio models: it must not wait for 0xD8. The dedicated 0x6C
                    // channel, when 0xD8 advertises it, remains authoritative.
                    val spatialIndices = spatialSceneIndices()
                    var spatialEnabled: Boolean? = null
                    if (configuration.advancedControls &&
                        advancedCapabilities?.supportsSpatialAudio != true &&
                        spatialIndices != null
                    ) {
                        spatialEnabled = scene.sceneIndex == spatialIndices.first
                        add(
                            ProtocolEvent.FeatureStateChanged(
                                EdifierSpatialAudioFeatureState(enabled = spatialEnabled),
                            ),
                        )
                    }
                    if (sceneLogCount < MAX_SCENE_LOGS) {
                        sceneLogCount++
                        val source = when {
                            group != null && EdifierSceneGroups.spatialItem(group) != null ->
                                "group-table"
                            configuration.sceneSpatialAudioFallback -> "fallback-trio"
                            else -> "none"
                        }
                        logDiagnostic(
                            "edifier scene rx cmd=%02X len=${frame.payload.size} ".format(
                                frame.commandIndex,
                            ) +
                                "sceneIndex=${scene.sceneIndex} groupIndex=${scene.groupIndex} " +
                                "resolvedGroup=$group item=${item?.enumType} " +
                                "game=$gameEnabled spatial=$spatialEnabled " +
                                "spatialIndex=${spatialIndices?.first} " +
                                "musicIndex=${spatialIndices?.second} source=$source " +
                                "capsLoaded=${capabilitiesComplete()}",
                        )
                    }
                    publishHandshakeIfNeeded()
                    return@forEach
                }
            }

            add(
                ProtocolEvent.UnknownFrame(
                    version = 0,
                    vendor = 0,
                    command = frame.commandIndex,
                    payloadSize = frame.payload.size,
                ),
            )
        }
    }

    override fun reset() {
        decoder.reset()
        handshakePublished = false
        componentBatterySeen = false
        advancedCapabilities = null
        sceneGroupIndex = null
        sceneIndex = null
        capabilityQueryAttempts = 0
        capabilityRetries = 0
        framesSinceCapabilityQuery = 0
        eqQuerySent = false
        lastKnownEqWireIndex = null
        ldacQuerySent = false
        spatialQuerySent = false
        sceneLogCount = 0
        lastLoggedAncGroup = null
        immediateCommands.clear()
        activeAncDialect = configuration.preferredAncIndex?.let(configuration::dialect)
    }

    private fun MutableList<ProtocolEvent>.publishHandshakeIfNeeded() {
        if (handshakePublished) return
        handshakePublished = true
        add(ProtocolEvent.HandshakeAccepted)
    }

    private fun EdifierWireCodec.BatteryState.toDomainBattery(): EarbudBattery = when (this) {
        is EdifierWireCodec.BatteryState.Aggregate -> when (configuration.batteryProjection) {
            EdifierBatteryProjection.OVERALL -> EarbudBattery(
                overall = BatteryReading(percent, charging = false),
            )
            EdifierBatteryProjection.TWS_AGGREGATE -> EarbudBattery.fromAggregate(percent)
        }

        is EdifierWireCodec.BatteryState.TwsComponents -> EarbudBattery(
            left = BatteryReading(leftPercent, charging = false),
            right = BatteryReading(rightPercent, charging = false),
            case = BatteryReading(casePercent, charging = caseCharging),
        )
    }

    private companion object {
        /** Automatic 0xD8 retries per session, on top of initial + refresh sends. */
        const val MAX_CAPABILITY_RETRIES = 3

        /** Non-0xD8 frames that must arrive before a missing 0xD8 reply is retried. */
        const val CAPABILITY_RETRY_AFTER_FRAMES = 3

        const val MAX_SCENE_LOGS = 12

        /** 0xD5 current-preset sentinel for "no current value". */
        const val EQ_NO_CURRENT_INDEX = 0xFF

        /** Bytes needed to cover eqGroup (13), LDAC (18) and spatial (20). */
        const val CAPABILITY_BITMAP_MIN_COMPLETE_SIZE = 21

        /** Fallback trio indices (music/game/spatial), as in scene groups 3/6/9/10/12. */
        const val FALLBACK_MUSIC_SCENE_INDEX = 0
        const val FALLBACK_SPATIAL_SCENE_INDEX = 2

        fun ByteArray.hexPrefix(limit: Int = 32): String =
            take(limit).joinToString("") { "%02X".format(it.toInt() and 0xFF) } +
                if (size > limit) ".." else ""

        fun batteryQueryPacket(query: EdifierBatteryQuery): ByteArray =
            when (query) {
                EdifierBatteryQuery.BATTERY -> EdifierWireCodec.queryBattery
                EdifierBatteryQuery.DEVICE_STATE -> EdifierWireCodec.queryDeviceState
            }
    }
}
