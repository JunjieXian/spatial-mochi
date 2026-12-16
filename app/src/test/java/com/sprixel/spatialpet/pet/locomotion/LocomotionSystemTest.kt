package com.sprixel.spatialpet.pet.locomotion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot

class LocomotionSystemTest {
    private val bounds = PetVolumeBounds.fromMeasuredVolume(
        volumeMin = SpatialVec3(-1f, -0.5f, -1f),
        volumeMax = SpatialVec3(1f, 0.5f, 1f),
        petHalfWidth = 0.10f,
        petHeight = 0.15f,
        petHalfDepth = 0.08f,
    )
    private val airborne = SpatialVec3(0.25f, 0.05f, -0.1f)

    @Test
    fun editorSurfacesCatchTheFootPivotAtEachHeightIncludingItsAuthoredOrigin() {
        for (supportY in listOf(-0.098f, -0.050f, -0.001f)) {
            val query = SurfaceHeightQuery { _, _ -> supportY }
            val state = LocomotionRuntimeState(bounds, initialPosition = SpatialVec3.ZERO, surfaceQuery = query)
            assertEquals(SpatialVec3.ZERO, state.position)
            repeat(40) {
                val previousY = state.position.y
                state.advance(dt = 1f / 90f)
                assertTrue(state.position.y in supportY..previousY)
            }
            assertEquals(SpatialVec3(y = supportY), state.position)
            assertEquals(0f, state.velocityY, 0f)
        }
    }

    @Test
    fun draggingBeyondTheTableUsesTheSafeVolumeBottom() {
        val editorBounds = PetVolumeBounds.fromMeasuredVolume(
            volumeMin = SpatialVec3(-0.25f, -0.1875f, -0.1875f),
            volumeMax = SpatialVec3(0.25f, 0.1875f, 0.1875f),
            petHalfWidth = 0.04f,
            petHeight = 0.10f,
            petHalfDepth = 0.036f,
            marginMeters = 0.001f,
            horizontalAnimPaddingMeters = 0.005f,
        )
        val query = SurfaceHeightQuery { position, floorY ->
            assertEquals(-0.1865f, floorY, 1e-6f)
            if (position.z <= 0.1f) -0.098f else null
        }
        val state = LocomotionRuntimeState(editorBounds, initialPosition = SpatialVec3.ZERO, surfaceQuery = query)
        repeat(20) { state.advance() }
        assertEquals(-0.098f, state.position.y, 0f)

        state.beginExternalControl()
        state.applyExternalDelta(SpatialVec3(z = 0.12f))
        repeat(20) { state.advance() }
        assertEquals(-0.098f, state.position.y, 0f)

        state.endExternalControl()
        repeat(20) { state.advance() }
        assertEquals(SpatialVec3(y = editorBounds.floorY, z = 0.12f), state.position)
        assertEquals(0f, state.velocityY, 0f)
    }

    @Test
    fun gravityLandsExactlyAndPreservesHorizontalPosition() {
        val state = LocomotionRuntimeState(bounds, airborne)
        assertEquals(-0.499f, bounds.floorY, 1e-6f)
        state.setMoveTarget(SpatialVec3(-0.3f, 0f, 0.3f))
        state.advance()
        assertEquals(-0.21f, state.velocityY, 1e-6f)
        assertEquals(airborne.y - 0.00525f, state.position.y, 1e-6f)

        repeat(20) {
            if (state.position.y == bounds.floorY) state.clearMoveTarget()
            state.advance()
            assertEquals(airborne.x, state.position.x, 0f)
            assertEquals(airborne.z, state.position.z, 0f)
            assertTrue(state.position.y >= bounds.floorY)
            assertTrue(state.position.y <= airborne.y)
        }
        assertEquals(bounds.floorY, state.position.y, 0f)
        assertEquals(0f, state.velocityY, 0f)
        assertEquals(airborne.copy(y = bounds.floorY), state.position)
    }

    @Test
    fun disabledGravityHoldsCurrentYAndClearsFallingVelocity() {
        val state = LocomotionRuntimeState(bounds, airborne)
        state.advance()
        val current = state.position
        repeat(10) { state.advance(gravityEnabled = false) }
        assertEquals(current, state.position)
        assertEquals(0f, state.velocityY, 0f)
        state.advance(gravity = 2f)
        assertEquals(-0.1f, state.velocityY, 1e-6f)
    }

    @Test
    fun arrivalAlignsExactlyAndWaitingTurnsInPlaceBeforeResuming() {
        val state = LocomotionRuntimeState(bounds)
        state.alignToAnchor(180f)
        state.setMoveTarget(SpatialVec3(0.05f, bounds.floorY, 0f))
        repeat(80) { state.advance() }
        val desk = state.position
        assertEquals(0.05f, desk.x, 0.00001f)
        assertEquals(180f, kotlin.math.abs(state.yawDegrees), 0f)
        state.setLookAtYaw(0f)
        repeat(80) { state.advance() }
        assertEquals(desk, state.position)
        assertEquals(0f, state.yawDegrees, 2f)
        state.alignToAnchor(180f)
        repeat(80) { state.advance() }
        assertEquals(desk, state.position)
        assertEquals(180f, kotlin.math.abs(state.yawDegrees), 0f)
        state.setMoveTarget(SpatialVec3(-0.05f, bounds.floorY, 0f))
        state.alignToAnchor(118f)
        repeat(80) { state.advance() }
        assertEquals(118f, state.yawDegrees, 0f)
        assertTrue(state.isPoseStable)
    }

    @Test
    fun movementUsesLiveSpeedAndTurnsTowardXZTarget() {
        val state = LocomotionRuntimeState(bounds)
        state.setLookAtYaw((-PI / 2).toFloat())
        state.setMoveTarget(SpatialVec3(0.05f, 0.2f, 0f))
        state.advance(moveSpeed = 0.2f)
        assertEquals(0.01f, state.position.x, 1e-6f)
        assertTrue(state.yawDegrees in 0.01f..9f)
        state.advance(moveSpeed = 0.4f)
        assertEquals(0.03f, state.position.x, 1e-6f)
        state.advance(moveSpeed = 1f)
        assertEquals(SpatialVec3(0.05f, bounds.floorY, 0f), state.position)
        val movingYaw = state.yawDegrees
        state.advance()
        assertTrue(state.yawDegrees < movingYaw)
    }

    @Test
    fun grabbingStopsFallingAndClipsDeltaThenReleasesFromRest() {
        val state = LocomotionRuntimeState(bounds, airborne)
        state.advance()
        assertTrue(state.velocityY < 0f)
        state.beginExternalControl()
        state.setMoveTarget(SpatialVec3(-0.3f, 0f, 0.3f))
        state.setLookAtYaw(1f)
        state.applyExternalDelta(SpatialVec3(5f, 5f, -5f))
        val held = SpatialVec3(bounds.maxX, bounds.maxY, bounds.minZ)
        assertEquals(1f - hypot(0.10f, 0.08f) - 0.025f - 0.03f, held.x, 1e-6f)
        repeat(4) { state.advance() }
        assertEquals(held, state.position)
        assertEquals(0f, state.velocityY, 0f)
        assertEquals(0f, state.yawDegrees, 0f)

        state.endExternalControl()
        state.advance()
        assertEquals(-0.21f, state.velocityY, 1e-6f)
        assertEquals(held.y - 0.00525f, state.position.y, 1e-6f)
        assertEquals(held.x, state.position.x, 0f)
        assertEquals(held.z, state.position.z, 0f)
    }

    @Test
    fun lookAtHasDeadZoneAndUsesShortestArcAcrossAngleWrap() {
        val state = LocomotionRuntimeState(bounds, initialYawDegrees = 179f)
        state.setLookAtYaw(radians(178f))
        state.advance()
        assertEquals(179f, state.yawDegrees, 0f)

        state.setLookAtYaw(radians(-170f))
        state.setLookAtYaw(Float.POSITIVE_INFINITY)
        state.setLookAtYaw(Float.NaN)
        state.advance()
        assertTrue(state.yawDegrees < -170f)
        assertTrue(PetLocomotionMath.shortestAngleDeltaDegrees(179f, state.yawDegrees) in 0.01f..9f)
        val yaw = state.yawDegrees
        state.clearLookAtYaw()
        state.advance()
        assertEquals(yaw, state.yawDegrees, 0f)
    }

    @Test
    fun rejectsInvalidTimeAndDeltaAndCapsLargeFrames() {
        val state = LocomotionRuntimeState(bounds, airborne)
        for (dt in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f, 0f)) {
            state.advance(dt = dt)
            assertEquals(airborne, state.position)
        }
        state.advance(dt = 10f)
        assertEquals(airborne.y - 0.00525f, state.position.y, 1e-6f)

        state.beginExternalControl()
        val held = state.position
        state.applyExternalDelta(SpatialVec3(Float.NaN, 0f, 0f))
        state.applyExternalDelta(SpatialVec3(0f, Float.POSITIVE_INFINITY, 0f))
        state.applyExternalDelta(SpatialVec3(0f, 0f, Float.NEGATIVE_INFINITY))
        assertEquals(held, state.position)
        state.resetToFloorCenter()
        assertEquals(bounds.centerOnFloor, state.position)
    }

    private fun LocomotionRuntimeState.advance(
        dt: Float = 0.05f,
        moveSpeed: Float = 0.24f,
        gravity: Float = 4.2f,
        gravityEnabled: Boolean = true,
    ) = step(dt, moveSpeed, gravity, gravityEnabled)

    private fun radians(degrees: Float): Float = (degrees * PI / 180.0).toFloat()
}
