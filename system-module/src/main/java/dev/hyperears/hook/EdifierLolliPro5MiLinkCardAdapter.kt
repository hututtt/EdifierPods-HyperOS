package dev.hyperears.hook

import dev.hyperears.integration.EarbudState
import dev.hyperears.integration.EdifierControlRequest
import dev.hyperears.integration.EdifierMiLinkPresentationIds
import dev.hyperears.integration.EdifierSpatialAudioFeatureState
import dev.hyperears.integration.StandardControlRequest
import dev.hyperears.localization.cardText

/**
 * Lolli Pro 5 card: native ANC row + 抗风噪 toggle (left) + 空间音效 toggle (right).
 * Game mode lives on the in-module Edifier control page instead (user request).
 *
 * Both toggles are identity-confirmed for this model (four noise modes and the
 * 音乐/游戏/空间音效 scene trio are verified on device / in Edifier Connect), so their
 * labels stay visible once noise control is confirmed instead of disappearing when a
 * capability bit or feature state has not landed yet. A toggle is only *enabled* when
 * its authoritative state exists to act on.
 */
internal object EdifierLolliPro5MiLinkCardAdapter : NativeAncToggleMiLinkCardAdapter(
    presentationId = EdifierMiLinkPresentationIds.LOLLI_PRO_5,
    modelLabel = "Edifier Lolli Pro 5",
    toggles = listOf(EdifierLolliWindNoiseToggleSpec, EdifierSpatialAudioToggleSpec),
)

/**
 * 抗风噪 switch. Availability follows the model identity plus confirmed noise control,
 * not the windNoiseControl capability bit alone: that bit is derived from the ANC
 * group table, and a group without a WIND entry (or a confirmation that landed via a
 * different path) must not make the label vanish. The request mapping is the shared
 * wind policy (ANC <-> WIND); outside the ANC branch the switch renders disabled.
 */
internal object EdifierLolliWindNoiseToggleSpec : MiLinkToggleSpec {
    override val label: String get() = cardText("wind_noise_reduction")

    override fun render(state: EarbudState): MiLinkToggleState {
        val value = WindNoiseToggleControlPolicy.render(state)
        return MiLinkToggleState(
            checked = value.checked,
            enabled = value.enabled,
            // This binding only exists for the Lolli presentation, so model
            // identity is already decided. Availability must not re-derive it
            // from a state snapshot that may lag (adapter/capabilities not yet
            // republished into the MiLink process) — that made the toggle
            // vanish and the remaining one stretch across the row.
            available = true,
        )
    }

    override fun request(state: EarbudState, checked: Boolean): StandardControlRequest.SetNoiseMode? =
        WindNoiseToggleControlPolicy.request(state, checked)?.let(StandardControlRequest::SetNoiseMode)
}

/**
 * 空间音效 switch. The feature state is published from the 0x08 scene reply (or the
 * dedicated 0x6C channel when 0xD8 advertises it); the label is shown for the Lolli
 * card even before that first reply, with the switch disabled until state exists.
 * ToggleController restores the authoritative value on tap, and the readback reply
 * re-renders it, so a failed scene write cannot leave a false on-state.
 */
internal object EdifierSpatialAudioToggleSpec : MiLinkToggleSpec {
    override val label: String get() = cardText("spatial_audio")

    override fun render(state: EarbudState): MiLinkToggleState {
        val feature = state.features.get<EdifierSpatialAudioFeatureState>()
        return MiLinkToggleState(
            checked = feature?.enabled == true,
            enabled = state.sessionActive &&
                (state.connected || state.controlQueuedOnly) && feature != null,
            // Same reasoning as the wind toggle: binding identity is the
            // evidence; only enablement waits for authoritative scene state.
            available = true,
        )
    }

    override fun request(state: EarbudState, checked: Boolean): EdifierControlRequest.SetSpatialAudio? {
        val current = render(state)
        return EdifierControlRequest.SetSpatialAudio(checked)
            .takeIf { current.enabled && current.checked != checked }
    }
}
