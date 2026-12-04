package com.sprixel.spatialpet.pet.scene

import android.util.Log
import androidx.annotation.MainThread
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.ecs.PetAgentComponent
import com.sprixel.spatialpet.pet.locomotion.PetLocomotionController
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.model.GlbPetModelProvider
import com.sprixel.spatialpet.pet.model.PetModelHandle
import com.sprixel.spatialpet.pet.model.PetModelProvider
import com.sprixel.spatialpet.pet.state.PetBehaviorMode
import com.sprixel.spatialpet.pet.state.PetStateSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lifecycle state of asynchronous pet model construction inside [PetSceneController].
 */
enum class PetModelLoadState {
    IDLE,
    LOADING,
    READY,
    FAILED,
}

/**
 * Validates that all three components of a raw gesture [Offset3D] are finite before entering
 * [com.sprixel.spatialpet.pet.state.PetState.HELD] or constructing an SDK [Vector3].
 */
internal fun toFinitePixelOffsetOrNull(offset: Offset3D): SpatialVec3? =
    toFinitePixelOffsetOrNull(offset.x, offset.y, offset.z)

internal fun toFinitePixelOffsetOrNull(
    x: Float,
    y: Float,
    z: Float,
): SpatialVec3? =
    if (x.isFinite() && y.isFinite() && z.isFinite()) {
        SpatialVec3(x = x, y = y, z = z)
    } else {
        null
    }

/**
 * Guards SDK [Vector3] construction and meter conversion against non-finite (`NaN`/`Infinity`)
 * raw gesture inputs and rejects non-finite converted outputs.
 */
internal inline fun convertFinitePixelDeltaToMeters(
    deltaPx: Offset3D,
    convertToMeters: (x: Float, y: Float, z: Float) -> SpatialVec3,
): SpatialVec3? {
    val finitePx = toFinitePixelOffsetOrNull(deltaPx) ?: return null
    val converted = convertToMeters(finitePx.x, finitePx.y, finitePx.z)
    return converted.takeIf { it.isFinite() }
}

/**
 * Pure-Kotlin coordinator governing asynchronous pet model loading, retry eligibility, and
 * live-window cancellation recovery.
 *
 * - When the container is still alive (`!isDisposed`, active generation, and active host scope) and
 *   the loader throws [CancellationException] internally, transitions to [PetModelLoadState.FAILED]
 *   so [retryLoad] remains available before rethrowing [CancellationException].
 * - When the container is disposing or its host scope is shutting down, propagates
 *   [CancellationException] without transitioning to [PetModelLoadState.FAILED].
 */
internal class PetModelLoadCoordinator<T>(
    private val disposeHandle: (T) -> Unit,
    private val onStateChanged: (PetModelLoadState, Throwable?) -> Unit = { _, _ -> },
) {
    var state: PetModelLoadState = PetModelLoadState.IDLE
        private set
    var lastError: Throwable? = null
        private set
    var isDisposed: Boolean = false
        private set

    private var loadingJob: Job? = null
    private var activeGeneration: Long = 0L

    fun canRetry(): Boolean =
        !isDisposed && state != PetModelLoadState.LOADING && state != PetModelLoadState.READY

    fun startLoad(
        scope: CoroutineScope,
        loader: suspend () -> T,
        onAttach: (T) -> Unit,
        onFailureCleanup: () -> Unit = {},
        onFailureLogged: (Throwable) -> Unit = {},
    ): Boolean {
        if (isDisposed) return false
        val generation = ++activeGeneration
        loadingJob?.cancel()
        updateState(PetModelLoadState.LOADING, null)

        loadingJob =
            scope.launch {
                var builtHandle: T? = null
                try {
                    val handle = loader()
                    builtHandle = handle
                    currentCoroutineContext().ensureActive()
                    if (isDisposed || generation != activeGeneration) {
                        builtHandle = null
                        runCatching { disposeHandle(handle) }
                        return@launch
                    }

                    onAttach(handle)
                    builtHandle = null // Ownership transferred to caller
                    updateState(PetModelLoadState.READY, null)
                } catch (cancelled: CancellationException) {
                    builtHandle?.let {
                        builtHandle = null
                        runCatching { disposeHandle(it) }
                    }
                    val hostScopeActive = scope.coroutineContext[Job]?.isActive != false
                    if (!isDisposed && generation == activeGeneration && hostScopeActive) {
                        onFailureCleanup()
                        updateState(PetModelLoadState.FAILED, cancelled)
                        onFailureLogged(cancelled)
                    }
                    throw cancelled
                } catch (t: Throwable) {
                    builtHandle?.let {
                        builtHandle = null
                        runCatching { disposeHandle(it) }
                    }
                    if (!isDisposed && generation == activeGeneration) {
                        onFailureCleanup()
                        updateState(PetModelLoadState.FAILED, t)
                        onFailureLogged(t)
                    }
                } finally {
                    builtHandle?.let {
                        builtHandle = null
                        runCatching { disposeHandle(it) }
                    }
                }
            }
        return true
    }

    fun retryLoad(
        scope: CoroutineScope,
        loader: suspend () -> T,
        onAttach: (T) -> Unit,
        onFailureCleanup: () -> Unit = {},
        onFailureLogged: (Throwable) -> Unit = {},
    ): Boolean {
        if (!canRetry()) return false
        return startLoad(
            scope = scope,
            loader = loader,
            onAttach = onAttach,
            onFailureCleanup = onFailureCleanup,
            onFailureLogged = onFailureLogged,
        )
    }

    fun dispose() {
        if (isDisposed) return
        isDisposed = true
        activeGeneration++
        loadingJob?.cancel()
        loadingJob = null
        state = PetModelLoadState.IDLE
        lastError = null
    }

    private fun updateState(
        newState: PetModelLoadState,
        error: Throwable?,
    ) {
        state = newState
        lastError = error
        onStateChanged(newState, error)
    }
}

/**
 * Owns the SpatialPet Entity hierarchy, [PetModelProvider] lifecycle, measured volume bounds,
 * and direct spatial drag translation inside a Shared Space Volumetric [SpatialView].
 *
 * All Entity/Component mutations execute strictly on @MainThread.
 */
class PetSceneController(
    private val modelProvider: PetModelProvider = GlbPetModelProvider(),
    private val locomotionController: PetLocomotionController = PetLocomotionController(),
) {
    private var attachedContent: SpatialViewContent? = null
    private var attachedScope: CoroutineScope? = null
    private var placementOwner: Entity? = null
    private var modelHandle: PetModelHandle? = null
    private var agentComponent: PetAgentComponent? = null
    private var convertPixelDeltaToMeters: ((Offset3D) -> SpatialVec3?)? = null
    private var onSnapshotChangedCallback: ((PetStateSnapshot) -> Unit)? = null
    private var onLoadStateChangedCallback: ((PetModelLoadState, Throwable?) -> Unit)? = null

    private val boundsTracker = VolumeBoundsCacheTracker()
    private val loadCoordinator =
        PetModelLoadCoordinator<PetModelHandle>(
            disposeHandle = { handle -> handle.dispose() },
            onStateChanged = { state, error ->
                onLoadStateChangedCallback?.invoke(state, error)
            },
        )

    private var isDraggingPet: Boolean = false
    private var disposed: Boolean = false

    val currentSnapshot: PetStateSnapshot
        get() = locomotionController.snapshot

    val loadState: PetModelLoadState
        get() = loadCoordinator.state

    val lastLoadError: Throwable?
        get() = loadCoordinator.lastError

    @MainThread
    fun attach(
        content: SpatialViewContent,
        scope: CoroutineScope,
        onSnapshotChanged: (PetStateSnapshot) -> Unit,
        onLoadStateChanged: ((PetModelLoadState, Throwable?) -> Unit)? = null,
    ) {
        if (disposed || placementOwner != null) return
        attachedContent = content
        attachedScope = scope
        onSnapshotChangedCallback = onSnapshotChanged
        onLoadStateChangedCallback = onLoadStateChanged

        val owner = Entity().apply { setName("pet_placement_owner") }
        content.addEntity(owner)
        placementOwner = owner

        // Convert finite incremental pixel drag offsets to right-handed container meters using SDK API.
        convertPixelDeltaToMeters = { deltaPx ->
            convertFinitePixelDeltaToMeters(deltaPx) { px, py, pz ->
                val localSpace = content.localSpatialCoordinateSpace
                val origin = content.convertPosition(Vector3.ZERO, ViewCoordinateSpace.Local, localSpace)
                val end =
                    content.convertPosition(
                        Vector3(px, py, pz),
                        ViewCoordinateSpace.Local,
                        localSpace,
                    )
                SpatialVec3(
                    x = end.x - origin.x,
                    y = end.y - origin.y,
                    z = end.z - origin.z,
                )
            }
        }

        launchModelLoad()
    }

    /**
     * Retries model loading after a prior [PetModelLoadState.FAILED] attempt.
     */
    @MainThread
    fun retryLoad(): Boolean {
        if (disposed || !loadCoordinator.canRetry()) {
            return false
        }
        val owner = placementOwner ?: return false
        val scope = attachedScope ?: return false
        if (attachedContent == null) return false

        clearModelInstance()
        return loadCoordinator.retryLoad(
            scope = scope,
            loader = { modelProvider.createPetModel() },
            onAttach = { handle -> attachLoadedModel(owner, handle) },
            onFailureCleanup = { clearModelInstance() },
            onFailureLogged = { error -> Log.e(TAG, "Failed to build pet model", error) },
        )
    }

    @MainThread
    fun updateBoundsIfNeeded(
        content: SpatialViewContent,
        windowLayout: VolumeLayoutSnapshot,
        spatialViewLayout: VolumeLayoutSnapshot,
    ) {
        if (disposed) return
        if (!boundsTracker.updateLayouts(windowLayout, spatialViewLayout)) return

        // Always cache the latest 3D layout dimensions so async model readiness can apply them
        // immediately without waiting for another Compose update pass.
        attachedContent = content
        applyCachedBoundsIfReady()
    }

    fun ownsHitEntity(hitEntity: Entity?): Boolean =
        modelHandle?.ownsHitEntity(hitEntity) == true

    @MainThread
    fun onDragStart(hitEntity: Entity?) {
        if (disposed || isDraggingPet || !ownsHitEntity(hitEntity)) return
        isDraggingPet = true
        val snapshot = locomotionController.beginDrag()
        modelHandle?.applyState(snapshot.state)
        publishSnapshot(snapshot)
    }

    @MainThread
    fun onDragDelta(
        hitEntity: Entity?,
        dragAmountPixels: Offset3D,
    ) {
        if (disposed) return
        if (toFinitePixelOffsetOrNull(dragAmountPixels) == null) return
        if (!isDraggingPet) {
            if (!ownsHitEntity(hitEntity)) return
            onDragStart(hitEntity)
        }
        val converter = convertPixelDeltaToMeters ?: return
        val deltaMeters = converter(dragAmountPixels) ?: return
        locomotionController.applyDragDeltaMeters(
            dx = deltaMeters.x,
            dy = deltaMeters.y,
            dz = deltaMeters.z,
        )
        syncRootTransformImmediate()
    }

    @MainThread
    fun onDragEnd() {
        if (disposed || !isDraggingPet) return
        isDraggingPet = false
        val snapshot = locomotionController.endDrag()
        modelHandle?.applyState(snapshot.state)
        syncRootTransformImmediate()
        publishSnapshot(snapshot)
    }

    @MainThread
    fun toggleWanderMode() {
        setAutoWanderEnabled(
            locomotionController.snapshot.behaviorMode != PetBehaviorMode.AUTONOMOUS_WANDER,
        )
    }

    @MainThread
    fun setAutoWanderEnabled(enabled: Boolean) {
        if (disposed) return
        val mode = if (enabled) PetBehaviorMode.AUTONOMOUS_WANDER else PetBehaviorMode.STAY_IDLE
        if (locomotionController.snapshot.behaviorMode == mode) return
        val snapshot = locomotionController.setBehaviorMode(mode)
        modelHandle?.applyState(snapshot.state)
        publishSnapshot(snapshot)
    }

    @MainThread
    fun resetToCenter() {
        if (disposed) return
        val snapshot = locomotionController.resetToCenter()
        modelHandle?.applyState(snapshot.state)
        syncRootTransformImmediate()
        publishSnapshot(snapshot)
    }

    @MainThread
    fun updateViewerYawDirectionDegrees(yawDegrees: Float) {
        if (disposed || !yawDegrees.isFinite()) return
        val rad = Math.toRadians(yawDegrees.toDouble())
        locomotionController.updateViewerDirection(
            dirX = sin(rad).toFloat(),
            dirZ = cos(rad).toFloat(),
        )
    }

    @MainThread
    fun updateViewerPosition(viewerPosition: SpatialVec3?) {
        if (disposed) return
        locomotionController.updateViewerPosition(viewerPosition, hasSource = true)
    }

    @MainThread
    fun clearViewerPose() {
        locomotionController.clearViewerPoseSource()
    }

    @MainThread
    fun dispose() {
        if (disposed) return
        disposed = true
        isDraggingPet = false
        loadCoordinator.dispose()
        clearModelInstance()
        convertPixelDeltaToMeters = null
        onSnapshotChangedCallback = null
        onLoadStateChangedCallback = null
        placementOwner?.destroy(true)
        placementOwner = null
        locomotionController.clearViewerPoseSource()
        attachedContent = null
        attachedScope = null
        boundsTracker.reset()
    }

    @MainThread
    private fun launchModelLoad() {
        val owner = placementOwner ?: return
        val scope = attachedScope ?: return

        clearModelInstance()
        loadCoordinator.startLoad(
            scope = scope,
            loader = { modelProvider.createPetModel() },
            onAttach = { handle -> attachLoadedModel(owner, handle) },
            onFailureCleanup = { clearModelInstance() },
            onFailureLogged = { error -> Log.e(TAG, "Failed to build pet model", error) },
        )
    }

    @MainThread
    private fun attachLoadedModel(
        owner: Entity,
        handle: PetModelHandle,
    ) {
        if (disposed || placementOwner !== owner) {
            handle.dispose()
            return
        }

        val initialPos = locomotionController.currentPosition
        handle.rootEntity.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(initialPos.x, initialPos.y, initialPos.z))
            setEulerAngles(EulerAngles(0f, locomotionController.currentYawDegrees, 0f))
        }

        val agent =
            PetAgentComponent(
                controller = locomotionController,
                modelHandle = handle,
                onSnapshotChanged = { snap -> onSnapshotChangedCallback?.invoke(snap) },
            )
        handle.rootEntity.components.set(agent)
        owner.addChild(handle.rootEntity)

        modelHandle = handle
        agentComponent = agent
        boundsTracker.invalidate()

        handle.applyState(locomotionController.snapshot.state)
        applyCachedBoundsIfReady()
        agent.publishSnapshotIfChanged(locomotionController.snapshot)
        Log.i(TAG, "Pet model attached via provider=${handle.providerId}")
    }

    @MainThread
    private fun applyCachedBoundsIfReady() {
        if (disposed) return
        val content = attachedContent ?: return
        val handle = modelHandle ?: return
        val pendingKey = boundsTracker.pendingKeyIfDirty() ?: return

        val measuredBounds =
            content.measureSafePetVolumeBounds(
                windowLayout = pendingKey.windowLayout,
                petMetrics = handle.metrics,
                marginMeters = 0.03f,
            ) ?: return

        val isInitialPlacement =
            boundsTracker.lastAppliedKey == null &&
                locomotionController.currentPosition == locomotionController.currentBounds.centerOnFloor
        locomotionController.updateBounds(measuredBounds)
        if (isInitialPlacement) locomotionController.resetToCenter()
        syncRootTransformImmediate()
        boundsTracker.markApplied(pendingKey)
        Log.i(
            TAG,
            "Measured pet volume bounds (conservative): X=[%.3f, %.3f] Y=[%.3f, %.3f] Z=[%.3f, %.3f] floorY=%.3f"
                .format(
                    measuredBounds.minX,
                    measuredBounds.maxX,
                    measuredBounds.minY,
                    measuredBounds.maxY,
                    measuredBounds.minZ,
                    measuredBounds.maxZ,
                    measuredBounds.floorY,
                ),
        )
    }

    @MainThread
    private fun clearModelInstance() {
        agentComponent?.onSnapshotChanged = null
        agentComponent?.controller = null
        agentComponent?.modelHandle = null
        agentComponent = null
        modelHandle?.dispose()
        modelHandle = null
    }

    @MainThread
    private fun syncRootTransformImmediate() {
        val root = modelHandle?.rootEntity ?: return
        val pos = locomotionController.currentPosition
        root.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(pos.x, pos.y, pos.z))
            setEulerAngles(EulerAngles(0f, locomotionController.currentYawDegrees, 0f))
        }
    }

    private fun publishSnapshot(snapshot: PetStateSnapshot) {
        val agent = agentComponent
        if (agent != null) {
            agent.publishSnapshotIfChanged(snapshot)
        } else {
            onSnapshotChangedCallback?.invoke(snapshot)
        }
    }

    companion object {
        private const val TAG = "SpatialPetScene"
    }
}
