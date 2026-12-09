package com.sprixel.spatialpet.pet.state

import android.content.res.AssetManager
import android.util.Log
import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.animation.AnimationPlayConfig
import com.pico.spatial.core.ecs.animation.AnimationPlaybackController
import com.pico.spatial.core.ecs.animation.AnimationTransitionMode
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
 * Snapshot of the pet's active state and remote status metadata for visual feedback (animations
 * and head-mounted status bubble).
 */
data class PetVisualStatus(
    val state: PetState = PetState.IDLE,
    val detail: String = "",
    val tool: String = "",
)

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
 * duration elapses in [tick]. Continuous [PetState.IDLE] time without interaction transitions to
 * [PetState.SLEEPY] after [idleToSleepySeconds], and any subsequent state update or local
 * interaction wakes it back up and resets the idle timer.
 */
class PetAnimationStateMachine(
    initialState: PetState = PetState.IDLE,
    private val idleToSleepySeconds: Float = DEFAULT_IDLE_TO_SLEEPY_SECONDS,
) {
    init {
        require(idleToSleepySeconds.isFinite() && idleToSleepySeconds > 0f) {
            "idleToSleepySeconds must be finite and positive: $idleToSleepySeconds"
        }
    }

    var currentState: PetState = initialState
        private set

    var currentDetail: String = ""
        private set

    var currentTool: String = ""
        private set

    var remoteBaseState: PetState =
        if (initialState.isTransient) PetState.IDLE else initialState
        private set

    var remoteBaseDetail: String = ""
        private set

    var remoteBaseTool: String = ""
        private set

    var locallyHeld: Boolean = false
        private set

    var idleElapsedSeconds: Float = 0f
        private set

    val visualStatus: PetVisualStatus
        get() = PetVisualStatus(state = currentState, detail = currentDetail, tool = currentTool)

    private var remainingDurationSeconds: Float? = initialState.defaultDurationSeconds
    private var localReactionActive: Boolean =
        initialState.isTransient && initialState.category == PetStateCategory.INTERACTION
    private var hasExplicitTimerOverride: Boolean = false

    var transientEntryEpoch: Long =
        if (initialState.isTransient && remainingDurationSeconds != null) 1L else 0L
        private set

    val hasActiveTimer: Boolean
        get() = remainingDurationSeconds != null

    val remainingTimerSeconds: Float?
        get() = remainingDurationSeconds

    /**
     * Marks the pet as physically held by the user, taking highest priority over remote states
     * and local transient reactions until [releaseHold] is called.
     */
    fun beginHold() {
        idleElapsedSeconds = 0f
        wakeUpSleepyBaseIfNeeded()
        locallyHeld = true
        currentState = PetState.HELD
        currentDetail = ""
        currentTool = ""
        remainingDurationSeconds = null
        localReactionActive = false
        hasExplicitTimerOverride = false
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
        idleElapsedSeconds = 0f
        if (locallyHeld) return
        wakeUpSleepyBaseIfNeeded()
        val isExplicitOverride = durationSeconds != null
        val resolvedDuration =
            if (isExplicitOverride) {
                if (durationSeconds.isFinite() && durationSeconds > 0f) durationSeconds else null
            } else {
                newState.defaultDurationSeconds
            }
        applyActiveState(
            newState = newState,
            durationSeconds = resolvedDuration,
            isLocalReaction = resolvedDuration != null && newState.category == PetStateCategory.INTERACTION,
            isExplicitTimerOverride = isExplicitOverride,
            detail = "",
            tool = "",
        )
    }

    /**
     * Applies a remote state update from the relay server.
     *
     * Sustained updates replace [remoteBaseState] and [remoteBaseDetail]. Timed harness updates
     * reset them to [PetState.IDLE] / `""`, and timed interaction updates preserve them. Local holds
     * and timed local reactions take priority over all remote playback. During a timed remote
     * interaction, sustained updates take effect when the reaction expires.
     */
    fun applyRemoteState(
        state: PetState,
        detail: String = "",
        tool: String = "",
    ) {
        idleElapsedSeconds = 0f
        val normalizedDetail = detail.trim()
        val normalizedTool = tool.trim()
        val isRemoteReaction = state.isTransient && state.category == PetStateCategory.INTERACTION
        if (state != PetState.SLEEPY) {
            wakeUpSleepyBaseIfNeeded()
        }
        if (!isRemoteReaction) {
            if (state.isTransient) {
                remoteBaseState = PetState.IDLE
                remoteBaseDetail = ""
                remoteBaseTool = normalizedTool
            } else {
                remoteBaseState = state
                remoteBaseDetail = normalizedDetail
                remoteBaseTool = normalizedTool
            }
        }
        if (locallyHeld || localReactionActive) return
        if (!state.isTransient && hasActiveTimer && currentState.category == PetStateCategory.INTERACTION) return

        applyActiveState(
            newState = state,
            durationSeconds = state.defaultDurationSeconds,
            isLocalReaction = false,
            isExplicitTimerOverride = false,
            detail = normalizedDetail,
            tool = normalizedTool,
        )
    }

    /**
     * Releases an active local [beginHold] grab back to the latest [remoteBaseState].
     */
    fun releaseHold() {
        if (!locallyHeld) return
        locallyHeld = false
        idleElapsedSeconds = 0f
        applyActiveState(
            newState = remoteBaseState,
            durationSeconds = null,
            isLocalReaction = false,
            isExplicitTimerOverride = false,
            detail = remoteBaseDetail,
            tool = remoteBaseTool,
        )
    }

    private fun wakeUpSleepyBaseIfNeeded() {
        if (remoteBaseState == PetState.SLEEPY) {
            remoteBaseState = PetState.IDLE
            remoteBaseDetail = ""
            remoteBaseTool = ""
        }
    }

    /**
     * Aligns an active default transient timer to the measured animation clip duration.
     *
     * Preserves explicit custom durations passed to [transitionTo] and ignores non-transient
     * states or out-of-range durations.
     */
    fun applyMeasuredClipDuration(durationSeconds: Float): Boolean {
        if (!currentState.isTransient || !hasActiveTimer || hasExplicitTimerOverride) {
            return false
        }
        if (!isValidMeasuredClipDuration(durationSeconds)) {
            return false
        }
        remainingDurationSeconds = durationSeconds
        return true
    }

    private fun applyActiveState(
        newState: PetState,
        durationSeconds: Float?,
        isLocalReaction: Boolean,
        isExplicitTimerOverride: Boolean,
        detail: String,
        tool: String,
    ) {
        currentState = newState
        currentDetail = detail
        currentTool = tool
        remainingDurationSeconds = durationSeconds
        localReactionActive = isLocalReaction
        hasExplicitTimerOverride = isExplicitTimerOverride
        if (newState.isTransient && durationSeconds != null) {
            transientEntryEpoch += 1L
        }
    }

    /**
     * Advances active transient timers and the [PetState.IDLE] auto-sleepy timer by [dtSeconds],
     * ignoring non-finite or non-positive deltas.
     */
    fun tick(dtSeconds: Float): PetState {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f) {
            return currentState
        }
        val remaining = remainingDurationSeconds
        if (remaining != null) {
            idleElapsedSeconds = 0f
            val updated = remaining - dtSeconds
            if (updated <= 0f) {
                remainingDurationSeconds = null
                localReactionActive = false
                hasExplicitTimerOverride = false
                currentState = remoteBaseState
                currentDetail = remoteBaseDetail
                currentTool = remoteBaseTool
            } else {
                remainingDurationSeconds = updated
            }
            return currentState
        }
        if (currentState == PetState.IDLE && !locallyHeld) {
            idleElapsedSeconds += dtSeconds
            if (idleElapsedSeconds >= idleToSleepySeconds) {
                idleElapsedSeconds = 0f
                applyActiveState(
                    newState = PetState.SLEEPY,
                    durationSeconds = null,
                    isLocalReaction = false,
                    isExplicitTimerOverride = false,
                    detail = "",
                    tool = "",
                )
            }
        } else {
            idleElapsedSeconds = 0f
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
        const val DEFAULT_IDLE_TO_SLEEPY_SECONDS: Float = 300f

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

internal const val INITIAL_TRANSITION_DURATION_SECONDS: Float = 0f
internal const val INTERACTIVE_TRANSITION_DURATION_SECONDS: Float = 0.25f
internal const val STANDARD_TRANSITION_DURATION_SECONDS: Float = 0.35f
internal const val RETURN_TO_IDLE_TRANSITION_DURATION_SECONDS: Float = 0.45f
internal const val MIN_VALID_CLIP_DURATION_SECONDS: Float = 0.2f
internal const val MAX_VALID_CLIP_DURATION_SECONDS: Float = 30f

internal fun isValidMeasuredClipDuration(durationSeconds: Float): Boolean =
    durationSeconds.isFinite() &&
        durationSeconds >= MIN_VALID_CLIP_DURATION_SECONDS &&
        durationSeconds <= MAX_VALID_CLIP_DURATION_SECONDS

/**
 * Picks the longest valid clip duration reported by active playback controllers, filtering out
 * non-finite or out-of-range values. Returns `null` when no valid duration is available.
 */
internal fun resolveMeasuredTransientDurationSeconds(durations: Iterable<Float>): Float? {
    var maxDuration: Float? = null
    for (duration in durations) {
        if (isValidMeasuredClipDuration(duration)) {
            maxDuration = if (maxDuration == null) duration else max(maxDuration, duration)
        }
    }
    return maxDuration
}

/**
 * Computes the Cross-Fade transition duration in seconds for entering [toState].
 *
 * Initial playback uses `0f` (no outgoing pose to blend from). High-responsiveness interaction
 * states ([PetState.HELD], [PetState.HAPPY]) use a responsive `0.25f` blend, regular state
 * transitions use `0.35f`, and returns to [PetState.IDLE] use a gentle `0.45f` blend.
 */
internal fun resolveTransitionDurationSeconds(
    toState: PetState,
    hasActiveClip: Boolean,
): Float {
    if (!hasActiveClip) return INITIAL_TRANSITION_DURATION_SECONDS
    return when (toState) {
        PetState.HELD, PetState.HAPPY -> INTERACTIVE_TRANSITION_DURATION_SECONDS
        PetState.IDLE -> RETURN_TO_IDLE_TRANSITION_DURATION_SECONDS
        PetState.THINKING,
        PetState.WORKING,
        PetState.WAITING,
        PetState.DONE,
        PetState.ERROR,
        PetState.SLEEPY -> STANDARD_TRANSITION_DURATION_SECONDS
    }
}

/**
 * Builds an [AnimationPlayConfig] using [AnimationTransitionMode.CROSSFADE] when
 * [transitionDurationSeconds] is finite and positive, or immediate [AnimationTransitionMode.DEFAULT]
 * playback otherwise.
 */
internal fun buildAnimationPlayConfig(transitionDurationSeconds: Float): AnimationPlayConfig {
    val safeDuration =
        if (transitionDurationSeconds.isFinite() && transitionDurationSeconds > 0f) {
            transitionDurationSeconds
        } else {
            0f
        }
    return if (safeDuration > 0f) {
        AnimationPlayConfig(
            transitionDuration = safeDuration,
            transitionMode = AnimationTransitionMode.CROSSFADE,
        )
    } else {
        AnimationPlayConfig(
            transitionDuration = 0f,
            transitionMode = AnimationTransitionMode.DEFAULT,
        )
    }
}

/**
 * Tracks the currently playing clip name and active/retiring playback controllers.
 *
 * Prevents redundant controller restarts when a new state resolves to the same NLA clip name, and
 * keeps outgoing controllers alive across the Cross-Fade window before releasing their handles.
 */
internal class ClipPlaybackTracker<C>(
    private val stopAndClose: (C) -> Unit,
    private val closeRetiring: (C) -> Unit = stopAndClose,
    private val startPlayback: (clipName: String, transitionDurationSeconds: Float) -> List<C>,
    private val closeMarginSeconds: Float = DEFAULT_CROSSFADE_CLOSE_MARGIN_SECONDS,
    private val maxRetiringBatches: Int = DEFAULT_MAX_RETIRING_BATCHES,
) {
    private data class RetiringBatch<C>(
        val controllers: List<C>,
        var remainingGraceSeconds: Float,
    )

    init {
        require(closeMarginSeconds.isFinite() && closeMarginSeconds >= 0f) {
            "closeMarginSeconds must be finite and non-negative: $closeMarginSeconds"
        }
        require(maxRetiringBatches > 0) {
            "maxRetiringBatches must be positive: $maxRetiringBatches"
        }
    }

    var activeClipName: String? = null
        private set
    private val activeControllers = mutableListOf<C>()
    private val retiringBatches = mutableListOf<RetiringBatch<C>>()

    val activeControllerCount: Int
        get() = activeControllers.size

    val retiringControllerCount: Int
        get() = retiringBatches.sumOf { it.controllers.size }

    fun activeControllersSnapshot(): List<C> = activeControllers.toList()

    fun syncToClip(
        targetClipName: String?,
        transitionDurationSeconds: Float = 0f,
    ): Boolean {
        if (targetClipName == null || targetClipName == activeClipName) {
            return false
        }
        val effectiveDuration =
            if (activeClipName != null &&
                transitionDurationSeconds.isFinite() &&
                transitionDurationSeconds > 0f
            ) {
                transitionDurationSeconds
            } else {
                0f
            }

        // Start the incoming clip while previous controllers are still playing so the engine can
        // cross-fade from the live outgoing skeletal pose instead of hard-cutting.
        val started = startPlayback(targetClipName, effectiveDuration)
        if (started.isEmpty()) {
            return false
        }

        val previous = activeControllers.toList()
        activeControllers.clear()
        activeControllers.addAll(started)
        activeClipName = targetClipName

        if (previous.isNotEmpty()) {
            if (effectiveDuration <= 0f) {
                closeControllers(previous, closeRetiring)
            } else {
                retiringBatches.add(
                    RetiringBatch(
                        controllers = previous,
                        remainingGraceSeconds = effectiveDuration + closeMarginSeconds,
                    ),
                )
                while (retiringBatches.size > maxRetiringBatches) {
                    val oldest = retiringBatches.removeAt(0)
                    closeControllers(oldest.controllers, closeRetiring)
                }
            }
        }
        return true
    }

    fun advanceTimers(dtSeconds: Float) {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f || retiringBatches.isEmpty()) {
            return
        }
        val iterator = retiringBatches.iterator()
        while (iterator.hasNext()) {
            val batch = iterator.next()
            batch.remainingGraceSeconds -= dtSeconds
            if (batch.remainingGraceSeconds <= 0f) {
                iterator.remove()
                closeControllers(batch.controllers, closeRetiring)
            }
        }
    }

    fun stopAll() {
        val current = activeControllers.toList()
        activeControllers.clear()
        val retiring = retiringBatches.flatMap { it.controllers }
        retiringBatches.clear()
        closeControllers(current, stopAndClose)
        closeControllers(retiring, stopAndClose)
        activeClipName = null
    }

    private fun closeControllers(
        controllers: List<C>,
        closer: (C) -> Unit,
    ) {
        for (controller in controllers) {
            runCatching { closer(controller) }
        }
    }

    companion object {
        const val DEFAULT_CROSSFADE_CLOSE_MARGIN_SECONDS: Float = 0.10f
        const val DEFAULT_MAX_RETIRING_BATCHES: Int = 6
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
            record.playbackTracker.advanceTimers(dt)
            val previousStatus = record.stateMachine.visualStatus
            record.stateMachine.tick(dt)
            val nextStatus = record.stateMachine.visualStatus
            if (nextStatus != previousStatus) {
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
                    stopAndClose = ::stopAndCloseControllerSafely,
                    closeRetiring = ::closeRetiringControllerSafely,
                    startPlayback = { clipName, transitionDurationSeconds ->
                        startClipPlayback(
                            config = config,
                            clipTargets = clipTargets,
                            clipName = clipName,
                            transitionDurationSeconds = transitionDurationSeconds,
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
     * Returns the current [PetVisualStatus] (state + optional remote detail/tool) for [entity],
     * falling back to its [AgentStateComponent] `initialState` if no visual is currently loaded.
     */
    @MainThread
    fun getVisualStatus(entity: Entity): PetVisualStatus {
        val active = records[entity.id]
        if (active != null) {
            return active.stateMachine.visualStatus
        }
        val rawInitial = entity.components[AgentStateComponent::class.java]?.initialState
        return PetVisualStatus(state = PetState.fromStringOrDefault(rawInitial, PetState.IDLE))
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
        val previousStatus = record.stateMachine.visualStatus
        record.stateMachine.beginHold()
        syncAnimationPlayback(record)
        if (record.stateMachine.visualStatus != previousStatus) record.onStateChanged()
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
        val previousStatus = record.stateMachine.visualStatus
        record.stateMachine.transitionTo(state)
        syncAnimationPlayback(record)
        if (record.stateMachine.visualStatus != previousStatus) record.onStateChanged()
    }

    /**
     * Applies a remote state update to [entity], deferring visual changes during local interaction.
     */
    @MainThread
    fun applyRemoteState(
        entity: Entity,
        state: PetState,
        detail: String = "",
        tool: String = "",
    ) {
        val record = records[entity.id]
        if (record == null) {
            Log.w(
                TAG,
                "Ignoring applyRemoteState($state) for unloaded entity ${entity.id}.",
            )
            return
        }
        val previousStatus = record.stateMachine.visualStatus
        record.stateMachine.applyRemoteState(state, detail = detail, tool = tool)
        syncAnimationPlayback(record)
        if (record.stateMachine.visualStatus != previousStatus) record.onStateChanged()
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
        val previousStatus = record.stateMachine.visualStatus
        record.stateMachine.releaseHold()
        syncAnimationPlayback(record)
        if (record.stateMachine.visualStatus != previousStatus) record.onStateChanged()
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
        var syncedTransientEpoch: Long = 0L,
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
        val fromClip = record.playbackTracker.activeClipName
        val transitionDurationSeconds =
            resolveTransitionDurationSeconds(
                toState = state,
                hasActiveClip = fromClip != null,
            )
        val switched =
            record.playbackTracker.syncToClip(
                targetClipName = targetClip,
                transitionDurationSeconds = transitionDurationSeconds,
            )

        val transientEpoch = record.stateMachine.transientEntryEpoch
        if (transientEpoch != record.syncedTransientEpoch) {
            record.syncedTransientEpoch = transientEpoch
            val measuredDuration =
                measureActiveClipDurationSeconds(record.playbackTracker.activeControllersSnapshot())
            if (measuredDuration != null) {
                record.stateMachine.applyMeasuredClipDuration(measuredDuration)
            }
        }

        if (switched) {
            val effectiveTransition = if (fromClip == null) 0f else transitionDurationSeconds
            val stateDuration = record.stateMachine.remainingTimerSeconds
            Log.i(
                TAG,
                "Switched clip for pet '${record.config.id}': fromClip=${fromClip ?: "<none>"}, " +
                    "toClip=$targetClip, state=$state, transitionDuration=${effectiveTransition}s, " +
                    "stateDuration=${stateDuration?.let { "${it}s" } ?: "sustained"}.",
            )
        }
    }

    @MainThread
    private fun measureActiveClipDurationSeconds(
        controllers: List<AnimationPlaybackController>,
    ): Float? =
        resolveMeasuredTransientDurationSeconds(
            controllers.mapNotNull { controller ->
                runCatching {
                    if (controller.valid) controller.getDuration() else null
                }.getOrNull()
            },
        )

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
        transitionDurationSeconds: Float,
    ): List<AnimationPlaybackController> {
        val normalizedKey = clipName.trim().lowercase()
        val controllers = mutableListOf<AnimationPlaybackController>()
        val playConfig = buildAnimationPlayConfig(transitionDurationSeconds)

        for (target in clipTargets) {
            val clip = target.clipsByLowerName[normalizedKey] ?: continue
            runCatching {
                val controller = target.targetEntity.playAnimation(clip, playConfig)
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
            Log.i(
                TAG,
                "Started clip '$clipName' for pet '${config.id}' on ${controllers.size} target(s) " +
                    "(transitionDuration=${playConfig.transitionDuration}s, mode=${playConfig.transitionMode}).",
            )
        }
        return controllers
    }

    @MainThread
    private fun closeRetiringControllerSafely(controller: AnimationPlaybackController) {
        runCatching { controller.close() }
    }

    @MainThread
    private fun stopAndCloseControllerSafely(controller: AnimationPlaybackController) {
        if (controller.valid) {
            runCatching { controller.stop() }
        }
        runCatching { controller.close() }
    }

    private companion object {
        private const val TAG = "SpatialPetAgentState"

        // Shared across System.register()-created instances and caller-held instances on @MainThread.
        private val records = mutableMapOf<Long, PetVisualRecord>()
    }
}
