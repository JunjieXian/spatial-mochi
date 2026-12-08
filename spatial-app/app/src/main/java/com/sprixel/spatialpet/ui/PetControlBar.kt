package com.sprixel.spatialpet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.VerticalDivider
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.filled.Settings
import com.pico.spatial.ui.design.windows.Toolbar
import com.pico.spatial.ui.design.windows.ToolbarDefaults
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.appString

/**
 * Segmented PICO SpatialUI [Toolbar] anchored beneath the Volumetric container.
 * Displays live relay connection status (indicator dot + text), current Agent [PetState] badge
 * (or load failure retry controls), and a dedicated circular Settings trigger segment.
 */
@Composable
internal fun PetFloatingControls(
    loadState: PetModelLoadState,
    petState: PetState,
    relayConnectionState: RelayConnectionState,
    relayEnabled: Boolean,
    onRetryLoad: () -> Unit,
    onOpenSettings: () -> Unit,
    onToolbarRegionHoverChanged: (region: String, hovered: Boolean) -> Unit,
    onClearToolbarHover: () -> Unit,
) {
    DisposableEffect(Unit) {
        onDispose { onClearToolbarHover() }
    }

    val connectionStatusLabel =
        when {
            relayEnabled && relayConnectionState == RelayConnectionState.CONNECTED ->
                appString(R.string.toolbar_conn_online)
            relayEnabled && relayConnectionState == RelayConnectionState.CONNECTING ->
                appString(R.string.toolbar_conn_connecting)
            else -> appString(R.string.toolbar_conn_offline)
        }

    Toolbar(
        contentConfiguration =
            ToolbarDefaults.contentConfiguration(
                enableMaterial = true,
                cornerSize = 32.dp,
                contentPadding = PaddingValues(0.dp),
                minWidth = 0.dp,
            ),
        supportingConfiguration =
            ToolbarDefaults.supportingConfiguration(
                enableMaterial = true,
                cornerSize = 32.dp,
                contentPadding = PaddingValues(0.dp),
                minWidth = 64.dp,
            ),
        supportingContent = {
            Box(
                modifier =
                    Modifier
                        .size(64.dp)
                        .observePointerHover(
                            key = "toolbar_supporting",
                            onHoverChanged = { hovered ->
                                onToolbarRegionHoverChanged("supporting", hovered)
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(
                    onClick = onOpenSettings,
                    size = IconButtonDefaults.Regular,
                    colors =
                        IconButtonDefaults.iconButtonColors(
                            containerColor = Color.Transparent,
                            contentColor = PicoTheme.colorScheme.labelPrimary,
                        ),
                ) {
                    Icon(
                        imageVector = PicoIcons.Filled.Settings,
                        contentDescription = appString(R.string.settings_open_cd),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        },
        content = {
            Row(
                modifier =
                    Modifier
                        .defaultMinSize(minHeight = 64.dp)
                        .observePointerHover(
                            key = "toolbar_main",
                            onHoverChanged = { hovered ->
                                onToolbarRegionHoverChanged("main", hovered)
                            },
                        )
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RelayStatusDot(
                        connectionState = relayConnectionState,
                        relayEnabled = relayEnabled,
                        showHalo = true,
                    )
                    Text(
                        text = connectionStatusLabel,
                        style = PicoTheme.typography.labelLarge,
                        color = PicoTheme.colorScheme.labelPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                VerticalDivider(modifier = Modifier.height(20.dp))

                if (loadState == PetModelLoadState.FAILED) {
                    PetLoadFailedChip()
                    Button(
                        onClick = onRetryLoad,
                        size = ButtonDefaults.Small,
                    ) {
                        Text(text = appString(R.string.pet_action_retry))
                    }
                } else {
                    AgentStateChip(petState = petState)
                }
            }
        },
    )
}

@Composable
internal fun RelayStatusDot(
    connectionState: RelayConnectionState,
    relayEnabled: Boolean,
    modifier: Modifier = Modifier,
    showHalo: Boolean = false,
) {
    val color =
        when {
            !relayEnabled -> PicoTheme.colorScheme.labelQuaternary
            connectionState == RelayConnectionState.CONNECTED -> PicoTheme.colorScheme.passable
            connectionState == RelayConnectionState.CONNECTING -> PicoTheme.colorScheme.alert
            else -> PicoTheme.colorScheme.labelQuaternary
        }
    if (showHalo) {
        Box(
            modifier =
                modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.24f)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(color),
            )
        }
    } else {
        Box(
            modifier =
                modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color),
        )
    }
}

@Composable
private fun AgentStateChip(petState: PetState) {
    val accentColor =
        when (petState) {
            PetState.THINKING, PetState.WORKING, PetState.HELD -> PicoTheme.colorScheme.interaction
            PetState.WAITING -> PicoTheme.colorScheme.alert
            PetState.DONE, PetState.HAPPY -> PicoTheme.colorScheme.passable
            PetState.ERROR -> PicoTheme.colorScheme.error
            PetState.IDLE, PetState.SLEEPY -> PicoTheme.colorScheme.labelTertiary
        }
    StatusBadgePill(
        dotColor = accentColor,
        label = appString(petStateLabelRes(petState)),
    )
}

@Composable
private fun PetLoadFailedChip() {
    StatusBadgePill(
        dotColor = PicoTheme.colorScheme.error,
        label = appString(R.string.pet_load_failed),
    )
}

@Composable
private fun StatusBadgePill(
    dotColor: Color,
    label: String,
) {
    Row(
        modifier =
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(PicoTheme.colorScheme.fillTertiary)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
        )
        Text(
            text = label,
            style = PicoTheme.typography.labelLarge,
            color = PicoTheme.colorScheme.labelPrimary,
            maxLines = 1,
            softWrap = false,
        )
    }
}
