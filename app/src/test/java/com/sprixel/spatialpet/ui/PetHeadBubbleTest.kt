package com.sprixel.spatialpet.ui

import com.sprixel.spatialpet.pet.character.DEEPSEEK_IDLE_TO_SLEEPY_SECONDS
import com.sprixel.spatialpet.pet.state.PetAnimationStateMachine
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.pet.state.PetVisualStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetHeadBubbleTest {
    @Test
    fun resolvePetBubbleUiState_hidesIdleAndHeldAndShowsAllOtherStates() {
        val idle = resolvePetBubbleUiState(PetVisualStatus(PetState.IDLE, detail = "ignored"))
        assertFalse(idle.visible)
        assertEquals(PetState.IDLE, idle.state)

        val held = resolvePetBubbleUiState(PetVisualStatus(PetState.HELD, detail = "ignored"))
        assertFalse(held.visible)
        assertEquals(PetState.HELD, held.state)

        val expectedVisible =
            listOf(
                Triple(PetState.THINKING, "💭", PetBubbleMotion.THINKING_DOTS),
                Triple(PetState.WORKING, "⚡", PetBubbleMotion.WORKING_SPINNER),
                Triple(PetState.WAITING, "✋", PetBubbleMotion.WAITING_PULSE),
                Triple(PetState.DONE, "✨", PetBubbleMotion.DONE_POP),
                Triple(PetState.ERROR, "😵", PetBubbleMotion.ERROR_SHAKE),
                Triple(PetState.HAPPY, "💖", PetBubbleMotion.HAPPY_BOUNCE),
                Triple(PetState.SLEEPY, "💤", PetBubbleMotion.SLEEPY_DRIFT),
            )
        for ((state, emoji, motion) in expectedVisible) {
            val resolved = resolvePetBubbleUiState(PetVisualStatus(state, detail = "  Step\n\t1  "))
            assertTrue("Expected $state bubble to be visible", resolved.visible)
            assertEquals(state, resolved.state)
            assertEquals(emoji, resolved.emoji)
            assertEquals(motion, resolved.motion)
            assertEquals("Step 1", resolved.detail)
        }
    }

    @Test
    fun stateMachineDetailLifecycle_tracksHoldTapAndDoneExpiryCorrectly() {
        val machine = PetAnimationStateMachine()

        // Remote WORKING with detail shows WORKING + detail
        machine.applyRemoteState(PetState.WORKING, detail = "Running tests", tool = "codex")
        var bubble = resolvePetBubbleUiState(machine.visualStatus)
        assertTrue(bubble.visible)
        assertEquals(PetState.WORKING, bubble.state)
        assertEquals("Running tests", bubble.detail)

        // Local tap -> HAPPY hides remote detail temporarily, then restores WORKING + detail
        machine.transitionTo(PetState.HAPPY)
        bubble = resolvePetBubbleUiState(machine.visualStatus)
        assertTrue(bubble.visible)
        assertEquals(PetState.HAPPY, bubble.state)
        assertEquals("", bubble.detail)

        machine.tick(3.1f)
        bubble = resolvePetBubbleUiState(machine.visualStatus)
        assertTrue(bubble.visible)
        assertEquals(PetState.WORKING, bubble.state)
        assertEquals("Running tests", bubble.detail)

        // Local HELD hides bubble even if remote updates arrive; release restores latest WAITING + detail
        machine.beginHold()
        assertFalse(resolvePetBubbleUiState(machine.visualStatus).visible)
        machine.applyRemoteState(PetState.WAITING, detail = "Approve Bash?", tool = "codex")
        assertFalse(resolvePetBubbleUiState(machine.visualStatus).visible)

        machine.releaseHold()
        bubble = resolvePetBubbleUiState(machine.visualStatus)
        assertTrue(bubble.visible)
        assertEquals(PetState.WAITING, bubble.state)
        assertEquals("Approve Bash?", bubble.detail)

        // Remote DONE shows for 3.0s then auto-expires to IDLE (hidden)
        machine.applyRemoteState(PetState.DONE, detail = "All green", tool = "codex")
        bubble = resolvePetBubbleUiState(machine.visualStatus)
        assertTrue(bubble.visible)
        assertEquals(PetState.DONE, bubble.state)
        assertEquals("All green", bubble.detail)

        machine.tick(3.1f)
        bubble = resolvePetBubbleUiState(machine.visualStatus)
        assertFalse(bubble.visible)
        assertEquals(PetState.IDLE, bubble.state)
    }

    @Test
    fun autoSleepyBubbleAppearsAfterIdleTimeoutAndHidesOnWake() {
        val machine = PetAnimationStateMachine(idleToSleepySeconds = DEEPSEEK_IDLE_TO_SLEEPY_SECONDS)
        assertFalse(resolvePetBubbleUiState(machine.visualStatus).visible)

        machine.tick(300f)
        val sleepyBubble = resolvePetBubbleUiState(machine.visualStatus)
        assertTrue(sleepyBubble.visible)
        assertEquals(PetState.SLEEPY, sleepyBubble.state)
        assertEquals("💤", sleepyBubble.emoji)
        assertEquals(PetBubbleMotion.SLEEPY_DRIFT, sleepyBubble.motion)

        machine.applyRemoteState(PetState.IDLE)
        val wokeBubble = resolvePetBubbleUiState(machine.visualStatus)
        assertFalse(wokeBubble.visible)
        assertEquals(PetState.IDLE, wokeBubble.state)
    }
}
