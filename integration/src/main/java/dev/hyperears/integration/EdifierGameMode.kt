package dev.hyperears.integration

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Shared lifecycle for models that explicitly opt into BES game-mode telemetry. */
abstract class EdifierGameModeAdapter : EdifierEarbudAdapter() {
    final override val featureStateContract: DeviceFeatureStateContract =
        StandardDeviceFeatureStateContract.extending { _, state ->
            state is EdifierGameModeFeatureState ||
                state is EdifierEqFeatureState ||
                state is EdifierLdacFeatureState ||
                state is EdifierSpatialAudioFeatureState
        }

    final override val controlRequestContract: ControlRequestContract =
        StandardControlRequestContract.extending { adapter, request ->
            val features = adapter.runtimeState().features
            when (request) {
                is EdifierControlRequest.SetGameMode ->
                    features.get<EdifierGameModeFeatureState>() != null
                is EdifierControlRequest.SetEqPreset ->
                    features.get<EdifierEqFeatureState>()
                        ?.presets?.any { it.wireIndex == request.wireIndex && !it.isCustom } == true
                is EdifierControlRequest.SetLdacMode ->
                    features.get<EdifierLdacFeatureState>() != null &&
                        request.mode in LDAC_MODES
                is EdifierControlRequest.SetSpatialAudio ->
                    features.get<EdifierSpatialAudioFeatureState>() != null ||
                        // Lolli Pro 5 identity confirms the scene trio; the feature
                        // is published from the 0x08 reply, but a tap that lands
                        // before it must not be rejected for a missing feature.
                        adapter.id == EdifierLolliPro5Adapter.ID
                else -> false
            }
        }

    override fun controlPolicy(request: ControlRequest): ControlExecutionPolicy = when (request) {
        is EdifierControlRequest.SetGameMode,
        is EdifierControlRequest.SetEqPreset,
        is EdifierControlRequest.SetLdacMode,
        is EdifierControlRequest.SetSpatialAudio,
        ->
            ControlExecutionPolicy(confirmation = ControlConfirmationPolicy.DEVICE_REPORT)
        else -> super.controlPolicy(request)
    }

    override fun onProtocolReset() {
        super.onProtocolReset()
        removeFeatureState(EdifierGameModeFeatureState.FEATURE_ID)
        removeFeatureState(EdifierEqFeatureState.FEATURE_ID)
        removeFeatureState(EdifierLdacFeatureState.FEATURE_ID)
        removeFeatureState(EdifierSpatialAudioFeatureState.FEATURE_ID)
    }

    private companion object {
        val LDAC_MODES = setOf(
            EdifierLdacFeatureState.MODE_OFF,
            EdifierLdacFeatureState.MODE_96K,
            EdifierLdacFeatureState.MODE_48K,
        )
    }
}

/** Protocol-confirmed low-latency mode exposed only by compatible Edifier adapters. */
@Serializable
@SerialName("edifier.game_mode")
data class EdifierGameModeFeatureState(
    val enabled: Boolean,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "edifier.game_mode"
    }
}

/** Edifier-owned requests remain outside the common refresh and three-state control family. */
@Serializable
sealed interface EdifierControlRequest : ControlRequest {
    @Serializable
    @SerialName("edifier.set_game_mode")
    data class SetGameMode(
        val enabled: Boolean,
    ) : EdifierControlRequest

    /** EQ preset by wire index within the headset-reported EQ group (0xC4). */
    @Serializable
    @SerialName("edifier.set_eq_preset")
    data class SetEqPreset(
        val wireIndex: Int,
    ) : EdifierControlRequest

    /** Legacy LDAC mode: 0 = off, 1 = 96 kHz, 2 = 44.1/48 kHz (0x49). */
    @Serializable
    @SerialName("edifier.set_ldac_mode")
    data class SetLdacMode(
        val mode: Int,
    ) : EdifierControlRequest

    @Serializable
    @SerialName("edifier.set_spatial_audio")
    data class SetSpatialAudio(
        val enabled: Boolean,
    ) : EdifierControlRequest
}
