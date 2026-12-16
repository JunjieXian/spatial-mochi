package com.sprixel.spatialpet.pet.network

import com.sprixel.spatialpet.pet.state.PetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerStatesTest {
    private val signals = mutableListOf<Pair<String, PetState?>>()
    private val bridge = PetRelaySyncBridge<String>(
        clientId = "test",
        sendText = { true },
        applyRemoteState = { _, _ -> },
        onReminder = { pet, status -> signals.add(pet to status?.state) },
    )
    private val first = RelayPetBinding("a", "first", "openai_codex")
    private val second = RelayPetBinding("b", "second", "codex")
    private val waiting = """{"type":"snapshot","tools":{"codex":{"state":"waiting","sessionId":"s"}}}"""
    private val states get() = bridge.workerStates.value

    private fun update(state: String, detail: String = "", time: Long = 0, session: String = "s") {
        bridge.onRawMessage(
            """{"type":"state_update","tool":"codex","state":"$state","sessionId":"$session","detail":"$detail","updatedAt":$time,"event":"tool/call"}""",
        )
    }

    @Test
    fun workingUpdatesPublishOnlyTheCurrentState() {
        bridge.updateBindings(listOf(first))
        repeat(7) { update("working", "step $it", it.toLong()) }
        update("working", "step 6", 99)
        assertEquals(mapOf("first" to PetState.WORKING), states)
        assertTrue(signals.isEmpty())
    }

    @Test
    fun reconnectRestoresScreensWithoutReplayingAlerts() {
        bridge.onConnected()
        bridge.onRawMessage(waiting)
        bridge.updateBindings(listOf(first, second))
        val before = states
        assertEquals(mapOf("first" to PetState.WAITING, "second" to PetState.WAITING), before)
        bridge.onRawMessage(waiting)
        bridge.onDisconnected()
        assertTrue(states.isEmpty())
        bridge.onConnected()
        assertTrue(states.isEmpty())
        bridge.onRawMessage(waiting)
        assertEquals(before, states)
        assertEquals(
            listOf("a" to PetState.WAITING, "b" to PetState.WAITING, "a" to null, "b" to null),
            signals,
        )
    }

    @Test
    fun onlyNewEpisodesTriggerAnotherReminder() {
        bridge.updateBindings(listOf(first))
        update("waiting")
        update("waiting", "permission")
        assertEquals(PetState.WAITING, states["first"])
        update("error")
        assertEquals(PetState.ERROR, states["first"])
        update("error", session = "another")
        update("working")
        assertEquals(PetState.WORKING, states["first"])
        update("waiting")
        assertEquals(
            listOf(PetState.WAITING, PetState.ERROR, PetState.ERROR, null, PetState.WAITING),
            signals.map { it.second },
        )
    }

    @Test
    fun rebindAndServerResetPreventStaleDetails() {
        bridge.updateBindings(listOf(first))
        bridge.onRawMessage(waiting)
        bridge.updateBindings(listOf(first.copy(tool = "dsh")))
        assertTrue(states.isEmpty())
        assertNull(signals.last().second)
        bridge.updateBindings(listOf(first))
        assertEquals(2, signals.size)
        bridge.resetTasks()
        assertTrue(states.isEmpty())
        bridge.onRawMessage(waiting)
        assertEquals(3, signals.size)
        bridge.onRawMessage("""{"type":"snapshot","tools":{}}""")
        assertTrue(states.isEmpty())
        assertNull(signals.last().second)
    }
}
