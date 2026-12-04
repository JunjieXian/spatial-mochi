package com.sprixel.spatialpet.pet.locomotion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class PetLocomotionMathTest {
    @Test
    fun fromMeasuredVolume_usesConservativeEnvelopeCovering45DegYawAndFlushFloor() {
        val volumeMin = SpatialVec3(-0.40f, -0.30f, -0.40f)
        val volumeMax = SpatialVec3(0.40f, 0.30f, 0.40f)
        val halfW = 0.10f
        val height = 0.245f
        val halfD = 0.115f
        val margin = 0.03f
        val horizAnim = 0.025f
        val topAnim = 0.03f
        val bottomAnim = 0.005f
        val floorClearance = 0.001f

        val bounds =
            PetVolumeBounds.fromMeasuredVolume(
                volumeMin = volumeMin,
                volumeMax = volumeMax,
                petHalfWidth = halfW,
                petHeight = height,
                petHalfDepth = halfD,
                marginMeters = margin,
                horizontalAnimPaddingMeters = horizAnim,
                verticalTopAnimPaddingMeters = topAnim,
                verticalBottomAnimPaddingMeters = bottomAnim,
                floorClearanceMeters = floorClearance,
            )

        val expectedHorizInset = hypot(halfW, halfD) + horizAnim + margin
        assertEquals(volumeMin.x + expectedHorizInset, bounds.minX, 1e-4f)
        assertEquals(volumeMax.x - expectedHorizInset, bounds.maxX, 1e-4f)
        assertEquals(volumeMin.z + expectedHorizInset, bounds.minZ, 1e-4f)
        assertEquals(volumeMax.z - expectedHorizInset, bounds.maxZ, 1e-4f)
        assertEquals(volumeMin.y + bottomAnim + floorClearance, bounds.minY, 1e-5f)
        assertEquals(bounds.minY, bounds.floorY, 1e-5f)
        assertEquals(volumeMax.y - height - topAnim - margin, bounds.maxY, 1e-4f)

        // Verify a collider placed at the extreme corner rotated by 45 deg around Y stays inside volume
        val yawRad = (45.0 * PI / 180.0).toFloat()
        val corners =
            listOf(
                halfW to halfD,
                halfW to -halfD,
                -halfW to halfD,
                -halfW to -halfD,
            )
        for ((lx, lz) in corners) {
            val rx = lx * cos(yawRad) + lz * sin(yawRad)
            val rz = -lx * sin(yawRad) + lz * cos(yawRad)
            val worldX = bounds.maxX + rx
            val worldZ = bounds.maxZ + rz
            assertTrue("Rotated X=$worldX clipped volumeMax.x", worldX <= volumeMax.x - margin)
            assertTrue("Rotated Z=$worldZ clipped volumeMax.z", worldZ <= volumeMax.z - margin)
        }
        assertTrue(
            "Top with animation padding clipped volumeMax.y",
            bounds.maxY + height + topAnim <= volumeMax.y - margin + 1e-4f,
        )
    }

    @Test
    fun fromMeasuredVolume_defaultFloorClearanceRestsFlushOnBottomPlaneWithinTwoMillimeters() {
        val volumeMin = SpatialVec3(-0.36f, -0.288f, -0.36f)
        val volumeMax = SpatialVec3(0.36f, 0.288f, 0.36f)
        val bounds =
            PetVolumeBounds.fromMeasuredVolume(
                volumeMin = volumeMin,
                volumeMax = volumeMax,
                petHalfWidth = 0.042f,
                petHeight = 0.1029f,
                petHalfDepth = 0.0504f,
            )

        val bottomGapMeters = bounds.floorY - volumeMin.y
        assertTrue("Bottom gap $bottomGapMeters m exceeded 2 mm", bottomGapMeters in 0f..0.002f)
        assertEquals(PetVolumeBounds.DEFAULT_FLOOR_CLEARANCE_METERS, bottomGapMeters, 1e-6f)
        assertEquals(bounds.minY, bounds.floorY, 1e-6f)
    }

    @Test
    fun fromMeasuredVolume_tinyVolumeSafelyDegeneratesToCenteredPointWithoutInverting() {
        val bounds =
            PetVolumeBounds.fromMeasuredVolume(
                volumeMin = SpatialVec3(-0.08f, -0.05f, -0.06f),
                volumeMax = SpatialVec3(0.12f, 0.15f, 0.14f),
                petHalfWidth = 0.10f,
                petHeight = 0.245f,
                petHalfDepth = 0.115f,
                marginMeters = 0.03f,
            )

        assertEquals(0.02f, bounds.minX, 1e-5f)
        assertEquals(0.02f, bounds.maxX, 1e-5f)
        assertEquals(0.04f, bounds.minZ, 1e-5f)
        assertEquals(0.04f, bounds.maxZ, 1e-5f)
        assertTrue(bounds.minY <= bounds.maxY)
        assertEquals(bounds.minY, bounds.maxY, 1e-5f)
        assertEquals(bounds.minY, bounds.floorY, 1e-5f)

        // Clamping any point into degenerate bounds must remain finite and exact
        val clamped = PetLocomotionMath.clampToBounds(SpatialVec3(9f, -9f, 9f), bounds)
        assertTrue(clamped.isFinite())
        assertEquals(bounds.centerX, clamped.x, 1e-5f)
        assertEquals(bounds.floorY, clamped.y, 1e-5f)
        assertEquals(bounds.centerZ, clamped.z, 1e-5f)
    }

    @Test
    fun clampToBounds_keepsOutOfRangePointInsideSafeVolume() {
        val bounds = PetVolumeBounds.DEFAULT
        val clamped =
            PetLocomotionMath.clampToBounds(
                SpatialVec3(5f, -10f, 3f),
                bounds,
            )

        assertEquals(bounds.maxX, clamped.x, 1e-5f)
        assertEquals(bounds.minY, clamped.y, 1e-5f)
        assertEquals(bounds.maxZ, clamped.z, 1e-5f)
    }

    @Test
    fun pickNextWanderTarget_staysWithinBoundsAndPreservesCustomAnchorPlaneY() {
        val bounds =
            PetVolumeBounds(
                minX = -0.25f,
                maxX = 0.25f,
                minY = -0.20f,
                maxY = 0.10f,
                minZ = -0.20f,
                maxZ = 0.20f,
                floorY = -0.12f,
            )
        val rng = Random(42)
        val customY = 0.04f
        val anchor = SpatialVec3(0.20f, customY, 0.15f)
        var current = anchor

        repeat(100) {
            val next =
                PetLocomotionMath.pickNextWanderTarget(
                    anchorCenter = anchor,
                    currentPosition = current,
                    bounds = bounds,
                    wanderRadiusMeters = 0.22f,
                    minStepDistanceMeters = 0.06f,
                    random = rng,
                )
            assertTrue("x=${next.x} out of bounds", next.x in bounds.minX..bounds.maxX)
            assertTrue("z=${next.z} out of bounds", next.z in bounds.minZ..bounds.maxZ)
            assertEquals(customY, next.y, 1e-5f)
            assertTrue(
                "target should move away from current position",
                current.distanceXZ(next) >= 0.05f,
            )
            current = next
        }
    }

    @Test
    fun computeTargetYawDegrees_matchesRightHandedPicoAxes() {
        assertEquals(0f, PetLocomotionMath.computeTargetYawDegrees(0f, 1f), 1e-3f)
        assertEquals(90f, PetLocomotionMath.computeTargetYawDegrees(1f, 0f), 1e-3f)
        assertEquals(-90f, PetLocomotionMath.computeTargetYawDegrees(-1f, 0f), 1e-3f)
        assertEquals(180f, abs(PetLocomotionMath.computeTargetYawDegrees(0f, -1f)), 1e-3f)
    }

    @Test
    fun stepYawSmooth_takesShortestArcAcrossWrapBoundaryAndGuardsNonFiniteInputs() {
        val stepped =
            PetLocomotionMath.stepYawSmooth(
                currentDegrees = 170f,
                targetDegrees = -170f,
                maxTurnRateDegPerSec = 100f,
                dtSeconds = 0.1f,
            )
        assertEquals(180f, abs(stepped), 1e-3f)

        val arrived =
            PetLocomotionMath.stepYawSmooth(
                currentDegrees = 170f,
                targetDegrees = -170f,
                maxTurnRateDegPerSec = 250f,
                dtSeconds = 0.1f,
            )
        assertEquals(-170f, arrived, 1e-3f)

        assertEquals(
            45f,
            PetLocomotionMath.stepYawSmooth(45f, 90f, 100f, Float.NaN),
            1e-5f,
        )
        assertEquals(
            45f,
            PetLocomotionMath.stepYawSmooth(45f, 90f, 100f, Float.POSITIVE_INFINITY),
            1e-5f,
        )
        assertEquals(
            45f,
            PetLocomotionMath.stepYawSmooth(45f, 90f, 100f, -0.2f),
            1e-5f,
        )
    }

    @Test
    fun resolveIdleLookTargetYawDegrees_enforcesDeadzonesAndGuardsInvalidInputs() {
        val pet = SpatialVec3(0f, -0.28f, 0f)

        // Front-right & front-left viewer positions yield expected signed yaw (+Z = 0, +X = +90)
        assertEquals(
            45f,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = SpatialVec3(1f, 0.2f, 1f),
                hasViewerSource = true,
                currentYawDegrees = 0f,
            )!!,
            1e-3f,
        )
        assertEquals(
            -45f,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = SpatialVec3(-1f, 0.2f, 1f),
                hasViewerSource = true,
                currentYawDegrees = 0f,
            )!!,
            1e-3f,
        )

        // Distance deadzone (<= 0.05 m) ignores overhead/near-zero horizontal offset
        assertEquals(
            null,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = SpatialVec3(0.03f, 0.5f, 0.03f),
                hasViewerSource = true,
                currentYawDegrees = 15f,
            ),
        )

        // Angular deadzone (<= 2 deg) suppresses micro-jitter
        assertEquals(
            null,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = SpatialVec3(0f, 0f, 1.5f),
                hasViewerSource = true,
                currentYawDegrees = 1.5f,
            ),
        )

        // Non-finite inputs return null safely
        assertEquals(
            null,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = SpatialVec3(Float.NaN, 0f, 1f),
                hasViewerSource = true,
                currentYawDegrees = 20f,
            ),
        )
        assertEquals(
            null,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = SpatialVec3(0f, Float.POSITIVE_INFINITY, 1f),
                hasViewerSource = true,
                currentYawDegrees = 20f,
            ),
        )

        // Missing viewer source defaults to +Z (0 deg) when outside deadzone
        assertEquals(
            0f,
            PetLocomotionMath.resolveIdleLookTargetYawDegrees(
                petPosition = pet,
                viewerPosition = null,
                hasViewerSource = false,
                currentYawDegrees = -40f,
            )!!,
            1e-5f,
        )
    }

    @Test
    fun stepYawDamped_takesShortestArcAcrossWrapBoundaryAndGuardsNonFiniteInputs() {
        val stepped =
            PetLocomotionMath.stepYawDamped(
                currentDegrees = 170f,
                targetDegrees = -170f,
                dampingRatePerSec = 6.5f,
                maxTurnRateDegPerSec = 150f,
                dtSeconds = 0.05f,
            )
        // Shortest arc from +170 to -170 moves through +180 / -180, never backwards through 0
        assertTrue("Expected yaw near ±180, got $stepped", abs(stepped) > 170f)

        assertEquals(
            35f,
            PetLocomotionMath.stepYawDamped(35f, Float.NaN, 6.5f, 150f, 0.03f),
            1e-5f,
        )
        assertEquals(
            35f,
            PetLocomotionMath.stepYawDamped(35f, 90f, 6.5f, 150f, Float.NaN),
            1e-5f,
        )
    }
}
