package com.sprixel.spatialpet.pet.locomotion

import android.util.Log
import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.simulation.CollisionCastHitMode
import com.pico.spatial.core.ecs.simulation.CollisionGroup
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.sprixel.spatialpet.pet.components.LocomotionComponent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Finds ground below the foot pivot in the pet's parent-local meter space. */
internal fun interface SurfaceHeightQuery {
    fun findSupportSurfaceY(position: SpatialVec3, volumeFloorY: Float): Float?
}

internal class EditorSurfaceHeightQuery(
    private val pet: Entity,
    private val editorColliders: Set<Entity>,
) : SurfaceHeightQuery {
    private var lastLoggedHitKey: String? = null

    override fun findSupportSurfaceY(position: SpatialVec3, volumeFloorY: Float): Float? {
        val scene = pet.scene ?: return null
        val originY = position.y + PROBE_OFFSET_METERS
        val maxDistance = originY - volumeFloorY
        if (maxDistance <= 0f) return null

        // The reference entity makes the ray and its hit positions use the same space as the foot pivot.
        val hits = scene.rayCast(
            origin = Vector3(position.x, originY, position.z),
            direction = DOWN,
            length = maxDistance,
            hitMode = CollisionCastHitMode.ALL,
            group = CollisionGroup(CollisionGroup.COLLISION_GROUP_ALL),
            referenceEntity = pet.getParent(),
        )
        val bestHit = hits.results.asSequence()
            .filter { it.entity in editorColliders && it.normal.y > 0f }
            .filter { it.position.y.isFinite() && it.position.y <= originY }
            .maxByOrNull { it.position.y }
        val hitKey = bestHit?.let { "${it.entity.getName()}:${it.position.y}" } ?: "none:$volumeFloorY"
        if (hitKey != lastLoggedHitKey) {
            lastLoggedHitKey = hitKey
            if (bestHit != null) {
                Log.i(
                    TAG,
                    "rayCast hit '${bestHit.entity.getName()}' at y=${bestHit.position.y} " +
                        "normal=${bestHit.normal} (petPos=$position, floorY=$volumeFloorY, hits=${hits.results.size})",
                )
            } else {
                Log.i(
                    TAG,
                    "rayCast missed editor colliders (petPos=$position, floorY=$volumeFloorY, hits=${hits.results.size})",
                )
            }
        }
        return bestHit?.position?.y
    }

    private companion object {
        const val TAG = "SpatialPetLocomotion"
        const val PROBE_OFFSET_METERS = 0.005f
        val DOWN = Vector3(0f, -1f, 0f)
    }
}

/** Advances the local pose of pets registered through [setBounds]. */
@MainThread
class LocomotionSystem : System() {
    private val query = EntityQueryCondition.hasComponent(LocomotionComponent::class.java)

    override fun update(context: SceneUpdateContext) {
        val dt = context.deltaTime
        if (!dt.isFinite() || dt <= 0f) return
        val frameCallbacks = linkedSetOf<() -> Unit>()
        for (entity in context.scene.queryEntity(query)) {
            val state = states[entity] ?: continue
            val component = entity.components[LocomotionComponent::class.java] ?: continue
            val transform = entity.components[TransformComponent::class.java] ?: continue
            val previousPosition = state.position
            val previousYaw = state.yawDegrees
            state.step(dt, component.moveSpeed, component.gravity, component.gravityEnabled)
            if (state.position != previousPosition) transform.writePosition(state)
            if (state.isSettled && lastLoggedSettledY[entity] != state.position.y) {
                lastLoggedSettledY[entity] = state.position.y
                Log.i(
                    TAG,
                    "Settled '${entity.getName()}' at position=${state.position} (yaw=${state.yawDegrees})",
                )
            }
            if (state.yawDegrees != previousYaw) {
                val angles = transform.eulerAngles
                transform.setEulerAngles(EulerAngles(angles.pitch, state.yawDegrees, angles.roll))
            }
            onFrame[entity]?.let(frameCallbacks::add)
        }
        // All poses for this scene are current before any character selects an avoidance target.
        frameCallbacks.forEach { it() }
    }

    // SDK registration instantiates the system by class. The scene owns enrollment and teardown.
    @MainThread
    companion object {
        private const val TAG = "SpatialPetLocomotion"
        private val states = mutableMapOf<Entity, LocomotionRuntimeState>()
        private val lastLoggedSettledY = mutableMapOf<Entity, Float>()
        private val onFrame = mutableMapOf<Entity, () -> Unit>()

        /** Registers the entity using its current local pose and the measured safe root bounds. */
        internal fun setBounds(
            entity: Entity,
            bounds: PetVolumeBounds,
            surfaceQuery: SurfaceHeightQuery,
            onSceneFrame: () -> Unit,
        ) {
            val transform = entity.components[TransformComponent::class.java] ?: return
            val state = states[entity]
            if (state != null) {
                state.setBounds(bounds)
                transform.writePosition(state)
                return
            }
            val position = transform.position
            states[entity] = LocomotionRuntimeState(
                bounds,
                SpatialVec3(position.x, position.y, position.z),
                transform.eulerAngles.yaw,
                surfaceQuery,
            )
            onFrame[entity] = onSceneFrame
        }

        internal fun motion(entity: Entity): CharacterMotion? = states[entity]?.let {
            CharacterMotion(it.position, it.yawDegrees, it.isSettled, it.hasMoveTarget, it.isPoseStable)
        }

        fun beginExternalControl(entity: Entity) {
            states[entity]?.beginExternalControl()
        }

        fun applyExternalDelta(entity: Entity, deltaMeters: SpatialVec3) {
            val state = states[entity] ?: return
            if (state.applyExternalDelta(deltaMeters)) {
                entity.components[TransformComponent::class.java]?.writePosition(state)
            }
        }

        fun endExternalControl(entity: Entity) {
            states[entity]?.endExternalControl()
        }

        fun setMoveTarget(entity: Entity, target: SpatialVec3) {
            states[entity]?.setMoveTarget(target)
        }

        fun clearMoveTarget(entity: Entity) {
            states[entity]?.clearMoveTarget()
        }

        fun setLookAtYaw(entity: Entity, targetYawRadians: Float) {
            states[entity]?.setLookAtYaw(targetYawRadians)
        }

        internal fun alignToAnchor(entity: Entity, yawDegrees: Float) {
            states[entity]?.alignToAnchor(yawDegrees)
        }

        fun clearLookAtYaw(entity: Entity) {
            states[entity]?.clearLookAtYaw()
        }

        fun resetToFloorCenter(entity: Entity) {
            val state = states[entity] ?: return
            state.resetToFloorCenter()
            entity.components[TransformComponent::class.java]?.writePosition(state)
        }

        /** Call before destroying or permanently detaching the entity. */
        fun removeEntity(entity: Entity) {
            states.remove(entity)
            lastLoggedSettledY.remove(entity)
            onFrame.remove(entity)
        }

        private fun TransformComponent.writePosition(state: LocomotionRuntimeState) {
            val (x, y, z) = state.position
            setPosition(Vector3(x, y, z))
        }
    }
}

internal data class CharacterMotion(
    val position: SpatialVec3,
    val yawDegrees: Float,
    val isSettled: Boolean,
    val hasMoveTarget: Boolean,
    val isPoseStable: Boolean,
)

internal class LocomotionRuntimeState(
    private var bounds: PetVolumeBounds,
    initialPosition: SpatialVec3 = bounds.centerOnFloor,
    initialYawDegrees: Float = 0f,
    private val surfaceQuery: SurfaceHeightQuery = SurfaceHeightQuery { _, _ -> null },
) {
    var position = if (initialPosition.isFinite()) initialPosition else bounds.centerOnFloor
        private set
    var yawDegrees = PetLocomotionMath.normalizeAngleDegrees(initialYawDegrees)
        private set
    var velocityY = 0f
        private set
    private var externalControlActive = false
    private var moveTarget: SpatialVec3? = null
    private var lookAtYawDegrees: Float? = null
    private var anchorFacing = false
    private var grounded = false
    private var stationarySeconds = 0.0

    val hasMoveTarget: Boolean get() = moveTarget != null
    val isSettled: Boolean
        get() = grounded && !externalControlActive && !hasMoveTarget && !isYawPending(lookAtYawDegrees)
    val isPoseStable: Boolean get() = isSettled && stationarySeconds >= POSE_SETTLE_SECONDS

    fun setBounds(bounds: PetVolumeBounds) {
        this.bounds = bounds
        val clamped = PetLocomotionMath.clampToBounds(position, bounds)
        if (position != clamped) {
            position = clamped
            stationarySeconds = 0.0
        }
        if (position.y <= bounds.floorY) velocityY = 0f
    }

    fun beginExternalControl() {
        externalControlActive = true
        grounded = false
        stationarySeconds = 0.0
        velocityY = 0f
        clearMoveTarget()
    }

    fun applyExternalDelta(deltaMeters: SpatialVec3): Boolean {
        if (!externalControlActive || !deltaMeters.isFinite()) return false
        position = PetLocomotionMath.clampToBounds(position + deltaMeters, bounds)
        return true
    }

    fun endExternalControl() {
        externalControlActive = false
    }

    fun setMoveTarget(target: SpatialVec3) {
        if (!target.isFinite()) return
        moveTarget = target
        stationarySeconds = 0.0
    }

    fun clearMoveTarget() {
        moveTarget = null
    }

    fun setLookAtYaw(targetYawRadians: Float) {
        if (!targetYawRadians.isFinite()) return
        anchorFacing = false
        lookAtYawDegrees = ((targetYawRadians.toDouble() % (2.0 * PI)) * (180.0 / PI)).toFloat()
    }

    // A fixed authored angle needs no viewer tracking dead zone.
    fun alignToAnchor(yawDegrees: Float) {
        if (!yawDegrees.isFinite()) return
        anchorFacing = true
        lookAtYawDegrees = PetLocomotionMath.normalizeAngleDegrees(yawDegrees)
    }

    fun clearLookAtYaw() {
        anchorFacing = false
        lookAtYawDegrees = null
    }

    fun resetToFloorCenter() {
        position = bounds.centerOnFloor
        velocityY = 0f
        stationarySeconds = 0.0
        clearMoveTarget()
    }

    fun step(rawDt: Float, moveSpeed: Float, gravity: Float, gravityEnabled: Boolean) {
        if (!rawDt.isFinite() || rawDt <= 0f || externalControlActive) return
        val dt = min(rawDt, 0.05f)
        val wasSettled = isSettled
        val previousPosition = position
        val previousYaw = yawDegrees
        advancePose(dt, moveSpeed, gravity, gravityEnabled)
        stationarySeconds = if (wasSettled && isSettled && position == previousPosition && yawDegrees == previousYaw) {
            min(stationarySeconds + dt, POSE_SETTLE_SECONDS)
        } else {
            0.0
        }
    }

    private fun advancePose(dt: Float, moveSpeed: Float, gravity: Float, gravityEnabled: Boolean) {
        if (gravityEnabled && gravity.isFinite() && gravity > 0f) {
            val hitY = surfaceQuery.findSupportSurfaceY(position, bounds.floorY)
            val supportY = max(hitY ?: bounds.floorY, bounds.floorY)
            if (position.y != supportY) {
                val previousVelocity = velocityY
                velocityY -= gravity * dt
                val nextY = position.y + (previousVelocity + velocityY) * (0.5f * dt)
                position = position.copy(y = max(nextY, supportY))
                if (position.y == supportY) velocityY = 0f
                grounded = position.y == supportY
                // Keep the horizontal drop location through the landing frame.
                turnToward(lookAtYawDegrees, dt)
                return
            }
        }
        velocityY = 0f
        grounded = true
        turnToward(stepMove(dt, moveSpeed) ?: lookAtYawDegrees, dt)
    }

    private fun stepMove(dt: Float, moveSpeed: Float): Float? {
        val target = moveTarget ?: return null
        if (!moveSpeed.isFinite() || moveSpeed <= 0f) {
            clearMoveTarget()
            return null
        }
        val destination = PetLocomotionMath.clampToHorizontalPlane(target, position.y, bounds)
        val distance = position.distanceXZ(destination)
        if (distance == 0f) {
            clearMoveTarget()
            return null
        }
        val dx = destination.x - position.x
        val dz = destination.z - position.z
        val stepDistance = moveSpeed * dt
        if (stepDistance >= distance) {
            position = destination
            clearMoveTarget()
        } else {
            val fraction = stepDistance / distance
            position = PetLocomotionMath.clampToBounds(
                SpatialVec3(position.x + dx * fraction, position.y, position.z + dz * fraction),
                bounds,
            )
        }
        return PetLocomotionMath.computeTargetYawDegrees(dx, dz)
    }

    private fun turnToward(targetDegrees: Float?, dt: Float) {
        if (targetDegrees == null) return
        if (!isYawPending(targetDegrees)) {
            if (anchorFacing && !hasMoveTarget && targetDegrees == lookAtYawDegrees) yawDegrees = targetDegrees
            return
        }
        yawDegrees = PetLocomotionMath.stepYawDamped(yawDegrees, targetDegrees, 7f, 180f, dt)
    }

    private fun isYawPending(targetDegrees: Float?): Boolean =
        targetDegrees != null && abs(PetLocomotionMath.shortestAngleDeltaDegrees(yawDegrees, targetDegrees)) > 2f

    private companion object {
        const val POSE_SETTLE_SECONDS = 0.5
    }
}
