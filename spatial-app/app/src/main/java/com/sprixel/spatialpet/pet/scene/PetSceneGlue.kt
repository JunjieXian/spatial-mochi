package com.sprixel.spatialpet.pet.scene

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LookAtComponent
import com.pico.spatial.core.ecs.LookAtForwardDirection
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.AssetBundle
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.content
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.components.AgentStateComponent
import com.sprixel.spatialpet.pet.components.InteractionComponent
import com.sprixel.spatialpet.pet.components.LocomotionComponent
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.interaction.InteractionHandler
import com.sprixel.spatialpet.pet.interaction.InteractionListener
import com.sprixel.spatialpet.pet.interaction.InteractionTargetHandle
import com.sprixel.spatialpet.pet.locomotion.EditorSurfaceHeightQuery
import com.sprixel.spatialpet.pet.locomotion.LocomotionSystem
import com.sprixel.spatialpet.pet.locomotion.PetVolumeBounds
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.network.PetRelaySyncBridge
import com.sprixel.spatialpet.pet.network.RelayAddressParser
import com.sprixel.spatialpet.pet.network.RelayConfig
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.network.RelayPetBinding
import com.sprixel.spatialpet.pet.network.RelayWebSocketClient
import com.sprixel.spatialpet.pet.network.normalizeToolId
import com.sprixel.spatialpet.pet.network.resolveBoundTool
import com.sprixel.spatialpet.pet.state.AgentStateSystem
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.pet.state.loadEntityWithRollbackSafety
import com.sprixel.spatialpet.ui.HEAD_BUBBLE_PANEL_HEIGHT_DP
import com.sprixel.spatialpet.ui.HEAD_BUBBLE_PANEL_WIDTH_DP
import com.sprixel.spatialpet.ui.PetBubbleUiState
import com.sprixel.spatialpet.ui.PetHeadBubble
import com.sprixel.spatialpet.ui.resolvePetBubbleUiState
import java.io.IOException
import java.util.Properties
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "SpatialPetScene"
private const val EDITOR_BUNDLE_URI = "asset://scenes/editor-scene.bundle"
private const val EDITOR_SCENE_KEY = "Default"
private const val EDITOR_VOLUME_SNAPSHOT = "scenes/editor-container-size.properties"
private const val METERS_PER_EDITOR_DP = 0.0008f
private const val HEAD_BUBBLE_GAP_METERS = 0.018f

internal fun <T> walkEditorScene(root: T, children: (T) -> Iterable<T>): Sequence<T> = sequence {
    yield(root)
    for (child in children(root)) yieldAll(walkEditorScene(child, children))
}

internal fun <T> findEditorPetProxies(entities: Iterable<T>, hasAgentState: (T) -> Boolean): List<T> =
    entities.filter(hasAgentState)

@MainThread
internal class PetSceneGlue(
    private val context: Context,
    private val scope: CoroutineScope,
    private val compositionContext: CompositionContext? = null,
    initialPetConfigPath: String? = null,
    initialHarnessTool: String? = null,
    initialRelayConfig: RelayConfig = RelayConfig.loadFromAssets(context.assets),
) {
    private val assets: AssetManager = context.assets
    var loadState by mutableStateOf(PetModelLoadState.LOADING)
        private set

    var selectedPetConfigPath by mutableStateOf(
        initialPetConfigPath?.let(PetProfileCatalog::normalizeConfigPath).orEmpty(),
    )
        private set

    var selectedHarnessTool by mutableStateOf(
        normalizeToolId(initialHarnessTool.orEmpty()),
    )
        private set

    var isSwitchingPet by mutableStateOf(false)
        private set

    var currentPetState by mutableStateOf(PetState.IDLE)
        private set

    val relayConnectionState: StateFlow<RelayConnectionState>
        get() = relayClient.connectionState

    val relayServerUrl: StateFlow<String>
        get() = relayClient.currentServerUrl

    val relayLastError: StateFlow<String?>
        get() = relayClient.lastError

    private var loader = newLoader()
    private val loadMutex = Mutex()
    private var swapJob: Job? = null
    private val agent = AgentStateSystem()
    private val editorVolume = loadEditorVolume()
    private var layouts = VolumeBoundsCacheTracker()
    private var content: SpatialViewContent? = null
    private var loadedScene: LoadedEditorScene? = null
    private var viewerYawRadians = 0f
    private var disposed = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var relayConfig: RelayConfig = initialRelayConfig
    private val relayBridge = PetRelaySyncBridge<Entity>(
        clientId = relayConfig.clientId,
        sendText = { text -> relayClient.sendText(text) },
        applyRemoteState = { entity, state ->
            if (!disposed) {
                agent.applyRemoteState(entity, state)
            }
        },
        dispatchToMain = { block ->
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!disposed) block()
            } else {
                mainHandler.post { if (!disposed) block() }
            }
        },
        logger = { message -> Log.i(TAG, message) },
        applyRemoteStatus = { entity, status ->
            if (!disposed) {
                agent.applyRemoteState(entity, status.state, status.detail, status.tool)
            }
        },
    )
    private val relayClient: RelayWebSocketClient = RelayWebSocketClient(
        config = relayConfig,
        scope = scope,
        onOpen = { relayBridge.onConnected() },
        onDisconnected = { relayBridge.onDisconnected() },
        onTextMessage = { text -> relayBridge.onRawMessage(text) },
        logger = { message -> Log.i(TAG, message) },
    )

    private val routes = PetGestureRoutes(
        requestState = agent::requestState,
        begin = LocomotionSystem::beginExternalControl,
        move = LocomotionSystem::applyExternalDelta,
        end = LocomotionSystem::endExternalControl,
        beginHold = agent::beginHold,
        releaseHold = agent::releaseHold,
    )
    val interaction = InteractionHandler(object : InteractionListener {
        override fun onTouch(entity: Entity, rapidTapCount: Int) = routes.touch(entity, rapidTapCount)

        override fun onGrabStart(entity: Entity) = routes.grabStart(entity)

        override fun onGrabMove(entity: Entity, deltaMeters: SpatialVec3) {
            val view = content ?: return
            val origin = view.localSpatialCoordinateSpace.origin
            val parent = entity.getParent()
            val end = origin.convertPositionTo(Vector3(deltaMeters.x, deltaMeters.y, deltaMeters.z), parent)
            val start = origin.convertPositionTo(Vector3.ZERO, parent)
            routes.grabMove(entity, SpatialVec3(end.x - start.x, end.y - start.y, end.z - start.z))
        }

        override fun onGrabEnd(entity: Entity) {
            if (loadedScene != null) routes.grabEnd(entity)
        }
    })

    fun startRelay() {
        if (disposed) return
        relayClient.connect()
    }

    @MainThread
    fun updateRelaySettings(
        serverUrl: String,
        enabled: Boolean,
    ) {
        if (disposed || !RelayAddressParser.isValidWsUrl(serverUrl)) return
        relayConfig = relayConfig.copy(serverUrl = serverUrl.trim(), enabled = enabled)
        relayClient.updateConfig(relayConfig)
    }

    @MainThread
    fun selectPet(
        configPath: String,
        harnessTool: String? = null,
    ) {
        if (disposed) return
        val normalized = PetProfileCatalog.normalizeConfigPath(configPath)
        if (normalized.isEmpty()) return
        val normalizedTool = harnessTool?.let(::normalizeToolId)
        if (normalized == selectedPetConfigPath &&
            (normalizedTool == null || normalizedTool == selectedHarnessTool) &&
            loadState == PetModelLoadState.READY &&
            !isSwitchingPet
        ) {
            return
        }
        selectedPetConfigPath = normalized
        if (normalizedTool != null) {
            selectedHarnessTool = normalizedTool
        }

        val scene = loadedScene
        if (scene == null) {
            if (loadState == PetModelLoadState.FAILED) {
                retryLoad()
            } else if (loadState == PetModelLoadState.LOADING) {
                val view = content ?: return
                loader.close()
                releaseLoadedScene()
                loader = newLoader()
                load(view)
            }
            return
        }

        swapJob?.cancel()
        swapJob =
            scope.launch {
                loadMutex.withLock {
                    if (disposed) return@withLock
                    val activeScene = loadedScene ?: return@withLock
                    val oldPet = activeScene.pets.firstOrNull() ?: return@withLock
                    isSwitchingPet = true
                    try {
                        val proxy = oldPet.entity
                        oldPet.target?.close()
                        oldPet.target = null
                        oldPet.bubbleEntity?.let { bubble -> runCatching { bubble.destroy(true) } }
                        oldPet.bubbleEntity = null
                        agent.unloadPet(proxy)
                        LocomotionSystem.removeEntity(proxy)

                        val stateComp = proxy.components[AgentStateComponent::class.java]
                        stateComp?.configPath = normalized
                        stateComp?.harnessTool = selectedHarnessTool

                        val bubbleState = mutableStateOf(PetBubbleUiState())
                        val visual = agent.loadPet(proxy, assets) {
                            onPetStateChanged(proxy)
                            bubbleState.value = resolvePetBubbleUiState(agent.getVisualStatus(proxy))
                        }
                        bubbleState.value = resolvePetBubbleUiState(agent.getVisualStatus(proxy))
                        currentPetState = agent.getState(proxy)
                        val size = visual.normalizedHalfExtents
                        val componentTool = stateComp?.harnessTool
                        val resolvedTool = resolveBoundTool(componentTool, visual.defaultHarnessTool)
                        if (selectedHarnessTool.isBlank()) {
                            selectedHarnessTool = resolvedTool
                        }
                        val replacement =
                            BoundPet(
                                entity = proxy,
                                petId = visual.petId,
                                harnessTool = resolvedTool,
                                halfExtents = SpatialVec3(size.x, size.y, size.z),
                                surfaceQuery = oldPet.surfaceQuery,
                                bubbleState = bubbleState,
                            )
                        replacement.bubbleEntity =
                            attachHeadBubble(
                                proxy = proxy,
                                petHeightMeters = size.y * 2f,
                                bubbleState = bubbleState,
                            )
                        if (proxy.components[InteractionComponent::class.java] != null) {
                            replacement.target =
                                interaction.attachInteractable(proxy, replacement.halfExtents, SpatialVec3(y = size.y))
                        }
                        activeScene.pets[0] = replacement
                        layouts.invalidate()
                        applyBounds(activeScene)
                        syncRelayBindings(activeScene)
                        loadState = PetModelLoadState.READY
                        Log.i(
                            TAG,
                            "Switched primary pet to '$normalized' (id=${replacement.petId}, tool=${replacement.harnessTool}).",
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        Log.w(TAG, "Failed switching primary pet to '$normalized'.", error)
                        releaseLoadedScene()
                        loadState = PetModelLoadState.FAILED
                    } finally {
                        isSwitchingPet = false
                    }
                }
            }
    }

    @MainThread
    fun selectHarnessTool(toolId: String) {
        if (disposed) return
        val normalized = normalizeToolId(toolId)
        if (normalized.isEmpty()) return
        val scene = loadedScene
        val primaryPet = scene?.pets?.firstOrNull()
        if (normalized == selectedHarnessTool && primaryPet?.harnessTool == normalized) return
        selectedHarnessTool = normalized
        if (scene == null || primaryPet == null) return

        primaryPet.entity.components[AgentStateComponent::class.java]?.harnessTool = normalized
        primaryPet.harnessTool = normalized
        // Reset state/bubble metadata from the previous tool before syncing; any cached state for
        // `normalized` in relayBridge is applied immediately inside syncRelayBindings.
        agent.applyRemoteState(primaryPet.entity, PetState.IDLE, detail = "", tool = "")
        syncRelayBindings(scene)
        Log.i(TAG, "Bound primary pet '${primaryPet.petId}' to harness tool '$normalized'.")
    }

    fun attach(view: SpatialViewContent) {
        if (view === content || disposed) return
        loader.close()
        swapJob?.cancel()
        swapJob = null
        releaseLoadedScene()
        content = view
        layouts = VolumeBoundsCacheTracker()
        loader = newLoader()
        load(view)
    }

    fun retryLoad() {
        val view = content ?: return
        if (loadState == PetModelLoadState.FAILED) load(view)
    }

    private fun newLoader() = PetLoadCoordinator(scope) { loadState = it }

    private fun load(view: SpatialViewContent) {
        loader.start(
            onFailure = { error ->
                releaseLoadedScene()
                Log.w(TAG, "Editor scene or pet load failed.", error)
            },
        ) {
            releaseLoadedScene()
            // A replacement view waits for any cancelled native load to finish its rollback.
            loadMutex.withLock { loadScene(view) }
        }
    }

    private suspend fun loadScene(view: SpatialViewContent) {
        // Each attempt owns its assets until it can publish a fully prepared scene.
        val attempt = LoadedEditorScene(view)
        try {
            val bundle = withContext(NonCancellable) {
                withContext(Dispatchers.IO) { AssetBundle.load(EDITOR_BUNDLE_URI) }.also {
                    attempt.bundle = it
                }
            }
            currentCoroutineContext().ensureActive()
            val root = loadEntityWithRollbackSafety(
                loadEntity = { bundle.loadModelSuspend(EDITOR_SCENE_KEY) },
                trackEntity = { attempt.root = it },
            )

            val authoredEntities = walkEditorScene(root) { it.getChildren().asList() }.toList()
            authoredEntities.forEach(::logEntity)
            val proxies = findEditorPetProxies(authoredEntities) {
                it.components[AgentStateComponent::class.java] != null
            }
            val proxySet = proxies.toHashSet()
            val colliders = authoredEntities.filterTo(mutableSetOf()) { entity ->
                entity.components[CollisionComponent::class.java] != null &&
                    generateSequence(entity) { it.getParent() }.none { it in proxySet }
            }

            for ((index, proxy) in proxies.withIndex()) {
                val stateComp = proxy.components[AgentStateComponent::class.java]
                if (index == 0 && stateComp != null) {
                    if (selectedPetConfigPath.isNotBlank()) {
                        stateComp.configPath = selectedPetConfigPath
                    }
                    if (selectedHarnessTool.isNotBlank()) {
                        stateComp.harnessTool = selectedHarnessTool
                    }
                }
                val bubbleState = mutableStateOf(PetBubbleUiState())
                val visual = agent.loadPet(proxy, assets) {
                    onPetStateChanged(proxy)
                    bubbleState.value = resolvePetBubbleUiState(agent.getVisualStatus(proxy))
                }
                bubbleState.value = resolvePetBubbleUiState(agent.getVisualStatus(proxy))
                val size = visual.normalizedHalfExtents
                val componentTool = stateComp?.harnessTool
                val resolvedTool = resolveBoundTool(componentTool, visual.defaultHarnessTool)
                if (index == 0) {
                    currentPetState = agent.getState(proxy)
                    if (selectedPetConfigPath.isBlank() && stateComp != null) {
                        selectedPetConfigPath = PetProfileCatalog.normalizeConfigPath(stateComp.configPath)
                    }
                    if (selectedHarnessTool.isBlank()) {
                        selectedHarnessTool = resolvedTool
                    }
                }
                val pet = BoundPet(
                    entity = proxy,
                    petId = visual.petId,
                    harnessTool = resolvedTool,
                    halfExtents = SpatialVec3(size.x, size.y, size.z),
                    surfaceQuery = EditorSurfaceHeightQuery(proxy, colliders),
                    bubbleState = bubbleState,
                )
                attempt.pets.add(pet)
                pet.bubbleEntity = attachHeadBubble(
                    proxy = proxy,
                    petHeightMeters = size.y * 2f,
                    bubbleState = bubbleState,
                )
                if (proxy.components[InteractionComponent::class.java] != null) {
                    pet.target = interaction.attachInteractable(proxy, pet.halfExtents, SpatialVec3(y = size.y))
                }
            }

            currentCoroutineContext().ensureActive()
            view.addEntity(root)
            applyBounds(attempt)
            syncRelayBindings(attempt)
            loadedScene = attempt
            Log.i(
                TAG,
                "Editor scene '$EDITOR_SCENE_KEY' ready with ${proxies.size} pet(s) " +
                    "and ${colliders.size} authored support collider(s).",
            )
        } catch (error: Throwable) {
            releaseScene(attempt)
            throw error
        }
    }

    fun updateBounds(
        view: SpatialViewContent,
        windowLayout: VolumeLayoutSnapshot,
        viewLayout: VolumeLayoutSnapshot,
    ) {
        if (disposed) return
        // SpatialView can replace the native view while its Compose state retains the initial flag.
        if (content !== view) attach(view)
        layouts.updateLayouts(windowLayout, viewLayout)
        val scene = loadedScene ?: return
        if (layouts.pendingKeyIfDirty() != null) applyBounds(scene)
    }

    private fun loadEditorVolume(): VolumeRegionMeters? {
        try {
            val properties = Properties()
            assets.open(EDITOR_VOLUME_SNAPSHOT).use(properties::load)
            val unit = properties.getProperty("unitType")
            if (unit != "Meter" && unit != "DevicePoint" && unit != "Dp") {
                throw IOException("Unsupported Editor volume unitType: $unit")
            }

            // Both Editor display units are stored as raw dp. The view will measure its own bounds.
            fun halfExtent(axis: String): Float {
                val dp = properties.getProperty(axis)?.toFloatOrNull()
                if (dp == null || !dp.isFinite() || dp <= 0f) {
                    throw IOException("Invalid Editor volume dimension: $axis")
                }
                return dp * METERS_PER_EDITOR_DP * 0.5f
            }

            val half = SpatialVec3(halfExtent("x"), halfExtent("y"), halfExtent("z"))
            return VolumeRegionMeters(SpatialVec3(-half.x, -half.y, -half.z), half)
        } catch (error: IOException) {
            Log.w(TAG, "Editor volume snapshot unavailable. Waiting for measured bounds.", error)
            return null
        }
    }

    private fun applyBounds(scene: LoadedEditorScene) {
        val key = layouts.pendingKeyIfDirty()
        val measured = key?.let { scene.view.measureSafeVolumeRegionMeters(it.windowLayout) }
        val firstMeasurement = layouts.lastAppliedKey == null
        val region = measured ?: editorVolume.takeIf { firstMeasurement } ?: return
        var logMeasuredBounds = measured != null && firstMeasurement
        val origin = scene.view.localSpatialCoordinateSpace.origin
        for (pet in scene.pets) {
            val entity = pet.entity
            if (entity.components[LocomotionComponent::class.java] == null) continue
            val parent = entity.getParent()
            val corners = region.corners().map { origin.convertPositionTo(Vector3(it.x, it.y, it.z), parent) }
            val min = SpatialVec3(corners.minOf { it.x }, corners.minOf { it.y }, corners.minOf { it.z })
            val max = SpatialVec3(corners.maxOf { it.x }, corners.maxOf { it.y }, corners.maxOf { it.z })
            val bounds = PetVolumeBounds.fromMeasuredVolume(
                volumeMin = min,
                volumeMax = max,
                petHalfWidth = pet.halfExtents.x,
                petHeight = pet.halfExtents.y * 2f,
                petHalfDepth = pet.halfExtents.z,
                marginMeters = 0.001f,
                horizontalAnimPaddingMeters = 0.005f,
                verticalTopAnimPaddingMeters = 0.01f,
            )
            LocomotionSystem.setBounds(entity, bounds, pet.surfaceQuery)
            if (logMeasuredBounds) {
                Log.i(TAG, "measuredVolumeMinY=${min.y} m, floorY=${bounds.floorY} m, maxY=${bounds.maxY} m")
                logMeasuredBounds = false
            }
            refreshLookDirection(entity)
        }
        if (measured != null) layouts.markApplied(key)
    }

    fun updateViewerYawDegrees(yawDegrees: Float) {
        if (disposed || !yawDegrees.isFinite()) return
        viewerYawRadians = Math.toRadians(yawDegrees.toDouble()).toFloat()
        loadedScene?.pets?.forEach { refreshLookDirection(it.entity) }
    }

    private fun onPetStateChanged(entity: Entity) {
        refreshLookDirection(entity)
        val primary = loadedScene?.pets?.firstOrNull()?.entity
        if (primary == null || primary === entity) {
            currentPetState = agent.getState(entity)
        }
    }

    private fun refreshLookDirection(entity: Entity) {
        if (agent.getState(entity) == PetState.IDLE) {
            LocomotionSystem.setLookAtYaw(entity, viewerYawRadians)
        } else {
            LocomotionSystem.clearLookAtYaw(entity)
        }
    }

    fun moveGrab(entity: Entity?, deltaPixels: Offset3D) {
        val view = content ?: return
        interaction.handleGrabMove(entity, deltaPixels, view)
    }

    fun dispose() {
        disposed = true
        swapJob?.cancel()
        swapJob = null
        relayClient.close()
        mainHandler.removeCallbacksAndMessages(null)
        loader.close()
        releaseLoadedScene()
        content = null
    }

    private fun syncRelayBindings(scene: LoadedEditorScene) {
        relayBridge.updateBindings(
            scene.pets.map { pet ->
                RelayPetBinding(
                    pet = pet.entity,
                    petId = pet.petId,
                    tool = pet.harnessTool,
                )
            },
        )
    }

    private fun releaseLoadedScene() {
        relayBridge.clearBindings()
        currentPetState = PetState.IDLE
        val scene = loadedScene ?: return
        loadedScene = null
        releaseScene(scene)
    }

    private fun attachHeadBubble(
        proxy: Entity,
        petHeightMeters: Float,
        bubbleState: State<PetBubbleUiState>,
    ): Entity? {
        if (context !is LifecycleOwner || context !is SavedStateRegistryOwner) {
            Log.w(TAG, "Skipping head bubble attachment because host context lacks LifecycleOwner/SavedStateRegistryOwner.")
            return null
        }
        val bubbleEntity = Entity().apply {
            setName("PetHeadBubble_${proxy.id}")
        }
        bubbleEntity.components.set(
            TransformComponent().apply {
                setPosition(Vector3(0f, petHeightMeters + HEAD_BUBBLE_GAP_METERS, 0f))
                setScaleVector(Vector3.ONE)
            },
        )
        bubbleEntity.components.set(
            LookAtComponent().apply {
                alignLocalUpToWorldUp = true
                lookAtForwardDirection = LookAtForwardDirection.POSITIVE_Z
                setViewerAsTarget()
            },
        )
        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val panelWidthPx = (HEAD_BUBBLE_PANEL_WIDTH_DP * density).roundToInt().coerceAtLeast(1)
        val panelHeightPx = (HEAD_BUBBLE_PANEL_HEIGHT_DP * density).roundToInt().coerceAtLeast(1)
        val panelComponent =
            AttachmentPanelComponent(
                context = context,
                width = panelWidthPx,
                height = panelHeightPx,
                alignment = AttachmentPanelComponent.Alignment.BOTTOM_CENTER,
            ).content(compositionContext) {
                PetHeadBubble(uiState = bubbleState.value)
            }
        bubbleEntity.components.set(panelComponent)
        if (!proxy.addChild(bubbleEntity)) {
            runCatching { bubbleEntity.destroy(true) }
            return null
        }
        return bubbleEntity
    }

    private fun releaseScene(scene: LoadedEditorScene) {
        for (pet in scene.pets) {
            pet.target?.close()
            pet.bubbleEntity?.let { bubble -> runCatching { bubble.destroy(true) } }
            pet.bubbleEntity = null
            agent.unloadPet(pet.entity)
            LocomotionSystem.removeEntity(pet.entity)
        }
        scene.root?.let { root ->
            runCatching { scene.view.removeEntity(root) }
            runCatching { root.destroy(true) }
        }
        scene.bundle?.let { bundle ->
            runCatching { bundle.releaseModel(EDITOR_SCENE_KEY) }
            runCatching { bundle.close() }
        }
    }

    private fun logEntity(entity: Entity) {
        val components = entity.components
        val pos = components[TransformComponent::class.java]?.position
        val names = components.joinToString { it.javaClass.simpleName }
        Log.i(TAG, "SceneTree '${entity.getName()}' parent='${entity.getParent()?.getName()}' local=$pos components=[$names]")
    }

    private class LoadedEditorScene(val view: SpatialViewContent) {
        var bundle: AssetBundle? = null
        var root: Entity? = null
        val pets = mutableListOf<BoundPet>()
    }

    private class BoundPet(
        val entity: Entity,
        val petId: String,
        var harnessTool: String,
        val halfExtents: SpatialVec3,
        val surfaceQuery: EditorSurfaceHeightQuery,
        val bubbleState: MutableState<PetBubbleUiState>,
        var bubbleEntity: Entity? = null,
        var target: InteractionTargetHandle? = null,
    )
}

internal class PetGestureRoutes<T>(
    private val requestState: (T, PetState) -> Unit,
    private val begin: (T) -> Unit,
    private val move: (T, SpatialVec3) -> Unit,
    private val end: (T) -> Unit,
    private val beginHold: (T) -> Unit = { entity -> requestState(entity, PetState.HELD) },
    private val releaseHold: (T) -> Unit = { entity -> requestState(entity, PetState.IDLE) },
) {
    fun touch(entity: T, count: Int) = requestState(entity, PetState.HAPPY)

    fun grabStart(entity: T) {
        begin(entity)
        beginHold(entity)
    }

    fun grabMove(entity: T, delta: SpatialVec3) = move(entity, delta)

    fun grabEnd(entity: T) {
        end(entity)
        releaseHold(entity)
    }
}

internal enum class PetModelLoadState { LOADING, READY, FAILED }

/** Owns the one in-flight load. A cancelled attempt can retry while its window is live. */
@MainThread
internal class PetLoadCoordinator(
    private val scope: CoroutineScope,
    private val onStateChanged: (PetModelLoadState) -> Unit,
) {
    var closed = false
        private set
    private var job: Job? = null
    private var ready = false

    fun start(onFailure: (Throwable) -> Unit, load: suspend () -> Unit) {
        if (closed || ready || job?.isActive == true || !scope.isActive) return
        onStateChanged(PetModelLoadState.LOADING)
        job = scope.launch {
            try {
                load()
                ensureActive()
                ready = true
                onStateChanged(PetModelLoadState.READY)
            } catch (error: Exception) {
                if (!closed && scope.isActive) {
                    onFailure(error)
                    onStateChanged(PetModelLoadState.FAILED)
                }
                if (error is CancellationException) throw error
            }
        }
    }

    fun close() {
        closed = true
        job?.cancel()
        job = null
    }
}
