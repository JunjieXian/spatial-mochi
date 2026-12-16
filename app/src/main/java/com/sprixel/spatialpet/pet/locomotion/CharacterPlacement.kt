package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.settings.CharacterPose
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random

private const val SEPARATION_METERS = 0.0001f

/** Circular horizontal footprint. Touching edges are allowed. */
internal data class CharacterFootprint(val position: SpatialVec3, val radius: Float) {
    fun overlaps(other: CharacterFootprint): Boolean =
        position.distanceXZ(other.position) < radius + other.radius
}

/** Desk markers sit at the feet. Raise older saved poses along with a raised office floor. */
internal fun PetVolumeBounds.withOfficeFloor(desks: Collection<CharacterPose>): PetVolumeBounds {
    val floor = desks.asSequence().map { it.y }.filter { it in minY..maxY }.minOrNull() ?: return this
    return copy(minY = floor, floorY = floor)
}

internal fun chooseCharacterSpawnPose(
    saved: CharacterPose?,
    anchor: CharacterPose,
    bounds: PetVolumeBounds,
    footprintRadius: Float,
    occupied: List<CharacterFootprint>,
    random: Random = Random.Default,
): CharacterPose {
    if (saved != null && saved.isFinite()) {
        val position = PetLocomotionMath.clampToBounds(SpatialVec3(saved.x, saved.y, saved.z), bounds)
        return position.toPose(saved.yawDegrees)
    }

    val origin = PetLocomotionMath.clampToBounds(SpatialVec3(anchor.x, anchor.y, anchor.z), bounds)
    val radius = maxOf(bounds.halfSpanX, bounds.halfSpanZ) * 0.7f
    repeat(24) {
        val candidate = origin + SpatialVec3(
            x = random.nextFloat() * (2f * radius) - radius,
            z = random.nextFloat() * (2f * radius) - radius,
        )
        val position = PetLocomotionMath.clampToBounds(candidate, bounds)
        if (occupied.none { CharacterFootprint(position, footprintRadius).overlaps(it) }) {
            return position.toPose(anchor.yawDegrees)
        }
    }
    val position = nearestClearPosition(CharacterFootprint(origin, footprintRadius), occupied, bounds) ?: origin
    return position.toPose(anchor.yawDegrees)
}

internal fun findCharacterAvoidanceTarget(
    character: CharacterFootprint,
    occupied: List<CharacterFootprint>,
    bounds: PetVolumeBounds,
): SpatialVec3? {
    if (occupied.none(character::overlaps)) return null
    return nearestClearPosition(character, occupied, bounds)
}

private fun nearestClearPosition(
    character: CharacterFootprint,
    occupied: List<CharacterFootprint>,
    bounds: PetVolumeBounds,
): SpatialVec3? {
    val origin = character.position
    var best: SpatialVec3? = null
    var bestDistance = Float.POSITIVE_INFINITY
    fun consider(x: Float, z: Float) {
        if (x !in bounds.minX..bounds.maxX || z !in bounds.minZ..bounds.maxZ) return
        val point = SpatialVec3(x, origin.y, z)
        val distance = origin.distanceXZ(point)
        if (distance >= bestDistance || occupied.any(character.copy(position = point)::overlaps)) return
        best = point
        bestDistance = distance
    }

    // Test radial projections and intersections with walls and other clearance circles.
    for ((i, other) in occupied.withIndex()) {
        val center = other.position
        val r = character.radius + other.radius + SEPARATION_METERS
        val d = center.distanceXZ(origin)
        if (d > 0f) {
            consider(center.x + (origin.x - center.x) * r / d, center.z + (origin.z - center.z) * r / d)
        } else {
            consider(center.x + r, center.z)
            consider(center.x - r, center.z)
            consider(center.x, center.z + r)
            consider(center.x, center.z - r)
        }
        for (x in listOf(bounds.minX, bounds.maxX)) {
            val dx = x - center.x
            if (abs(dx) > r) continue
            val dz = sqrt(r * r - dx * dx)
            consider(x, center.z + dz)
            consider(x, center.z - dz)
        }
        for (z in listOf(bounds.minZ, bounds.maxZ)) {
            val dz = z - center.z
            if (abs(dz) > r) continue
            val dx = sqrt(r * r - dz * dz)
            consider(center.x + dx, z)
            consider(center.x - dx, z)
        }
        for (j in 0 until i) {
            val next = occupied[j]
            val gap = center.distanceXZ(next.position)
            val r2 = character.radius + next.radius + SEPARATION_METERS
            if (gap == 0f || gap > r + r2 || gap < abs(r - r2)) continue
            val along = (r * r - r2 * r2 + gap * gap) / (2f * gap)
            val across = sqrt(maxOf(0f, r * r - along * along))
            val dx = (next.position.x - center.x) / gap
            val dz = (next.position.z - center.z) / gap
            val x = center.x + along * dx
            val z = center.z + along * dz
            consider(x - across * dz, z + across * dx)
            consider(x + across * dz, z - across * dx)
        }
    }
    return best
}

internal fun SpatialVec3.toPose(yawDegrees: Float): CharacterPose =
    CharacterPose(x, y, z, PetLocomotionMath.normalizeAngleDegrees(yawDegrees))

internal fun hasCharacterPoseChanged(previous: CharacterPose?, current: CharacterPose): Boolean {
    if (!current.isFinite()) return false
    if (previous == null || !previous.isFinite()) return true
    val distance = hypot(hypot(current.x - previous.x, current.y - previous.y), current.z - previous.z)
    val yawDelta = PetLocomotionMath.shortestAngleDeltaDegrees(previous.yawDegrees, current.yawDegrees)
    return distance > 0.001f || abs(yawDelta) > 1f
}
