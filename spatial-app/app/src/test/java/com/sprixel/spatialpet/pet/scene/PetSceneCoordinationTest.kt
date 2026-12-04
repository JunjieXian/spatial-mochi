package com.sprixel.spatialpet.pet.scene

import com.pico.spatial.ui.foundation.layout.IntSize3D
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.model.PetModelMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetSceneCoordinationTest {
    private class FakeHandle(val id: String) {
        var disposed: Boolean = false
    }

    @Test
    fun liveWindowCancellation_recoversToFailedAndRetryLoadSucceeds() =
        runBlocking {
            val observedStates = mutableListOf<PetModelLoadState>()
            val attached = mutableListOf<FakeHandle>()
            val coordinator =
                PetModelLoadCoordinator<FakeHandle>(
                    disposeHandle = { it.disposed = true },
                    onStateChanged = { state, _ -> observedStates.add(state) },
                )

            val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
            var attempt = 0
            val started =
                coordinator.startLoad(
                    scope = scope,
                    loader = {
                        attempt++
                        throw CancellationException("provider cancelled internally")
                    },
                    onAttach = { attached.add(it) },
                )

            assertTrue(started)
            assertEquals(1, attempt)
            assertEquals(PetModelLoadState.FAILED, coordinator.state)
            assertTrue(coordinator.lastError is CancellationException)
            assertTrue("Live window cancellation must remain retryable", coordinator.canRetry())
            assertTrue(attached.isEmpty())

            // Retry must succeed and move to READY
            val retried =
                coordinator.retryLoad(
                    scope = scope,
                    loader = {
                        attempt++
                        FakeHandle("whale_ok")
                    },
                    onAttach = { attached.add(it) },
                )

            assertTrue(retried)
            assertEquals(2, attempt)
            assertEquals(PetModelLoadState.READY, coordinator.state)
            assertNull(coordinator.lastError)
            assertFalse(coordinator.canRetry())
            assertEquals(listOf("whale_ok"), attached.map { it.id })
            assertEquals(
                listOf(
                    PetModelLoadState.LOADING,
                    PetModelLoadState.FAILED,
                    PetModelLoadState.LOADING,
                    PetModelLoadState.READY,
                ),
                observedStates,
            )
            scope.cancel()
        }

    @Test
    fun disposedContainerCancellation_doesNotEnterFailedAndRejectsRetry() =
        runBlocking {
            val observedStates = mutableListOf<PetModelLoadState>()
            val coordinator =
                PetModelLoadCoordinator<FakeHandle>(
                    disposeHandle = { it.disposed = true },
                    onStateChanged = { state, _ -> observedStates.add(state) },
                )

            val gate = CompletableDeferred<FakeHandle>()
            val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

            coordinator.startLoad(
                scope = scope,
                loader = { gate.await() },
                onAttach = { },
            )
            assertEquals(PetModelLoadState.LOADING, coordinator.state)
            assertFalse(coordinator.canRetry())

            coordinator.dispose()

            assertTrue(coordinator.isDisposed)
            assertEquals(PetModelLoadState.IDLE, coordinator.state)
            assertFalse(coordinator.canRetry())
            assertEquals(listOf(PetModelLoadState.LOADING), observedStates)
            scope.cancel()
        }

    @Test
    fun hostScopeCancellation_doesNotEmitFailedOnShuttingDownScope() =
        runBlocking {
            val observedStates = mutableListOf<PetModelLoadState>()
            val coordinator =
                PetModelLoadCoordinator<FakeHandle>(
                    disposeHandle = { it.disposed = true },
                    onStateChanged = { state, _ -> observedStates.add(state) },
                )

            val gate = CompletableDeferred<FakeHandle>()
            val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

            coordinator.startLoad(
                scope = scope,
                loader = { gate.await() },
                onAttach = { },
            )
            scope.cancel()

            assertNotEquals(PetModelLoadState.FAILED, coordinator.state)
            assertEquals(listOf(PetModelLoadState.LOADING), observedStates)
        }

    @Test
    fun nonFiniteOffset3D_isInterceptedBeforeVector3Construction() {
        val badOffsets =
            listOf(
                Offset3D(Float.NaN, 0f, 0f),
                Offset3D(0f, Float.NaN, 0f),
                Offset3D(0f, 0f, Float.NaN),
                Offset3D(Float.POSITIVE_INFINITY, 1f, 2f),
                Offset3D(1f, Float.POSITIVE_INFINITY, 2f),
                Offset3D(1f, 2f, Float.POSITIVE_INFINITY),
                Offset3D(Float.NEGATIVE_INFINITY, 1f, 2f),
                Offset3D(1f, Float.NEGATIVE_INFINITY, 2f),
                Offset3D(1f, 2f, Float.NEGATIVE_INFINITY),
            )

        for (bad in badOffsets) {
            assertNull("Expected null finite check for $bad", toFinitePixelOffsetOrNull(bad))
            val converted =
                convertFinitePixelDeltaToMeters(bad) { _, _, _ ->
                    throw AssertionError("SDK Vector3 converter must not be invoked for non-finite $bad")
                }
            assertNull("Expected null converted output for $bad", converted)
        }

        // Valid finite input invokes converter cleanly
        var invoked = false
        val valid =
            convertFinitePixelDeltaToMeters(Offset3D(10f, -20f, 5f)) { x, y, z ->
                invoked = true
                SpatialVec3(x * 0.001f, -y * 0.001f, z * 0.001f)
            }
        assertTrue(invoked)
        assertNotNull(valid)
        assertEquals(0.01f, valid!!.x, 1e-6f)
        assertEquals(0.02f, valid.y, 1e-6f)
        assertEquals(0.005f, valid.z, 1e-6f)

        // Non-finite converter output is also rejected
        val badOutput =
            convertFinitePixelDeltaToMeters(Offset3D(10f, 10f, 10f)) { _, _, _ ->
                SpatialVec3(Float.NaN, 0f, 0f)
            }
        assertNull(badOutput)
    }

    @Test
    fun volumeBoundsCache_invalidatesWhenDepthOrZPositionChangesIndependently() {
        val tracker = VolumeBoundsCacheTracker()
        val baseWindow =
            VolumeLayoutSnapshot(
                sizePx = IntSize3D(width = 960, height = 720, depth = 960),
                positionInWindowPx = Offset3D(0f, 0f, 0f),
            )
        val baseSpatialView =
            VolumeLayoutSnapshot(
                sizePx = IntSize3D(width = 960, height = 720, depth = 960),
                positionInWindowPx = Offset3D(0f, 0f, 0f),
            )

        assertTrue(tracker.updateLayouts(baseWindow, baseSpatialView))
        val firstKey = tracker.pendingKeyIfDirty()
        assertNotNull(firstKey)
        tracker.markApplied(firstKey!!)
        assertNull(tracker.pendingKeyIfDirty())

        // Changing ONLY window depth (width & height unchanged) must invalidate cache
        val resizedWindowDepth =
            baseWindow.copy(sizePx = IntSize3D(width = 960, height = 720, depth = 640))
        assertTrue(tracker.updateLayouts(resizedWindowDepth, baseSpatialView))
        val secondKey = tracker.pendingKeyIfDirty()
        assertNotNull("Expected cache invalidation when window depth changes", secondKey)
        assertNotEquals(firstKey, secondKey)
        tracker.markApplied(secondKey!!)
        assertNull(tracker.pendingKeyIfDirty())

        // Changing ONLY SpatialView depth (width & height unchanged) must invalidate cache
        val resizedViewDepth =
            baseSpatialView.copy(sizePx = IntSize3D(width = 960, height = 720, depth = 480))
        assertTrue(tracker.updateLayouts(resizedWindowDepth, resizedViewDepth))
        val thirdKey = tracker.pendingKeyIfDirty()
        assertNotNull("Expected cache invalidation when SpatialView depth changes", thirdKey)
        assertNotEquals(secondKey, thirdKey)
        tracker.markApplied(thirdKey!!)

        // Changing ONLY Z offset in window must invalidate cache
        val shiftedViewZ =
            resizedViewDepth.copy(positionInWindowPx = Offset3D(0f, 0f, 36f))
        assertTrue(tracker.updateLayouts(resizedWindowDepth, shiftedViewZ))
        val fourthKey = tracker.pendingKeyIfDirty()
        assertNotNull("Expected cache invalidation when window Z offset changes", fourthKey)
        assertNotEquals(thirdKey, fourthKey)
    }

    @Test
    fun computeSafePetVolumeBoundsFromCorners_intersectsMeasuredWindowZWhenPositiveDepthAvailable() {
        val metrics =
            PetModelMetrics(
                halfWidthMeters = 0.10f,
                heightMeters = 0.245f,
                halfDepthMeters = 0.115f,
            )
        val spatialViewHalfExtent = SpatialVec3(0.45f, 0.35f, 0.45f)

        // Window has narrower measured Z [-0.24, +0.26] than SpatialView [-0.45, +0.45]
        val withWindowDepth =
            computeSafePetVolumeBoundsFromCorners(
                spatialViewHalfExtent = spatialViewHalfExtent,
                windowBackTopLeftMeters = SpatialVec3(-0.45f, 0.35f, -0.24f),
                windowFrontBottomRightMeters = SpatialVec3(0.45f, -0.35f, 0.26f),
                hasMeasuredWindowDepth = true,
                petMetrics = metrics,
            )
        assertNotNull(withWindowDepth)

        // When window depth is unavailable (0 in 2D Compose layout), Z safely uses SpatialView extent [-0.45, +0.45]
        val withoutWindowDepth =
            computeSafePetVolumeBoundsFromCorners(
                spatialViewHalfExtent = spatialViewHalfExtent,
                windowBackTopLeftMeters = SpatialVec3(-0.45f, 0.35f, 0f),
                windowFrontBottomRightMeters = SpatialVec3(0.45f, -0.35f, 0f),
                hasMeasuredWindowDepth = false,
                petMetrics = metrics,
            )
        assertNotNull(withoutWindowDepth)
        assertTrue(
            "Measured narrower window depth must tighten Z bounds compared to full SpatialView depth",
            withWindowDepth!!.halfSpanZ < withoutWindowDepth!!.halfSpanZ,
        )
    }

    @Test
    fun updateViewerYawDirectionDegrees_updatesControllerAndIgnoresNonFiniteAngles() {
        val locomotion = com.sprixel.spatialpet.pet.locomotion.PetLocomotionController()
        val sceneController = PetSceneController(locomotionController = locomotion)

        sceneController.updateViewerYawDirectionDegrees(90f)
        repeat(80) { locomotion.step(0.04f) }
        assertEquals(90f, locomotion.currentYawDegrees, 2.2f)

        // Non-finite yaw angles must be ignored safely
        val stableYaw = locomotion.currentYawDegrees
        sceneController.updateViewerYawDirectionDegrees(Float.NaN)
        sceneController.updateViewerYawDirectionDegrees(Float.POSITIVE_INFINITY)
        assertEquals(stableYaw, locomotion.step(0.03f).rootYawDegrees, 1e-5f)

        // Clearing viewer pose defaults smoothly back to 0 deg (+Z)
        sceneController.clearViewerPose()
        repeat(80) { locomotion.step(0.04f) }
        assertEquals(0f, kotlin.math.abs(locomotion.currentYawDegrees), 2.2f)
    }

    @Test
    fun cancelledBeforeAttachAfterLoaderReturns_disposesHandleWithoutAttaching() =
        runBlocking {
            val observedStates = mutableListOf<PetModelLoadState>()
            val attached = mutableListOf<FakeHandle>()
            val coordinator =
                PetModelLoadCoordinator<FakeHandle>(
                    disposeHandle = { it.disposed = true },
                    onStateChanged = { state, _ -> observedStates.add(state) },
                )

            val loaderStarted = CompletableDeferred<Unit>()
            val allowLoaderReturn = CompletableDeferred<Unit>()
            val createdHandle = FakeHandle("whale_late_return")
            val hostJob = Job()
            val scope = CoroutineScope(hostJob + Dispatchers.Unconfined)

            coordinator.startLoad(
                scope = scope,
                loader = {
                    withContext(NonCancellable) {
                        loaderStarted.complete(Unit)
                        allowLoaderReturn.await()
                        createdHandle
                    }
                },
                onAttach = { attached.add(it) },
            )

            withTimeout(5_000L) {
                loaderStarted.await()
                coordinator.dispose()
                allowLoaderReturn.complete(Unit)
            }

            assertTrue("Handle returned after cancellation must be disposed", createdHandle.disposed)
            assertTrue("Cancelled load must never attach handle", attached.isEmpty())
            assertTrue(coordinator.isDisposed)
            assertEquals(PetModelLoadState.IDLE, coordinator.state)
            assertEquals(listOf(PetModelLoadState.LOADING), observedStates)
            scope.cancel()
        }
}
