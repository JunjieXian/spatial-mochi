package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.settings.CharacterPose
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

private const val SEPARATION_METERS = 0.002f

/** Axis-aligned horizontal envelope that also contains the model as it turns. */
internal data class CharacterFootprint(val position: SpatialVec3, val halfExtent: Float) {
    fun overlaps(other: CharacterFootprint): Boolean {
        val clearance = halfExtent + other.halfExtent
        return abs(position.x - other.position.x) < clearance &&
            abs(position.z - other.position.z) < clearance
    }
}

internal fun chooseCharacterSpawnPose(
    saved: CharacterPose?,
    anchor: CharacterPose,
    bounds: PetVolumeBounds,
    halfExtent: Float,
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
        if (occupied.none { CharacterFootprint(position, halfExtent).overlaps(it) }) {
            return position.toPose(anchor.yawDegrees)
        }
    }
    val position = nearestClearPosition(CharacterFootprint(origin, halfExtent), occupied, bounds) ?: origin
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
    val xs = mutableListOf(origin.x, bounds.minX, bounds.maxX)
    val zs = mutableListOf(origin.z, bounds.minZ, bounds.maxZ)
    for (other in occupied) {
        val clearance = character.halfExtent + other.halfExtent + SEPARATION_METERS
        xs.add(other.position.x - clearance)
        xs.add(other.position.x + clearance)
        zs.add(other.position.z - clearance)
        zs.add(other.position.z + clearance)
    }

    // A nearest free point lies at the current coordinate or on a blocker/volume edge on each axis.
    var best: SpatialVec3? = null
    var bestDistance = Float.POSITIVE_INFINITY
    for (x in xs.filter { it in bounds.minX..bounds.maxX }) {
        for (z in zs.filter { it in bounds.minZ..bounds.maxZ }) {
            val candidate = SpatialVec3(x, origin.y, z)
            val distance = origin.distanceXZ(candidate)
            if (distance >= bestDistance) continue
            val expanded = CharacterFootprint(candidate, character.halfExtent + SEPARATION_METERS / 2f)
            if (occupied.any(expanded::overlaps)) continue
            best = candidate
            bestDistance = distance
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
    return distance > 0.001f || abs(yawDelta) >= 2f
}
