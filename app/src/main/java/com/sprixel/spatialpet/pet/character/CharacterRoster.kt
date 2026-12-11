package com.sprixel.spatialpet.pet.character

import com.sprixel.spatialpet.pet.network.RelayPetBinding
import com.sprixel.spatialpet.pet.network.normalizeToolId
import com.sprixel.spatialpet.settings.CharacterSlot
import com.sprixel.spatialpet.settings.MAX_CHARACTERS

internal data class CharacterRosterDiff(
    val removedIds: List<String>,
    val added: List<CharacterSlot>,
    val rebound: List<CharacterSlot>,
)

internal fun diffCharacterSlots(
    active: List<CharacterSlot>,
    desired: List<CharacterSlot>,
    retryIds: Set<String> = emptySet(),
): CharacterRosterDiff {
    val previous = active.associateBy { it.instanceId }
    val next = desired.associateBy { it.instanceId }
    return CharacterRosterDiff(
        removedIds = active.filter { it.instanceId in retryIds || next[it.instanceId]?.configPath != it.configPath }
            .map { it.instanceId },
        added = desired.filter { it.instanceId in retryIds || previous[it.instanceId]?.configPath != it.configPath },
        rebound = desired.filter { slot ->
            val old = previous[slot.instanceId]
            slot.instanceId !in retryIds &&
                old != null && old.configPath == slot.configPath && old.harnessTool != slot.harnessTool
        },
    )
}

internal fun selectCharacterSlots(
    slots: List<CharacterSlot>,
    resolveSlot: (CharacterSlot) -> CharacterSlot?,
): List<IndexedValue<CharacterSlot>> =
    slots.asSequence()
        .withIndex()
        .filter { it.value.instanceId.isNotBlank() }
        .mapNotNull { (index, slot) -> resolveSlot(slot)?.let { IndexedValue(index, it) } }
        .distinctBy { it.value.instanceId }
        .take(MAX_CHARACTERS)
        .toList()

internal fun <P> collectCharacterRelayBindings(
    characters: List<P>,
    instanceId: (P) -> String,
    harnessTool: (P) -> String,
): List<RelayPetBinding<P>> = characters.mapNotNull { character ->
    val tool = normalizeToolId(harnessTool(character))
    if (tool.isEmpty()) null else RelayPetBinding(character, instanceId(character), tool)
}
