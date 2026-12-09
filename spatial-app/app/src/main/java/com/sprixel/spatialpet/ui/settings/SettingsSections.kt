package com.sprixel.spatialpet.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.CircularProgressDefaults
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.HorizontalDivider
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.ListItem
import com.pico.spatial.ui.design.ListItemDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.outlined.ArrowDown
import com.pico.spatial.ui.design.icons.outlined.ArrowOutsideUp
import com.pico.spatial.ui.design.icons.outlined.ArrowRight
import com.pico.spatial.ui.design.icons.outlined.ArrowUp
import com.pico.spatial.ui.design.icons.outlined.Check
import com.pico.spatial.ui.design.icons.outlined.Cube
import com.pico.spatial.ui.design.icons.outlined.Link
import com.pico.spatial.ui.design.icons.outlined.Planet
import com.pico.spatial.ui.design.icons.outlined.Wifi
import com.pico.spatial.ui.design.menu.Menu
import com.pico.spatial.ui.design.menu.MenuItem
import com.pico.spatial.ui.design.menu.MenuItemDefaults
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.network.DiscoveredRelayServer
import com.sprixel.spatialpet.pet.network.DiscoverySource
import com.sprixel.spatialpet.pet.network.HarnessToolOption
import com.sprixel.spatialpet.pet.network.RelayAddressError
import com.sprixel.spatialpet.pet.network.RelayAddressParseResult
import com.sprixel.spatialpet.pet.network.RelayAddressParser
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.network.normalizeToolId
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.settings.AppLanguage
import com.sprixel.spatialpet.settings.appString
import com.sprixel.spatialpet.ui.RelayStatusDot

@Composable
internal fun PetListSection(
    availablePets: List<PetCatalogEntry>,
    selectedPetConfigPath: String,
    selectedHarnessTool: String,
    petHarnessTools: Map<String, String>,
    petLoadState: PetModelLoadState,
    isSwitchingPet: Boolean,
    onOpenPetDetail: (String) -> Unit,
    onRetryLoadPet: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(
            title = appString(R.string.settings_pet_section_title),
            subtitle = appString(R.string.settings_pet_section_subtitle),
        )

        if (availablePets.isEmpty()) {
            EmptyStateCard(message = appString(R.string.settings_pet_empty))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (entry in availablePets) {
                    val isSelected = entry.configPath.equals(selectedPetConfigPath, ignoreCase = true)
                    val rawTool =
                        if (isSelected && selectedHarnessTool.isNotBlank()) {
                            selectedHarnessTool
                        } else {
                            petHarnessTools[entry.configPath] ?: entry.profile.defaultHarnessTool
                        }
                    val displayTool = HarnessToolOption.displayNameForToolId(rawTool)
                    val toolLabel =
                        if (displayTool.isNotEmpty()) {
                            appString(R.string.settings_pet_bound_tool, displayTool)
                        } else {
                            appString(R.string.settings_pet_local_only)
                        }
                    val supportingText =
                        if (isSelected) {
                            appString(R.string.settings_pet_card_active_summary, toolLabel)
                        } else {
                            toolLabel
                        }
                    val shape = RoundedCornerShape(14.dp)
                    val itemBg =
                        if (isSelected) {
                            PicoTheme.colorScheme.fillSecondary
                        } else {
                            PicoTheme.colorScheme.fillTertiary
                        }
                    ListItem(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { selected = isSelected }
                                .clickable { onOpenPetDetail(entry.configPath) },
                        shape = shape,
                        padding = PaddingValues(16.dp),
                        colors =
                            ListItemDefaults.listItemColors(
                                backgroundColor = itemBg,
                                headlineColor = PicoTheme.colorScheme.labelPrimary,
                                supportingColor = PicoTheme.colorScheme.labelSecondary,
                                leadingColor = PicoTheme.colorScheme.labelPrimary,
                                trailingColor = PicoTheme.colorScheme.labelPrimary,
                            ),
                        leadingContent = {
                            Icon(
                                imageVector = PicoIcons.Outlined.Cube,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                            )
                        },
                        headlineContent = {
                            Text(
                                text = entry.profile.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Text(
                                text = supportingText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent =
                            if (isSelected && isSwitchingPet) {
                                {
                                    CircularProgressIndicator(
                                        progressSize = CircularProgressDefaults.Small,
                                    )
                                }
                            } else {
                                {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = PicoIcons.Outlined.Check,
                                                contentDescription = appString(R.string.settings_selected_cd),
                                                modifier = Modifier.size(18.dp),
                                                tint = PicoTheme.colorScheme.passable,
                                            )
                                        }
                                        Icon(
                                            imageVector = PicoIcons.Outlined.ArrowRight,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = PicoTheme.colorScheme.labelSecondary,
                                        )
                                    }
                                }
                            },
                    )
                }
            }
        }

        if (petLoadState == PetModelLoadState.FAILED) {
            PetLoadErrorBanner(onRetryLoadPet = onRetryLoadPet)
        }
    }
}

@Composable
internal fun PetDetailSection(
    pet: PetCatalogEntry,
    isActivePet: Boolean,
    harnessTool: String,
    petLoadState: PetModelLoadState,
    isSwitchingPet: Boolean,
    onActivatePet: (String) -> Unit,
    onSelectHarnessTool: (String) -> Unit,
    onRetryLoadPet: () -> Unit,
) {
    val statusDesc =
        when {
            isActivePet && isSwitchingPet -> appString(R.string.settings_pet_detail_status_switching)
            isActivePet -> appString(R.string.settings_pet_detail_status_active)
            else -> appString(R.string.settings_pet_detail_status_inactive)
        }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ListItem(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            padding = PaddingValues(16.dp),
            colors =
                ListItemDefaults.listItemColors(
                    backgroundColor =
                        if (isActivePet) {
                            PicoTheme.colorScheme.fillSecondary
                        } else {
                            PicoTheme.colorScheme.fillTertiary
                        },
                    headlineColor = PicoTheme.colorScheme.labelPrimary,
                    supportingColor = PicoTheme.colorScheme.labelSecondary,
                    leadingColor = PicoTheme.colorScheme.labelPrimary,
                    trailingColor = PicoTheme.colorScheme.labelPrimary,
                ),
            leadingContent = {
                Icon(
                    imageVector = PicoIcons.Outlined.Cube,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
            },
            headlineContent = {
                Text(
                    text = appString(R.string.settings_pet_detail_status_title),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    text = statusDesc,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent =
                when {
                    isActivePet && isSwitchingPet -> {
                        {
                            CircularProgressIndicator(
                                progressSize = CircularProgressDefaults.Small,
                            )
                        }
                    }
                    isActivePet -> {
                        {
                            Row(
                                modifier =
                                    Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(PicoTheme.colorScheme.fillTertiary)
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = PicoIcons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = PicoTheme.colorScheme.passable,
                                )
                                Text(
                                    text = appString(R.string.settings_pet_detail_active_badge),
                                    style = PicoTheme.typography.labelMedium,
                                    color = PicoTheme.colorScheme.labelPrimary,
                                )
                            }
                        }
                    }
                    else -> {
                        {
                            Button(
                                onClick = { onActivatePet(pet.configPath) },
                                size = ButtonDefaults.Small,
                                enabled = !isSwitchingPet,
                            ) {
                                Text(text = appString(R.string.settings_pet_detail_activate))
                            }
                        }
                    }
                },
        )

        if (isActivePet && petLoadState == PetModelLoadState.FAILED) {
            PetLoadErrorBanner(onRetryLoadPet = onRetryLoadPet)
        }

        HorizontalDivider()

        HarnessToolDropdownSection(
            petConfigPath = pet.configPath,
            selectedHarnessTool = harnessTool,
            enabled = !(isActivePet && isSwitchingPet),
            onSelectHarnessTool = onSelectHarnessTool,
        )
    }
}

@Composable
private fun PetLoadErrorBanner(onRetryLoadPet: () -> Unit) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(PicoTheme.colorScheme.fillTertiary)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = appString(R.string.settings_pet_load_error),
            style = PicoTheme.typography.bodySmall,
            color = PicoTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Button(
            onClick = onRetryLoadPet,
            size = ButtonDefaults.Small,
        ) {
            Text(text = appString(R.string.pet_action_retry))
        }
    }
}

@Composable
private fun HarnessToolDropdownSection(
    petConfigPath: String,
    selectedHarnessTool: String,
    enabled: Boolean,
    onSelectHarnessTool: (String) -> Unit,
) {
    var harnessMenuExpanded by remember(petConfigPath) { mutableStateOf(false) }
    val normalizedSelectedTool = normalizeToolId(selectedHarnessTool)
    val selectedDisplayName =
        HarnessToolOption
            .displayNameForToolId(normalizedSelectedTool)
            .ifEmpty { appString(R.string.settings_pet_harness_unselected) }
    val selectedSubtitle =
        if (normalizedSelectedTool.isNotEmpty()) {
            appString(R.string.settings_pet_harness_change_hint)
        } else {
            appString(R.string.settings_pet_harness_unbound_hint)
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = appString(R.string.settings_pet_harness_section_title),
            subtitle = appString(R.string.settings_pet_harness_section_subtitle),
        )

        Box(modifier = Modifier.fillMaxWidth()) {
            ListItem(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled) {
                            harnessMenuExpanded = !harnessMenuExpanded
                        },
                shape = RoundedCornerShape(14.dp),
                padding = PaddingValues(16.dp),
                colors =
                    ListItemDefaults.listItemColors(
                        backgroundColor =
                            if (harnessMenuExpanded) {
                                PicoTheme.colorScheme.fillSecondary
                            } else {
                                PicoTheme.colorScheme.fillTertiary
                            },
                        headlineColor = PicoTheme.colorScheme.labelPrimary,
                        supportingColor = PicoTheme.colorScheme.labelSecondary,
                        leadingColor = PicoTheme.colorScheme.labelPrimary,
                        trailingColor = PicoTheme.colorScheme.labelPrimary,
                    ),
                leadingContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                },
                headlineContent = {
                    Text(
                        text = selectedDisplayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = {
                    Text(
                        text = selectedSubtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector =
                            if (harnessMenuExpanded) {
                                PicoIcons.Outlined.ArrowUp
                            } else {
                                PicoIcons.Outlined.ArrowDown
                            },
                        contentDescription = appString(R.string.settings_pet_harness_dropdown_cd),
                        modifier = Modifier.size(20.dp),
                    )
                },
            )

            if (harnessMenuExpanded) {
                Menu(
                    onDismissRequest = { harnessMenuExpanded = false },
                ) {
                    for (option in HarnessToolOption.entries) {
                        val isOptionSelected =
                            option.toolId.equals(normalizedSelectedTool, ignoreCase = true)
                        MenuItem(
                            modifier = Modifier.fillMaxWidth(),
                            title = {
                                Text(
                                    text = option.displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingIcon =
                                if (isOptionSelected) {
                                    {
                                        Icon(
                                            imageVector = PicoIcons.Outlined.Check,
                                            contentDescription = appString(R.string.settings_selected_cd),
                                            modifier = Modifier.size(18.dp),
                                            tint = PicoTheme.colorScheme.passable,
                                        )
                                    }
                                } else {
                                    null
                                },
                            contentColors =
                                if (isOptionSelected) {
                                    MenuItemDefaults.menuItemColors(
                                        containerColor = PicoTheme.colorScheme.fillSecondary,
                                    )
                                } else {
                                    MenuItemDefaults.menuItemColors()
                                },
                            onClick = {
                                harnessMenuExpanded = false
                                onSelectHarnessTool(option.toolId)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConnectionSettingsSection(
    relayEnabled: Boolean,
    relayServerUrl: String,
    relayConnectionState: RelayConnectionState,
    relayLastError: String?,
    isScanningLan: Boolean,
    hasScannedLan: Boolean,
    discoveredServers: List<DiscoveredRelayServer>,
    onToggleRelayEnabled: (Boolean) -> Unit,
    onConnectRelay: (String) -> Unit,
    onStartLanScan: () -> Unit,
    onStopLanScan: () -> Unit,
) {
    val initialEndpoint = remember(relayServerUrl) { RelayAddressParser.extractHostAndPort(relayServerUrl) }
    var manualHost by remember(relayServerUrl) { mutableStateOf(initialEndpoint.first) }
    var manualPort by remember(relayServerUrl) { mutableStateOf(initialEndpoint.second) }
    var hostError by remember(relayServerUrl) { mutableStateOf<RelayAddressError?>(null) }
    var portError by remember(relayServerUrl) { mutableStateOf<RelayAddressError?>(null) }

    val isConnected = relayEnabled && relayConnectionState == RelayConnectionState.CONNECTED
    val displayedIp =
        remember(relayEnabled, relayConnectionState, relayServerUrl) {
            resolveDisplayedConnectionIp(
                relayEnabled = relayEnabled,
                connectionState = relayConnectionState,
                relayServerUrl = relayServerUrl,
            )
        }

    val statusText =
        when {
            !relayEnabled -> appString(R.string.settings_conn_status_disabled)
            relayConnectionState == RelayConnectionState.CONNECTED -> appString(R.string.settings_conn_status_connected)
            relayConnectionState == RelayConnectionState.CONNECTING -> appString(R.string.settings_conn_status_connecting)
            else -> appString(R.string.settings_conn_status_disconnected)
        }

    val toggleCd = appString(R.string.settings_conn_enable_cd)

    fun submitManual() {
        when (val parsed = RelayAddressParser.parseManualInput(manualHost, manualPort)) {
            is RelayAddressParseResult.Valid -> {
                hostError = null
                portError = null
                manualHost = parsed.endpoint.host
                manualPort = parsed.endpoint.port.toString()
                onConnectRelay(parsed.endpoint.wsUrl)
            }
            is RelayAddressParseResult.Invalid -> {
                when (parsed.error) {
                    RelayAddressError.INVALID_PORT -> {
                        hostError = null
                        portError = parsed.error
                    }
                    else -> {
                        hostError = parsed.error
                        portError = null
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Status & enable toggle strip
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (isConnected) {
                            PicoTheme.colorScheme.fillSecondary
                        } else {
                            PicoTheme.colorScheme.fillTertiary
                        },
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RelayStatusDot(
                        connectionState = relayConnectionState,
                        relayEnabled = relayEnabled,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = statusText,
                            style = PicoTheme.typography.titleSmall,
                            color = PicoTheme.colorScheme.labelPrimary,
                        )
                        if (displayedIp != null) {
                            Text(
                                text = displayedIp,
                                style = PicoTheme.typography.bodySmall,
                                color = PicoTheme.colorScheme.labelSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = appString(R.string.settings_conn_enable_label),
                        style = PicoTheme.typography.labelMedium,
                        color = PicoTheme.colorScheme.labelSecondary,
                    )
                    Switch(
                        checked = relayEnabled,
                        onCheckedChange = onToggleRelayEnabled,
                        modifier = Modifier.semantics { contentDescription = toggleCd },
                    )
                }
            }
            if (relayEnabled && !relayLastError.isNullOrBlank() && relayConnectionState != RelayConnectionState.CONNECTED) {
                Text(
                    text = relayLastError,
                    style = PicoTheme.typography.bodyTiny,
                    color = PicoTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // LAN Auto-Discovery section
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = appString(R.string.settings_conn_discovery_title),
                    style = PicoTheme.typography.titleSmall,
                    color = PicoTheme.colorScheme.labelPrimary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isScanningLan) {
                        CircularProgressIndicator(
                            progressSize = CircularProgressDefaults.Small,
                        )
                    }
                    Button(
                        onClick = if (isScanningLan) onStopLanScan else onStartLanScan,
                        size = ButtonDefaults.Small,
                    ) {
                        Text(
                            text =
                                if (isScanningLan) {
                                    appString(R.string.settings_conn_discovery_stop)
                                } else {
                                    appString(R.string.settings_conn_discovery_scan)
                                },
                        )
                    }
                }
            }

            if (isScanningLan && discoveredServers.isEmpty()) {
                EmptyStateCard(message = appString(R.string.settings_conn_discovery_scanning))
            } else if (!isScanningLan && hasScannedLan && discoveredServers.isEmpty()) {
                EmptyStateCard(message = appString(R.string.settings_conn_discovery_empty))
            } else if (discoveredServers.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (server in discoveredServers) {
                        val isActiveTarget = server.wsUrl.equals(relayServerUrl, ignoreCase = true)
                        val isConnectedTarget =
                            isActiveTarget && relayEnabled && relayConnectionState == RelayConnectionState.CONNECTED
                        val sourceLabel =
                            when (server.source) {
                                DiscoverySource.UDP_BROADCAST -> appString(R.string.settings_conn_source_udp)
                                DiscoverySource.LOCAL_PRIORITY -> appString(R.string.settings_conn_source_local)
                                DiscoverySource.LAN_SUBNET_SCAN -> appString(R.string.settings_conn_source_scan)
                            }
                        val titleLabel = formatDiscoveredServerTitle(server)
                        val shape = RoundedCornerShape(14.dp)
                        ListItem(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics { selected = isActiveTarget }
                                    .clickable {
                                        manualHost = server.host
                                        manualPort = server.port.toString()
                                        hostError = null
                                        portError = null
                                        onConnectRelay(server.wsUrl)
                                    },
                            shape = shape,
                            padding = PaddingValues(14.dp),
                            colors =
                                ListItemDefaults.listItemColors(
                                    backgroundColor =
                                        if (isActiveTarget) {
                                            PicoTheme.colorScheme.fillSecondary
                                        } else {
                                            PicoTheme.colorScheme.fillTertiary
                                        },
                                    headlineColor = PicoTheme.colorScheme.labelPrimary,
                                    supportingColor = PicoTheme.colorScheme.labelSecondary,
                                    leadingColor = PicoTheme.colorScheme.labelPrimary,
                                    trailingColor = PicoTheme.colorScheme.labelPrimary,
                                ),
                            leadingContent = {
                                Icon(
                                    imageVector = PicoIcons.Outlined.Wifi,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            headlineContent = {
                                Text(
                                    text = titleLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    text =
                                        appString(
                                            R.string.settings_conn_server_meta,
                                            sourceLabel,
                                            server.latencyMs,
                                        ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingContent = {
                                Icon(
                                    imageVector =
                                        if (isConnectedTarget) {
                                            PicoIcons.Outlined.Check
                                        } else {
                                            PicoIcons.Outlined.Link
                                        },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint =
                                        if (isConnectedTarget) {
                                            PicoTheme.colorScheme.passable
                                        } else {
                                            PicoTheme.colorScheme.labelSecondary
                                        },
                                )
                            },
                        )
                    }
                }
            }
        }

        HorizontalDivider()

        // Manual IP / URL entry section
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = appString(R.string.settings_conn_manual_title),
                subtitle = appString(R.string.settings_conn_host_hint),
            )

            Text(
                text = appString(R.string.settings_conn_host_label),
                style = PicoTheme.typography.labelMedium,
                color = PicoTheme.colorScheme.labelSecondary,
            )
            val hostErrorText = resolveAddressErrorText(hostError)
            TextField(
                value = manualHost,
                onValueChange = {
                    manualHost = it
                    hostError = null
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = hostErrorText != null,
                placeholder = { Text(text = appString(R.string.settings_conn_host_placeholder)) },
                supportingText =
                    if (hostErrorText != null) {
                        { Text(text = hostErrorText) }
                    } else {
                        null
                    },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )

            Text(
                text = appString(R.string.settings_conn_port_label),
                style = PicoTheme.typography.labelMedium,
                color = PicoTheme.colorScheme.labelSecondary,
            )
            val portErrorText = resolveAddressErrorText(portError)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                TextField(
                    value = manualPort,
                    onValueChange = {
                        manualPort = it
                        portError = null
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    isError = portErrorText != null,
                    placeholder = { Text(text = appString(R.string.settings_conn_port_placeholder)) },
                    supportingText =
                        if (portErrorText != null) {
                            { Text(text = portErrorText) }
                        } else {
                            null
                        },
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions = KeyboardActions(onDone = { submitManual() }),
                )
                Button(
                    onClick = { submitManual() },
                    size = ButtonDefaults.Regular,
                ) {
                    Text(text = appString(R.string.settings_conn_connect))
                }
            }
        }
    }
}

@Composable
internal fun LanguageSettingsSection(
    currentLanguage: AppLanguage,
    onSelectLanguage: (AppLanguage) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(
            title = appString(R.string.settings_lang_section_title),
            subtitle = appString(R.string.settings_lang_section_subtitle),
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (language in AppLanguage.entries) {
                val isSelected = language == currentLanguage
                val description =
                    when (language) {
                        AppLanguage.ZH_CN -> appString(R.string.settings_lang_zh_desc)
                        AppLanguage.EN_US -> appString(R.string.settings_lang_en_desc)
                    }
                val shape = RoundedCornerShape(14.dp)
                ListItem(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { selected = isSelected }
                            .clickable { onSelectLanguage(language) },
                    shape = shape,
                    padding = PaddingValues(16.dp),
                    colors =
                        ListItemDefaults.listItemColors(
                            backgroundColor =
                                if (isSelected) {
                                    PicoTheme.colorScheme.fillSecondary
                                } else {
                                    PicoTheme.colorScheme.fillTertiary
                                },
                            headlineColor = PicoTheme.colorScheme.labelPrimary,
                            supportingColor = PicoTheme.colorScheme.labelSecondary,
                            leadingColor = PicoTheme.colorScheme.labelPrimary,
                            trailingColor = PicoTheme.colorScheme.labelPrimary,
                        ),
                    leadingContent = {
                        Icon(
                            imageVector = PicoIcons.Outlined.Planet,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    headlineContent = { Text(text = language.nativeLabel) },
                    supportingContent = { Text(text = description) },
                    trailingContent =
                        if (isSelected) {
                            {
                                Icon(
                                    imageVector = PicoIcons.Outlined.Check,
                                    contentDescription = appString(R.string.settings_selected_cd),
                                    modifier = Modifier.size(20.dp),
                                    tint = PicoTheme.colorScheme.passable,
                                )
                            }
                        } else {
                            null
                        },
                )
            }
        }
    }
}

private const val GITHUB_REPO_URL: String = "https://github.com/JunjieXian/spatial-mochi"

@Composable
internal fun AboutSettingsSection() {
    val context = LocalContext.current
    val appVersion = remember(context) { resolveAppVersionName(context) }

    fun openRepoUrl() {
        runCatching {
            val intent =
                Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Project overview card
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PicoTheme.colorScheme.fillTertiary)
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(PicoTheme.colorScheme.fillSecondary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = PicoIcons.Outlined.Cube,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = PicoTheme.colorScheme.labelPrimary,
                        )
                    }
                    Text(
                        text = appString(R.string.app_name),
                        style = PicoTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PicoTheme.colorScheme.labelPrimary,
                    )
                }
                if (appVersion.isNotEmpty()) {
                    Text(
                        text = "v$appVersion",
                        style = PicoTheme.typography.labelMedium,
                        color = PicoTheme.colorScheme.labelSecondary,
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(PicoTheme.colorScheme.fillSecondary)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = appString(R.string.settings_about_app_desc),
                style = PicoTheme.typography.bodySmall,
                color = PicoTheme.colorScheme.labelSecondary,
            )
        }

        HorizontalDivider()

        // How to connect steps
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = appString(R.string.settings_about_guide_title),
                subtitle = appString(R.string.settings_about_guide_subtitle),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AboutStepCard(
                    stepNumber = "1",
                    title = appString(R.string.settings_about_step_1_title),
                    description = appString(R.string.settings_about_step_1_desc),
                )
                AboutStepCard(
                    stepNumber = "2",
                    title = appString(R.string.settings_about_step_2_title),
                    description = appString(R.string.settings_about_step_2_desc),
                )
            }
        }

        HorizontalDivider()

        // Open source repository card
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = appString(R.string.settings_about_repo_title),
                subtitle = appString(R.string.settings_about_repo_subtitle),
            )
            ListItem(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { openRepoUrl() },
                shape = RoundedCornerShape(14.dp),
                padding = PaddingValues(16.dp),
                colors =
                    ListItemDefaults.listItemColors(
                        backgroundColor = PicoTheme.colorScheme.fillTertiary,
                        headlineColor = PicoTheme.colorScheme.labelPrimary,
                        supportingColor = PicoTheme.colorScheme.labelSecondary,
                        leadingColor = PicoTheme.colorScheme.labelPrimary,
                        trailingColor = PicoTheme.colorScheme.labelPrimary,
                    ),
                leadingContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                },
                headlineContent = {
                    Text(
                        text = appString(R.string.settings_about_repo_name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = {
                    Text(
                        text = GITHUB_REPO_URL,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector = PicoIcons.Outlined.ArrowOutsideUp,
                        contentDescription = appString(R.string.settings_about_repo_open_cd),
                        modifier = Modifier.size(18.dp),
                        tint = PicoTheme.colorScheme.labelSecondary,
                    )
                },
            )
        }
    }
}

@Composable
private fun AboutStepCard(
    stepNumber: String,
    title: String,
    description: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(PicoTheme.colorScheme.fillTertiary)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(PicoTheme.colorScheme.fillSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stepNumber,
                style = PicoTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = PicoTheme.colorScheme.labelPrimary,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = PicoTheme.typography.titleSmall,
                color = PicoTheme.colorScheme.labelPrimary,
            )
            Text(
                text = description,
                style = PicoTheme.typography.bodySmall,
                color = PicoTheme.colorScheme.labelSecondary,
            )
        }
    }
}

private fun resolveAppVersionName(context: Context): String =
    runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

internal fun resolveDisplayedConnectionIp(
    relayEnabled: Boolean,
    connectionState: RelayConnectionState,
    relayServerUrl: String,
): String? {
    if (!relayEnabled || connectionState != RelayConnectionState.CONNECTED) {
        return null
    }
    val host = RelayAddressParser.extractHostAndPort(relayServerUrl).first.trim()
    return host.ifEmpty { null }
}

internal fun formatDiscoveredServerTitle(server: DiscoveredRelayServer): String {
    val hostWithOptionalPort =
        if (server.port != RelayAddressParser.DEFAULT_RELAY_PORT) {
            "${server.host}:${server.port}"
        } else {
            server.host
        }
    return if (server.hostName.isNotBlank()) {
        "${server.hostName} ($hostWithOptionalPort)"
    } else {
        hostWithOptionalPort
    }
}

@Composable
private fun resolveAddressErrorText(error: RelayAddressError?): String? =
    when (error) {
        null -> null
        RelayAddressError.EMPTY_HOST -> appString(R.string.settings_conn_error_empty_host)
        RelayAddressError.INVALID_HOST -> appString(R.string.settings_conn_error_invalid_host)
        RelayAddressError.INVALID_PORT -> appString(R.string.settings_conn_error_invalid_port)
        RelayAddressError.UNSUPPORTED_SCHEME -> appString(R.string.settings_conn_error_unsupported_scheme)
    }

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = PicoTheme.typography.titleSmall,
            color = PicoTheme.colorScheme.labelPrimary,
        )
        Text(
            text = subtitle,
            style = PicoTheme.typography.bodySmall,
            color = PicoTheme.colorScheme.labelSecondary,
        )
    }
}

@Composable
private fun EmptyStateCard(message: String) {
    Text(
        text = message,
        style = PicoTheme.typography.bodySmall,
        color = PicoTheme.colorScheme.labelSecondary,
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(PicoTheme.colorScheme.fillTertiary)
                .padding(14.dp),
    )
}
