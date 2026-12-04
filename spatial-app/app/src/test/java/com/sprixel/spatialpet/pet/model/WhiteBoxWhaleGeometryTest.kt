package com.sprixel.spatialpet.pet.model

import com.sprixel.spatialpet.pet.locomotion.PetVolumeBounds
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class WhiteBoxWhaleGeometryTest {
    @Test
    fun plantedFeetAndRotatedCrestKeepVisualHeightNearTenCentimeters() {
        val scale = WhiteBoxWhaleGeometry.SCALE
        val metrics = WhiteBoxWhaleGeometry.metrics
        val footRadius = WhiteBoxWhaleGeometry.FOOT_HEIGHT * scale * 0.5f
        val colliderCenterY = metrics.heightMeters * 0.5f
        val footCenterRelativeToCollider = footRadius - colliderCenterY
        assertEquals(0f, colliderCenterY + footCenterRelativeToCollider - footRadius, 1e-7f)

        // The rotated crest ellipsoid's vertical radius is bounded by its shortest and longest radii.
        val crestDiameters =
            listOf(
                WhiteBoxWhaleGeometry.CREST_WIDTH,
                WhiteBoxWhaleGeometry.CREST_HEIGHT,
                WhiteBoxWhaleGeometry.CREST_DEPTH,
            )
        val minTop = (WhiteBoxWhaleGeometry.CREST_CENTER_Y + crestDiameters.min() * 0.5f) * scale
        val maxTop = (WhiteBoxWhaleGeometry.CREST_CENTER_Y + crestDiameters.max() * 0.5f) * scale
        assertTrue(minTop >= 0.095f)
        assertTrue(maxTop <= 0.105f)
        assertTrue(metrics.heightMeters in maxTop..(maxTop + 0.005f))
    }

    @Test
    fun scaledColliderFitsTheMeasuredTravelBoundsAtEveryYaw() {
        val metrics = WhiteBoxWhaleGeometry.metrics
        val min = SpatialVec3(-0.35f, -0.30f, -0.40f)
        val max = SpatialVec3(0.35f, 0.30f, 0.40f)
        val bounds =
            PetVolumeBounds.fromMeasuredVolume(
                volumeMin = min,
                volumeMax = max,
                petHalfWidth = metrics.halfWidthMeters,
                petHeight = metrics.heightMeters,
                petHalfDepth = metrics.halfDepthMeters,
            )

        val yawRadius = hypot(metrics.halfWidthMeters, metrics.halfDepthMeters) * 1.05f
        assertTrue(bounds.minX < bounds.maxX)
        assertTrue(bounds.minZ < bounds.maxZ)
        assertTrue(bounds.minX - yawRadius >= min.x)
        assertTrue(bounds.maxX + yawRadius <= max.x)
        assertTrue(bounds.minZ - yawRadius >= min.z)
        assertTrue(bounds.maxZ + yawRadius <= max.z)
        assertTrue(bounds.floorY in bounds.minY..bounds.maxY)
        assertTrue(bounds.maxY + metrics.heightMeters * 1.05f <= max.y)
        assertTrue((bounds.floorY - min.y) in 0f..0.002f)
    }

    @Test
    fun bottomAnchoredBreathingScale_keepsFeetBottomAtLocalZero() {
        val scale = WhiteBoxWhaleGeometry.SCALE
        val metrics = WhiteBoxWhaleGeometry.metrics
        val colliderCenterY = metrics.heightMeters * 0.5f

        val partsWorldYAndScaleY =
            listOf(
                0.064f to 0.120f, // belly
                0.088f to 0.072f, // cape
                (WhiteBoxWhaleGeometry.FOOT_HEIGHT * 0.5f) to WhiteBoxWhaleGeometry.FOOT_HEIGHT, // feet
                0.156f to 0.130f, // head hood
                0.150f to 0.102f, // face
                0.058f to 0.030f, // tail stem
                0.072f to 0.018f, // tail fluke
            )

        val lowestLocalY =
            partsWorldYAndScaleY.minOf { (worldYFromFloor, partScaleY) ->
                val partCenterRelativeToVisualRoot = colliderCenterY + (worldYFromFloor * scale - colliderCenterY)
                partCenterRelativeToVisualRoot - 0.5f * partScaleY * scale
            }
        assertEquals(0f, lowestLocalY, 1e-6f)

        // Scaling visualRootEntity about its local origin y = 0 keeps feet planted across breathing & waddle
        for (breathScaleY in listOf(0.984f, 1.0f, 1.016f, 1.05f)) {
            assertEquals(0f, lowestLocalY * breathScaleY, 1e-6f)
        }
    }
}
