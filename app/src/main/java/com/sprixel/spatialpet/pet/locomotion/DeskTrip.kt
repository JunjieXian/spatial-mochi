package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.CharacterPose

/** Relay events assign a desk. Only an observed task completion can schedule a break. */
internal class DeskTrip {
    private var remote = PetState.IDLE
    private var deskPending = false
    private var breakPending = false
    var assigned: CharacterPose? = null
        private set
    var resting: CharacterPose? = null
        private set
    val facingViewer get() = remote == PetState.WAITING
    val reserved get() = (assigned ?: resting)?.position()

    fun update(state: PetState) {
        if (state == remote) return
        val previous = remote
        remote = state
        when (state) {
            PetState.WORKING, PetState.WAITING -> {
                resting = null
                breakPending = false
                deskPending = assigned == null
            }
            PetState.DONE -> {
                deskPending = false
                breakPending = previous == PetState.WORKING || previous == PetState.WAITING ||
                    previous == PetState.THINKING
            }
            PetState.IDLE -> {
                assigned = null
                deskPending = false
            }
            PetState.THINKING -> {
                resting = null
                breakPending = false
            }
            else -> grab()
        }
    }

    fun grab() {
        deskPending = false
        breakPending = false
        assigned = null
        resting = null
    }

    fun reset() {
        grab()
        remote = PetState.IDLE
    }

    fun destination(desk: CharacterPose?, held: Boolean): SpatialVec3? {
        if (held || desk == null || (!deskPending && assigned == null)) return null
        if (assigned == desk) return null
        deskPending = false
        assigned = desk
        return desk.position()
    }

    fun startBreak(visual: PetState, choose: () -> CharacterPose?): SpatialVec3? {
        if (!breakPending || visual != PetState.IDLE) return null
        breakPending = false
        assigned = null
        resting = choose()
        return resting?.position()
    }

    private fun CharacterPose.position() = SpatialVec3(x, y, z)
}

internal fun chooseRelaxSpot(
    spots: List<CharacterPose>,
    radius: Float,
    occupied: List<CharacterFootprint>,
): CharacterPose? = spots.filter { pose ->
    val candidate = CharacterFootprint(SpatialVec3(pose.x, pose.y, pose.z), radius)
    occupied.none(candidate::overlaps)
}.randomOrNull()
