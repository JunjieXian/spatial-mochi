package com.sprixel.spatialpet.pet.character

import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import com.sprixel.spatialpet.pet.config.PetCatalogEntry
import com.sprixel.spatialpet.pet.config.PetProfileCatalog
import com.sprixel.spatialpet.pet.locomotion.CharacterFootprint
import com.sprixel.spatialpet.pet.locomotion.findCharacterAvoidanceTarget
import com.sprixel.spatialpet.pet.network.RelayPetBinding
import com.sprixel.spatialpet.pet.network.resolveBoundTool
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.scene.VolumeRegionMeters
import com.sprixel.spatialpet.settings.CharacterPose
import com.sprixel.spatialpet.settings.CharacterSlot
import com.sprixel.spatialpet.settings.MAX_CHARACTERS

@MainThread
internal class CharacterManager(
    private val scene: CharacterScene,
    private val catalog: List<PetCatalogEntry>,
    private val updateRelayBindings: (List<RelayPetBinding<CharacterBase>>) -> Unit,
    private val onPoseChanged: (String, CharacterPose) -> Unit,
) {
    private val active = mutableMapOf<String, CharacterBase>()
    private var activeSlots = emptyList<CharacterSlot>()
    private var ordered by mutableStateOf(emptyList<CharacterBase>())
    private var volume: VolumeRegionMeters? = null
    private var viewerYawDegrees = 0f
    private val settledOrder = linkedSetOf<String>()
    private var lastAvoidanceFootprints: Map<String, CharacterFootprint>? = null
    private val onFrame: () -> Unit = ::updatePlacement

    val characters: List<CharacterRuntimeInfo>
        get() = ordered.map { character ->
            CharacterRuntimeInfo(
                instanceId = character.instanceId,
                profileId = character.profile.id,
                displayName = character.profile.name,
                iconPath = character.profile.iconPath,
                index = character.index,
                harnessTool = character.harnessTool,
                state = character.state,
                loadState = character.loadState,
            )
        }

    fun spawn(slot: CharacterSlot) {
        if (active.size < MAX_CHARACTERS && slot.instanceId !in active) sync(activeSlots + slot)
    }

    fun destroy(instanceId: String) {
        sync(activeSlots.filterNot { it.instanceId == instanceId })
    }

    fun retryFailedCharacters(slots: List<CharacterSlot>) {
        val failedIds = ordered.filter { it.loadState == PetModelLoadState.FAILED }
            .mapTo(mutableSetOf()) { it.instanceId }
        if (failedIds.isNotEmpty()) sync(slots, failedIds)
    }

    fun sync(slots: List<CharacterSlot>) = sync(slots, emptySet())

    private fun sync(slots: List<CharacterSlot>, retryIds: Set<String>) {
        val desired = selectCharacterSlots(slots, ::resolveSlot)
        val desiredSlots = desired.map { it.value }
        val diff = diffCharacterSlots(activeSlots, desiredSlots, retryIds)
        val additions = diff.added.mapNotNull { slot ->
            createCharacter(slot)?.let { slot.instanceId to it }
        }.toMap()
        // Keep failed entries visible for another retry if creating their replacement throws.
        val retiring = diff.removedIds
            .filter { it !in retryIds || it in additions }
            .mapNotNull(active::get)
        retiring.forEach(CharacterBase::cancel)
        diff.rebound.forEach { active[it.instanceId]?.bindHarness(it.harnessTool) }

        val next = desired.mapNotNull { (index, slot) ->
            val character = additions[slot.instanceId] ?: active[slot.instanceId]?.takeUnless { it in retiring }
            character?.also { it.index = index + 1 }
        }
        try {
            // Cancelled entries are excluded before any of their native resources are removed.
            if (retiring.isNotEmpty() || additions.isNotEmpty() || diff.rebound.isNotEmpty() ||
                ordered != next
            ) {
                updateRelayBindings(collectCharacterRelayBindings(next, CharacterBase::instanceId, CharacterBase::harnessTool))
            }
        } finally {
            retiring.forEach { character ->
                character.release()
                active.remove(character.instanceId)
                settledOrder.remove(character.instanceId)
            }
            active.putAll(additions)
            activeSlots = desiredSlots.filter { it.instanceId in active }
            ordered = next
            additions.values.forEach { character ->
                character.updateViewerYaw(viewerYawDegrees)
                character.updateVolume(volume, ::occupied, onFrame)
                character.start(::occupied, onFrame)
            }
        }
    }

    private fun resolveSlot(slot: CharacterSlot): CharacterSlot? {
        val entry = PetProfileCatalog.findEntry(catalog, slot.configPath)
        if (entry == null || !CharacterRegistry.supports(entry.profile.id)) {
            Log.w(TAG, "Skipping slot '${slot.instanceId}' with unregistered profile '${slot.configPath}'.")
            return null
        }
        return slot.copy(
            configPath = entry.configPath,
            harnessTool = resolveBoundTool(slot.harnessTool, entry.profile.defaultHarnessTool),
        )
    }

    private fun createCharacter(slot: CharacterSlot): CharacterBase? {
        val entry = checkNotNull(PetProfileCatalog.findEntry(catalog, slot.configPath))
        return try {
            CharacterRegistry.create(slot, entry.profile, scene)
        } catch (error: Exception) {
            Log.w(TAG, "Could not create character '${slot.instanceId}'.", error)
            null
        }
    }

    fun find(entity: Entity): CharacterBase? = active.values.firstOrNull { it.entity == entity }

    fun workerAt(index: Int): CharacterBase? = ordered.firstOrNull { it.index == index }

    fun beginGrab(character: CharacterBase) {
        settledOrder.remove(character.instanceId)
        lastAvoidanceFootprints = null
        character.beginGrab()
    }

    fun updateVolume(region: VolumeRegionMeters) {
        if (volume == region) return
        volume = region
        lastAvoidanceFootprints = null
        ordered.forEach { it.updateVolume(region, ::occupied, onFrame) }
    }

    fun updateViewerYaw(degrees: Float) {
        viewerYawDegrees = degrees
        ordered.forEach { it.updateViewerYaw(degrees) }
    }

    private fun occupied(character: CharacterBase): List<CharacterFootprint> =
        ordered.mapNotNull { other ->
            if (other === character) null else other.motion()?.let { other.footprint(other.reservedPosition ?: it.position) }
        }

    private fun updatePlacement() {
        val motion = ordered.mapNotNull { current ->
            current.motion()?.let { current.instanceId to it }
        }.toMap()
        val settled = motion.filterValues { it.isSettled }
        settledOrder.retainAll(settled.keys)
        settledOrder.addAll(settled.keys)
        if (motion.values.none { it.hasMoveTarget }) {
            val footprints = settledOrder.associateWith { id ->
                active.getValue(id).footprint(settled.getValue(id).position)
            }
            if (footprints != lastAvoidanceFootprints) {
                lastAvoidanceFootprints = footprints
                startAvoidance(footprints)
            }
        }
        // A character scheduled to walk away reports once it arrives.
        ordered.forEach { it.updatePlacement(onPoseChanged, ::occupied) }
    }

    private fun startAvoidance(footprints: Map<String, CharacterFootprint>) {
        // Let the assigned worker keep its desk when an idle pet occupies it.
        val orderedIds = settledOrder.sortedByDescending { active.getValue(it).occupiesDesk }
        for (index in orderedIds.lastIndex downTo 1) {
            val id = orderedIds[index]
            val character = active.getValue(id)
            val bounds = character.bounds ?: continue
            if (!character.canWalk || character.occupiesDesk) continue
            val footprint = footprints.getValue(id)
            val overlapsEarlier = orderedIds.take(index).any { footprint.overlaps(footprints.getValue(it)) }
            if (!overlapsEarlier) continue
            // Only settled pairs trigger a walk, but a turning pet still occupies its destination.
            val destination = findCharacterAvoidanceTarget(footprint, occupied(character), bounds) ?: continue
            character.moveTo(destination)
            return
        }
    }

    fun close() = sync(emptyList())

    private companion object {
        const val TAG = "SpatialPetRoster"
    }
}
