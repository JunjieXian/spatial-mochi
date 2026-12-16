package com.sprixel.spatialpet.pet.character

import android.content.Context
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LookAtComponent
import com.pico.spatial.core.ecs.LookAtForwardDirection
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.content
import com.sprixel.spatialpet.pet.components.AgentStateComponent
import com.sprixel.spatialpet.pet.components.InteractionComponent
import com.sprixel.spatialpet.pet.components.LocomotionComponent
import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.pet.interaction.InteractionHandler
import com.sprixel.spatialpet.pet.interaction.InteractionTargetHandle
import com.sprixel.spatialpet.pet.locomotion.CharacterFootprint
import com.sprixel.spatialpet.pet.locomotion.CharacterMotion
import com.sprixel.spatialpet.pet.locomotion.DeskTrip
import com.sprixel.spatialpet.pet.locomotion.EditorSurfaceHeightQuery
import com.sprixel.spatialpet.pet.locomotion.LocomotionSystem
import com.sprixel.spatialpet.pet.locomotion.PetLocomotionMath
import com.sprixel.spatialpet.pet.locomotion.PetVolumeBounds
import com.sprixel.spatialpet.pet.locomotion.ReminderTrip
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.locomotion.chooseCharacterSpawnPose
import com.sprixel.spatialpet.pet.locomotion.chooseRelaxSpot
import com.sprixel.spatialpet.pet.locomotion.hasCharacterPoseChanged
import com.sprixel.spatialpet.pet.locomotion.toPose
import com.sprixel.spatialpet.pet.locomotion.withOfficeFloor
import com.sprixel.spatialpet.pet.network.RelayToolStatus
import com.sprixel.spatialpet.pet.network.resolveBoundTool
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.scene.VolumeRegionMeters
import com.sprixel.spatialpet.pet.state.AgentStateSystem
import com.sprixel.spatialpet.pet.state.PetAnimationStateMachine
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.CharacterPose
import com.sprixel.spatialpet.settings.CharacterSlot
import com.sprixel.spatialpet.ui.HEAD_BUBBLE_PANEL_HEIGHT_DP
import com.sprixel.spatialpet.ui.HEAD_BUBBLE_PANEL_WIDTH_DP
import com.sprixel.spatialpet.ui.OFFICE_SUMMARY_LIFT_DP
import com.sprixel.spatialpet.ui.PetHeadBubble
import com.sprixel.spatialpet.ui.resolvePetBubbleUiState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class CharacterScene(
    val context: Context,
    val scope: CoroutineScope,
    val compositionContext: CompositionContext?,
    val parent: Entity,
    val officeScale: Float,
    val anchorPose: CharacterPose,
    val desks: Map<Int, CharacterPose>,
    val relaxSpots: List<CharacterPose>,
    val screens: Map<Int, Entity>,
    val agentTemplate: AgentStateComponent,
    val interactionTemplate: InteractionComponent,
    val locomotionTemplate: LocomotionComponent,
    val colliders: Set<Entity>,
    val interaction: InteractionHandler,
) {
    val agent = AgentStateSystem()
}

/** Owns the entity, animation state, interaction target and UI for one persisted slot. */
@MainThread
internal abstract class CharacterBase(
    private val slot: CharacterSlot,
    val profile: PetProfileConfig,
    private val scene: CharacterScene,
    idleToSleepySeconds: Float? = null,
) {
    val instanceId: String get() = slot.instanceId
    var harnessTool by mutableStateOf(resolveBoundTool(slot.harnessTool, profile.defaultHarnessTool))
        private set
    var index by mutableStateOf(0)
    var loadState by mutableStateOf(PetModelLoadState.LOADING)
        private set

    private val agentComponent = (scene.agentTemplate.clone() as AgentStateComponent).apply {
        configPath = slot.configPath
        harnessTool = this@CharacterBase.harnessTool
    }
    private val locomotion = scene.locomotionTemplate.clone() as LocomotionComponent
    val entity = createEntity()
    private val job = SupervisorJob(scene.scope.coroutineContext[Job])
    protected val scope = CoroutineScope(scene.scope.coroutineContext + job)
    private val initialState = PetState.fromStringOrDefault(agentComponent.initialState, PetState.IDLE)
    private val machine = PetAnimationStateMachine(initialState, idleToSleepySeconds)
    private var status by mutableStateOf(machine.visualStatus)
    val state: PetState get() = status.state

    private val surfaceQuery = EditorSurfaceHeightQuery(entity, scene.colliders)
    private var target: InteractionTargetHandle? = null
    private var bubble: Entity? = null
    private var extents: SpatialVec3? = null
    private var volume: VolumeRegionMeters? = null
    private var viewerYawDegrees = 0f
    private var restoredAtViewerYaw: Float? = null
    private var lastReportedPose = slot.pose
    private val reminder = ReminderTrip()
    private val work = DeskTrip()
    val occupiesDesk: Boolean get() = work.assigned != null
    val reservedPosition: SpatialVec3? get() = reminder.destination ?: work.reserved
    val desk: CharacterPose? get() = scene.desks[index]
    private var released = false
    var bounds: PetVolumeBounds? = null
        private set

    private val active: Boolean get() = scope.isActive && !released
    private val ready: Boolean get() = active && loadState == PetModelLoadState.READY
    val canWalk: Boolean get() = locomotion.moveSpeed.isFinite() && locomotion.moveSpeed > 0f

    private fun createEntity(): Entity {
        val root = Entity()
        try {
            root.setName("Character_${slot.instanceId}")
            root.components.set(TransformComponent())
            root.components.set(agentComponent)
            // clone() returns Component. Register the concrete type used by InteractionHandler.
            root.components.set(scene.interactionTemplate.clone() as InteractionComponent)
            root.components.set(locomotion)
            return root
        } catch (error: Throwable) {
            runCatching { root.destroy(true) }
            throw error
        }
    }

    fun start(occupied: (CharacterBase) -> List<CharacterFootprint>, onFrame: () -> Unit) {
        scope.launch {
            try {
                val size = scene.agent.loadPet(entity, profile, machine, ::animationClip, ::refreshStatus)
                if (!active) return@launch
                extents = SpatialVec3(size.x, size.y, size.z)
                applyVolume(occupied, onFrame)
            } catch (error: CancellationException) {
                if (active) failLoad(error)
                throw error
            } catch (error: Exception) {
                if (active) failLoad(error)
            }
        }
    }

    fun updateVolume(
        region: VolumeRegionMeters?,
        occupied: (CharacterBase) -> List<CharacterFootprint>,
        onFrame: () -> Unit,
    ) {
        volume = region
        applyVolume(occupied, onFrame)
    }

    private fun applyVolume(occupied: (CharacterBase) -> List<CharacterFootprint>, onFrame: () -> Unit) {
        if (!active || loadState == PetModelLoadState.FAILED) return
        val size = extents ?: return
        val region = volume ?: return
        val nextBounds = PetVolumeBounds.fromMeasuredVolume(
            volumeMin = region.min,
            volumeMax = region.max,
            petHalfWidth = size.x,
            petHeight = size.y * 2f,
            petHalfDepth = size.z,
            marginMeters = 0.001f,
            horizontalAnimPaddingMeters = 0.005f,
            verticalTopAnimPaddingMeters = 0.01f,
        ).withOfficeFloor(scene.desks.values)
        bounds = nextBounds
        if (ready) {
            LocomotionSystem.setBounds(entity, nextBounds, surfaceQuery, onFrame)
            return
        }
        try {
            val preferred = slot.pose?.takeIf { it.isFinite() } ?: desk
            val pose = chooseCharacterSpawnPose(
                preferred, scene.anchorPose, nextBounds, maxOf(size.x, size.z), occupied(this),
            )
            checkNotNull(entity.components[TransformComponent::class.java]).apply {
                setPosition(Vector3(pose.x, pose.y, pose.z))
                setEulerAngles(EulerAngles(0f, pose.yawDegrees, 0f))
            }
            if (preferred != null) restoredAtViewerYaw = viewerYawDegrees
            bubble = attachHeadBubble(size.y * 2f)
            target = scene.interaction.attachInteractable(entity, size, SpatialVec3(y = size.y))
            check(scene.parent.addChild(entity)) { "Could not attach character $instanceId to the scene." }
            LocomotionSystem.setBounds(entity, nextBounds, surfaceQuery, onFrame)
            status = machine.visualStatus
            loadState = PetModelLoadState.READY
            refreshLookDirection()
            onReady()
        } catch (error: Exception) {
            failLoad(error)
        }
    }

    private fun failLoad(error: Exception) {
        Log.w(TAG, "Failed loading character '$instanceId'.", error)
        cancel()
        clearVisuals()
        loadState = PetModelLoadState.FAILED
    }

    /** Model, scene attachment and movement bounds are ready. Launch instance work in [scope]. */
    protected open fun onReady() = Unit
    protected open fun onStateChanged(previous: PetState, current: PetState) = Unit
    /** Paired with onReady, after scope cancellation and before removing visuals. */
    protected open fun onRelease() = Unit

    protected open fun animationClip(state: PetState): String = profile.resolveAnimationClip(state)
    protected open fun onTouch(rapidTapCount: Int) = Unit

    protected fun requestState(state: PetState) {
        if (!ready) return
        machine.transitionTo(state)
        refreshPlayback()
    }

    fun touch(rapidTapCount: Int) {
        if (ready) onTouch(rapidTapCount)
    }

    fun beginGrab() {
        if (!ready) return
        work.grab()
        reminder.cancel()
        restoredAtViewerYaw = null
        LocomotionSystem.beginExternalControl(entity)
        machine.beginHold()
        refreshPlayback()
    }

    fun moveGrab(delta: SpatialVec3) {
        if (ready) LocomotionSystem.applyExternalDelta(entity, delta)
    }

    fun endGrab() {
        if (!ready) return
        LocomotionSystem.endExternalControl(entity)
        machine.releaseHold()
        refreshPlayback()
    }

    fun bindHarness(tool: String) {
        if (!active) return
        val resolved = resolveBoundTool(tool, profile.defaultHarnessTool)
        if (harnessTool == resolved) return
        harnessTool = resolved
        agentComponent.harnessTool = resolved
        work.reset()
        machine.resetHarnessState()
        refreshPlayback()
    }

    fun applyRemoteStatus(remote: RelayToolStatus) {
        if (!active || remote.tool != harnessTool || loadState == PetModelLoadState.FAILED) return
        work.update(remote.state)
        if (remote.state == PetState.WAITING || remote.state == PetState.WORKING) {
            reminder.cancel()
        }
        val summary = if (remote.state == PetState.WORKING) remote.detail.ifBlank { remote.event } else ""
        machine.applyRemoteState(remote.state, summary, remote.tool)
        refreshPlayback()
    }

    private fun refreshPlayback() {
        if (!active) return
        scene.agent.refreshPlayback(entity)
        refreshStatus()
    }

    private fun refreshStatus() {
        if (!active) return
        val previous = state
        status = machine.visualStatus
        refreshLookDirection()
        if (ready && previous != state) onStateChanged(previous, state)
    }

    fun updateViewerYaw(degrees: Float) {
        if (!active) return
        viewerYawDegrees = degrees
        val previous = restoredAtViewerYaw
        if (previous != null && abs(PetLocomotionMath.shortestAngleDeltaDegrees(previous, degrees)) >= 2f) {
            restoredAtViewerYaw = null
        }
        refreshLookDirection()
    }

    private fun refreshLookDirection() {
        if (!ready) return
        val anchor = work.assigned ?: work.resting
        if (anchor != null && !work.facingViewer && !reminder.active) {
            LocomotionSystem.alignToAnchor(entity, anchor.yawDegrees)
            return
        }
        val yaw = when {
            work.facingViewer -> viewerYawDegrees
            reminder.atFront -> viewerYawDegrees
            reminder.temporary -> reminder.returningYaw
            state == PetState.IDLE && restoredAtViewerYaw == null -> viewerYawDegrees
            else -> null
        }
        if (yaw != null) {
            LocomotionSystem.setLookAtYaw(entity, Math.toRadians(yaw.toDouble()).toFloat())
        } else {
            LocomotionSystem.clearLookAtYaw(entity)
        }
    }

    fun motion(): CharacterMotion? = if (ready) LocomotionSystem.motion(entity) else null

    fun footprint(position: SpatialVec3): CharacterFootprint {
        val size = checkNotNull(extents)
        return CharacterFootprint(position, maxOf(size.x, size.z))
    }

    fun onReminder(remote: RelayToolStatus?) {
        if (!active || !canWalk) return
        if (remote == null) {
            reminder.end()?.let(::moveTo)
        } else if (remote.state == PetState.ERROR && state != PetState.HELD) {
            reminder.request()
        }
    }

    fun updatePlacement(
        onPoseChanged: (String, CharacterPose) -> Unit,
        occupied: (CharacterBase) -> List<CharacterFootprint>,
    ) {
        val motion = motion() ?: return
        // The first working snapshot may arrive before the model loads or during a grab.
        if (canWalk) {
            val destination = work.startBreak(state) {
                chooseRelaxSpot(scene.relaxSpots, footprint(motion.position).radius, occupied(this))
            } ?: work.destination(desk, held = state == PetState.HELD)
            destination?.let { target ->
                reminder.cancel()
                moveTo(target)
                return
            }
        }
        if (reminder.active) {
            if (reminder.atFront) return
            val wasTemporary = reminder.temporary
            val target = reminder.advance(motion, bounds ?: return, footprint(motion.position).radius) { occupied(this) }
            if (target != null) moveTo(target)
            if (reminder.temporary) return
            if (wasTemporary) {
                restoredAtViewerYaw = viewerYawDegrees
                refreshLookDirection()
            }
        }
        if (!motion.isPoseStable) return
        val pose = motion.position.toPose(motion.yawDegrees)
        if (hasCharacterPoseChanged(lastReportedPose, pose)) {
            lastReportedPose = pose
            onPoseChanged(instanceId, pose)
        }
    }

    fun moveTo(position: SpatialVec3) {
        if (!ready) return
        restoredAtViewerYaw = null
        LocomotionSystem.setMoveTarget(entity, position)
        refreshLookDirection()
    }

    /** The manager cancels the scope and unbinds relay before calling [release]. */
    fun cancel() {
        job.cancel()
    }

    fun release() {
        if (released) return
        cancel()
        released = true
        clearVisuals()
        runCatching { entity.destroy(true) }
    }

    private fun clearVisuals() {
        if (loadState == PetModelLoadState.READY) {
            runCatching { onRelease() }
                .onFailure { Log.w(TAG, "Failed releasing character resources for '$instanceId'.", it) }
        }
        target?.close()
        target = null
        bubble?.let { runCatching { it.destroy(true) } }
        bubble = null
        scene.agent.unloadPet(entity)
        LocomotionSystem.removeEntity(entity)
    }

    private fun attachHeadBubble(heightMeters: Float): Entity? {
        val context = scene.context
        if (context !is LifecycleOwner || context !is SavedStateRegistryOwner) {
            Log.w(TAG, "Host context cannot own a character bubble.")
            return null
        }
        val panel = Entity()
        try {
            panel.setName("PetHeadBubble_${entity.id}")
            val office = scene.desks.isNotEmpty()
            panel.components.set(TransformComponent().apply {
                // Keep the bubble above the monitor row when looking down at the office.
                val bubbleY = heightMeters + if (office) 0.070f else 0.018f
                setPosition(Vector3(0f, bubbleY, 0f))
                setScaleVector(Vector3.ONE)
            })
            panel.components.set(LookAtComponent().apply {
                alignLocalUpToWorldUp = true
                lookAtForwardDirection = LookAtForwardDirection.POSITIVE_Z
                setViewerAsTarget()
            })
            val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
            val width = (HEAD_BUBBLE_PANEL_WIDTH_DP * density).roundToInt().coerceAtLeast(1)
            val heightDp = HEAD_BUBBLE_PANEL_HEIGHT_DP + if (office) OFFICE_SUMMARY_LIFT_DP else 0f
            val height = (heightDp * density).roundToInt().coerceAtLeast(1)
            val attachment = AttachmentPanelComponent(
                context = context,
                width = width,
                height = height,
                alignment = AttachmentPanelComponent.Alignment.BOTTOM_CENTER,
            ).content(scene.compositionContext) {
                PetHeadBubble(uiState = resolvePetBubbleUiState(status), office = office)
            }
            panel.components.set(attachment)
            check(entity.addChild(panel)) { "Could not attach bubble for $instanceId." }
            return panel
        } catch (error: Exception) {
            runCatching { panel.destroy(true) }
            Log.w(TAG, "Failed attaching bubble for '$instanceId'.", error)
            return null
        }
    }

    private companion object {
        const val TAG = "SpatialPetCharacter"
    }
}
