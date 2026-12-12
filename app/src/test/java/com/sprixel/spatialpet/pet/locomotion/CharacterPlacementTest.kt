package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.settings.CharacterPose
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterPlacementTest {
    private val bounds = PetVolumeBounds(-0.4f, 0.4f, 0f, 0.15f, -0.4f, 0.4f, 0f)

    @Test
    fun savedPoseKeepsHeadingAndClampsEachAxis() {
        val saved = CharacterPose(2f, -0.1f, -0.52f, 75f)
        val anchor = CharacterPose(0.03f, 0.12f, 0.05f, 0f)
        val occupied = listOf(CharacterFootprint(SpatialVec3(0.4f, 0f, -0.4f), 0.08f))
        val pose = chooseCharacterSpawnPose(saved, anchor, bounds, 0.08f, occupied, Random(0))
        assertEquals(CharacterPose(0.4f, 0f, -0.4f, 75f), pose)
    }

    @Test
    fun randomSpawnStaysAtDropHeightAndAvoidsExistingCharacters() {
        val anchor = CharacterPose(0f, 0.1f, 0f, -35f)
        val occupied = listOf(CharacterFootprint(SpatialVec3.ZERO, 0.08f))
        repeat(20) { seed ->
            val pose = chooseCharacterSpawnPose(null, anchor, bounds, 0.08f, occupied, Random(seed))
            assertEquals(anchor.y, pose.y, 0f)
            assertEquals(anchor.yawDegrees, pose.yawDegrees, 0f)
            assertTrue(pose.x in bounds.minX..bounds.maxX && pose.z in bounds.minZ..bounds.maxZ)
            assertFalse(CharacterFootprint(SpatialVec3(pose.x, pose.y, pose.z), 0.08f).overlaps(occupied.single()))
        }
    }

    @Test
    fun avoidancePicksTheNearestClearEdgeInsideBounds() {
        val origin = SpatialVec3(0.31f, 0.03f, 0f)
        val character = CharacterFootprint(origin, 0.05f)
        val blockers = listOf(
            CharacterFootprint(SpatialVec3(0.28f, 0f, 0f), 0.05f),
            CharacterFootprint(SpatialVec3(0.38f, 0f, 0f), 0.05f),
        )
        val target = requireNotNull(findCharacterAvoidanceTarget(character, blockers, bounds))
        assertEquals(0.33f, target.x, 1e-5f)
        assertEquals(origin.y, target.y, 0f)
        assertEquals(0.1001f, target.distanceXZ(blockers.first().position), 1e-5f)
        assertTrue(blockers.none { CharacterFootprint(target, 0.05f).overlaps(it) })
        assertNull(findCharacterAvoidanceTarget(CharacterFootprint(target, 0.05f), blockers, bounds))
    }

    @Test
    fun touchingOrDiagonallySeparatedCharactersStayPut() {
        val blocker = listOf(CharacterFootprint(SpatialVec3.ZERO, 0.05f))
        for (position in listOf(SpatialVec3(x = 0.1f), SpatialVec3(x = 0.075f, z = 0.075f))) {
            assertNull(findCharacterAvoidanceTarget(CharacterFootprint(position, 0.05f), blocker, bounds))
        }
    }

    @Test
    fun shallowOverlapOnlyMovesByPenetrationAndTolerance() {
        val pet = CharacterFootprint(SpatialVec3(x = 0.057f, z = 0.076f), 0.06f)
        val blocker = CharacterFootprint(SpatialVec3.ZERO, 0.04f)
        val target = requireNotNull(findCharacterAvoidanceTarget(pet, listOf(blocker), bounds))
        assertEquals(0.0051f, pet.position.distanceXZ(target), 1e-5f)
        assertFalse(pet.copy(position = target).overlaps(blocker))
    }

    @Test
    fun fivePetsAtOnePointSeparateWithoutReusingAnOccupiedDestination() {
        val radius = 0.04325912f
        val origin = CharacterFootprint(SpatialVec3.ZERO, radius)
        val pets = MutableList(5) { origin }
        for (index in 1 until pets.size) {
            val others = pets.filterIndexed { i, _ -> i != index }
            val target = requireNotNull(findCharacterAvoidanceTarget(pets[index], others, bounds))
            pets[index] = origin.copy(position = target)
            assertFalse(others.any(pets[index]::overlaps))
            assertEquals(2f * radius, target.distanceXZ(origin.position), 0.00011f)
        }
        pets.forEachIndexed { i, pet ->
            assertNull(findCharacterAvoidanceTarget(pet, pets.filterIndexed { j, _ -> i != j }, bounds))
        }
    }

    @Test
    fun avoidanceLeavesAnImpossibleOverlapInPlace() {
        val narrow = bounds.copy(minX = 0f, maxX = 0f, minZ = 0f, maxZ = 0f)
        val footprint = CharacterFootprint(SpatialVec3.ZERO, 0.1f)
        assertNull(findCharacterAvoidanceTarget(footprint, listOf(footprint), narrow))
    }

    @Test
    fun poseReportingChecksEuclideanDistanceAndShortestYawArc() {
        val previous = CharacterPose(0f, 0f, 0f, 179.8f)
        assertTrue(hasCharacterPoseChanged(null, previous))
        assertFalse(hasCharacterPoseChanged(previous, previous.copy(x = 0.001f, yawDegrees = -179.8f)))
        assertTrue(hasCharacterPoseChanged(previous, previous.copy(x = 0.0007f, z = 0.0008f)))
        assertTrue(hasCharacterPoseChanged(previous, previous.copy(yawDegrees = -179f)))
        val facingZero = previous.copy(yawDegrees = 0f)
        assertFalse(hasCharacterPoseChanged(facingZero, facingZero.copy(yawDegrees = 1f)))
        assertFalse(hasCharacterPoseChanged(previous, previous.copy(y = Float.NaN)))
    }

    @Test
    fun characterBecomesSettledOnlyWhenReleasedAndDoneWalking() {
        val motion = LocomotionRuntimeState(bounds, SpatialVec3(0f, 0.1f, 0f))
        repeat(15) { motion.step(0.05f, 0.24f, 4.2f, gravityEnabled = true) }
        assertTrue(motion.isSettled)
        motion.setMoveTarget(SpatialVec3(x = 0.05f))
        assertFalse(motion.isSettled)
        motion.beginExternalControl()
        motion.applyExternalDelta(SpatialVec3(y = 0.1f))
        motion.step(0.05f, 0.24f, 4.2f, gravityEnabled = true)
        assertFalse(motion.isSettled)
        assertFalse(motion.hasMoveTarget)
        motion.endExternalControl()
        motion.step(0.05f, 0.24f, 4.2f, gravityEnabled = true)
        assertFalse(motion.isSettled)
        repeat(15) { motion.step(0.05f, 0.24f, 4.2f, gravityEnabled = true) }
        assertTrue(motion.isSettled)
    }

    @Test
    fun poseBecomesStableHalfASecondAfterYawConverges() {
        val motion = LocomotionRuntimeState(bounds, initialYawDegrees = 170f)
        repeat(12) { motion.stepFrame() }
        assertTrue(motion.isPoseStable)

        val target = Math.toRadians(-90.0).toFloat()
        motion.setLookAtYaw(target)
        assertFalse(motion.isSettled)
        repeat(40) {
            if (motion.isSettled) return@repeat
            motion.stepFrame()
            assertFalse(motion.isPoseStable)
        }
        assertTrue(motion.isSettled)
        val settledYaw = motion.yawDegrees
        assertEquals(-90f, settledYaw, 2f)
        repeat(9) {
            motion.setLookAtYaw(target)
            motion.stepFrame()
            assertFalse(motion.isPoseStable)
        }
        motion.stepFrame()
        assertTrue(motion.isPoseStable)
        assertEquals(settledYaw, motion.yawDegrees, 0f)
    }

    @Test
    fun grabAndDropRestartTheStationaryConfirmationWindow() {
        val motion = LocomotionRuntimeState(bounds)
        repeat(10) { motion.stepFrame() }
        assertFalse(motion.isPoseStable)

        motion.beginExternalControl()
        motion.applyExternalDelta(SpatialVec3(x = 0.1f, y = 0.1f))
        repeat(12) { motion.stepFrame() }
        assertFalse(motion.isPoseStable)

        motion.endExternalControl()
        repeat(20) {
            if (motion.isSettled) return@repeat
            motion.stepFrame()
            assertFalse(motion.isPoseStable)
        }
        assertTrue(motion.isSettled)
        repeat(9) {
            motion.stepFrame()
            assertFalse(motion.isPoseStable)
        }
        motion.stepFrame()
        assertTrue(motion.isPoseStable)
    }

    private fun LocomotionRuntimeState.stepFrame() = step(0.05f, 0.24f, 4.2f, gravityEnabled = true)
}
