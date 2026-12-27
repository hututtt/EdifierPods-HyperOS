package dev.hyperears.integration

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * Advanced Edifier controls (EQ preset / LDAC / spatial audio), aligned with the
 * EdifierPods-ColorOS reference implementation (Panda35064/edifierpods-coloros,
 * GPL-3.0), whose opcodes come from Edifier Connect v8.5.8:
 *
 *  - Capability bitmap 0xD8: byte 13 = eqGroupIndex (>0 means EQ presets exist),
 *    byte 18 bit 2 = LDAC, byte 20 bit 0 = spatial audio (isSupportSoundSpace).
 *  - EQ: query 0xD5 -> [presetWireIndex]; set 0xC4 [presetWireIndex].
 *    Preset names come from [EdifierEqGroups] for the reported eqGroupIndex.
 *  - LDAC (legacy channel): query 0x48 -> [mode]; set 0x49 [mode],
 *    0 = off, 1 = 96 kHz, 2 = 44.1/48 kHz. Switching reconnects the headset.
 *  - Spatial audio: query 0x6C -> [0/1]; set 0x6D [0/1].
 *
 * EQ and LDAC are capability-gated: a feature state is only published after the
 * headset's own 0xD8 bitmap advertises it AND the matching query is answered, so a
 * model that does not support them never receives their set commands. Spatial audio
 * prefers the dedicated 0x6C/0x6D channel when the bitmap advertises it, but models
 * whose identity already confirms a music/game/spatial scene trio (Lolli Pro 5) also
 * publish it from the 0x08 scene reply, so the control does not depend on 0xD8
 * arriving. Which bits the Lolli Pro 5 actually sets is pending real-device
 * verification; the 0xD8 trace in the diagnostic log is there to settle it.
 */

@Serializable
data class EdifierEqPreset(
    val wireIndex: Int,
    val labelZh: String,
    val isCustom: Boolean = false,
)

@Serializable
@SerialName("edifier.eq")
data class EdifierEqFeatureState(
    val groupIndex: Int,
    val currentWireIndex: Int?,
    val presets: List<EdifierEqPreset>,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "edifier.eq"
    }
}

@Serializable
@SerialName("edifier.ldac")
data class EdifierLdacFeatureState(
    /** 0 = off, 1 = 96 kHz, 2 = 44.1/48 kHz (legacy 0x48/0x49 channel). */
    val mode: Int,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "edifier.ldac"
        const val MODE_OFF = 0
        const val MODE_96K = 1
        const val MODE_48K = 2
    }
}

@Serializable
@SerialName("edifier.spatial_audio")
data class EdifierSpatialAudioFeatureState(
    val enabled: Boolean,
) : DeviceFeatureState {
    @Transient
    override val featureId: String = FEATURE_ID

    companion object {
        const val FEATURE_ID = "edifier.spatial_audio"
    }
}

/**
 * Bounded diagnostic sink for the Edifier advanced-control protocol path.
 *
 * The integration layer stays Android-free; the runtime installs a sink that forwards to
 * ModuleLog (tag HyperEars/Edifier). Lines are emitted only for 0xD8 sends/replies, scene
 * replies and ANC-group resolution, each capped per session by the caller, so enabling
 * diagnostic logging yields a short, locatable trace instead of a frame dump.
 */
object EdifierProtocolDiagnostics {
    @Volatile
    var sink: ((String) -> Unit)? = null

    fun log(message: String) {
        sink?.invoke(message)
    }
}

/** Capability facts decoded from the 0xD8 bitmap; only the advanced-control bits. */
internal data class EdifierAdvancedCapabilities(
    val eqGroupIndex: Int,
    val supportsLdac: Boolean,
    val supportsSpatialAudio: Boolean,
    /** Byte 17 bit 6: scene modes (0x08/0x09) exist. Diagnostic/context only. */
    val supportsScene: Boolean = false,
    /** Byte 18 bit 4: dedicated wind-noise support bit. Diagnostic/context only. */
    val supportsWindNoise: Boolean = false,
    /** Byte 0 low nibble: ANC group hint from the bitmap. Diagnostic only. */
    val ncGroupIndex: Int = 0,
    /** Raw payload length this snapshot was decoded from; longer replies may refine it. */
    val payloadSize: Int = 0,
    /** True when the payload only became plausible after XOR 0xA5 decoding. */
    val xorDecoded: Boolean = false,
) {
    val supportsEq: Boolean get() = eqGroupIndex > 0 && EdifierEqGroups.presets(eqGroupIndex).isNotEmpty()

    /** Outcome of [parseAuto]: the decoded caps plus how the payload was interpreted. */
    internal data class ParseResult(
        val capabilities: EdifierAdvancedCapabilities,
        val xorDecoded: Boolean,
        val reason: String,
    )

    companion object {
        private const val XOR_KEY = 0xA5

        /**
         * Bitmap layout per EdifierProtocol.DeviceCapabilities.parse in
         * edifierpods-coloros (Edifier Connect v8.5.8 DeviceFunctionQueryResponse).
         *
         * Short payloads are parsed per-field against the actual length, exactly like the
         * reference: a reply truncated before byte 20 still yields its EQ group instead of
         * being discarded whole. Only an empty payload is unparseable. The payload must
         * already be decrypted by the caller; see [parseAuto] for the XOR-tolerant variant.
         */
        fun parse(payload: ByteArray): EdifierAdvancedCapabilities? {
            if (payload.isEmpty()) return null
            fun u8(index: Int) = payload.getOrNull(index)?.toInt()?.and(0xFF) ?: 0
            fun bit(index: Int, shift: Int) = ((u8(index) shr shift) and 1) == 1
            return EdifierAdvancedCapabilities(
                eqGroupIndex = u8(13),
                supportsLdac = bit(18, 2),
                supportsSpatialAudio = bit(20, 0),
                supportsScene = bit(17, 6),
                supportsWindNoise = bit(18, 4),
                ncGroupIndex = u8(0) and 0x0F,
                payloadSize = payload.size,
            )
        }

        /**
         * Parses a 0xD8 payload that is expected to be plaintext but might still arrive
         * XOR 0xA5-encoded on some firmware, choosing the decoding by plausibility:
         *
         *  - A plaintext EQ group inside the known EQ table is decisive for plaintext.
         *    (An XOR-encoded group byte can never alias into the table: known groups are
         *    < 128, so group xor 0xA5 always has the high bit set and lands above it.)
         *  - Otherwise an XOR-decoded EQ group inside the table is decisive for XOR.
         *  - Otherwise, a plaintext EQ group outside the table combined with several raw
         *    0xA5 bytes (encoded zeroes) means XOR with no EQ group.
         *  - Everything else (including the all-zero "nothing advertised" bitmap and
         *    short payloads without byte 13) stays plaintext.
         */
        fun parseAuto(payload: ByteArray): ParseResult? {
            val plain = parse(payload) ?: return null
            if (plain.supportsEq) {
                return ParseResult(plain, xorDecoded = false, reason = "plain-eq-group-known")
            }
            val decodedPayload = ByteArray(payload.size) {
                ((payload[it].toInt() and 0xFF) xor XOR_KEY).toByte()
            }
            val decoded = parse(decodedPayload) ?: return ParseResult(plain, false, "plain-fallback")
            if (decoded.supportsEq) {
                return ParseResult(
                    decoded.copy(xorDecoded = true),
                    xorDecoded = true,
                    reason = "xor-eq-group-known",
                )
            }
            val rawA5Count = payload.count { (it.toInt() and 0xFF) == XOR_KEY }
            val plainEqImplausible = plain.eqGroupIndex > 0 && !plain.supportsEq
            if (plainEqImplausible && rawA5Count >= 3 && decoded.eqGroupIndex == 0) {
                return ParseResult(
                    decoded.copy(xorDecoded = true),
                    xorDecoded = true,
                    reason = "xor-encoded-zeroes",
                )
            }
            return ParseResult(plain, xorDecoded = false, reason = "plain-default")
        }
    }
}
