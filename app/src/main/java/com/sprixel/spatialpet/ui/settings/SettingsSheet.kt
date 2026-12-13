package com.sprixel.spatialpet.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.R as SpatialUiDesignR
import com.pico.spatial.ui.design.SegmentControl
import com.pico.spatial.ui.design.SegmentControlDefaults
import com.pico.spatial.ui.design.SegmentItem
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.containerCornerRadius
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.outlined.ArrowLeft
import com.pico.spatial.ui.design.icons.outlined.Cube
import com.pico.spatial.ui.design.icons.outlined.Info
import com.pico.spatial.ui.design.icons.outlined.Planet
import com.pico.spatial.ui.design.icons.outlined.Wifi
import com.pico.spatial.ui.design.itemContentPadding
import com.pico.spatial.ui.design.textStyle
import com.pico.spatial.ui.design.windows.Sheet
import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.character.CharacterRuntimeInfo
import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.network.DiscoveredRelayServer
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.settings.AppLanguage
import com.sprixel.spatialpet.settings.CharacterSlot
import com.sprixel.spatialpet.settings.MAX_CHARACTERS
import com.sprixel.spatialpet.settings.appString

enum class SettingsTab {
    PET,
    CONNECTION,
    LANGUAGE,
    ABOUT,
}

/**
 * SpatialUI Settings [Sheet] for character management, desktop relay, language, and app info.
 */
@Composable
internal fun SettingsSheet(
    availablePets: List<PetCatalogEntry>,
    characters: List<CharacterSlot>,
    runtime: List<CharacterRuntimeInfo>,
    relayEnabled: Boolean,
    relayServerUrl: String,
    relayConnectionState: RelayConnectionState,
    relayLastError: String?,
    isScanningLan: Boolean,
    hasScannedLan: Boolean,
    discoveredServers: List<DiscoveredRelayServer>,
    currentLanguage: AppLanguage,
    onAddCharacter: (configPath: String, toolId: String) -> Unit,
    onRemoveCharacter: (instanceId: String) -> Unit,
    onSetCharacterHarness: (instanceId: String, toolId: String) -> Unit,
    onRetryLoad: () -> Unit,
    onToggleRelayEnabled: (Boolean) -> Unit,
    onConnectRelay: (String) -> Unit,
    onStartLanScan: () -> Unit,
    onStopLanScan: () -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf(SettingsTab.PET) }
    var isAddingCharacter by remember { mutableStateOf(false) }

    var pendingPet by remember { mutableStateOf<PetCatalogEntry?>(null) }
    var detailId by remember { mutableStateOf<String?>(null) }
    val detail = characters.firstOrNull { it.instanceId == detailId }
    val relayOnline = relayEnabled && relayConnectionState == RelayConnectionState.CONNECTED
    val inSubpage = isAddingCharacter || detail != null
    fun showList() {
        detailId = null
        isAddingCharacter = false
        pendingPet = null
    }
    fun goBack() {
        if (pendingPet != null) pendingPet = null else showList()
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == SettingsTab.CONNECTION && !isScanningLan && !hasScannedLan) {
            onStartLanScan()
        }
    }

    Sheet(
        modifier = Modifier.width(600.dp),
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        onDismissRequest = {
            if (inSubpage) {
                goBack()
            } else {
                onDismiss()
            }
        },
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(start = 28.dp, top = 0.dp, end = 28.dp, bottom = 24.dp),
        contentSpace = 16.dp,
        leadingAction = {
            if (inSubpage) {
                SheetHeaderBackButton(
                    contentDescription = appString(R.string.settings_back_cd),
                    onClick = ::goBack,
                )
            } else {
                SheetHeaderCloseButton(
                    contentDescription = appString(R.string.settings_close_cd),
                    onClick = onDismiss,
                )
            }
        },
        trailingAction =
            if (inSubpage) {
                {
                    SheetHeaderCloseButton(
                        contentDescription = appString(R.string.settings_close_cd),
                        onClick = onDismiss,
                    )
                }
            } else {
                null
            },
        title = {
            Text(
                text = appString(
                    when {
                        isAddingCharacter -> R.string.settings_character_add
                        detail != null -> R.string.settings_character_details
                        else -> R.string.settings_title
                    },
                ),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) {
        if (!inSubpage) {
            val segmentSize = SegmentControlDefaults.Regular
            SegmentControl(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(segmentSize.height),
                cornerRadius = segmentSize.containerCornerRadius(),
            ) {
                for (tab in SettingsTab.entries) {
                    val label =
                        when (tab) {
                            SettingsTab.PET -> appString(R.string.settings_tab_pet)
                            SettingsTab.CONNECTION -> appString(R.string.settings_tab_connection)
                            SettingsTab.LANGUAGE -> appString(R.string.settings_tab_language)
                            SettingsTab.ABOUT -> appString(R.string.settings_tab_about)
                        }
                    val icon =
                        when (tab) {
                            SettingsTab.PET -> PicoIcons.Outlined.Cube
                            SettingsTab.CONNECTION -> PicoIcons.Outlined.Wifi
                            SettingsTab.LANGUAGE -> PicoIcons.Outlined.Planet
                            SettingsTab.ABOUT -> PicoIcons.Outlined.Info
                        }
                    SegmentItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        textStyle = segmentSize.textStyle(),
                        contentPadding = segmentSize.itemContentPadding(),
                        title = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                    )
                }
            }
        }

        if (isAddingCharacter) {
            AddCharacterSection(
                availablePets = availablePets,
                selectedPet = pendingPet,
                onSelectPet = { pendingPet = it },
                canAddCharacter = characters.size < MAX_CHARACTERS,
                onCancel = ::showList,
                onAddCharacter = { configPath, toolId ->
                    onAddCharacter(configPath, toolId)
                    showList()
                },
            )
            return@Sheet
        }

        val scrollState = rememberScrollState()
        LaunchedEffect(detailId, selectedTab) { scrollState.scrollTo(0) }
        Column(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 320.dp, max = 440.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (detail != null) {
                CharacterDetailSection(
                    profile = availablePets.firstOrNull { it.configPath == detail.configPath },
                    runtime = runtime.firstOrNull { it.instanceId == detail.instanceId },
                    character = detail,
                    index = characters.indexOf(detail) + 1,
                    relayOnline = relayOnline,
                    onRemove = {
                        onRemoveCharacter(detail.instanceId)
                        showList()
                    },
                    onSetHarness = { onSetCharacterHarness(detail.instanceId, it) },
                    onRetryLoad = onRetryLoad,
                )
            } else {
                when (selectedTab) {
                    SettingsTab.PET ->
                        CharacterListSection(
                            availablePets = availablePets,
                            characters = characters,
                            runtime = runtime,
                            relayOnline = relayOnline,
                            onOpenAddCharacter = { isAddingCharacter = true },
                            onOpenCharacter = { detailId = it },
                        )
                    SettingsTab.CONNECTION ->
                        ConnectionSettingsSection(
                            relayEnabled = relayEnabled,
                            relayServerUrl = relayServerUrl,
                            relayConnectionState = relayConnectionState,
                            relayLastError = relayLastError,
                            isScanningLan = isScanningLan,
                            hasScannedLan = hasScannedLan,
                            discoveredServers = discoveredServers,
                            onToggleRelayEnabled = onToggleRelayEnabled,
                            onConnectRelay = onConnectRelay,
                            onStartLanScan = onStartLanScan,
                            onStopLanScan = onStopLanScan,
                        )
                    SettingsTab.LANGUAGE ->
                        LanguageSettingsSection(
                            currentLanguage = currentLanguage,
                            onSelectLanguage = onSelectLanguage,
                        )
                    SettingsTab.ABOUT -> AboutSettingsSection()
                }
            }
        }
    }
}

@Composable
private fun SheetHeaderBackButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        colors =
            IconButtonDefaults.iconButtonColors(
                containerColor = PicoTheme.colorScheme.fillTertiary,
                contentColor = PicoTheme.colorScheme.labelPrimary,
            ),
        size = IconButtonDefaults.Small,
    ) {
        Icon(
            imageVector = PicoIcons.Outlined.ArrowLeft,
            contentDescription = contentDescription,
        )
    }
}

@Composable
private fun SheetHeaderCloseButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        colors =
            IconButtonDefaults.iconButtonColors(
                containerColor = PicoTheme.colorScheme.fillTertiary,
                contentColor = PicoTheme.colorScheme.labelPrimary,
            ),
        size = IconButtonDefaults.Small,
    ) {
        Icon(
            painter = painterResource(id = SpatialUiDesignR.drawable.ic_sui_close),
            contentDescription = contentDescription,
        )
    }
}
