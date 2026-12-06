package com.sprixel.spatialpet.pet.state

import android.content.res.AssetManager
import android.util.Log
import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.animation.AnimationPlaybackController
import com.pico.spatial.core.ecs.resource.AnimationResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.sprixel.spatialpet.pet.components.AgentStateComponent
import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.pet.config.PetProfileConfigParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Result returned by [AgentStateSystem.loadPet] for downstream collider/bounds wiring.
 */
data class LoadedPetVisual(
    val normalizedHalfExtents: Vector3,
    val petId: String = "",
    val defaultHarnessTool: String = "",
)

/**
 * Pure Kotlin state machine and NLA animation clip selector for [AgentStateSystem].
 *
 * Transient states ([PetState.isTransient], driven by [PetState.defaultDurationSeconds])
 * automatically return to [PetState.IDLE] or the latest [remoteBaseState] after their configured
 * duration elapses in [tick].
 */
class PetAnimationStateMachine(
    initialState: PetState = PetState.IDLE,
) {
    var currentState: PetState = initialState
        private set

    var remoteBaseState: PetState =
        if (initialState.isTransient) PetState.IDLE else initialState
        private set

    var locallyHeld: Boolean = false
        private set

    private var remainingDurationSeconds: Float? = initialState.defaultDurationSeconds
    private var localReactionActive: Boolean =
        initialState.isTransient && initialState.category == PetStateCategory.INTERACTION

    val hasActiveTimer: Boolean
        get() = remainingDurationSeconds != null

    val remainingTimerSeconds: Float?
        get() = remainingDurationSeconds

    /**
     * Marks the pet as physically held by the user, taking highest priority over remote states
     * and local transient reactions until [releaseHold] is called.
     */
    fun beginHold() {
        locallyHeld = true
        currentState = PetState.HELD
        remainingDurationSeconds = null
        localReactionActive = false
    }

    /**
     * Transitions locally to [newState].
     *
     * - [PetState.HELD] enters physical hold via [beginHold].
     * - Other states are ignored while [locallyHeld] is active.
     * - If [durationSeconds] is finite and positive, uses it as the auto-return timer; otherwise
     *   uses [PetState.defaultDurationSeconds] (or remains sustained until the next transition
     *   when `null`).
     */
    fun transitionTo(
        newState: PetState,
        durationSeconds: Float? = null,
    ) {
        if (newState == PetState.HELD) {
            beginHold()
            return
        }
        if (locallyHeld) return
        val resolvedDuration =
            if (durationSeconds != null) {
                if (durationSeconds.isFinite() && durationSeconds > 0f) durationSeconds else null
            } else {
                newState.defaultDurationSeconds
            }
        applyActiveState(
            newState = newState,
            durationSeconds = resolvedDuration,
            isLocalReaction = resolvedDuration != null && newState.category == PetStateCategory.INTERACTION,
        )
    }

    /**
     * Applies a remote state update from the relay server.
     *
     * Sustained updates replace [remoteBaseState]. Timed harness updates reset it to [PetState.IDLE],
     * and timed interaction updates preserve it. Local holds and timed local reactions take
     * priority over all remote playback. During a timed remote interaction, sustained updates take
     * effect when the reaction expires.
     */
    fun applyRemoteState(state: PetState) {
        val isRemoteReaction = state.isTransient && state.category == PetStateCategory.INTERACTION
        if (!isRemoteReaction) {
            remoteBaseState = if (state.isTransient) PetState.IDLE else state
        }
        if (locallyHeld || localReactionActive) return
        if (!state.isTransient && hasActiveTimer && currentState.category == PetStateCategory.INTERACTION) return

        applyActiveState(
            newState = state,
            durationSeconds = state.defaultDurationSeconds,
            isLocalReaction = false,
        )
    }

    /**
     * Releases an active local [beginHold] grab back to the latest [remoteBaseState].
     */
    fun releaseHold() {
        if (!locallyHeld) return
        locallyHeld = false
        applyActiveState(
            newState = remoteBaseState,
            durationSeconds = null,
            isLocalReaction = false,
        )
    }

    private fun applyActiveState(
        newState: PetState,
        durationSeconds: Float?,
        isLocalReaction: Boolean,
    ) {
        currentState = newState
        remainingDurationSeconds = durationSeconds
        localReactionActive = isLocalReaction
    }

    /**
     * Advances any active reaction timer by [dtSeconds], ignoring non-finite or non-positive deltas.
     */
    fun tick(dtSeconds: Float): PetState {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f) {
            return currentState
        }
        val remaining = remainingDurationSeconds ?: return currentState
        val updated = remaining - dtSeconds
        if (updated <= 0f) {
            remainingDurationSeconds = null
            localReactionActive = false
            currentState = remoteBaseState
        } else {
            remainingDurationSeconds = updated
        }
        return currentState
    }

    /**
     * Resolves the canonical clip name in [availableClips] for [state] using [config]:
     * 1. Match `config.resolveAnimationClip(state)` (which already defaults blank/missing entries
     *    to `config.defaultAnimation`), case-insensitively.
     * 2. If that clip does not exist in [availableClips], fall back to `config.defaultAnimation`.
     * 3. If still not found, fall back to the first clip in [availableClips] (or `null` if empty).
     */
    fun resolveTargetClip(
        config: PetProfileConfig,
        availableClips: Set<String>,
        state: PetState = currentState,
    ): String? {
        if (availableClips.isEmpty()) return null

        val configuredClip = config.resolveAnimationClip(state)
        findMatchingClip(availableClips, configuredClip)?.let { return it }

        findMatchingClip(availableClips, config.defaultAnimation)?.let { return it }

        return availableClips.firstOrNull()
    }

    companion object {
        private fun findMatchingClip(
            availableClips: Set<String>,
            targetName: String,
        ): String? {
            val trimmed = targetName.trim()
            if (trimmed.isEmpty()) return null
            return availableClips.firstOrNull { it.trim().equals(trimmed, ignoreCase = true) }
        }
    }
}

internal data class RawModelBounds(
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
) {
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    val depth: Float get() = maxZ - minZ

    fun isValid(): Boolean =
        minX.isFinite() &&
            minY.isFinite() &&
            minZ.isFinite() &&
            maxX.isFinite() &&
            maxY.isFinite() &&
            maxZ.isFinite() &&
            height > MIN_VALID_HEIGHT_METERS &&
            width >= 0f &&
            depth >= 0f

    companion object {
        private const val MIN_VALID_HEIGHT_METERS = 1e-4f
        val UNIT_FALLBACK =
            RawModelBounds(
                minX = -0.4f,
                minY = 0f,
                minZ = -0.4f,
                maxX = 0.4f,
                maxY = 1f,
                maxZ = 0.4f,
            )
    }
}

internal data class ModelNormalization(
    val uniformScale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val offsetZ: Float,
    val halfWidth: Float,
    val halfHeight: Float,
    val halfDepth: Float,
)

/**
 * Computes uniform height scaling (~10 cm), floor-flush (`y = 0`) centering offset, and
 * normalized half-extents for a loaded GLB model facing `+Z`.
 */
internal fun computeModelNormalization(
    rawBounds: RawModelBounds,
    targetHeightMeters: Float,
): ModelNormalization {
    require(rawBounds.isValid()) { "rawBounds must be finite with positive height: $rawBounds" }
    require(targetHeightMeters.isFinite() && targetHeightMeters > 0f) {
        "targetHeightMeters must be finite and positive: $targetHeightMeters"
    }

    val uniformScale = targetHeightMeters / rawBounds.height
    val centerX = (rawBounds.minX + rawBounds.maxX) * 0.5f
    val centerZ = (rawBounds.minZ + rawBounds.maxZ) * 0.5f

    val offsetX = -centerX * uniformScale
    val offsetY = -rawBounds.minY * uniformScale
    val offsetZ = -centerZ * uniformScale

    val minHorizontalHalf = targetHeightMeters * 0.25f
    val halfWidth = max(rawBounds.width * uniformScale * 0.5f, minHorizontalHalf)
    val halfHeight = targetHeightMeters * 0.5f
    val halfDepth = max(rawBounds.depth * uniformScale * 0.5f, minHorizontalHalf)

    return ModelNormalization(
        uniformScale = uniformScale,
        offsetX = offsetX,
        offsetY = offsetY,
        offsetZ = offsetZ,
        halfWidth = halfWidth,
        halfHeight = halfHeight,
        halfDepth = halfDepth,
    )
}

/**
 * Tracks the currently playing clip name and prevents redundant controller restart when a new
 * state resolves to the exact same NLA clip name.
 */
internal class ClipPlaybackTracker<C>(
    private val stopAndClose: (C) -> Unit,
    private val startPlayback: (clipName: String) -> List<C>,
) {
    var activeClipName: String? = null
        private set
    private val activeControllers = mutableListOf<C>()

    fun syncToClip(targetClipName: String?): Boolean {
        if (targetClipName == null || targetClipName == activeClipName) {
            return false
        }
        stopAll()
        val started = startPlayback(targetClipName)
        activeControllers.addAll(started)
        activeClipName = targetClipName
        return true
    }

    fun stopAll() {
        val current = activeControllers.toList()
        activeControllers.clear()
        for (controller in current) {
            runCatching { stopAndClose(controller) }
        }
        activeClipName = null
    }
}

/**
 * Loads an entity inside [NonCancellable] and registers it immediately so coroutine cancellation
 * across dispatcher boundaries always triggers deterministic rollback.
 */
internal suspend fun <E> loadEntityWithRollbackSafety(
    loadEntity: suspend () -> E,
    trackEntity: (E) -> Unit,
): E {
    val loaded =
        withContext(NonCancellable) {
            loadEntity().also(trackEntity)
        }
    currentCoroutineContext().ensureActive()
    return loaded
}

/**
 * Independent ECS [System] that loads config-driven GLB pet visuals from [AgentStateComponent],
 * drives timed state transitions in [update], and dispatches NLA skeletal animations with
 * default-clip fallback and anti-twitch clip deduplication.
 */
class AgentStateSystem : System() {
    private val agentQueryCondition =
        EntityQueryCondition.hasComponent(AgentStateComponent::class.java)

    @MainThread
    override fun update(context: SceneUpdateContext) {
        val dt = context.deltaTime
        if (!dt.isFinite() || dt <= 0f) return

        val entities = context.scene.queryEntity(agentQueryCondition)
        for (entity in entities) {
            val record = records[entity.id] ?: continue
            val previousState = record.stateMachine.currentState
            val nextState = record.stateMachine.tick(dt)
            if (nextState != previousState) {
                syncAnimationPlayback(record)
                record.onStateChanged()
            }
        }
    }

    /**
     * Loads the GLB declared by [entity]'s [AgentStateComponent], normalizes it to
     * `config.targetHeightMeters` with floor grounding at `y = 0` facing `+Z`, collects all NLA
     * clips, and starts playback for `initialState`.
     */
    @MainThread
    suspend fun loadPet(
        entity: Entity,
        assets: AssetManager,
        onStateChanged: () -> Unit = {},
    ): LoadedPetVisual {
        val entityId = entity.id
        check(entityId !in records) { "Entity $entityId already owns a pet visual." }
        val stateComponent =
            entity.components[AgentStateComponent::class.java]
                ?: throw IllegalStateException("Entity $entityId is missing AgentStateComponent.")
        val configPath = stateComponent.configPath
        val initialState = PetState.fromStringOrDefault(stateComponent.initialState, PetState.IDLE)

        val config =
            withContext(Dispatchers.IO) {
                PetProfileConfigParser.loadFromAssets(assets, configPath)
            }

        var visualRoot: Entity? = null
        var playbackTracker: ClipPlaybackTracker<AnimationPlaybackController>? = null

        try {
            val loadedModel =
                loadEntityWithRollbackSafety(
                    loadEntity = { Entity.loadSuspend(config.glbAssetUri()) },
                    trackEntity = { visualRoot = it },
                )

            val rawBounds = measureRawBounds(loadedModel, config.glbAssetUri())
            val normalization =
                computeModelNormalization(
                    rawBounds = rawBounds,
                    targetHeightMeters = config.targetHeightMeters,
                )

            loadedModel.components[TransformComponent::class.java]?.apply {
                setPosition(Vector3(normalization.offsetX, normalization.offsetY, normalization.offsetZ))
                setEulerAngles(EulerAngles(0f, 0f, 0f))
                setScaleVector(
                    Vector3(
                        normalization.uniformScale,
                        normalization.uniformScale,
                        normalization.uniformScale,
                    ),
                )
            }

            check(entity.addChild(loadedModel)) { "Could not attach the GLB to entity $entityId." }

            val (clipTargets, availableClips) = collectClipTargets(loadedModel)
            if (availableClips.isEmpty()) {
                Log.w(TAG, "No playable NLA clips found for pet '${config.id}' (${config.glbAssetUri()}).")
            }

            val tracker =
                ClipPlaybackTracker<AnimationPlaybackController>(
                    stopAndClose = ::closeControllerSafely,
                    startPlayback = { clipName ->
                        startClipPlayback(
                            config = config,
                            clipTargets = clipTargets,
                            clipName = clipName,
                        )
                    },
                )
            playbackTracker = tracker

            val stateMachine = PetAnimationStateMachine(initialState = initialState)
            val record =
                PetVisualRecord(
                    config = config,
                    visualRoot = loadedModel,
                    stateMachine = stateMachine,
                    availableClips = availableClips,
                    playbackTracker = tracker,
                    onStateChanged = onStateChanged,
                )

            records[entityId] = record
            syncAnimationPlayback(record)

            return LoadedPetVisual(
                normalizedHalfExtents =
                    Vector3(
                        normalization.halfWidth,
                        normalization.halfHeight,
                        normalization.halfDepth,
                    ),
                petId = config.id,
                defaultHarnessTool = config.defaultHarnessTool,
            )
        } catch (t: Throwable) {
            records.remove(entityId)
            runCatching { playbackTracker?.stopAll() }
            runCatching { visualRoot?.destroy(true) }
            throw t
        }
    }

    /**
     * Returns the current [PetState] for [entity], falling back to its [AgentStateComponent]
     * `initialState` or [PetState.IDLE] if no visual is currently loaded.
     */
    @MainThread
    fun getState(entity: Entity): PetState {
        val active = records[entity.id]
        if (active != null) {
            return active.stateMachine.currentState
        }
        val rawInitial = entity.components[AgentStateComponent::class.java]?.initialState
        return PetState.fromStringOrDefault(rawInitial, PetState.IDLE)
    }

    /**
     * Begins a local physical hold on [entity], taking highest priority until [releaseHold].
     */
    @MainThread
    fun beginHold(entity: Entity) {
        val record = records[entity.id]
        if (record == null) {
            Log.w(TAG, "Ignoring beginHold for unloaded entity ${entity.id}.")
            return
        }
        val previousState = record.stateMachine.currentState
        record.stateMachine.beginHold()
        syncAnimationPlayback(record)
        if (record.stateMachine.currentState != previousState) record.onStateChanged()
    }

    /**
     * Requests a discrete local transition to [state] for [entity] and updates its skeletal
     * animation only if the resolved clip name differs from the currently playing clip.
     */
    @MainThread
    fun requestState(
        entity: Entity,
        state: PetState,
    ) {
        val record = records[entity.id]
        if (record == null) {
            Log.w(TAG, "Ignoring requestState($state) for unloaded entity ${entity.id}.")
            return
        }
        val previousState = record.stateMachine.currentState
        record.stateMachine.transitionTo(state)
        syncAnimationPlayback(record)
        if (record.stateMachine.currentState != previousState) record.onStateChanged()
    }

    /**
     * Applies a remote state update to [entity], deferring visual changes during local interaction.
     */
    @MainThread
    fun applyRemoteState(
        entity: Entity,
        state: PetState,
    ) {
        val record = records[entity.id]
        if (record == null) {
            Log.w(
                TAG,
                "Ignoring applyRemoteState($state) for unloaded entity ${entity.id}.",
            )
            return
        }
        val previousState = record.stateMachine.currentState
        record.stateMachine.applyRemoteState(state)
        syncAnimationPlayback(record)
        if (record.stateMachine.currentState != previousState) record.onStateChanged()
    }

    /**
     * Releases an active local [beginHold] grab for [entity], restoring its latest remote base
     * state.
     */
    @MainThread
    fun releaseHold(entity: Entity) {
        val record = records[entity.id]
        if (record == null) {
            Log.w(TAG, "Ignoring releaseHold for unloaded entity ${entity.id}.")
            return
        }
        val previousState = record.stateMachine.currentState
        record.stateMachine.releaseHold()
        syncAnimationPlayback(record)
        if (record.stateMachine.currentState != previousState) record.onStateChanged()
    }

    /**
     * Returns the current remote base state recorded for [entity], defaulting to [PetState.IDLE].
     */
    @MainThread
    fun getRemoteBaseState(entity: Entity): PetState =
        records[entity.id]?.stateMachine?.remoteBaseState ?: PetState.IDLE

    /**
     * Stops active animation controllers and destroys the loaded visual subtree for [entity].
     */
    @MainThread
    fun unloadPet(entity: Entity) {
        val record = records.remove(entity.id) ?: return
        disposeRecordSafely(record)
    }

    private data class SkinnedClipTarget(
        val targetEntity: Entity,
        val clipsByLowerName: Map<String, AnimationResource>,
    )

    private class PetVisualRecord(
        val config: PetProfileConfig,
        val visualRoot: Entity,
        val stateMachine: PetAnimationStateMachine,
        val availableClips: Set<String>,
        val playbackTracker: ClipPlaybackTracker<AnimationPlaybackController>,
        val onStateChanged: () -> Unit,
    )

    @MainThread
    private fun syncAnimationPlayback(record: PetVisualRecord) {
        val state = record.stateMachine.currentState
        val targetClip =
            record.stateMachine.resolveTargetClip(
                config = record.config,
                availableClips = record.availableClips,
                state = state,
            )
        if (targetClip == null) {
            Log.w(
                TAG,
                "No animation clip available for pet '${record.config.id}' in state $state.",
            )
            return
        }
        record.playbackTracker.syncToClip(targetClip)
    }

    @MainThread
    private fun disposeRecordSafely(record: PetVisualRecord) {
        runCatching { record.playbackTracker.stopAll() }
        runCatching { record.visualRoot.destroy(true) }
    }

    @MainThread
    private fun measureRawBounds(
        loadedModel: Entity,
        assetUri: String,
    ): RawModelBounds {
        val measured =
            runCatching {
                val box = loadedModel.getVisualBounds(loadedModel, true, false)
                if (box.isEmpty()) {
                    null
                } else {
                    val min = box.min
                    val max = box.max
                    RawModelBounds(
                        minX = min.x,
                        minY = min.y,
                        minZ = min.z,
                        maxX = max.x,
                        maxY = max.y,
                        maxZ = max.z,
                    )
                }
            }.getOrElse { error ->
                Log.w(TAG, "Failed reading visual bounds for '$assetUri'; using unit fallback.", error)
                null
            }

        return if (measured != null && measured.isValid()) {
            measured
        } else {
            Log.w(TAG, "Empty/invalid visual bounds for '$assetUri'; using unit fallback.")
            RawModelBounds.UNIT_FALLBACK
        }
    }

    @MainThread
    private fun collectClipTargets(
        loadedModel: Entity,
    ): Pair<List<SkinnedClipTarget>, Set<String>> {
        val skinnedEntities = loadedModel.findSkinnedMeshEntity(true)
        val candidates =
            if (skinnedEntities.isNotEmpty()) {
                skinnedEntities.toList()
            } else {
                listOf(loadedModel)
            }

        val targets = mutableListOf<SkinnedClipTarget>()
        val availableClips = linkedSetOf<String>()

        for (target in candidates) {
            val resources = target.getAnimationResources()
            if (resources.isEmpty()) continue
            val clipsByLowerName = linkedMapOf<String, AnimationResource>()
            for (resource in resources) {
                val rawName = resource.getName()
                val normalizedKey = rawName.trim().lowercase()
                if (normalizedKey.isEmpty()) continue
                if (!clipsByLowerName.containsKey(normalizedKey)) {
                    clipsByLowerName[normalizedKey] = resource
                }
                availableClips.add(rawName)
            }
            if (clipsByLowerName.isNotEmpty()) {
                targets.add(SkinnedClipTarget(targetEntity = target, clipsByLowerName = clipsByLowerName))
            }
        }

        return targets to availableClips
    }

    @MainThread
    private fun startClipPlayback(
        config: PetProfileConfig,
        clipTargets: List<SkinnedClipTarget>,
        clipName: String,
    ): List<AnimationPlaybackController> {
        val normalizedKey = clipName.trim().lowercase()
        val controllers = mutableListOf<AnimationPlaybackController>()

        for (target in clipTargets) {
            val clip = target.clipsByLowerName[normalizedKey] ?: continue
            runCatching {
                val controller = target.targetEntity.playAnimation(clip)
                if (controller.valid) {
                    controllers.add(controller)
                } else {
                    controller.close()
                }
            }.onFailure { error ->
                Log.w(
                    TAG,
                    "Failed starting clip '$clipName' for pet '${config.id}' on '${target.targetEntity.getName()}'.",
                    error,
                )
            }
        }
        if (controllers.isNotEmpty()) {
            Log.i(TAG, "Started clip '$clipName' for pet '${config.id}' on ${controllers.size} target(s).")
        }
        return controllers
    }

    @MainThread
    private fun closeControllerSafely(controller: AnimationPlaybackController) {
        if (!controller.valid) return
        runCatching { controller.stop() }
        runCatching { controller.close() }
    }

    private companion object {
        private const val TAG = "SpatialPetAgentState"

        // Shared across System.register()-created instances and caller-held instances on @MainThread.
        private val records = mutableMapOf<Long, PetVisualRecord>()
    }
}
