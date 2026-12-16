package com.sprixel.spatialpet.pet.scene

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.AssetBundle
import com.pico.spatial.core.ecs.resource.ResourceLoadingException
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.character.CharacterBase
import com.sprixel.spatialpet.pet.character.CharacterManager
import com.sprixel.spatialpet.pet.character.CharacterRuntimeInfo
import com.sprixel.spatialpet.pet.character.CharacterScene
import com.sprixel.spatialpet.pet.components.AgentStateComponent
import com.sprixel.spatialpet.pet.components.InteractionComponent
import com.sprixel.spatialpet.pet.components.LocomotionComponent
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.interaction.InteractionHandler
import com.sprixel.spatialpet.pet.interaction.InteractionListener
import com.sprixel.spatialpet.pet.locomotion.PetLocomotionMath
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.locomotion.toPose
import com.sprixel.spatialpet.pet.network.PetRelaySyncBridge
import com.sprixel.spatialpet.pet.network.RelayAddressParser
import com.sprixel.spatialpet.pet.network.RelayConfig
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.network.RelayToolStatus
import com.sprixel.spatialpet.pet.network.RelayWebSocketClient
import com.sprixel.spatialpet.pet.state.loadEntityWithRollbackSafety
import com.sprixel.spatialpet.settings.CharacterPose
import com.sprixel.spatialpet.settings.CharacterSlot
import java.io.IOException
import java.util.Properties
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
private const val EDITOR_SCENE_KEY = "Scenes/Default"
private const val EDITOR_CHARACTER_ANCHOR = "Anchor_PetProxy"
private const val EDITOR_VOLUME_SNAPSHOT = "scenes/editor-container-size.properties"
private const val METERS_PER_EDITOR_DP = 0.0008f

internal fun <T> walkEditorScene(root: T, children: (T) -> Iterable<T>): Sequence<T> = sequence {
    yield(root)
    for (child in children(root)) yieldAll(walkEditorScene(child, children))
}

internal fun <T> findCharacterAnchor(
    entities: Iterable<T>,
    name: (T) -> String,
    hasTemplates: (T) -> Boolean,
): T? = entities.singleOrNull { name(it) == EDITOR_CHARACTER_ANCHOR }?.takeIf(hasTemplates)

internal fun <T> officeMarkers(nodes: List<T>, kind: String, name: (T) -> String): Map<Int, T> {
    val pattern = Regex("${kind}_([0-9]{2})", RegexOption.IGNORE_CASE)
    return nodes.mapNotNull { node ->
        val index = pattern.matchEntire(name(node))?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
        if (index == 0 || (kind != "Relax" && index > 4)) null else index to node
    }.groupBy({ it.first }, { it.second }).mapNotNull { (index, matches) ->
        matches.singleOrNull()?.let { index to it }
    }.toMap()
}

/** Local transforms from marker to character parent, excluding that shared parent. */
internal fun markerPose(chain: List<Transform>): CharacterPose? {
    if (chain.isEmpty()) return null
    var point = Vector3.ZERO
    var forward = Vector3(0f, 0f, 1f)
    for (local in chain) {
        point = local.position + local.quaternion.rotateVector(local.scale * point)
        forward = local.quaternion.rotateVector(forward)
    }
    val yaw = PetLocomotionMath.computeTargetYawDegrees(forward.x, forward.z)
    return CharacterPose(point.x, point.y, point.z, yaw).takeIf { it.isFinite() }
}

private fun Entity.poseRelativeTo(parent: Entity): CharacterPose? {
    // Native world matrices can be stale during bundle initialization.
    val chain = mutableListOf<Transform>()
    var current = this
    while (current != parent) {
        val local = current.components[TransformComponent::class.java] ?: return null
        chain += Transform(local.position, local.quaternion, local.scaleVector)
        current = current.getParent() ?: return null
    }
    return markerPose(chain)
}

@MainThread
internal class PetSceneGlue(
    private val context: Context,
    private val scope: CoroutineScope,
    private val compositionContext: CompositionContext? = null,
    initialRelayConfig: RelayConfig = RelayConfig.loadFromAssets(context.assets),
    private val onCharacterPoseChanged: (instanceId: String, pose: CharacterPose) -> Unit,
) {
    private val assets = context.assets
    private val catalog by lazy { PetProfileCatalog.loadFromAssets(assets) }
    var loadState by mutableStateOf(PetModelLoadState.LOADING)
        private set

    private var characterManager by mutableStateOf<CharacterManager?>(null)
    val characters: List<CharacterRuntimeInfo>
        get() = characterManager?.characters.orEmpty()

    val relayConnectionState: StateFlow<RelayConnectionState>
        get() = relayClient.connectionState

    val relayServerUrl: StateFlow<String>
        get() = relayClient.currentServerUrl

    val relayLastError: StateFlow<String?>
        get() = relayClient.lastError

    private var desiredSlots = emptyList<CharacterSlot>()
    private var loader = newLoader()
    private val loadMutex = Mutex()
    private val editorVolume = loadEditorVolume()
    private var layouts = VolumeBoundsCacheTracker()
    private var content: SpatialViewContent? = null
    private var loadedScene: LoadedEditorScene? = null
    private var viewerYawDegrees = 0f
    private var disposed = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var relayConfig = initialRelayConfig
    private val relayBridge = PetRelaySyncBridge<CharacterBase>(
        clientId = relayConfig.clientId,
        sendText = { text -> relayClient.sendText(text) },
        applyRemoteState = { character, state ->
            character.applyRemoteStatus(RelayToolStatus(character.harnessTool, state))
        },
        dispatchToMain = { block ->
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!disposed) block()
            } else {
                mainHandler.post { if (!disposed) block() }
            }
        },
        logger = { message -> Log.i(TAG, message) },
        applyRemoteStatus = CharacterBase::applyRemoteStatus,
        onReminder = CharacterBase::onReminder,
    )
    private val relayClient: RelayWebSocketClient = RelayWebSocketClient(
        config = relayConfig,
        scope = scope,
        onOpen = { relayBridge.onConnected() },
        onDisconnected = { relayBridge.onDisconnected() },
        onTextMessage = relayBridge::onRawMessage,
        logger = { message -> Log.i(TAG, message) },
    )

    private val routes = PetGestureRoutes(
        resolve = { entity: Entity -> characterManager?.find(entity) },
        onTouch = CharacterBase::touch,
        start = { character -> characterManager?.beginGrab(character) },
        move = CharacterBase::moveGrab,
        end = CharacterBase::endGrab,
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

        override fun onGrabEnd(entity: Entity) = routes.grabEnd(entity)
    })

    fun startRelay() {
        if (!disposed) relayClient.connect()
    }

    fun updateRelaySettings(serverUrl: String, enabled: Boolean) {
        if (disposed || !RelayAddressParser.isValidWsUrl(serverUrl)) return
        if (!enabled || serverUrl.trim() != relayConfig.serverUrl) relayBridge.resetTasks()
        relayConfig = relayConfig.copy(serverUrl = serverUrl.trim(), enabled = enabled)
        relayClient.updateConfig(relayConfig)
    }

    fun syncCharacters(slots: List<CharacterSlot>) {
        if (disposed) return
        desiredSlots = slots.toList()
        characterManager?.sync(desiredSlots)
    }

    fun attach(view: SpatialViewContent) {
        if (view === content || disposed) return
        loader.close()
        releaseLoadedScene()
        content = view
        layouts = VolumeBoundsCacheTracker()
        loader = newLoader()
        load(view)
    }

    fun retryLoad() {
        val view = content ?: return
        if (disposed || loadState == PetModelLoadState.LOADING) return
        if (loadState == PetModelLoadState.READY) {
            characterManager?.retryFailedCharacters(desiredSlots)
            return
        }
        loader.close()
        releaseLoadedScene()
        layouts.invalidate()
        loader = newLoader()
        load(view)
    }

    private fun newLoader() = PetLoadCoordinator(scope) { loadState = it }

    private fun load(view: SpatialViewContent) {
        loader.start(
            onFailure = { error ->
                releaseLoadedScene()
                Log.w(TAG, "Editor scene load failed.", error)
            },
        ) {
            // A replacement view waits for any cancelled native load to finish its rollback.
            loadMutex.withLock { loadScene(view) }
        }
    }

    private suspend fun loadScene(view: SpatialViewContent) {
        val attempt = LoadedEditorScene(view)
        try {
            val bundle = withContext(NonCancellable) {
                withContext(Dispatchers.IO) { AssetBundle.load(EDITOR_BUNDLE_URI) }.also { attempt.bundle = it }
            }
            currentCoroutineContext().ensureActive()
            val root = loadEntityWithRollbackSafety(
                loadEntity = {
                    try {
                        bundle.loadModelSuspend(attempt.modelKey)
                    } catch (error: ResourceLoadingException) {
                        // Interactive Editor builds use Scenes as the root, CLI packs use Sources.
                        if (error.errorCode != ResourceLoadingException.ResourceErrorCode.NO_ENTRY) throw error
                        attempt.modelKey = "Default"
                        bundle.loadModelSuspend(attempt.modelKey)
                    }
                },
                trackEntity = { attempt.root = it },
            )
            val entities = walkEditorScene(root) { it.getChildren().asList() }.toList()
            val anchor = checkNotNull(findCharacterAnchor(entities, Entity::getName) {
                it.components[AgentStateComponent::class.java] != null &&
                    it.components[InteractionComponent::class.java] != null &&
                    it.components[LocomotionComponent::class.java] != null
            }) { "Expected one '$EDITOR_CHARACTER_ANCHOR' with all three character components." }
            val parent = checkNotNull(anchor.getParent()) { "Character anchor must have a parent entity." }
            val transform = checkNotNull(anchor.components[TransformComponent::class.java])
            val position = transform.position
            val colliders = entities.filterTo(mutableSetOf()) { entity ->
                entity.components[CollisionComponent::class.java] != null &&
                    generateSequence(entity) { it.getParent() }.none { it == anchor }
            }
            val siblings = parent.getChildren().asList()
            val office = siblings.singleOrNull { it.getName() in setOf("MiniOffice", "MiniOffice_1") }
                ?.components?.get(TransformComponent::class.java)
            val officeScale = office?.scaleVector?.x?.takeIf { it.isFinite() && it > 0f } ?: 1f
            fun poses(kind: String) = officeMarkers(entities, kind, Entity::getName).mapNotNull { (index, marker) ->
                marker.poseRelativeTo(parent)?.let { index to it }
            }.toMap()
            val scene = CharacterScene(
                context = context,
                scope = scope,
                compositionContext = compositionContext,
                parent = parent,
                officeScale = officeScale,
                anchorPose = SpatialVec3(position.x, position.y, position.z).toPose(transform.eulerAngles.yaw),
                desks = poses("Worker"),
                relaxSpots = poses("Relax").values.toList(),
                screens = officeMarkers(entities, "Screen", Entity::getName),
                agentTemplate = checkNotNull(anchor.components[AgentStateComponent::class.java]),
                interactionTemplate = checkNotNull(anchor.components[InteractionComponent::class.java]),
                locomotionTemplate = checkNotNull(anchor.components[LocomotionComponent::class.java]),
                colliders = colliders,
                interaction = interaction,
            )
            val manager = CharacterManager(scene, catalog, relayBridge::updateBindings) { id, pose ->
                if (!disposed && loadedScene === attempt) {
                    desiredSlots = desiredSlots.map { if (it.instanceId == id) it.copy(pose = pose) else it }
                    onCharacterPoseChanged(id, pose)
                }
            }
            attempt.parent = parent
            attempt.manager = manager

            currentCoroutineContext().ensureActive()
            view.addEntity(root)
            applyBounds(attempt)
            loadedScene = attempt
            characterManager = manager
            manager.updateViewerYaw(viewerYawDegrees)
            manager.sync(desiredSlots)
            attachWorkerScreens(scene, manager, relayConnectionState, relayBridge.workerStates)
            Log.i(TAG, "Editor scene '${attempt.modelKey}' ready with ${colliders.size} authored support colliders.")
        } catch (error: Throwable) {
            if (loadedScene === attempt) releaseLoadedScene() else releaseScene(attempt)
            throw error
        }
    }

    fun updateBounds(
        view: SpatialViewContent,
        windowLayout: VolumeLayoutSnapshot,
        viewLayout: VolumeLayoutSnapshot,
    ) {
        if (disposed) return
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
        val region = measured ?: editorVolume.takeIf { layouts.lastAppliedKey == null } ?: return
        val origin = scene.view.localSpatialCoordinateSpace.origin
        val corners = region.corners().map {
            origin.convertPositionTo(Vector3(it.x, it.y, it.z), scene.parent)
        }
        val min = SpatialVec3(corners.minOf { it.x }, corners.minOf { it.y }, corners.minOf { it.z })
        val max = SpatialVec3(corners.maxOf { it.x }, corners.maxOf { it.y }, corners.maxOf { it.z })
        scene.manager?.updateVolume(VolumeRegionMeters(min, max))
        if (measured != null) layouts.markApplied(key)
    }

    fun updateViewerYawDegrees(yawDegrees: Float) {
        if (disposed || !yawDegrees.isFinite()) return
        viewerYawDegrees = yawDegrees
        characterManager?.updateViewerYaw(yawDegrees)
    }

    fun moveGrab(entity: Entity?, deltaPixels: Offset3D) {
        val view = content ?: return
        if (!disposed) interaction.handleGrabMove(entity, deltaPixels, view)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        loader.close()
        releaseLoadedScene()
        relayClient.close()
        mainHandler.removeCallbacksAndMessages(null)
        content = null
    }

    private fun releaseLoadedScene() {
        val scene = loadedScene ?: return
        loadedScene = null
        try {
            releaseScene(scene)
        } finally {
            characterManager = null
        }
    }

    private fun releaseScene(scene: LoadedEditorScene) {
        scene.manager?.close()
        scene.root?.let { root ->
            runCatching { scene.view.removeEntity(root) }
            runCatching { root.destroy(true) }
        }
        scene.bundle?.let { bundle ->
            runCatching { bundle.releaseModel(scene.modelKey) }
            runCatching { bundle.close() }
        }
    }

    private class LoadedEditorScene(val view: SpatialViewContent) {
        var modelKey = EDITOR_SCENE_KEY
        var bundle: AssetBundle? = null
        var root: Entity? = null
        var parent: Entity? = null
        var manager: CharacterManager? = null
    }
}

internal class PetGestureRoutes<T, C>(
    private val resolve: (T) -> C?,
    private val onTouch: (C, Int) -> Unit,
    private val start: (C) -> Unit,
    private val move: (C, SpatialVec3) -> Unit,
    private val end: (C) -> Unit,
) {
    fun touch(entity: T, count: Int) {
        resolve(entity)?.let { onTouch(it, count) }
    }

    fun grabStart(entity: T) {
        resolve(entity)?.let(start)
    }

    fun grabMove(entity: T, delta: SpatialVec3) {
        resolve(entity)?.let { move(it, delta) }
    }

    fun grabEnd(entity: T) {
        resolve(entity)?.let(end)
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
