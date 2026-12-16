package com.sprixel.spatialpet.pet.scene

import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.sprixel.spatialpet.settings.CharacterPose
import com.sprixel.spatialpet.pet.locomotion.withOfficeFloor
import com.sprixel.spatialpet.pet.locomotion.PetVolumeBounds
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkerDeskTest {
    @Test fun raisedFloorClampsOldPosesAndPreservesTheLegacySceneWithoutDesks() {
        val desks = listOf(CharacterPose(0f, -0.18f, 0f, 0f), CharacterPose(0f, 3f, 0f, 0f))
        val bounds = PetVolumeBounds.DEFAULT.copy(minY = -0.199f, floorY = -0.199f)
        assertEquals(-0.18f, bounds.withOfficeFloor(desks).floorY)
        assertEquals(-0.18f, bounds.withOfficeFloor(desks).minY)
        assertEquals(bounds, bounds.withOfficeFloor(emptyList()))
    }

    @Test fun resolvesNestedMarkersAndRejectsAmbiguousOrInvalidNames() {
        val tree = mapOf(
            "Root" to listOf("Workspace", "Root_Relax", "Worker_04", "Worker_05", "Worker_3"),
            "Workspace" to listOf("Station_02", "Worker_04"),
            "Station_02" to listOf("Pad", "Monitor"),
            "Pad" to listOf("Worker_02"),
            "Monitor" to listOf("screen_02"),
            "Root_Relax" to listOf("Relax_05", "Relax_01"),
        )
        val nodes = walkEditorScene("Root") { tree[it].orEmpty() }.toList()
        assertEquals(mapOf(2 to "Worker_02"), officeMarkers(nodes, "Worker") { it })
        assertEquals(mapOf(2 to "screen_02"), officeMarkers(nodes, "Screen") { it })
        assertEquals(setOf(1, 5), officeMarkers(nodes, "Relax") { it }.keys)
    }

    @Test fun anchorPoseIncludesPadAndStationRotationAndScale() {
        val halfTurn = Quat(0f, 1f, 0f, 0f)
        val worker = Transform(Vector3.ZERO, halfTurn, Vector3.ONE)
        val pad = Transform(Vector3(0.1f, 0f, 0.03f), Quat(0f, 0f, 0f, 1f), Vector3.ONE)
        val station = Transform(Vector3(0f, -0.18f, 0f), halfTurn, Vector3(2f, 1f, 1f))
        assertEquals(180f, kotlin.math.abs(markerPose(listOf(worker))!!.yawDegrees), 0.001f)
        val pose = markerPose(listOf(worker, pad, station))!!
        assertEquals(-0.2f, pose.x, 0.00001f)
        assertEquals(-0.18f, pose.y, 0.00001f)
        assertEquals(-0.03f, pose.z, 0.00001f)
        assertEquals(0f, pose.yawDegrees, 0.001f)
    }

    @Test fun screenScaleFollowsOffice() {
        assertEquals(0.4f, screenScale(0.8f), 0.00001f)
        assertEquals(0.5f, screenScale(1f), 0.00001f)
    }
}
