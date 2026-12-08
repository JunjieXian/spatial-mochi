package com.sprixel.spatialpet.ui

import com.sprixel.spatialpet.pet.state.PetState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarFocusControllerTest {
    @Test
    fun defaultHiddenOnStartupEvenWithInitialContainerFocus() = runBlocking {
        val controller = ToolbarFocusController(scope = this, hideDelayMs = 150L)
        assertFalse(controller.isVisible.value)

        // Initial container focus signal on cold launch must not pop up the toolbar automatically.
        controller.onContainerFocusChanged(true)
        assertFalse(controller.isVisible.value)
        controller.dispose()
    }

    @Test
    fun petAndToolbarHoverOverlapsKeepToolbarVisibleUntilAllHoverExitsAndGraceExpires() = runBlocking {
        val controller = ToolbarFocusController(scope = this, hideDelayMs = 150L)

        controller.onPetHoverChanged(true)
        assertTrue(controller.isVisible.value)

        // Move focus from pet -> main toolbar -> supporting settings segment -> off.
        controller.onToolbarRegionHoverChanged("main", true)
        controller.onPetHoverChanged(false)
        delay(220L)
        assertTrue("Toolbar hover should suppress auto-hide.", controller.isVisible.value)

        controller.onToolbarRegionHoverChanged("supporting", true)
        controller.onToolbarRegionHoverChanged("main", false)
        delay(220L)
        assertTrue("Supporting segment hover should keep toolbar visible.", controller.isVisible.value)

        controller.onToolbarRegionHoverChanged("supporting", false)
        yield()
        assertTrue("Grace window should keep toolbar visible briefly after exit.", controller.isVisible.value)

        delay(240L)
        assertFalse("Toolbar should auto-hide after grace period expires.", controller.isVisible.value)
        controller.dispose()
    }

    @Test
    fun containerRefocusRevealsTemporarilyAndUnfocusHidesImmediatelyWhenIdle() = runBlocking {
        val controller = ToolbarFocusController(scope = this, hideDelayMs = 150L)

        // Initial focus true -> user looks away -> user refocuses pet container.
        controller.onContainerFocusChanged(true)
        assertFalse(controller.isVisible.value)

        controller.onContainerFocusChanged(false)
        assertFalse(controller.isVisible.value)

        controller.onContainerFocusChanged(true)
        assertTrue(controller.isVisible.value)

        // Unfocusing while not hovered/grabbed/open hides immediately without waiting for grace delay.
        controller.onContainerFocusChanged(false)
        assertFalse(controller.isVisible.value)

        // Refocusing again auto-hides after hideDelayMs when left untouched.
        controller.onContainerFocusChanged(true)
        assertTrue(controller.isVisible.value)
        delay(240L)
        assertFalse(controller.isVisible.value)
        controller.dispose()
    }

    @Test
    fun interactionGrabSettingsAndLoadFailureControlVisibilityLifecycle() = runBlocking {
        val controller = ToolbarFocusController(scope = this, hideDelayMs = 150L)

        controller.onInteraction()
        assertTrue(controller.isVisible.value)
        delay(240L)
        assertFalse(controller.isVisible.value)

        controller.onGrabActiveChanged(true)
        delay(200L)
        assertTrue(controller.isVisible.value)
        controller.onGrabActiveChanged(false)
        assertTrue(controller.isVisible.value)
        delay(240L)
        assertFalse(controller.isVisible.value)

        controller.onSettingsOpenChanged(true)
        assertTrue(controller.isVisible.value)
        controller.onContainerFocusChanged(false)
        assertTrue("Open settings keeps toolbar visible.", controller.isVisible.value)
        controller.onSettingsOpenChanged(false)
        delay(240L)
        assertFalse(controller.isVisible.value)

        controller.onLoadFailedChanged(true)
        assertTrue(controller.isVisible.value)
        controller.onLoadFailedChanged(false)
        assertFalse(controller.isVisible.value)
        controller.dispose()
    }

    @Test
    fun petStateLabelRes_coversAllNineStatesWithDistinctResources() {
        val labelsByState = PetState.entries.associateWith(::petStateLabelRes)
        assertEquals(9, labelsByState.size)
        assertTrue(labelsByState.values.all { it != 0 })
        assertEquals(labelsByState.size, labelsByState.values.toSet().size)
    }
}
