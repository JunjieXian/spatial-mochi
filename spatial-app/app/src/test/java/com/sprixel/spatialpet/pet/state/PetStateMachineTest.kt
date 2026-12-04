package com.sprixel.spatialpet.pet.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetStateMachineTest {
    @Test
    fun initialSnapshot_isIdleWithWanderDisabled() {
        val sm = PetStateMachine()
        assertEquals(PetState.IDLE, sm.currentState)
        assertEquals(PetBehaviorMode.STAY_IDLE, sm.behaviorMode)
        assertEquals(PetStateSnapshot(), sm.snapshot)
        assertFalse(sm.onEvent(PetStateEvent.StartWander).accepted)
    }

    @Test
    fun wanderCycle_transitionsBetweenIdleAndWanderWhenAutonomous() {
        val sm = PetStateMachine()
        sm.onEvent(PetStateEvent.SetBehaviorMode(PetBehaviorMode.AUTONOMOUS_WANDER))

        val start = sm.onEvent(PetStateEvent.StartWander)
        assertTrue(start.accepted)
        assertEquals(PetState.WANDER, sm.currentState)

        val arrive = sm.onEvent(PetStateEvent.ArriveAtWanderTarget)
        assertTrue(arrive.accepted)
        assertEquals(PetState.IDLE, sm.currentState)
    }

    @Test
    fun toggleBehaviorMode_haltsActiveWanderAndBlocksFutureWander() {
        val sm = PetStateMachine(initialMode = PetBehaviorMode.AUTONOMOUS_WANDER)
        sm.onEvent(PetStateEvent.StartWander)
        assertEquals(PetState.WANDER, sm.currentState)

        val toggledOff = sm.onEvent(PetStateEvent.ToggleBehaviorMode)
        assertTrue(toggledOff.accepted)
        assertEquals(PetBehaviorMode.STAY_IDLE, sm.behaviorMode)
        assertEquals(PetState.IDLE, sm.currentState)

        val blockedWander = sm.onEvent(PetStateEvent.StartWander)
        assertFalse(blockedWander.accepted)
        assertEquals(PetState.IDLE, sm.currentState)

        sm.onEvent(PetStateEvent.ToggleBehaviorMode)
        assertEquals(PetBehaviorMode.AUTONOMOUS_WANDER, sm.behaviorMode)
        assertTrue(sm.onEvent(PetStateEvent.StartWander).accepted)
        assertEquals(PetState.WANDER, sm.currentState)
    }

    @Test
    fun dragLifecycle_entersHeldAndPreservesBehaviorModeOnRelease() {
        val sm = PetStateMachine(initialMode = PetBehaviorMode.AUTONOMOUS_WANDER)
        sm.onEvent(PetStateEvent.StartWander)

        val begin = sm.onEvent(PetStateEvent.BeginDrag)
        assertTrue(begin.accepted)
        assertEquals(PetState.HELD, sm.currentState)
        assertEquals(PetBehaviorMode.AUTONOMOUS_WANDER, sm.behaviorMode)

        // Re-entrant BeginDrag is idempotent (rejected without changing state)
        val duplicateBegin = sm.onEvent(PetStateEvent.BeginDrag)
        assertFalse(duplicateBegin.accepted)
        assertFalse(duplicateBegin.changed)
        assertEquals(PetState.HELD, sm.currentState)

        // Reset and wander requests are ignored while held
        assertFalse(sm.onEvent(PetStateEvent.ResetToCenter).accepted)
        assertFalse(sm.onEvent(PetStateEvent.StartWander).accepted)

        val end = sm.onEvent(PetStateEvent.EndDrag)
        assertTrue(end.accepted)
        assertEquals(PetState.IDLE, sm.currentState)
        assertEquals(PetBehaviorMode.AUTONOMOUS_WANDER, sm.behaviorMode)

        // Duplicate EndDrag is idempotent (rejected safely)
        val duplicateEnd = sm.onEvent(PetStateEvent.EndDrag)
        assertFalse(duplicateEnd.accepted)
        assertFalse(duplicateEnd.changed)
        assertEquals(PetState.IDLE, sm.currentState)
    }

    @Test
    fun externalStateHook_enforcesAllowlistAndRejectsHeldSpoofing() {
        val sm = PetStateMachine()

        // External request cannot spoof HELD or hijack locomotion WANDER
        val spoofHeld =
            sm.onEvent(PetStateEvent.ExternalStateRequested(PetState.HELD, source = "external"))
        assertFalse(spoofHeld.accepted)
        assertEquals(PetState.IDLE, sm.currentState)

        val spoofWander =
            sm.onEvent(PetStateEvent.ExternalStateRequested(PetState.WANDER, source = "external"))
        assertFalse(spoofWander.accepted)
        assertEquals(PetState.IDLE, sm.currentState)

        // Allowlisted V2/V3 states succeed when not HELD
        val thinking =
            sm.onEvent(PetStateEvent.ExternalStateRequested(PetState.THINKING, source = "v3_harness"))
        assertTrue(thinking.accepted)
        assertEquals(PetState.THINKING, sm.currentState)

        val happy =
            sm.onEvent(PetStateEvent.ExternalStateRequested(PetState.HAPPY, source = "v2_tap"))
        assertTrue(happy.accepted)
        assertEquals(PetState.HAPPY, sm.currentState)

        // User grip blocks all external state overrides
        sm.onEvent(PetStateEvent.BeginDrag)
        val blockedShy =
            sm.onEvent(PetStateEvent.ExternalStateRequested(PetState.SHY, source = "v2_poke"))
        assertFalse(blockedShy.accepted)
        assertEquals(PetState.HELD, sm.currentState)
    }
}
