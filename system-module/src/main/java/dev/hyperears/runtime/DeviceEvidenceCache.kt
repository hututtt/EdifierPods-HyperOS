package dev.hyperears.runtime

import android.content.Context
import androidx.core.content.edit
import dev.hyperears.integration.DeviceFeatureSnapshot
import dev.hyperears.integration.EarbudCapabilities
import dev.hyperears.integration.FeatureStateTransport
import dev.hyperears.integration.NoiseMode

/**
 * Last confirmed protocol evidence for one headset, persisted per device
 * address in the Bluetooth process's own storage. When the other paired
 * device owns the single-owner vendor channel, the card and home screen
 * render from this cache instead of collapsing to volume-only.
 *
 * Only evidence the headset itself reported is stored (capabilities, noise
 * modes, feature states incl. battery/EQ/scene); nothing is invented here.
 */
internal data class CachedDeviceEvidence(
    val adapterId: String,
    val capabilities: EarbudCapabilities,
    val noiseModes: Set<NoiseMode>,
    val features: DeviceFeatureSnapshot,
    val savedAtMillis: Long,
)

internal class DeviceEvidenceCache(context: Context) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(address: String, adapterId: String): CachedDeviceEvidence? {
        val prefix = keyPrefix(address)
        if (preferences.getString(prefix + KEY_ADAPTER, null) != adapterId) return null
        val features = preferences.getString(prefix + KEY_FEATURES, null)
            ?.let(FeatureStateTransport::decode) ?: return null
        val caps = preferences.getString(prefix + KEY_CAPABILITIES, null)
            ?.let(::decodeCapabilities) ?: return null
        val modes = preferences.getString(prefix + KEY_NOISE_MODES, null)
            .orEmpty()
            .split(',')
            .mapNotNull { name -> NoiseMode.entries.firstOrNull { it.name == name } }
            .toSet()
        return CachedDeviceEvidence(
            adapterId = adapterId,
            capabilities = caps,
            noiseModes = modes,
            features = features,
            savedAtMillis = preferences.getLong(prefix + KEY_SAVED_AT, 0L),
        )
    }

    fun save(address: String, evidence: CachedDeviceEvidence) {
        val prefix = keyPrefix(address)
        runCatching {
            preferences.edit {
                putString(prefix + KEY_ADAPTER, evidence.adapterId)
                putString(prefix + KEY_CAPABILITIES, encodeCapabilities(evidence.capabilities))
                putString(
                    prefix + KEY_NOISE_MODES,
                    evidence.noiseModes.joinToString(",") { it.name },
                )
                putString(prefix + KEY_FEATURES, FeatureStateTransport.encode(evidence.features))
                putLong(prefix + KEY_SAVED_AT, evidence.savedAtMillis)
            }
        }
    }

    private fun keyPrefix(address: String): String =
        address.uppercase().replace(":", "") + "."

    companion object {
        private const val PREFERENCES_NAME = "edifierpods_device_evidence"
        private const val KEY_ADAPTER = "adapter"
        private const val KEY_CAPABILITIES = "capabilities"
        private const val KEY_NOISE_MODES = "noise_modes"
        private const val KEY_FEATURES = "features"
        private const val KEY_SAVED_AT = "saved_at"

        internal fun encodeCapabilities(caps: EarbudCapabilities): String = listOf(
            caps.battery, caps.noiseControl, caps.windNoiseControl, caps.audioHandoff,
            caps.spatialAudio, caps.wearDetection, caps.findDevice,
        ).joinToString(",") { if (it) "1" else "0" }

        internal fun decodeCapabilities(encoded: String): EarbudCapabilities? {
            val parts = encoded.split(',')
            if (parts.size != 7 || parts.any { it != "0" && it != "1" }) return null
            val flags = parts.map { it == "1" }
            return EarbudCapabilities(
                battery = flags[0],
                noiseControl = flags[1],
                windNoiseControl = flags[2],
                audioHandoff = flags[3],
                spatialAudio = flags[4],
                wearDetection = flags[5],
                findDevice = flags[6],
            )
        }
    }
}
