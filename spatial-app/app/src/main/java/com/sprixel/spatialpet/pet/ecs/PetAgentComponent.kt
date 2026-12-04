package com.sprixel.spatialpet.pet.ecs

import com.pico.spatial.core.ecs.Component
import com.sprixel.spatialpet.pet.locomotion.PetLocomotionController
import com.sprixel.spatialpet.pet.model.PetModelHandle
import com.sprixel.spatialpet.pet.state.PetStateSnapshot

/**
 * Custom ECS Component binding a pet Entity to its [PetLocomotionController] and [PetModelHandle].
 *
 * State notifications to Compose UI are strictly edge-triggered (only when [PetStateSnapshot]
 * changes) so per-frame 3D updates never trigger Compose recomposition.
 */
class PetAgentComponent(
    var controller: PetLocomotionController? = null,
    var modelHandle: PetModelHandle? = null,
    var onSnapshotChanged: ((PetStateSnapshot) -> Unit)? = null,
) : Component() {
    internal var lastPublishedSnapshot: PetStateSnapshot? = null

    fun publishSnapshotIfChanged(snapshot: PetStateSnapshot) {
        if (lastPublishedSnapshot != snapshot) {
            lastPublishedSnapshot = snapshot
            onSnapshotChanged?.invoke(snapshot)
        }
    }
}
