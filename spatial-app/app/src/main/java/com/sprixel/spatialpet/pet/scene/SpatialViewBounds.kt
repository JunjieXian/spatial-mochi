package com.sprixel.spatialpet.pet.scene

import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.layout.IntSize3D
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.locomotion.PetVolumeBounds
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Snapshot of a Compose container's 3D layout size (`IntSize3D`: width, height, depth in px)
 * and 3D window-space origin (`Offset3D` in px) reported by `LayoutCoordinates`.
 */
data class VolumeLayoutSnapshot(
    val sizePx: IntSize3D = IntSize3D.Zero,
    val positionInWindowPx: Offset3D = Offset3D.Zero,
) {
    val hasPositive2DArea: Boolean
        get() = sizePx.width > 0 && sizePx.height > 0

    val isFinitePosition: Boolean
        get() =
            positionInWindowPx.x.isFinite() &&
                positionInWindowPx.y.isFinite() &&
                positionInWindowPx.z.isFinite()

    companion object {
        val ZERO = VolumeLayoutSnapshot()
    }
}

/**
 * 3D cache key for volume bounds measurement: invalidates whenever width, height, depth, or
 * window-space 3D offset of either the enclosing window container or the [SpatialView] changes.
 */
internal data class VolumeBoundsCacheKey(
    val windowLayout: VolumeLayoutSnapshot,
    val spatialViewLayout: VolumeLayoutSnapshot,
)

/**
 * Tracks 3D layout snapshots and cache invalidation state for [PetSceneGlue].
 */
internal class VolumeBoundsCacheTracker {
    var cachedWindowLayout: VolumeLayoutSnapshot = VolumeLayoutSnapshot.ZERO
        private set
    var cachedSpatialViewLayout: VolumeLayoutSnapshot = VolumeLayoutSnapshot.ZERO
        private set
    var lastAppliedKey: VolumeBoundsCacheKey? = null
        private set

    fun updateLayouts(
        windowLayout: VolumeLayoutSnapshot,
        spatialViewLayout: VolumeLayoutSnapshot,
    ): Boolean {
        if (!windowLayout.hasPositive2DArea || !spatialViewLayout.hasPositive2DArea) return false
        if (!windowLayout.isFinitePosition || !spatialViewLayout.isFinitePosition) return false
        cachedWindowLayout = windowLayout
        cachedSpatialViewLayout = spatialViewLayout
        return true
    }

    fun pendingKeyIfDirty(): VolumeBoundsCacheKey? {
        if (!cachedWindowLayout.hasPositive2DArea || !cachedSpatialViewLayout.hasPositive2DArea) {
            return null
        }
        if (!cachedWindowLayout.isFinitePosition || !cachedSpatialViewLayout.isFinitePosition) {
            return null
        }
        val nextKey = VolumeBoundsCacheKey(cachedWindowLayout, cachedSpatialViewLayout)
        return if (lastAppliedKey == nextKey) null else nextKey
    }

    fun markApplied(key: VolumeBoundsCacheKey) {
        lastAppliedKey = key
    }

    fun invalidate() {
        lastAppliedKey = null
    }
}

/**
 * Measured axis-aligned region in right-handed local meter space.
 */
data class VolumeRegionMeters(
    val min: SpatialVec3,
    val max: SpatialVec3,
) {
    fun corners(): List<SpatialVec3> =
        listOf(
            SpatialVec3(min.x, min.y, min.z),
            SpatialVec3(min.x, min.y, max.z),
            SpatialVec3(min.x, max.y, min.z),
            SpatialVec3(min.x, max.y, max.z),
            SpatialVec3(max.x, min.y, min.z),
            SpatialVec3(max.x, min.y, max.z),
            SpatialVec3(max.x, max.y, min.z),
            SpatialVec3(max.x, max.y, max.z),
        )
}

/**
 * Measures the runtime intersection of the current [SpatialView] and its enclosing
 * [WindowContainer] in right-handed local meter space using official SDK coordinate conversion,
 * avoiding any hardcoded dp/px-to-meter ratios.
 */
fun SpatialViewContent.measureSafeVolumeRegionMeters(
    windowLayout: VolumeLayoutSnapshot,
): VolumeRegionMeters? {
    if (!windowLayout.hasPositive2DArea || !windowLayout.isFinitePosition) {
        return null
    }

    val localSpace = localSpatialCoordinateSpace
    val spatialViewTopLeftBack =
        convertPosition(Vector3.ZERO, ViewCoordinateSpace.Local, localSpace)

    val spatialViewHalfExtent =
        SpatialVec3(
            x = abs(spatialViewTopLeftBack.x),
            y = abs(spatialViewTopLeftBack.y),
            z = abs(spatialViewTopLeftBack.z),
        )
    if (
        !spatialViewHalfExtent.isFinite() ||
            spatialViewHalfExtent.x <= 0f ||
            spatialViewHalfExtent.y <= 0f ||
            spatialViewHalfExtent.z <= 0f
    ) {
        return null
    }

    val winX0 = windowLayout.positionInWindowPx.x
    val winY0 = windowLayout.positionInWindowPx.y
    val winZ0 = windowLayout.positionInWindowPx.z
    val winX1 = winX0 + windowLayout.sizePx.width.toFloat()
    val winY1 = winY0 + windowLayout.sizePx.height.toFloat()
    val hasMeasuredWindowDepth = windowLayout.sizePx.depth > 0
    val winZ1 = if (hasMeasuredWindowDepth) winZ0 + windowLayout.sizePx.depth.toFloat() else winZ0

    val windowBackTopLeft =
        convertPosition(Vector3(winX0, winY0, winZ0), ViewCoordinateSpace.Global, localSpace)
    val windowFrontBottomRight =
        convertPosition(Vector3(winX1, winY1, winZ1), ViewCoordinateSpace.Global, localSpace)

    return computeSafeVolumeRegionFromCorners(
        spatialViewHalfExtent = spatialViewHalfExtent,
        windowBackTopLeftMeters =
            SpatialVec3(windowBackTopLeft.x, windowBackTopLeft.y, windowBackTopLeft.z),
        windowFrontBottomRightMeters =
            SpatialVec3(
                windowFrontBottomRight.x,
                windowFrontBottomRight.y,
                windowFrontBottomRight.z,
            ),
        hasMeasuredWindowDepth = hasMeasuredWindowDepth,
    )
}

/**
 * Measures the runtime intersection of the current [SpatialView] and its enclosing
 * [WindowContainer] in right-handed local meter space using official SDK coordinate conversion,
 * avoiding any hardcoded dp/px-to-meter ratios.
 *
 * Uses [PetVolumeBounds.fromMeasuredVolume]'s conservative yaw-rotated and animation-padded
 * envelope for the animated model and its rotated collider.
 */
fun SpatialViewContent.measureSafePetVolumeBounds(
    windowLayout: VolumeLayoutSnapshot,
    petHalfExtents: SpatialVec3,
    marginMeters: Float = 0.03f,
    horizontalAnimPaddingMeters: Float = 0.025f,
    verticalTopAnimPaddingMeters: Float = 0.03f,
    verticalBottomAnimPaddingMeters: Float = 0f,
    floorClearanceMeters: Float = PetVolumeBounds.DEFAULT_FLOOR_CLEARANCE_METERS,
): PetVolumeBounds? {
    val region = measureSafeVolumeRegionMeters(windowLayout) ?: return null
    return PetVolumeBounds.fromMeasuredVolume(
        volumeMin = region.min,
        volumeMax = region.max,
        petHalfWidth = petHalfExtents.x,
        petHeight = petHalfExtents.y * 2f,
        petHalfDepth = petHalfExtents.z,
        marginMeters = marginMeters,
        horizontalAnimPaddingMeters = horizontalAnimPaddingMeters,
        verticalTopAnimPaddingMeters = verticalTopAnimPaddingMeters,
        verticalBottomAnimPaddingMeters = verticalBottomAnimPaddingMeters,
        floorClearanceMeters = floorClearanceMeters,
    )
}

/**
 * Pure-Kotlin 3D box intersection in right-handed meter space.
 *
 * When [hasMeasuredWindowDepth] is true and the converted window Z span is non-degenerate, the
 * actual measured `[minZ, maxZ]` window range is intersected with `[-spatialViewHalfExtent.z,
 * +spatialViewHalfExtent.z]`. Note that 2D Compose root wrappers (e.g. `Box` without explicit
 * `.depth(...)`) report `layoutDepth == 0` in `LayoutCoordinates.sizeIn3D`, and Android
 * `View.getLocationInWindow` only reports a 2D XY origin; in that case (`!hasMeasuredWindowDepth`
 * or zero converted Z span), Z safely falls back to the measured `SpatialView` depth extent
 * (`[-spatialViewHalfExtent.z, +spatialViewHalfExtent.z]`) instead of collapsing depth to zero.
 */
internal fun computeSafeVolumeRegionFromCorners(
    spatialViewHalfExtent: SpatialVec3,
    windowBackTopLeftMeters: SpatialVec3,
    windowFrontBottomRightMeters: SpatialVec3,
    hasMeasuredWindowDepth: Boolean,
): VolumeRegionMeters? {
    if (
        !spatialViewHalfExtent.isFinite() ||
            !windowBackTopLeftMeters.isFinite() ||
            !windowFrontBottomRightMeters.isFinite()
    ) {
        return null
    }
    if (
        spatialViewHalfExtent.x <= 0f ||
            spatialViewHalfExtent.y <= 0f ||
            spatialViewHalfExtent.z <= 0f
    ) {
        return null
    }

    val winMinX = min(windowBackTopLeftMeters.x, windowFrontBottomRightMeters.x)
    val winMaxX = max(windowBackTopLeftMeters.x, windowFrontBottomRightMeters.x)
    val winMinY = min(windowBackTopLeftMeters.y, windowFrontBottomRightMeters.y)
    val winMaxY = max(windowBackTopLeftMeters.y, windowFrontBottomRightMeters.y)

    val measuredWinMinZ = min(windowBackTopLeftMeters.z, windowFrontBottomRightMeters.z)
    val measuredWinMaxZ = max(windowBackTopLeftMeters.z, windowFrontBottomRightMeters.z)
    val useMeasuredWindowZ = hasMeasuredWindowDepth && (measuredWinMaxZ - measuredWinMinZ) > 1e-5f
    val winMinZ = if (useMeasuredWindowZ) measuredWinMinZ else -spatialViewHalfExtent.z
    val winMaxZ = if (useMeasuredWindowZ) measuredWinMaxZ else spatialViewHalfExtent.z

    val minX = max(-spatialViewHalfExtent.x, winMinX)
    val maxX = min(spatialViewHalfExtent.x, winMaxX)
    val minY = max(-spatialViewHalfExtent.y, winMinY)
    val maxY = min(spatialViewHalfExtent.y, winMaxY)
    val minZ = max(-spatialViewHalfExtent.z, winMinZ)
    val maxZ = min(spatialViewHalfExtent.z, winMaxZ)

    if (minX > maxX || minY > maxY || minZ > maxZ) {
        return null
    }

    return VolumeRegionMeters(
        min = SpatialVec3(minX, minY, minZ),
        max = SpatialVec3(maxX, maxY, maxZ),
    )
}

/**
 * Pure-Kotlin 3D box intersection and conservative pet envelope calculation.
 */
internal fun computeSafePetVolumeBoundsFromCorners(
    spatialViewHalfExtent: SpatialVec3,
    windowBackTopLeftMeters: SpatialVec3,
    windowFrontBottomRightMeters: SpatialVec3,
    hasMeasuredWindowDepth: Boolean,
    petHalfExtents: SpatialVec3,
    marginMeters: Float = 0.03f,
    horizontalAnimPaddingMeters: Float = 0.025f,
    verticalTopAnimPaddingMeters: Float = 0.03f,
    verticalBottomAnimPaddingMeters: Float = 0f,
    floorClearanceMeters: Float = PetVolumeBounds.DEFAULT_FLOOR_CLEARANCE_METERS,
): PetVolumeBounds? {
    val region =
        computeSafeVolumeRegionFromCorners(
            spatialViewHalfExtent = spatialViewHalfExtent,
            windowBackTopLeftMeters = windowBackTopLeftMeters,
            windowFrontBottomRightMeters = windowFrontBottomRightMeters,
            hasMeasuredWindowDepth = hasMeasuredWindowDepth,
        ) ?: return null

    return PetVolumeBounds.fromMeasuredVolume(
        volumeMin = region.min,
        volumeMax = region.max,
        petHalfWidth = petHalfExtents.x,
        petHeight = petHalfExtents.y * 2f,
        petHalfDepth = petHalfExtents.z,
        marginMeters = marginMeters,
        horizontalAnimPaddingMeters = horizontalAnimPaddingMeters,
        verticalTopAnimPaddingMeters = verticalTopAnimPaddingMeters,
        verticalBottomAnimPaddingMeters = verticalBottomAnimPaddingMeters,
        floorClearanceMeters = floorClearanceMeters,
    )
}
