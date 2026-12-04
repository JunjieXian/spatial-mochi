package com.sprixel.spatialpet.pet.locomotion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pure Kotlin 3D vector in PICO right-handed meter coordinates
 * (+X right, +Y up, +Z toward the user).
 */
data class SpatialVec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    operator fun plus(other: SpatialVec3): SpatialVec3 =
        SpatialVec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: SpatialVec3): SpatialVec3 =
        SpatialVec3(x - other.x, y - other.y, z - other.z)

    fun distanceXZ(other: SpatialVec3): Float = hypot(other.x - x, other.z - z)

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val ZERO = SpatialVec3(0f, 0f, 0f)
    }
}

/**
 * Safe travel bounds for the pet's root origin (bottom-center pivot) inside a Volumetric container.
 * Coordinates are expressed in the container's local right-handed meter space.
 */
data class PetVolumeBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
    val minZ: Float,
    val maxZ: Float,
    val floorY: Float,
) {
    val centerX: Float
        get() = (minX + maxX) * 0.5f

    val centerZ: Float
        get() = (minZ + maxZ) * 0.5f

    val centerOnFloor: SpatialVec3
        get() = SpatialVec3(centerX, floorY, centerZ)

    val halfSpanX: Float
        get() = max(0f, (maxX - minX) * 0.5f)

    val halfSpanZ: Float
        get() = max(0f, (maxZ - minZ) * 0.5f)

    companion object {
        /**
         * Smallest floor clearance (1 mm) above the Volumetric bottom plane to prevent
         * z-fighting or foot clipping while keeping the pet visibly planted on the surface.
         */
        const val DEFAULT_FLOOR_CLEARANCE_METERS = 0.001f

        /**
         * Conservative fallback bounds before SpatialView reports measured container size.
         */
        val DEFAULT =
            PetVolumeBounds(
                minX = -0.18f,
                maxX = 0.18f,
                minY = -0.179f,
                maxY = 0.05f,
                minZ = -0.18f,
                maxZ = 0.18f,
                floorY = -0.179f,
            )

        /**
         * Derives safe pet-root bounds from a measured volume box using a conservative envelope:
         * - Horizontal X/Z reserves `hypot(petHalfWidth, petHalfDepth)` so any yaw rotation
         *   (including 45 deg diagonal box corners) plus procedural roll/scale sway and
         *   [marginMeters] never clips the container walls.
         * - Vertical Y anchors [floorY] directly at `volumeMin.y + floorClearanceMeters`
         *   (plus optional [verticalBottomAnimPaddingMeters]) so bottom-pivoted models rest
         *   flush on the Volumetric container's bottom plane without floating, while reserving
         *   full [petHeight], [verticalTopAnimPaddingMeters], and [marginMeters] overhead.
         * - If the measured volume is smaller than the conservative envelope on any axis, that axis
         *   safely degenerates to its centered point (`min == max`) instead of inverting or throwing.
         */
        fun fromMeasuredVolume(
            volumeMin: SpatialVec3,
            volumeMax: SpatialVec3,
            petHalfWidth: Float,
            petHeight: Float,
            petHalfDepth: Float,
            marginMeters: Float = 0.03f,
            horizontalAnimPaddingMeters: Float = 0.025f,
            verticalTopAnimPaddingMeters: Float = 0.03f,
            verticalBottomAnimPaddingMeters: Float = 0f,
            floorClearanceMeters: Float = DEFAULT_FLOOR_CLEARANCE_METERS,
        ): PetVolumeBounds {
            val safeHalfW = max(0f, petHalfWidth)
            val safeHeight = max(0f, petHeight)
            val safeHalfD = max(0f, petHalfDepth)
            val safeMargin = max(0f, marginMeters)
            val safeHorizAnim = max(0f, horizontalAnimPaddingMeters)
            val safeTopAnim = max(0f, verticalTopAnimPaddingMeters)
            val safeBottomAnim = max(0f, verticalBottomAnimPaddingMeters)
            val safeFloorClearance = max(0f, floorClearanceMeters)

            val rotatedHorizontalRadius = hypot(safeHalfW, safeHalfD) + safeHorizAnim + safeMargin

            val rawMinX = volumeMin.x + rotatedHorizontalRadius
            val rawMaxX = volumeMax.x - rotatedHorizontalRadius
            val centerX = (volumeMin.x + volumeMax.x) * 0.5f
            val safeMinX = if (rawMinX <= rawMaxX) rawMinX else centerX
            val safeMaxX = if (rawMinX <= rawMaxX) rawMaxX else centerX

            val rawMinZ = volumeMin.z + rotatedHorizontalRadius
            val rawMaxZ = volumeMax.z - rotatedHorizontalRadius
            val centerZ = (volumeMin.z + volumeMax.z) * 0.5f
            val safeMinZ = if (rawMinZ <= rawMaxZ) rawMinZ else centerZ
            val safeMaxZ = if (rawMinZ <= rawMaxZ) rawMaxZ else centerZ

            val rawMinY = volumeMin.y + safeBottomAnim + safeFloorClearance
            val rawMaxY = volumeMax.y - safeHeight - safeTopAnim - safeMargin
            val centerBottomY = (volumeMin.y + volumeMax.y) * 0.5f - safeHeight * 0.5f
            val safeMinY = if (rawMinY <= rawMaxY) rawMinY else centerBottomY
            val safeMaxY = if (rawMinY <= rawMaxY) rawMaxY else centerBottomY

            val floorY = safeMinY

            return PetVolumeBounds(
                minX = safeMinX,
                maxX = safeMaxX,
                minY = safeMinY,
                maxY = safeMaxY,
                minZ = safeMinZ,
                maxZ = safeMaxZ,
                floorY = floorY,
            )
        }
    }
}

/**
 * Pure math utilities for XZ wandering, volume clipping prevention, and smooth yaw turning.
 */
object PetLocomotionMath {
    private const val RAD_TO_DEG = (180.0 / PI).toFloat()
    private const val TWO_PI = (2.0 * PI).toFloat()

    fun clampToBounds(
        position: SpatialVec3,
        bounds: PetVolumeBounds,
    ): SpatialVec3 =
        SpatialVec3(
            x = position.x.coerceIn(bounds.minX, bounds.maxX),
            y = position.y.coerceIn(bounds.minY, bounds.maxY),
            z = position.z.coerceIn(bounds.minZ, bounds.maxZ),
        )

    fun clampToHorizontalPlane(
        position: SpatialVec3,
        planeY: Float,
        bounds: PetVolumeBounds,
    ): SpatialVec3 =
        SpatialVec3(
            x = position.x.coerceIn(bounds.minX, bounds.maxX),
            y = planeY.coerceIn(bounds.minY, bounds.maxY),
            z = position.z.coerceIn(bounds.minZ, bounds.maxZ),
        )

    /**
     * Picks the next horizontal XZ destination around [anchorCenter] within [wanderRadiusMeters],
     * strictly clipped inside [bounds] while preserving [anchorCenter]'s clamped Y height.
     * Attempts multiple samples to ensure a meaningful travel distance of at least
     * [minStepDistanceMeters] when space permits.
     */
    fun pickNextWanderTarget(
        anchorCenter: SpatialVec3,
        currentPosition: SpatialVec3,
        bounds: PetVolumeBounds,
        wanderRadiusMeters: Float,
        minStepDistanceMeters: Float = 0.06f,
        random: Random = Random.Default,
    ): SpatialVec3 {
        val clampedAnchor = clampToBounds(anchorCenter, bounds)
        val planeY = clampedAnchor.y
        val clampedCurrent = clampToHorizontalPlane(currentPosition, planeY, bounds)
        val effectiveRadius = max(0f, wanderRadiusMeters)

        if (effectiveRadius <= 1e-4f || (bounds.halfSpanX <= 1e-4f && bounds.halfSpanZ <= 1e-4f)) {
            return clampedAnchor
        }

        var bestCandidate = clampedAnchor
        var bestDistance = clampedCurrent.distanceXZ(bestCandidate)

        repeat(12) {
            val angle = random.nextFloat() * TWO_PI
            val radialFraction = 0.45f + 0.55f * random.nextFloat()
            val dist = effectiveRadius * radialFraction
            val rawCandidate =
                SpatialVec3(
                    x = clampedAnchor.x + sin(angle) * dist,
                    y = planeY,
                    z = clampedAnchor.z + cos(angle) * dist,
                )
            val candidate = clampToHorizontalPlane(rawCandidate, planeY, bounds)
            val stepDist = clampedCurrent.distanceXZ(candidate)
            if (stepDist >= minStepDistanceMeters) {
                return candidate
            }
            if (stepDist > bestDistance) {
                bestDistance = stepDist
                bestCandidate = candidate
            }
        }

        // Deterministic fallback toward the opposite side of the anchor if random samples were too close.
        if (bestDistance < minStepDistanceMeters) {
            val fallbackX =
                if (clampedCurrent.x >= clampedAnchor.x) {
                    clampedAnchor.x - effectiveRadius * 0.7f
                } else {
                    clampedAnchor.x + effectiveRadius * 0.7f
                }
            val fallbackZ =
                if (clampedCurrent.z >= clampedAnchor.z) {
                    clampedAnchor.z - effectiveRadius * 0.45f
                } else {
                    clampedAnchor.z + effectiveRadius * 0.45f
                }
            val fallback =
                clampToHorizontalPlane(
                    SpatialVec3(fallbackX, planeY, fallbackZ),
                    planeY,
                    bounds,
                )
            if (clampedCurrent.distanceXZ(fallback) > bestDistance) {
                return fallback
            }
        }

        return bestCandidate
    }

    /**
     * Computes yaw angle in degrees in PICO right-handed space (+Z forward = 0 deg,
     * +X right = +90 deg, -X left = -90 deg, -Z backward = ±180 deg).
     */
    fun computeTargetYawDegrees(
        dx: Float,
        dz: Float,
    ): Float {
        if (!dx.isFinite() || !dz.isFinite() || hypot(dx, dz) < 1e-5f) return 0f
        return normalizeAngleDegrees(atan2(dx, dz) * RAD_TO_DEG)
    }

    fun normalizeAngleDegrees(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        var angle = degrees % 360f
        if (angle > 180f) angle -= 360f
        if (angle < -180f) angle += 360f
        return angle
    }

    fun shortestAngleDeltaDegrees(
        fromDegrees: Float,
        toDegrees: Float,
    ): Float = normalizeAngleDegrees(toDegrees - fromDegrees)

    /**
     * Advances [currentDegrees] toward [targetDegrees] along the shortest angular arc,
     * capped by [maxTurnRateDegPerSec] * [dtSeconds].
     */
    fun stepYawSmooth(
        currentDegrees: Float,
        targetDegrees: Float,
        maxTurnRateDegPerSec: Float,
        dtSeconds: Float,
    ): Float {
        if (!currentDegrees.isFinite() || !targetDegrees.isFinite()) return 0f
        if (!maxTurnRateDegPerSec.isFinite() || !dtSeconds.isFinite() || dtSeconds <= 0f) {
            return normalizeAngleDegrees(currentDegrees)
        }
        val delta = shortestAngleDeltaDegrees(currentDegrees, targetDegrees)
        val maxStep = max(0f, maxTurnRateDegPerSec * dtSeconds)
        return if (abs(delta) <= maxStep) {
            normalizeAngleDegrees(targetDegrees)
        } else {
            val step = if (delta > 0f) min(delta, maxStep) else max(delta, -maxStep)
            normalizeAngleDegrees(currentDegrees + step)
        }
    }

    /**
     * Resolves the desired IDLE yaw angle (in degrees, +Z forward = 0 deg) so the pet's front
     * faces [viewerPosition] from [petPosition], respecting horizontal-distance and angular
     * deadzones to prevent jitter.
     *
     * Returns `null` when [viewerPosition] is non-finite, within [minHorizontalDistanceMeters],
     * or already within [yawDeadzoneDegrees] of [currentYawDegrees]. When [viewerPosition] is
     * `null` and [hasViewerSource] is false, defaults toward `+Z` (0 deg) if outside the angular
     * deadzone.
     */
    fun resolveIdleLookTargetYawDegrees(
        petPosition: SpatialVec3,
        viewerPosition: SpatialVec3?,
        hasViewerSource: Boolean,
        currentYawDegrees: Float,
        minHorizontalDistanceMeters: Float = 0.05f,
        yawDeadzoneDegrees: Float = 2f,
    ): Float? {
        if (!petPosition.isFinite() || !currentYawDegrees.isFinite()) return null
        val safeMinDist = max(0f, minHorizontalDistanceMeters)
        val safeYawDeadzone = max(0f, yawDeadzoneDegrees)

        val desiredYaw =
            if (viewerPosition == null) {
                if (hasViewerSource) return null else 0f
            } else {
                if (!viewerPosition.isFinite()) return null
                val dx = viewerPosition.x - petPosition.x
                val dz = viewerPosition.z - petPosition.z
                if (hypot(dx, dz) <= safeMinDist) return null
                computeTargetYawDegrees(dx, dz)
            }

        val delta = abs(shortestAngleDeltaDegrees(currentYawDegrees, desiredYaw))
        return if (delta > safeYawDeadzone) desiredYaw else null
    }

    /**
     * Exponentially damped shortest-arc yaw interpolation capped by [maxTurnRateDegPerSec] *
     * [dtSeconds] for smooth, natural IDLE head/body orientation toward the user.
     */
    fun stepYawDamped(
        currentDegrees: Float,
        targetDegrees: Float,
        dampingRatePerSec: Float,
        maxTurnRateDegPerSec: Float,
        dtSeconds: Float,
    ): Float {
        if (!currentDegrees.isFinite()) return 0f
        if (!targetDegrees.isFinite()) return normalizeAngleDegrees(currentDegrees)
        if (!dampingRatePerSec.isFinite() || !maxTurnRateDegPerSec.isFinite() || !dtSeconds.isFinite() || dtSeconds <= 0f) {
            return normalizeAngleDegrees(currentDegrees)
        }
        val delta = shortestAngleDeltaDegrees(currentDegrees, targetDegrees)
        if (abs(delta) <= 1e-3f) return normalizeAngleDegrees(targetDegrees)
        val safeDamping = max(0f, dampingRatePerSec)
        val blend = (1f - exp(-safeDamping * dtSeconds)).coerceIn(0f, 1f)
        val maxStep = max(0f, maxTurnRateDegPerSec * dtSeconds)
        val desiredStep = delta * blend
        val clampedStep =
            if (abs(desiredStep) > maxStep) {
                if (delta > 0f) maxStep else -maxStep
            } else {
                desiredStep
            }
        return normalizeAngleDegrees(currentDegrees + clampedStep)
    }
}
