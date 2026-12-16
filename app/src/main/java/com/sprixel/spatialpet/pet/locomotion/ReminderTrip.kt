package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.settings.CharacterPose

/** A reminder borrows the pet's position until a grab or a new working period takes over. */
internal class ReminderTrip {
    private var requested = false
    private var returning = false
    private var origin: CharacterPose? = null
    var destination: SpatialVec3? = null
        private set
    val active: Boolean get() = requested || temporary
    val atFront: Boolean get() = !returning && temporary
    val temporary: Boolean get() = origin != null
    val returningYaw: Float? get() = if (returning) origin?.yawDegrees else null

    fun request() {
        requested = true
    }

    fun end(): SpatialVec3? {
        requested = false
        val home = origin ?: return null
        returning = true
        return SpatialVec3(home.x, home.y, home.z).also { destination = it }
    }

    fun cancel() {
        requested = false
        returning = false
        origin = null
        destination = null
    }

    /** Wait for landing and any existing avoidance walk before recording the return pose. */
    fun advance(
        motion: CharacterMotion,
        bounds: PetVolumeBounds,
        radius: Float,
        occupied: () -> List<CharacterFootprint>,
    ): SpatialVec3? {
        if (!motion.isSettled) return null
        if (returning) {
            returning = false
            origin = null
            destination = null
        }
        if (!requested || origin != null) return null
        val start = motion.position
        // Leave room for the toolbar and the pet's silhouette at the lip of the floor.
        val front = start.copy(z = maxOf(start.z, bounds.maxZ - bounds.halfSpanZ * 0.28f))
        val others = occupied()
        val footprint = CharacterFootprint(front, radius)
        val target = if (others.any(footprint::overlaps)) {
            findCharacterAvoidanceTarget(footprint, others, bounds)
        } else front
        if (target == null || target.z < start.z) {
            cancel()
            return null
        }
        origin = start.toPose(motion.yawDegrees)
        destination = target
        return target
    }
}
