package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.pet.state.PetBehaviorMode
import com.sprixel.spatialpet.pet.state.PetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class PetLocomotionControllerTest {
    private val testBounds =
        PetVolumeBounds(
            minX = -0.25f,
            maxX = 0.25f,
            minY = -0.18f,
            maxY = 0.12f,
            minZ = -0.25f,
            maxZ = 0.25f,
            floorY = -0.10f,
        )

    @Test
    fun autonomousWander_movesOnFloorPlaneWithinBoundsAndReturnsToIdle() {
        val controller =
            PetLocomotionController(
                config =
                    PetLocomotionConfig(
                        initialIdleDelaySec = 0.2f,
                        walkSpeedMetersPerSec = 0.20f,
                        minStepDistanceMeters = 0.08f,
                    ),
                random = Random(7),
                initialBounds = testBounds,
            )
        controller.setBehaviorMode(PetBehaviorMode.AUTONOMOUS_WANDER)

        val startPos = controller.currentPosition
        var sawWander = false
        var sawArrivalBackToIdle = false

        repeat(240) {
            val frame = controller.step(0.03f)
            assertTrue(frame.rootPosition.x in testBounds.minX..testBounds.maxX)
            assertTrue(frame.rootPosition.z in testBounds.minZ..testBounds.maxZ)
            assertEquals(testBounds.floorY, frame.rootPosition.y, 1e-4f)

            if (frame.snapshot.state == PetState.WANDER) {
                sawWander = true
            } else if (sawWander && frame.snapshot.state == PetState.IDLE) {
                sawArrivalBackToIdle = true
            }
        }

        assertTrue("Expected controller to enter WANDER", sawWander)
        assertTrue("Expected controller to arrive and return to IDLE", sawArrivalBackToIdle)
        assertTrue(
            "Expected visible XZ displacement after wandering",
            startPos.distanceXZ(controller.currentPosition) > 0.05f,
        )
    }

    @Test
    fun midWanderGrabDragRelease_fallsAtReleaseXZThenResumesWanderOnFloor() {
        val controller =
            PetLocomotionController(
                config =
                    PetLocomotionConfig(
                        initialIdleDelaySec = 0.15f,
                        postDragIdlePauseSec = 0.45f,
                        walkSpeedMetersPerSec = 0.20f,
                        minStepDistanceMeters = 0.08f,
                    ),
                random = Random(11),
                initialBounds = testBounds,
            )
        controller.setBehaviorMode(PetBehaviorMode.AUTONOMOUS_WANDER)

        for (frame in 1..40) {
            if (controller.step(0.03f).snapshot.state == PetState.WANDER) break
        }
        assertEquals(PetState.WANDER, controller.snapshot.state)

        // Pinch-grab mid-wander -> enters HELD
        controller.beginDrag()
        assertEquals(PetState.HELD, controller.snapshot.state)

        // Drag to a custom 3D position with non-floorY height (y = +0.06f)
        val deltaY = 0.06f - controller.currentPosition.y
        val deltaX = 0.12f - controller.currentPosition.x
        val deltaZ = -0.08f - controller.currentPosition.z
        val dragged = controller.applyDragDeltaMeters(deltaX, deltaY, deltaZ)
        assertEquals(0.12f, dragged.x, 1e-4f)
        assertEquals(0.06f, dragged.y, 1e-4f)
        assertEquals(-0.08f, dragged.z, 1e-4f)

        val released = controller.endDrag()
        assertEquals(PetState.IDLE, released.state)
        val floorAnchor = dragged.copy(y = testBounds.floorY)
        assertEquals(floorAnchor, controller.currentWanderAnchor)
        assertEquals(dragged, controller.currentPosition)
        repeat(10) {
            val frame = controller.step(0.03f)
            assertEquals(PetState.IDLE, frame.snapshot.state)
            assertEquals(dragged.x, frame.rootPosition.x, 0f)
            assertEquals(dragged.z, frame.rootPosition.z, 0f)
        }
        assertEquals(floorAnchor, controller.currentPosition)

        var resumedWander = false
        repeat(150) {
            val frame = controller.step(0.03f)
            assertEquals(testBounds.floorY, frame.rootPosition.y, 0f)
            if (frame.snapshot.state == PetState.WANDER) {
                resumedWander = true
            }
        }
        assertTrue("Expected pet to resume WANDER after landing", resumedWander)
        assertTrue(
            "Expected XZ movement around new drop anchor",
            floorAnchor.distanceXZ(controller.currentPosition) > 0.04f,
        )

        // Reset to center restores both horizontal center and default floorY
        controller.resetToCenter()
        assertEquals(PetState.IDLE, controller.snapshot.state)
        assertEquals(testBounds.centerOnFloor, controller.currentPosition)
        assertEquals(testBounds.centerOnFloor, controller.currentWanderAnchor)
        assertEquals(testBounds.floorY, controller.currentPosition.y, 1e-5f)
        assertEquals(0f, abs(controller.currentYawDegrees), 1e-4f)
    }

    @Test
    fun reentrantDragAndDuplicateEndDrag_areIdempotentAndSafe() {
        val controller =
            PetLocomotionController(
                random = Random(17),
                initialBounds = testBounds,
            )

        // Duplicate endDrag before any drag is a safe no-op
        val initialAnchor = controller.currentWanderAnchor
        val beforeDragEnd = controller.endDrag()
        assertEquals(PetState.IDLE, beforeDragEnd.state)
        assertEquals(initialAnchor, controller.currentWanderAnchor)

        // Begin drag twice (re-entrant) stays HELD without corrupting state
        controller.beginDrag()
        controller.applyDragDeltaMeters(0.10f, 0.09f, 0.05f)
        val posBeforeDuplicateBegin = controller.currentPosition
        val duplicateBegin = controller.beginDrag()
        assertEquals(PetState.HELD, duplicateBegin.state)
        assertEquals(posBeforeDuplicateBegin, controller.currentPosition)

        // End drag once, then duplicate endDrag must remain idempotent
        val firstEnd = controller.endDrag()
        assertEquals(PetState.IDLE, firstEnd.state)
        val anchorAfterFirstEnd = controller.currentWanderAnchor

        val secondEnd = controller.endDrag()
        assertEquals(PetState.IDLE, secondEnd.state)
        assertEquals(anchorAfterFirstEnd, controller.currentWanderAnchor)
    }

    @Test
    fun largeAndInvalidDtAndInvalidDragDeltas_keepFallingPoseFiniteAndAboveFloor() {
        val controller =
            PetLocomotionController(
                random = Random(29),
                initialBounds = testBounds,
            )

        controller.applyDragDeltaMeters(0f, 0.20f, 0f)
        controller.endDrag()
        val initialFall = controller.step(Float.MAX_VALUE)
        assertEquals(0.10f - 0.5f * 4.2f * 0.05f * 0.05f, initialFall.rootPosition.y, 1e-6f)
        val initialVelocity = controller.verticalVelocityMetersPerSec

        val badDts =
            listOf(
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                -0.1f,
                0f,
            )
        for (badDt in badDts) {
            val frame = controller.step(badDt)
            assertTrue("Position became non-finite for dt=$badDt", frame.rootPosition.isFinite())
            assertTrue("Yaw became non-finite for dt=$badDt", frame.rootYawDegrees.isFinite())
            assertTrue("Visual yaw became non-finite for dt=$badDt", frame.visualYawDegrees.isFinite())
            assertTrue("ScaleX became non-finite for dt=$badDt", frame.visualScaleX.isFinite())
            assertTrue("ScaleY became non-finite for dt=$badDt", frame.visualScaleY.isFinite())
            assertTrue("ScaleZ became non-finite for dt=$badDt", frame.visualScaleZ.isFinite())
            assertEquals(initialFall, frame)
            assertEquals(initialVelocity, controller.verticalVelocityMetersPerSec, 0f)
        }
        repeat(12) {
            val frame = controller.step(Float.MAX_VALUE)
            assertTrue(frame.rootPosition.y in testBounds.floorY..testBounds.maxY)
        }
        assertEquals(testBounds.floorY, controller.currentPosition.y, 0f)
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)

        // Non-finite drag deltas are safely ignored
        val posBeforeBadDrag = controller.currentPosition
        controller.beginDrag()
        controller.applyDragDeltaMeters(Float.NaN, 0.05f, 0f)
        controller.applyDragDeltaMeters(0.02f, Float.POSITIVE_INFINITY, 0f)
        controller.applyDragDeltaMeters(0f, 0f, Float.NEGATIVE_INFINITY)
        assertEquals(posBeforeBadDrag, controller.currentPosition)
        assertTrue(controller.currentPosition.isFinite())
    }

    @Test
    fun defaultMode_staysIdleOnFloorWhileBreathing() {
        val controller =
            PetLocomotionController(
                random = Random(23),
                initialBounds = testBounds,
            )
        val origin = controller.currentPosition
        assertEquals(testBounds.centerOnFloor, origin)
        assertEquals(PetBehaviorMode.STAY_IDLE, controller.snapshot.behaviorMode)
        var sawBreathing = false
        repeat(150) {
            val frame = controller.step(0.03f)
            assertEquals(PetState.IDLE, frame.snapshot.state)
            assertEquals(origin, frame.rootPosition)
            sawBreathing = sawBreathing || frame.visualScaleY != 1f
        }
        assertTrue(sawBreathing)
    }

    @Test
    fun releaseFromHeight_acceleratesDownwardAndSettlesExactlyOverReleaseXZ() {
        val controller = PetLocomotionController(initialBounds = testBounds)
        val hold = controller.applyDragDeltaMeters(0.11f, 0.18f, -0.07f)
        repeat(20) { assertEquals(hold, controller.step(0.02f).rootPosition) }
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)
        controller.endDrag()

        val first = controller.step(0.02f)
        val second = controller.step(0.02f)
        assertEquals(-4.2f * 0.04f, controller.verticalVelocityMetersPerSec, 1e-6f)
        assertTrue(first.rootPosition.y < hold.y)
        assertTrue(first.rootPosition.y - second.rootPosition.y > hold.y - first.rootPosition.y)

        repeat(60) {
            val frame = controller.step(0.02f)
            assertEquals(PetState.IDLE, frame.snapshot.state)
            assertEquals(hold.x, frame.rootPosition.x, 0f)
            assertEquals(hold.z, frame.rootPosition.z, 0f)
            assertTrue(frame.rootPosition.y >= testBounds.floorY)
        }
        assertEquals(testBounds.floorY, controller.currentPosition.y, 0f)
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)
    }

    @Test
    fun regrabbingDuringFall_stopsMotionAndRestartsFromRestOnRelease() {
        val controller = PetLocomotionController(initialBounds = testBounds)
        controller.applyDragDeltaMeters(0f, 0.15f, 0f)
        controller.endDrag()
        repeat(4) { controller.step(0.03f) }
        assertTrue(controller.verticalVelocityMetersPerSec < 0f)
        assertTrue(controller.currentPosition.y > testBounds.floorY)

        assertEquals(PetState.HELD, controller.beginDrag().state)
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)
        val regripped = controller.applyDragDeltaMeters(-0.09f, 0.10f, 0.04f)
        repeat(20) { assertEquals(regripped, controller.step(0.03f).rootPosition) }
        controller.endDrag()
        val first = controller.step(0.03f)
        assertEquals(regripped.y - 0.5f * 4.2f * 0.03f * 0.03f, first.rootPosition.y, 1e-6f)
        repeat(60) { controller.step(0.03f) }
        assertEquals(regripped.copy(y = testBounds.floorY), controller.currentPosition)
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)
    }

    @Test
    fun boundaryChanges_fallToLowerFloorAndImmediatelyClearHigherFloor() {
        val controller = PetLocomotionController(initialBounds = testBounds)
        controller.applyDragDeltaMeters(0.07f, 0f, 0.08f)
        controller.endDrag()
        val oldPosition = controller.currentPosition
        val lowerFloor = testBounds.copy(floorY = -0.16f)
        controller.updateBounds(lowerFloor)
        assertEquals(oldPosition, controller.currentPosition)
        controller.step(0.02f)
        assertTrue(controller.currentPosition.y in lowerFloor.floorY..oldPosition.y)
        assertTrue(controller.verticalVelocityMetersPerSec < 0f)
        repeat(20) { controller.step(0.02f) }
        assertEquals(oldPosition.copy(y = lowerFloor.floorY), controller.currentPosition)
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)

        val higherFloor = testBounds.copy(floorY = -0.02f)
        controller.updateBounds(higherFloor)
        assertEquals(oldPosition.copy(y = higherFloor.floorY), controller.currentPosition)

        controller.beginDrag()
        controller.updateBounds(testBounds.copy(floorY = 0.03f))
        assertEquals(oldPosition.copy(y = higherFloor.floorY), controller.currentPosition)
        controller.endDrag()
        assertEquals(oldPosition.copy(y = 0.03f), controller.currentPosition)
    }

    @Test
    fun bottomAnchoredBreathingAndGravityLanding_stayFlushOnMeasuredVolumeFloor() {
        val volumeMin = SpatialVec3(-0.36f, -0.288f, -0.36f)
        val volumeMax = SpatialVec3(0.36f, 0.288f, 0.36f)
        val measuredBounds =
            PetVolumeBounds.fromMeasuredVolume(
                volumeMin = volumeMin,
                volumeMax = volumeMax,
                petHalfWidth = 0.042f,
                petHeight = 0.1029f,
                petHalfDepth = 0.0504f,
            )
        val controller = PetLocomotionController(initialBounds = measuredBounds)

        // Resting floor stays within 0..2 mm of volumeMin.y (1 mm default)
        val restingGap = controller.currentPosition.y - volumeMin.y
        assertTrue("Expected flush floor gap in 0..2mm, got $restingGap m", restingGap in 0f..0.002f)

        // Bottom-anchored breathing: rootPosition.y remains pinned to floorY and visualBottomOffset(0f) * scaleY == 0f
        var sawStretch = false
        var sawCompress = false
        repeat(120) {
            val frame = controller.step(0.03f)
            assertEquals(measuredBounds.floorY, frame.rootPosition.y, 0f)
            val visualBottomWorldY = frame.rootPosition.y + 0f * frame.visualScaleY
            assertEquals(measuredBounds.floorY, visualBottomWorldY, 0f)
            if (frame.visualScaleY > 1f) sawStretch = true
            if (frame.visualScaleY < 1f) sawCompress = true
        }
        assertTrue(sawStretch && sawCompress)

        // Lift and release -> falls straight back onto exact measured floorY
        controller.beginDrag()
        controller.applyDragDeltaMeters(0.05f, 0.16f, -0.04f)
        controller.endDrag()
        repeat(40) { controller.step(0.03f) }
        assertEquals(measuredBounds.floorY, controller.currentPosition.y, 0f)
        assertEquals(0f, controller.verticalVelocityMetersPerSec, 0f)
    }

    @Test
    fun idleSmoothLookAtUser_tracksLeftRightBackShortestArcRespectsDeadzonesAndIgnoresHeld() {
        val controller = PetLocomotionController(initialBounds = testBounds)

        // Look toward front-right (+X, +Z) -> positive yaw (+45 deg)
        controller.updateViewerPosition(SpatialVec3(1.2f, 0.2f, 1.2f))
        val yawAfterFirstStep = controller.step(0.04f).rootYawDegrees
        assertTrue("Expected gradual positive turn toward +45, got $yawAfterFirstStep", yawAfterFirstStep in 1f..45f)
        repeat(60) { controller.step(0.04f) }
        assertEquals(45f, controller.currentYawDegrees, 2.2f)

        // Look toward front-left (-X, +Z) -> negative yaw (-60 deg)
        controller.updateViewerPosition(SpatialVec3(-1.732f, 0.2f, 1.0f))
        repeat(80) { controller.step(0.04f) }
        assertEquals(-60f, controller.currentYawDegrees, 2.2f)

        // Cross ±180 boundary smoothly: turn from +160 to -160 (40 deg arc through ±180, never through 0)
        controller.updateViewerPosition(SpatialVec3(0.55f, 0f, -1.5f)) // ~+159.9 deg
        repeat(90) { controller.step(0.04f) }
        assertTrue("Expected near +160 deg, got ${controller.currentYawDegrees}", controller.currentYawDegrees > 150f)

        controller.updateViewerPosition(SpatialVec3(-0.55f, 0f, -1.5f)) // ~-159.9 deg
        repeat(15) {
            val yaw = controller.step(0.03f).rootYawDegrees
            assertTrue("Shortest arc must cross ±180 rather than 0, got $yaw", abs(yaw) > 140f)
        }
        repeat(60) { controller.step(0.04f) }
        assertTrue("Expected near -160 deg, got ${controller.currentYawDegrees}", controller.currentYawDegrees < -150f)

        // Deadzone checks: <= 0.05 m horizontal offset & <= 2 deg angle diff keep yaw steady
        val stableYaw = controller.currentYawDegrees
        controller.updateViewerPosition(
            SpatialVec3(
                controller.currentPosition.x + 0.02f,
                0.5f,
                controller.currentPosition.z + 0.02f,
            ),
        )
        repeat(10) {
            assertEquals(stableYaw, controller.step(0.03f).rootYawDegrees, 1e-5f)
        }

        // Non-finite viewer input is safely ignored without corrupting yaw
        controller.updateViewerPosition(SpatialVec3(Float.NaN, 0f, Float.POSITIVE_INFINITY))
        val afterBadPose = controller.step(0.03f)
        assertTrue(afterBadPose.rootYawDegrees.isFinite())
        assertEquals(stableYaw, afterBadPose.rootYawDegrees, 1e-5f)

        // HELD state is NOT overridden by IDLE viewer pose (gently returns toward +Z / 0 deg)
        controller.beginDrag()
        controller.updateViewerPosition(SpatialVec3(1.5f, 0f, 0f)) // +90 deg viewer
        val heldStartAbs = abs(controller.currentYawDegrees)
        repeat(10) { controller.step(0.03f) }
        assertTrue(
            "HELD should orient toward +Z rather than IDLE viewer target",
            abs(controller.currentYawDegrees) < heldStartAbs,
        )
        controller.endDrag()
        repeat(40) { controller.step(0.03f) }

        // Clearing viewer source defaults IDLE smoothly back toward +Z (0 deg)
        controller.clearViewerPoseSource()
        repeat(80) { controller.step(0.04f) }
        assertEquals(0f, abs(controller.currentYawDegrees), 2.2f)
    }
}
