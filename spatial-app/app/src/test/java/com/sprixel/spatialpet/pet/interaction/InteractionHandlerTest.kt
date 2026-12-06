package com.sprixel.spatialpet.pet.interaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractionHandlerTest {
    @Test
    fun editorCollisionIsReusedAndAnInitiallyMissingHitBoxIsCreatedOnlyOnce() {
        val editorCollision = Any()
        var collision: Any? = editorCollision
        var creations = 0
        val install = {
            collision = Any()
            creations++
            Unit
        }

        installMissingHitBox(collision, install)
        assertSame(editorCollision, collision)
        assertEquals(0, creations)

        collision = null
        installMissingHitBox(collision, install)
        val generatedCollision = collision
        installMissingHitBox(collision, install)
        assertSame(generatedCollision, collision)
        assertEquals(1, creations)
    }

    @Test
    fun touchCountsWithinWindowAndIgnoresDisabledTouches() {
        val controller = InteractionController()
        assertNull(controller.handleTouch(touchEnabled = false, nowMillis = 0))
        assertEquals(1, controller.handleTouch(touchEnabled = true, nowMillis = 100))
        assertEquals(2, controller.handleTouch(touchEnabled = true, nowMillis = 1600))
        assertEquals(3, controller.handleTouch(touchEnabled = true, nowMillis = 2300))
        assertNull(controller.handleTouch(touchEnabled = false, nowMillis = 3500))
        assertEquals(1, controller.handleTouch(touchEnabled = true, nowMillis = 3801))
    }

    @Test
    fun grabStartAndEndAreIdempotentAndDisablingGrabBlocksMoves() {
        val controller = InteractionController()
        assertFalse(controller.handleGrabStart(grabEnabled = false))
        assertFalse(controller.handleGrabMove(true, 1f, 2f, 3f))
        assertFalse(controller.handleGrabEnd())
        assertTrue(controller.handleGrabStart(grabEnabled = true))
        assertNull(controller.handleTouch(touchEnabled = true, nowMillis = 100))
        assertFalse(controller.handleGrabStart(grabEnabled = true))
        assertFalse(controller.handleGrabMove(false, 1f, 2f, 3f))
        assertTrue(controller.handleGrabMove(true, 1f, 2f, 3f))
        assertTrue(controller.handleGrabEnd())
        assertEquals(1, controller.handleTouch(touchEnabled = true, nowMillis = 200))
        assertFalse(controller.handleGrabEnd())
        assertFalse(controller.handleGrabMove(true, 1f, 2f, 3f))
        assertTrue(controller.handleGrabStart(grabEnabled = true))
    }

    @Test
    fun grabMoveRejectsNonFiniteDeltasOnAllAxes() {
        val controller = InteractionController()
        controller.handleGrabStart(grabEnabled = true)
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFalse(controller.handleGrabMove(true, value, 0f, 0f))
            assertFalse(controller.handleGrabMove(true, 0f, value, 0f))
            assertFalse(controller.handleGrabMove(true, 0f, 0f, value))
        }
        assertTrue(controller.handleGrabMove(true, -0.1f, 0.2f, -0.3f))
    }
}
