package com.sprixel.spatialpet.pet.character

import com.sprixel.spatialpet.pet.network.PetRelaySyncBridge
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.CharacterPose
import com.sprixel.spatialpet.settings.CharacterSlot
import com.sprixel.spatialpet.settings.MAX_CHARACTERS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterRosterTest {
    private fun slot(id: Int, tool: String = "dsh") =
        CharacterSlot("deepseek-${id.toString(16).padStart(8, '0')}", "pets/deepseek.json", tool)

    @Test
    fun eachProfileHasItsOwnCharacterClass() {
        assertEquals(::DeepseekCharacter, CharacterRegistry.factoryFor("deepseek"))
        assertEquals(::GptCharacter, CharacterRegistry.factoryFor("codex"))
        assertEquals(::ClaudeCharacter, CharacterRegistry.factoryFor("claude-code"))
        assertEquals(::GeminiCharacter, CharacterRegistry.factoryFor("gemini"))
    }

    @Test
    fun slotsPreserveDisplayIndexesAndSkipUnknownAndDuplicateEntriesBeforeTheLimit() {
        val invalid = slot(0).copy(configPath = "pets/other.json")
        val slots = listOf(invalid, slot(1)) + (1..8).map { slot(it) }
        val selected = selectCharacterSlots(slots) { it.takeIf { value -> value.configPath == "pets/deepseek.json" } }
        assertEquals((1..MAX_CHARACTERS).map { slot(it) }, selected.map { it.value })
        assertEquals(listOf(1, 3, 4, 5, 6), selected.map { it.index })
        assertTrue(CharacterRegistry.supports("deepseek"))
        assertFalse(CharacterRegistry.supports("other"))
    }

    @Test
    fun rosterDiffIgnoresPoseAndOrderChangesAndReportsRebindsAndReplacements() {
        val old = (1..4).map { slot(it) }
        val moved = slot(1).copy(pose = CharacterPose(0.12f, 0.03f, 0.04f, 85f))
        assertEquals(CharacterRosterDiff(emptyList(), emptyList(), emptyList()),
            diffCharacterSlots(old, listOf(old[2], moved, old[3], old[1])))

        val rebound = slot(2, "codex")
        val replaced = slot(4).copy(configPath = "pets/other.json")
        val added = slot(5)
        assertEquals(
            CharacterRosterDiff(listOf(slot(3).instanceId, slot(4).instanceId), listOf(replaced, added), listOf(rebound)),
            diffCharacterSlots(old, listOf(rebound, moved, replaced, added)),
        )
        assertEquals(old.map { it.instanceId }, diffCharacterSlots(old, emptyList()).removedIds)
    }

    @Test
    fun retryReplacesOnlyTheFailedSlots() {
        val original = listOf(slot(1), slot(2), slot(3), slot(4))
        val retried = listOf(original[1].copy(harnessTool = "codex"), original[3])
        val desired = listOf(original[0], retried[0], original[2], retried[1])

        assertEquals(
            CharacterRosterDiff(retried.map { it.instanceId }, retried, emptyList()),
            diffCharacterSlots(original, desired, retryIds = retried.map { it.instanceId }.toSet()),
        )
    }

    @Test
    fun bindingsKeepIndependentInstanceIdsAndFanOutToTheSameTool() {
        val first = slot(1, " DSH ")
        val second = slot(2, "dsh")
        val other = slot(3, "codex")
        val unbound = slot(4, "")
        val bindings = collectCharacterRelayBindings(
            listOf(first, second, other, unbound), CharacterSlot::instanceId, CharacterSlot::harnessTool,
        )
        assertEquals(listOf(first.instanceId, second.instanceId, other.instanceId), bindings.map { it.petId })
        assertEquals(listOf("dsh", "dsh", "codex"), bindings.map { it.tool })

        val delivered = mutableListOf<Pair<String, PetState>>()
        val bridge = PetRelaySyncBridge<CharacterSlot>(
            clientId = "test",
            sendText = { true },
            applyRemoteState = { slot, state -> delivered.add(slot.instanceId to state) },
        )
        bridge.updateBindings(bindings)
        bridge.onRawMessage("""{"type":"state_update","tool":"dsh","state":"working"}""")
        assertEquals(listOf(first.instanceId, second.instanceId).map { it to PetState.WORKING }, delivered)

        delivered.clear()
        bridge.updateBindings(bindings.filter { it.pet != first })
        bridge.onRawMessage("""{"type":"state_update","tool":"dsh","state":"waiting"}""")
        assertEquals(listOf(second.instanceId to PetState.WAITING), delivered)
    }
}
