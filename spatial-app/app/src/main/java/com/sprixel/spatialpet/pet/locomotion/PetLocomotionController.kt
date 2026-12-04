package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.pet.state.PetBehaviorMode
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.pet.state.PetStateEvent
import com.sprixel.spatialpet.pet.state.PetStateMachine
import com.sprixel.spatialpet.pet.state.PetStateSnapshot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Configuration parameters for V1 wandering, turning, breathing, and drag placement.
 */
data class PetLocomotionConfig(
    val wanderRadiusMeters: Float = 0.22f,
    val minStepDistanceMeters: Float = 0.08f,
    val walkSpeedMetersPerSec: Float = 0.14f,
    val turnRateDegPerSec: Float = 220f,
    val idleLookTurnRateDegPerSec: Float = 150f,
    val idleLookDampingRatePerSec: Float = 6.5f,
    val idleLookMinHorizontalDistMeters: Float = 0.05f,
    val idleLookDeadzoneDegrees: Float = 2f,
    val arrivalEpsilonMeters: Float = 0.012f,
    val initialIdleDelaySec: Float = 1.2f,
    val minIdlePauseSec: Float = 1.5f,
    val maxIdlePauseSec: Float = 2.8f,
    val postDragIdlePauseSec: Float = 1.1f,
    val maxFrameDtSec: Float = 0.05f,
)

/**
 * Per-frame pose output written directly to ECS TransformComponents on @MainThread.
 */
data class PetPoseFrame(
    val rootPosition: SpatialVec3,
    val rootYawDegrees: Float,
    val visualYawDegrees: Float,
    val visualScaleX: Float,
    val visualScaleY: Float,
    val visualScaleZ: Float,
    val snapshot: PetStateSnapshot,
) {
    val isHeld: Boolean
        get() = snapshot.state == PetState.HELD
}

/**
 * Pure Kotlin locomotion and procedural animation driven by the ECS scene loop.
 *
 * A released pet falls vertically over the user's chosen XZ position and can wander once grounded.
 */
class PetLocomotionController(
    private val stateMachine: PetStateMachine = PetStateMachine(),
    private val config: PetLocomotionConfig = PetLocomotionConfig(),
    private val random: Random = Random.Default,
    initialBounds: PetVolumeBounds = PetVolumeBounds.DEFAULT,
) {
    private var bounds: PetVolumeBounds = initialBounds
    private var rootPosition: SpatialVec3 = initialBounds.centerOnFloor
    private var wanderAnchor: SpatialVec3 = initialBounds.centerOnFloor
    private var wanderTarget: SpatialVec3? = null
    private var yawDegrees: Float = 0f

    private var elapsedTimeSec: Float = 0f
    private var walkCyclePhase: Float = 0f
    private var idleRemainingSec: Float = config.initialIdleDelaySec
    private var hasViewerPoseSource: Boolean = false
    private var lastValidViewerPosition: SpatialVec3? = null
    internal var verticalVelocityMetersPerSec: Float = 0f
        private set

    val snapshot: PetStateSnapshot
        get() = stateMachine.snapshot

    val currentPosition: SpatialVec3
        get() = rootPosition

    val currentWanderAnchor: SpatialVec3
        get() = wanderAnchor

    val currentWanderTarget: SpatialVec3?
        get() = wanderTarget

    val currentYawDegrees: Float
        get() = yawDegrees

    val currentBounds: PetVolumeBounds
        get() = bounds

    /**
     * Updates the latest viewer/head position in the same right-handed meter space as [rootPosition].
     *
     * Non-finite (`NaN`/`Infinity`) positions are safely ignored while keeping the previous valid
     * gaze target. When [hasSource] is false, IDLE smoothly defaults toward `+Z` (0 deg).
     */
    fun updateViewerPosition(
        viewerPosition: SpatialVec3?,
        hasSource: Boolean = true,
    ) {
        if (!hasSource) {
            hasViewerPoseSource = false
            lastValidViewerPosition = null
            return
        }
        hasViewerPoseSource = true
        if (viewerPosition != null && viewerPosition.isFinite()) {
            lastValidViewerPosition = viewerPosition
        }
    }

    /**
     * Convenience wrapper to supply a finite horizontal viewer direction relative to the pet
     * when the runtime API provides orientation toward the viewer rather than absolute coordinates.
     */
    fun updateViewerDirection(
        dirX: Float,
        dirZ: Float,
        referenceDistanceMeters: Float = 1.5f,
    ) {
        hasViewerPoseSource = true
        if (!dirX.isFinite() || !dirZ.isFinite() || !referenceDistanceMeters.isFinite()) return
        val len = hypot(dirX, dirZ)
        if (len < 1e-5f || referenceDistanceMeters <= 0f) return
        val scale = referenceDistanceMeters / len
        lastValidViewerPosition =
            SpatialVec3(
                x = rootPosition.x + dirX * scale,
                y = rootPosition.y,
                z = rootPosition.z + dirZ * scale,
            )
    }

    fun clearViewerPoseSource() {
        updateViewerPosition(viewerPosition = null, hasSource = false)
    }

    fun updateBounds(newBounds: PetVolumeBounds) {
        bounds = newBounds
        rootPosition = PetLocomotionMath.clampToBounds(rootPosition, bounds)
        wanderAnchor = PetLocomotionMath.clampToHorizontalPlane(wanderAnchor, bounds.floorY, bounds)
        wanderTarget =
            wanderTarget?.let { PetLocomotionMath.clampToHorizontalPlane(it, bounds.floorY, bounds) }

        if (stateMachine.currentState == PetState.HELD) return

        settleOnFloorIfReached()
        if (rootPosition.y > bounds.floorY && stateMachine.currentState == PetState.WANDER) {
            stateMachine.onEvent(PetStateEvent.ArriveAtWanderTarget)
            wanderTarget = null
            idleRemainingSec = nextIdleDuration()
        }
    }

    fun setBehaviorMode(mode: PetBehaviorMode): PetStateSnapshot {
        val transition = stateMachine.onEvent(PetStateEvent.SetBehaviorMode(mode))
        onModeUpdated(transition.current.behaviorMode)
        return transition.current
    }

    fun toggleBehaviorMode(): PetStateSnapshot {
        val transition = stateMachine.onEvent(PetStateEvent.ToggleBehaviorMode)
        onModeUpdated(transition.current.behaviorMode)
        return transition.current
    }

    fun requestExternalState(
        state: PetState,
        source: String = "external",
    ): PetStateSnapshot {
        val transition = stateMachine.onEvent(PetStateEvent.ExternalStateRequested(state, source))
        if (transition.accepted) {
            wanderTarget = null
        }
        return transition.current
    }

    fun beginDrag(): PetStateSnapshot {
        if (stateMachine.currentState == PetState.HELD) {
            return stateMachine.snapshot
        }
        verticalVelocityMetersPerSec = 0f
        wanderTarget = null
        return stateMachine.onEvent(PetStateEvent.BeginDrag).current
    }

    fun applyDragDeltaMeters(
        dx: Float,
        dy: Float,
        dz: Float,
    ): SpatialVec3 {
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) {
            return rootPosition
        }
        if (stateMachine.currentState != PetState.HELD) {
            beginDrag()
        }
        val candidate =
            SpatialVec3(
                x = rootPosition.x + dx,
                y = rootPosition.y + dy,
                z = rootPosition.z + dz,
            )
        rootPosition = PetLocomotionMath.clampToBounds(candidate, bounds)
        return rootPosition
    }

    fun endDrag(): PetStateSnapshot {
        if (stateMachine.currentState != PetState.HELD) {
            return stateMachine.snapshot
        }
        settleOnFloorIfReached()
        wanderAnchor = rootPosition.copy(y = bounds.floorY)
        idleRemainingSec = config.postDragIdlePauseSec
        return stateMachine.onEvent(PetStateEvent.EndDrag).current
    }

    fun resetToCenter(): PetStateSnapshot {
        val transition = stateMachine.onEvent(PetStateEvent.ResetToCenter)
        if (transition.accepted) {
            rootPosition = bounds.centerOnFloor
            wanderAnchor = bounds.centerOnFloor
            verticalVelocityMetersPerSec = 0f
            wanderTarget = null
            yawDegrees = 0f
            idleRemainingSec = config.initialIdleDelaySec
        }
        return transition.current
    }

    fun step(rawDtSeconds: Float): PetPoseFrame {
        if (!rawDtSeconds.isFinite() || rawDtSeconds <= 0f) {
            return buildPoseFrame()
        }
        val dt = rawDtSeconds.coerceAtMost(config.maxFrameDtSec)
        elapsedTimeSec += dt

        when (stateMachine.currentState) {
            PetState.HELD -> stepHeld(dt)
            else -> stepReleased(dt)
        }

        return buildPoseFrame()
    }

    private fun settleOnFloorIfReached() {
        if (rootPosition.y <= bounds.floorY) {
            if (rootPosition.y < bounds.floorY) {
                rootPosition = rootPosition.copy(y = bounds.floorY)
            }
            verticalVelocityMetersPerSec = 0f
        }
    }

    private fun stepReleased(dt: Float) {
        if (rootPosition.y > bounds.floorY) {
            // Exact constant-acceleration step. Only vertical motion runs until contact.
            val oldVelocity = verticalVelocityMetersPerSec
            verticalVelocityMetersPerSec -= GRAVITY_METERS_PER_SEC_SQUARED * dt
            rootPosition =
                rootPosition.copy(
                    y = rootPosition.y + (oldVelocity + verticalVelocityMetersPerSec) * 0.5f * dt,
                )
            settleOnFloorIfReached()
            if (stateMachine.currentState != PetState.WANDER) {
                stepIdleGaze(dt)
            }
            return
        }

        when (stateMachine.currentState) {
            PetState.WANDER -> stepWander(dt)
            else -> stepIdle(dt)
        }
    }

    private fun onModeUpdated(newMode: PetBehaviorMode) {
        if (newMode == PetBehaviorMode.STAY_IDLE) {
            wanderTarget = null
        } else if (stateMachine.currentState == PetState.IDLE) {
            // Start wandering promptly when user switches Wander back on.
            idleRemainingSec = min(idleRemainingSec, 0.25f)
        }
    }

    private fun stepHeld(dt: Float) {
        // Gently orient toward the user (+Z) when picked up so the pet looks at you.
        yawDegrees =
            PetLocomotionMath.stepYawSmooth(
                currentDegrees = yawDegrees,
                targetDegrees = 0f,
                maxTurnRateDegPerSec = config.turnRateDegPerSec * 0.7f,
                dtSeconds = dt,
            )
    }

    private fun stepIdle(dt: Float) {
        stepIdleGaze(dt)
        if (stateMachine.behaviorMode != PetBehaviorMode.AUTONOMOUS_WANDER) {
            return
        }

        idleRemainingSec -= dt
        if (idleRemainingSec <= 0f) {
            val nextTarget =
                PetLocomotionMath.pickNextWanderTarget(
                    anchorCenter = wanderAnchor,
                    currentPosition = rootPosition,
                    bounds = bounds,
                    wanderRadiusMeters = config.wanderRadiusMeters,
                    minStepDistanceMeters = config.minStepDistanceMeters,
                    random = random,
                )
            if (rootPosition.distanceXZ(nextTarget) > config.arrivalEpsilonMeters) {
                wanderTarget = nextTarget
                stateMachine.onEvent(PetStateEvent.StartWander)
            } else {
                idleRemainingSec = nextIdleDuration()
            }
        }
    }

    private fun stepIdleGaze(dt: Float) {
        val targetYaw =
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = rootPosition,
                viewerPosition = lastValidViewerPosition,
                hasViewerSource = hasViewerPoseSource,
                currentYawDegrees = yawDegrees,
                minHorizontalDistanceMeters = config.idleLookMinHorizontalDistMeters,
                yawDeadzoneDegrees = config.idleLookDeadzoneDegrees,
            ) ?: return
        yawDegrees =
            PetLocomotionMath.stepYawDamped(
                currentDegrees = yawDegrees,
                targetDegrees = targetYaw,
                dampingRatePerSec = config.idleLookDampingRatePerSec,
                maxTurnRateDegPerSec = config.idleLookTurnRateDegPerSec,
                dtSeconds = dt,
            )
    }

    private fun stepWander(dt: Float) {
        val target = wanderTarget
        if (target == null) {
            stateMachine.onEvent(PetStateEvent.ArriveAtWanderTarget)
            idleRemainingSec = nextIdleDuration()
            return
        }

        val planeY = bounds.floorY
        val dx = target.x - rootPosition.x
        val dz = target.z - rootPosition.z
        val dist = hypot(dx, dz)

        if (dist <= config.arrivalEpsilonMeters) {
            rootPosition = PetLocomotionMath.clampToHorizontalPlane(target, planeY, bounds)
            wanderTarget = null
            stateMachine.onEvent(PetStateEvent.ArriveAtWanderTarget)
            idleRemainingSec = nextIdleDuration()
            return
        }

        val targetYaw = PetLocomotionMath.computeTargetYawDegrees(dx, dz)
        yawDegrees =
            PetLocomotionMath.stepYawSmooth(
                currentDegrees = yawDegrees,
                targetDegrees = targetYaw,
                maxTurnRateDegPerSec = config.turnRateDegPerSec,
                dtSeconds = dt,
            )

        // Slow slightly while executing sharp turns so motion looks natural and curved.
        val yawError = abs(PetLocomotionMath.shortestAngleDeltaDegrees(yawDegrees, targetYaw))
        val turnSpeedFactor =
            when {
                yawError > 70f -> 0.35f
                yawError > 30f -> 0.70f
                else -> 1.0f
            }

        val stepDist = min(dist, config.walkSpeedMetersPerSec * turnSpeedFactor * dt)
        val invDist = 1f / dist
        val nextPos =
            SpatialVec3(
                x = rootPosition.x + dx * invDist * stepDist,
                y = planeY,
                z = rootPosition.z + dz * invDist * stepDist,
            )
        rootPosition = PetLocomotionMath.clampToHorizontalPlane(nextPos, planeY, bounds)
        walkCyclePhase += dt * 9.5f
    }

    private fun nextIdleDuration(): Float {
        val span = (config.maxIdlePauseSec - config.minIdlePauseSec).coerceAtLeast(0f)
        return config.minIdlePauseSec + random.nextFloat() * span
    }

    private fun buildPoseFrame(): PetPoseFrame {
        val twoPi = (2.0 * PI).toFloat()
        val breathWave = sin(elapsedTimeSec * 0.45f * twoPi)
        val swayWave = sin(elapsedTimeSec * 0.28f * twoPi)

        return when (stateMachine.currentState) {
            PetState.HELD -> {
                PetPoseFrame(
                    rootPosition = rootPosition,
                    rootYawDegrees = yawDegrees,
                    visualYawDegrees = sin(elapsedTimeSec * 1.4f * twoPi) * 4.5f,
                    visualScaleX = 0.96f,
                    visualScaleY = 1.05f,
                    visualScaleZ = 0.96f,
                    snapshot = stateMachine.snapshot,
                )
            }
            PetState.WANDER -> {
                val squash = sin(walkCyclePhase * 2f) * 0.015f
                PetPoseFrame(
                    rootPosition = rootPosition,
                    rootYawDegrees = yawDegrees,
                    visualYawDegrees = sin(walkCyclePhase) * 4.2f,
                    visualScaleX = 1f - squash * 0.5f,
                    visualScaleY = 1f + squash,
                    visualScaleZ = 1f - squash * 0.5f,
                    snapshot = stateMachine.snapshot,
                )
            }
            else -> {
                // Breathing and yaw sway preserve contact for the bottom-centered feet.
                val breathY = 1f + breathWave * 0.016f
                val breathXZ = 1f - breathWave * 0.008f
                PetPoseFrame(
                    rootPosition = rootPosition,
                    rootYawDegrees = yawDegrees,
                    visualYawDegrees = swayWave * 2.0f,
                    visualScaleX = breathXZ,
                    visualScaleY = breathY,
                    visualScaleZ = breathXZ,
                    snapshot = stateMachine.snapshot,
                )
            }
        }
    }

    private companion object {
        const val GRAVITY_METERS_PER_SEC_SQUARED = 4.2f
    }
}
