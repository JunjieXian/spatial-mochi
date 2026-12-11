package com.sprixel.spatialpet.content

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.System
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.orientation
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.foundation.layout.sizeIn3D
import com.pico.spatial.ui.geometry.Offset3D
import com.pico.spatial.ui.layout.positionInWindow3D
import com.pico.spatial.ui.platform.LocalSpatialContainerStateManager
import com.pico.spatial.ui.platform.LocalVolumeViewPointManager
import com.pico.spatial.ui.platform.ViewPoint
import com.pico.spatial.ui.platform.VolumeViewPointListener
import com.sprixel.spatialpet.pet.character.CharacterRegistry
import com.sprixel.spatialpet.pet.components.AgentStateComponent
import com.sprixel.spatialpet.pet.components.InteractionComponent
import com.sprixel.spatialpet.pet.components.LocomotionComponent
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.locomotion.LocomotionSystem
import com.sprixel.spatialpet.pet.network.DiscoveredRelayServer
import com.sprixel.spatialpet.pet.network.RelayAddressParser
import com.sprixel.spatialpet.pet.network.RelayConfig
import com.sprixel.spatialpet.pet.network.RelayLanDiscovery
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.scene.PetSceneGlue
import com.sprixel.spatialpet.pet.scene.VolumeLayoutSnapshot
import com.sprixel.spatialpet.pet.state.AgentStateSystem
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.AppSettingsRepository
import com.sprixel.spatialpet.settings.CharacterSlot
import com.sprixel.spatialpet.settings.ProvideAppLocale
import com.sprixel.spatialpet.settings.SharedPreferencesKeyValueStore
import com.sprixel.spatialpet.ui.PetFloatingControls
import com.sprixel.spatialpet.ui.ToolbarFocusController
import com.sprixel.spatialpet.ui.observePointerHover
import com.sprixel.spatialpet.ui.settings.SettingsSheet
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Root SpatialPet Shared Space Volumetric entry.
 *
 * Hosts the transparent 3D Volumetric [SpatialView] (no 2D background box) with direct
 * pinch-drag manipulation on the pet entity and ECS-driven behavior. Exposes a minimal
 * SpatialUI floating capsule for opening settings and recovering from model load failures.
 */
@Composable
fun HomePage() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val viewpointManager = LocalVolumeViewPointManager.current
    val containerStateManager = LocalSpatialContainerStateManager.current
    val containerFocused = containerStateManager.isFocused.value

    val availablePets = remember(context) {
        PetProfileCatalog.loadFromAssets(context.assets).filter { CharacterRegistry.supports(it.profile.id) }
    }
    val defaultRelayConfig = remember(context) { RelayConfig.loadFromAssets(context.assets) }
    val settingsRepository =
        remember(context, availablePets, defaultRelayConfig) {
            AppSettingsRepository(
                store = SharedPreferencesKeyValueStore.create(context),
                defaultRelayConfig = defaultRelayConfig,
                availablePets = availablePets,
            )
        }
    val settings by settingsRepository.settings.collectAsState()

    ProvideAppLocale(language = settings.language) {
        val compositionContext = rememberCompositionContext()
        val scene =
            remember(context, coroutineScope, compositionContext, viewpointManager) {
                val initial = settingsRepository.settings.value
                PetSceneGlue(
                    context = context,
                    scope = coroutineScope,
                    compositionContext = compositionContext,
                    initialRelayConfig =
                        defaultRelayConfig.copy(
                            serverUrl = initial.relayServerUrl,
                            enabled = initial.relayEnabled,
                        ),
                    // TODO(integration): Connect settingsRepository::updateCharacterPose.
                    onCharacterPoseChanged = { id, pose -> Log.d("SpatialPetHome", "Settled $id at $pose") },
                )
            }
        val lanDiscovery = remember { RelayLanDiscovery() }
        val toolbarFocusController = remember(coroutineScope) { ToolbarFocusController(coroutineScope) }
        val mainHandler = remember { Handler(Looper.getMainLooper()) }

        var showSettings by remember { mutableStateOf(false) }
        var isScanningLan by remember { mutableStateOf(false) }
        var hasScannedLan by remember { mutableStateOf(false) }
        var discoveredServers by remember { mutableStateOf<List<DiscoveredRelayServer>>(emptyList()) }
        var scanJob by remember { mutableStateOf<Job?>(null) }

        fun stopLanScan() {
            scanJob?.cancel()
            scanJob = null
            isScanningLan = false
        }

        fun startLanScan() {
            scanJob?.cancel()
            val (savedHost, savedPortStr) = RelayAddressParser.extractHostAndPort(settings.relayServerUrl)
            val priorityHosts = if (savedHost.isNotBlank()) listOf(savedHost) else emptyList()
            val targetPort = savedPortStr.toIntOrNull() ?: RelayAddressParser.DEFAULT_RELAY_PORT
            isScanningLan = true
            hasScannedLan = true
            scanJob =
                coroutineScope.launch {
                    try {
                        lanDiscovery.discover(priorityHosts = priorityHosts, port = targetPort).collect { servers ->
                            discoveredServers = servers
                        }
                    } finally {
                        isScanningLan = false
                    }
                }
        }

        var windowContentLayout by remember { mutableStateOf(VolumeLayoutSnapshot.ZERO) }
        var spatialViewLayout by remember { mutableStateOf(VolumeLayoutSnapshot.ZERO) }
        DisposableEffect(scene, viewpointManager, mainHandler, lanDiscovery) {
            Component.register(LocomotionComponent::class.java)
            Component.register(AgentStateComponent::class.java)
            Component.register(InteractionComponent::class.java)
            System.register(AgentStateSystem::class.java)
            System.register(LocomotionSystem::class.java)
            scene.startRelay()
            scene.updateViewerYawDegrees(
                viewpointManager.viewpoint.value.orientation.degree,
            )
            val viewpointListener =
                object : VolumeViewPointListener {
                    override fun onViewpointChanged(viewpoint: ViewPoint) {
                        val targetYawDeg = viewpoint.orientation.degree
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            scene.updateViewerYawDegrees(targetYawDeg)
                        } else {
                            mainHandler.post {
                                scene.updateViewerYawDegrees(targetYawDeg)
                            }
                        }
                    }
                }
            viewpointManager.addViewPointListener(viewpointListener)
            onDispose {
                viewpointManager.removeViewPointListener(viewpointListener)
                mainHandler.removeCallbacksAndMessages(null)
                toolbarFocusController.dispose()
                scanJob?.cancel()
                scanJob = null
                lanDiscovery.shutdown()
                try {
                    scene.dispose()
                } finally {
                    System.unregister(LocomotionSystem::class.java)
                    System.unregister(AgentStateSystem::class.java)
                    Component.unregister(InteractionComponent::class.java)
                    Component.unregister(AgentStateComponent::class.java)
                    Component.unregister(LocomotionComponent::class.java)
                }
            }
        }

        LaunchedEffect(containerFocused) {
            toolbarFocusController.onContainerFocusChanged(containerFocused)
        }
        LaunchedEffect(showSettings) {
            toolbarFocusController.onSettingsOpenChanged(showSettings)
        }
        // TODO(integration): Observe settings.characters directly after merging the settings work.
        LaunchedEffect(scene, settings.selectedPetConfigPath, settings.selectedHarnessTool) {
            scene.syncCharacters(
                listOf(
                    CharacterSlot(
                        instanceId = "deepseek-00000000",
                        configPath = settings.selectedPetConfigPath,
                        harnessTool = settings.selectedHarnessTool,
                    ),
                ),
            )
        }
        // TODO(integration): Feed the plural runtime list to both UI surfaces.
        val activeCharacter = scene.characters.firstOrNull()
        val activeLoadState = if (scene.loadState == PetModelLoadState.READY) {
            activeCharacter?.loadState ?: scene.loadState
        } else {
            scene.loadState
        }
        LaunchedEffect(activeLoadState) {
            toolbarFocusController.onLoadFailedChanged(activeLoadState == PetModelLoadState.FAILED)
        }

        val relayConnectionState by scene.relayConnectionState.collectAsState()
        val relayServerUrl by scene.relayServerUrl.collectAsState()
        val relayLastError by scene.relayLastError.collectAsState()
        val isToolbarVisible by toolbarFocusController.isVisible.collectAsState()

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coordinates ->
                        windowContentLayout = coordinates.toVolumeLayoutSnapshot()
                    },
        ) {
            SpatialView(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { coordinates ->
                            spatialViewLayout = coordinates.toVolumeLayoutSnapshot()
                        }
                        .observePointerHover(
                            key = scene,
                            onHoverChanged = toolbarFocusController::onPetHoverChanged,
                            onPress = toolbarFocusController::onInteraction,
                        )
                        .pointerInput(context, scene) {
                            detectSpatialTapGesture(
                                context,
                                targetedToEntity = TargetEntity.any { scene.interaction.ownsTarget(it) },
                            ) { tap ->
                                toolbarFocusController.onInteraction()
                                scene.interaction.handleTouch(tap.targetEntity)
                            }
                        }
                        .pointerInput(context, scene) {
                            var grabbedEntity: Entity? = null
                            val finishGrab = {
                                val target = grabbedEntity
                                grabbedEntity = null
                                toolbarFocusController.onGrabActiveChanged(false)
                                scene.interaction.handleGrabEnd(target)
                            }
                            try {
                                detectSpatialDragGesture(
                                    context = context,
                                    targetedToEntity = TargetEntity.any { scene.interaction.ownsTarget(it) },
                                    onDragStart = { _, drag ->
                                        grabbedEntity = drag.targetEntity
                                        toolbarFocusController.onGrabActiveChanged(true)
                                        scene.interaction.handleGrabStart(grabbedEntity)
                                    },
                                    onDragEnd = { finishGrab() },
                                    onDragCancel = { finishGrab() },
                                    onDrag = { drag -> scene.moveGrab(grabbedEntity, drag.dragAmount) },
                                )
                            } finally {
                                finishGrab()
                            }
                        },
                initial = { content, _ -> scene.attach(content) },
                update = { content, _ -> scene.updateBounds(content, windowContentLayout, spatialViewLayout) },
            )

            if (isToolbarVisible) {
                PetFloatingControls(
                    loadState = activeLoadState,
                    petState = activeCharacter?.state ?: PetState.IDLE,
                    relayConnectionState = relayConnectionState,
                    relayEnabled = settings.relayEnabled,
                    onRetryLoad = scene::retryLoad,
                    onOpenSettings = { showSettings = true },
                    onToolbarRegionHoverChanged = toolbarFocusController::onToolbarRegionHoverChanged,
                    onClearToolbarHover = toolbarFocusController::clearToolbarHover,
                )
            }

            if (showSettings) {
                SettingsSheet(
                    availablePets = availablePets,
                    selectedPetConfigPath = settings.selectedPetConfigPath,
                    selectedHarnessTool = activeCharacter?.harnessTool ?: settings.selectedHarnessTool,
                    petHarnessTools = settings.petHarnessTools,
                    petLoadState = activeLoadState,
                    isSwitchingPet = false,
                    relayEnabled = settings.relayEnabled,
                    relayServerUrl = relayServerUrl,
                    relayConnectionState = relayConnectionState,
                    relayLastError = relayLastError,
                    isScanningLan = isScanningLan,
                    hasScannedLan = hasScannedLan,
                    discoveredServers = discoveredServers,
                    currentLanguage = settings.language,
                    onSelectPet = settingsRepository::selectPet,
                    onSelectHarnessTool = settingsRepository::selectHarnessToolForPet,
                    onRetryLoadPet = scene::retryLoad,
                    onToggleRelayEnabled = { enabled ->
                        settingsRepository.setRelayEnabled(enabled)
                        scene.updateRelaySettings(settings.relayServerUrl, enabled)
                    },
                    onConnectRelay = { wsUrl ->
                        settingsRepository.updateRelayConnection(wsUrl, enabled = true)
                        scene.updateRelaySettings(wsUrl, enabled = true)
                    },
                    onStartLanScan = ::startLanScan,
                    onStopLanScan = ::stopLanScan,
                    onSelectLanguage = settingsRepository::setLanguage,
                    onDismiss = {
                        stopLanScan()
                        showSettings = false
                    },
                )
            }
        }
    }
}

private fun LayoutCoordinates.toVolumeLayoutSnapshot(): VolumeLayoutSnapshot {
    if (!isAttached) return VolumeLayoutSnapshot.ZERO
    val pos3D = runCatching { positionInWindow3D() }.getOrElse { Offset3D.Zero }
    val safePos =
        if (pos3D.x.isFinite() && pos3D.y.isFinite() && pos3D.z.isFinite()) {
            pos3D
        } else {
            Offset3D.Zero
        }
    return VolumeLayoutSnapshot(
        sizePx = sizeIn3D,
        positionInWindowPx = safePos,
    )
}
