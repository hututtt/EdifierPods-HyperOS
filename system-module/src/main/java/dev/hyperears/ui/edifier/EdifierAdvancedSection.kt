package dev.hyperears.ui.edifier

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.hyperears.R
import dev.hyperears.integration.ControlOwnership
import dev.hyperears.integration.ControlRequest
import dev.hyperears.integration.EdifierControlRequest
import dev.hyperears.integration.EdifierEqFeatureState
import dev.hyperears.integration.EdifierGameModeFeatureState
import dev.hyperears.integration.EdifierLdacFeatureState
import dev.hyperears.integration.EdifierSpatialAudioFeatureState
import dev.hyperears.ui.dashboard.DashboardCardStyle
import dev.hyperears.ui.dashboard.DeviceSessionSnapshot

private const val LOLLI_PRO_5_ADAPTER_ID = "edifier-lolli-pro-5"

/**
 * Edifier advanced controls (scene mode / EQ preset / LDAC / spatial audio),
 * embedded in the dashboard device card instead of a dedicated tab. Battery
 * and noise mode already live on the card, so they are not repeated here.
 *
 * Data path is the existing bridge: state arrives via ACTION_STATE_CHANGED
 * broadcasts from the hooked Bluetooth process, controls go back through
 * ACTION_CONTROL with the session token. Every control shown is backed by a
 * feature state the headset itself reported; a Lolli Pro 5 that has not
 * reported capabilities yet gets a waiting placeholder instead of controls
 * that would send speculative commands. Other headsets render nothing.
 *
 * Rendering uses the dashboard card style so the section matches both the
 * Miuix and Material3 home screens without installing its own theme.
 */
@Composable
internal fun EdifierAdvancedSection(
    session: DeviceSessionSnapshot,
    style: DashboardCardStyle,
    onControl: (address: String, sessionToken: String, request: ControlRequest) -> Unit,
    onRefresh: () -> Unit,
) {
    val state = session.state
    val eq = state.features.get<EdifierEqFeatureState>()
    val ldac = state.features.get<EdifierLdacFeatureState>()
    val spatial = state.features.get<EdifierSpatialAudioFeatureState>()
    val game = state.features.get<EdifierGameModeFeatureState>()
    val hasAdvancedFeature = eq != null || ldac != null || spatial != null || game != null
    if (state.adapter?.id != LOLLI_PRO_5_ADAPTER_ID && !hasAdvancedFeature) return

    val address = state.address.orEmpty()
    val token = session.sessionToken
    // Occupied/yielded taps queue and actively retake the channel.
    val controllable = state.controlQueuedOnly || state.connected &&
        state.lifecycle.controlOwnership == ControlOwnership.MODULE

    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(style.divider))
        Spacer(Modifier.height(12.dp))

        if (state.controlQueuedOnly) {
            NoteText(
                text = stringResource(
                    if (state.controlChannelOccupied) {
                        R.string.control_other_device_detail
                    } else {
                        R.string.control_yielded_idle_detail
                    },
                ),
                style = style,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
        }

        if (!hasAdvancedFeature) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NoteText(
                    text = stringResource(R.string.edifier_waiting_capability),
                    style = style,
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = stringResource(R.string.edifier_refresh),
                    style = style.body.copy(color = style.accent, fontWeight = FontWeight.Medium),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button, onClick = onRefresh)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            return@Column
        }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Scene mode is a three-way choice in Edifier Connect
            // (音乐 / 游戏 / 空间音效), all on the 0x08/0x09 scene channel.
            if (game != null && spatial != null) {
                Section(title = stringResource(R.string.edifier_scene_mode), style = style) {
                    ChipRow {
                        AdvancedChip(
                            label = stringResource(R.string.edifier_scene_music),
                            selected = !game.enabled && !spatial.enabled,
                            enabled = controllable,
                            style = style,
                            onClick = {
                                onControl(
                                    address, token,
                                    if (spatial.enabled) {
                                        EdifierControlRequest.SetSpatialAudio(false)
                                    } else {
                                        EdifierControlRequest.SetGameMode(false)
                                    },
                                )
                            },
                        )
                        AdvancedChip(
                            label = stringResource(R.string.edifier_game_mode),
                            selected = game.enabled,
                            enabled = controllable,
                            style = style,
                            onClick = {
                                onControl(
                                    address, token,
                                    EdifierControlRequest.SetGameMode(true),
                                )
                            },
                        )
                        AdvancedChip(
                            label = stringResource(R.string.edifier_spatial_audio),
                            selected = spatial.enabled,
                            enabled = controllable,
                            style = style,
                            onClick = {
                                onControl(
                                    address, token,
                                    EdifierControlRequest.SetSpatialAudio(true),
                                )
                            },
                        )
                    }
                }
            } else if (game != null) {
                SwitchRow(
                    label = stringResource(R.string.edifier_game_mode),
                    checked = game.enabled,
                    enabled = controllable,
                    style = style,
                    onCheckedChange = { enabled ->
                        onControl(
                            address, token,
                            EdifierControlRequest.SetGameMode(enabled),
                        )
                    },
                )
            }

            if (eq != null) {
                Section(title = stringResource(R.string.edifier_eq_preset), style = style) {
                    ChipRow {
                        eq.presets.forEach { preset ->
                            AdvancedChip(
                                label = preset.labelZh,
                                selected = eq.currentWireIndex == preset.wireIndex,
                                enabled = controllable && !preset.isCustom,
                                style = style,
                                onClick = {
                                    onControl(
                                        address, token,
                                        EdifierControlRequest.SetEqPreset(preset.wireIndex),
                                    )
                                },
                            )
                        }
                    }
                    if (eq.presets.any { it.isCustom }) {
                        Spacer(Modifier.height(8.dp))
                        NoteText(stringResource(R.string.edifier_eq_custom_note), style)
                    }
                }
            }

            if (ldac != null) {
                Section(title = stringResource(R.string.edifier_ldac), style = style) {
                    ChipRow {
                        listOf(
                            EdifierLdacFeatureState.MODE_OFF to R.string.edifier_ldac_off,
                            EdifierLdacFeatureState.MODE_96K to R.string.edifier_ldac_96k,
                            EdifierLdacFeatureState.MODE_48K to R.string.edifier_ldac_48k,
                        ).forEach { (mode, labelRes) ->
                            AdvancedChip(
                                label = stringResource(labelRes),
                                selected = ldac.mode == mode,
                                enabled = controllable,
                                style = style,
                                onClick = {
                                    onControl(
                                        address, token,
                                        EdifierControlRequest.SetLdacMode(mode),
                                    )
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    NoteText(stringResource(R.string.edifier_ldac_note), style)
                }
            }

            if (spatial != null && game == null) {
                SwitchRow(
                    label = stringResource(R.string.edifier_spatial_audio),
                    checked = spatial.enabled,
                    enabled = controllable,
                    style = style,
                    onCheckedChange = { enabled ->
                        onControl(
                            address, token,
                            EdifierControlRequest.SetSpatialAudio(enabled),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun Section(title: String, style: DashboardCardStyle, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        BasicText(
            text = title,
            style = style.body.copy(color = style.foreground, fontWeight = FontWeight.SemiBold),
        )
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
private fun AdvancedChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    style: DashboardCardStyle,
    onClick: () -> Unit,
) {
    val container = when {
        selected && enabled -> style.accent
        selected -> style.accent.copy(alpha = 0.4f)
        else -> style.secondary.copy(alpha = 0.12f)
    }
    val content = when {
        selected -> Color.White
        enabled -> style.foreground
        else -> style.secondary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(container)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        BasicText(
            text = label,
            style = style.body.copy(color = content, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    style: DashboardCardStyle,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = label,
            style = style.body.copy(color = style.foreground, fontWeight = FontWeight.SemiBold),
        )
        val track = when {
            checked && enabled -> style.accent
            checked -> style.accent.copy(alpha = 0.4f)
            else -> style.secondary.copy(alpha = 0.3f)
        }
        Box(
            modifier = Modifier
                .width(48.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(50))
                .background(track)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
    }
}

@Composable
private fun NoteText(text: String, style: DashboardCardStyle, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        style = style.annotation.copy(color = style.secondary),
        modifier = modifier,
    )
}
