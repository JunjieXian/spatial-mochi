package com.sprixel.spatialpet.pet.model

import com.sprixel.spatialpet.pet.ecs.resolveVisualRootPose
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.state.PetState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable

class GlbPetModelProviderTest {
    @Test
    fun defaultAndFallbackAssetUris_pointToToonAndPureUnlitGlbs() {
        assertEquals("asset://models/deepseek_pet_toon.glb", GlbPetModelProvider.DEFAULT_ASSET_URI)
        assertEquals("asset://models/deepseek_pet_unlit.glb", GlbPetModelProvider.FALLBACK_UNLIT_ASSET_URI)
    }

    @Test
    fun deepseekGlbNormalization_scalesToTenCentimetersAndGroundsBottomAtZero() {
        val raw = GlbPetModelProvider.DEEPSEEK_FALLBACK_RAW_BOUNDS
        val norm = computeGlbNormalization(rawBounds = raw, targetHeightMeters = 0.10f)

        // Height after scaling must equal 0.10 m, lifting negative outline min.y flush to y = 0
        assertTrue("Outline hull extends slightly below 0 in raw space", raw.min.y < 0f)
        assertTrue("Floor offset must lift negative raw min.y to y = 0", norm.localOffsetFromFloor.y > 0f)
        val scaledBottomY = raw.min.y * norm.uniformScale + norm.localOffsetFromFloor.y
        val scaledTopY = raw.max.y * norm.uniformScale + norm.localOffsetFromFloor.y
        assertEquals(0f, scaledBottomY, 1e-6f)
        assertEquals(0.10f, scaledTopY, 1e-6f)
        assertEquals(0.10f, norm.metrics.heightMeters, 1e-6f)

        // Horizontal X and Z bounding-box centers must align to (0, 0)
        val scaledCenterX = ((raw.min.x + raw.max.x) * 0.5f) * norm.uniformScale + norm.localOffsetFromFloor.x
        val scaledCenterZ = ((raw.min.z + raw.max.z) * 0.5f) * norm.uniformScale + norm.localOffsetFromFloor.z
        assertEquals(0f, scaledCenterX, 1e-6f)
        assertEquals(0f, scaledCenterZ, 1e-6f)

        // Collider half extents must enclose the scaled mesh plus padding
        val expectedHalfW = raw.width * norm.uniformScale * 0.5f + GlbPetModelProvider.DEFAULT_COLLIDER_PADDING_METERS
        val expectedHalfD = raw.depth * norm.uniformScale * 0.5f + GlbPetModelProvider.DEFAULT_COLLIDER_PADDING_METERS
        assertEquals(expectedHalfW, norm.metrics.halfWidthMeters, 1e-6f)
        assertEquals(expectedHalfD, norm.metrics.halfDepthMeters, 1e-6f)
    }

    @Test
    fun normalization_handlesNonZeroRawFloorAndYawOffset() {
        val raw =
            GlbRawBounds(
                min = SpatialVec3(x = -0.2f, y = -0.5f, z = -0.8f),
                max = SpatialVec3(x = 0.6f, y = 1.5f, z = 0.2f),
            )
        // Raw height = 2.0, target = 0.10 -> scale = 0.05
        // Raw center = (0.2, -, -0.3) -> scaled center = (0.01, -, -0.015)
        val norm180 =
            computeGlbNormalization(
                rawBounds = raw,
                targetHeightMeters = 0.10f,
                yawOffsetDegrees = 180f,
                colliderPaddingMeters = 0f,
            )

        assertEquals(0.05f, norm180.uniformScale, 1e-6f)
        // Floor offset lifts raw.min.y (-0.5 * 0.05 = -0.025) up by +0.025 to land at y = 0
        assertEquals(0.025f, norm180.localOffsetFromFloor.y, 1e-6f)
        assertEquals(0f, raw.min.y * norm180.uniformScale + norm180.localOffsetFromFloor.y, 1e-6f)
        // 180 deg yaw flips X and Z signs of the rotated center before negating
        assertEquals(0.01f, norm180.localOffsetFromFloor.x, 1e-5f)
        assertEquals(-0.015f, norm180.localOffsetFromFloor.z, 1e-5f)

        // 90 deg yaw swaps width (0.8 * 0.05 = 0.04) and depth (1.0 * 0.05 = 0.05)
        val norm90 =
            computeGlbNormalization(
                rawBounds = raw,
                targetHeightMeters = 0.10f,
                yawOffsetDegrees = 90f,
                colliderPaddingMeters = 0f,
            )
        assertEquals(0.025f, norm90.metrics.halfWidthMeters, 1e-5f)
        assertEquals(0.025f, norm90.metrics.halfDepthMeters, 1e-5f) // clamped to min targetHeight*0.25
    }

    @Test
    fun resolveEffectiveRawBounds_fallsBackWhenRuntimeBoundsAreNullOrDegenerate() {
        val fallback = GlbPetModelProvider.DEEPSEEK_FALLBACK_RAW_BOUNDS
        assertEquals(fallback, resolveEffectiveRawBounds(null, fallback))
        assertEquals(
            fallback,
            resolveEffectiveRawBounds(
                GlbRawBounds(SpatialVec3.ZERO, SpatialVec3.ZERO),
                fallback,
            ),
        )
        assertEquals(
            fallback,
            resolveEffectiveRawBounds(
                GlbRawBounds(SpatialVec3(0f, Float.NaN, 0f), SpatialVec3(1f, 1f, 1f)),
                fallback,
            ),
        )

        val validRuntime = GlbRawBounds(SpatialVec3(-0.3f, 0.01f, -0.4f), SpatialVec3(0.3f, 1.01f, 0.3f))
        assertEquals(validRuntime, resolveEffectiveRawBounds(validRuntime, fallback))
    }

    @Test
    fun selectPreferredAnimationIndex_prioritizesExactThenContainsThenFirst() {
        // Exact case-insensitive match wins even if a contains-match appears earlier
        assertEquals(
            1,
            selectPreferredAnimationIndex(listOf("Armature|Idle_Alt", "Idle", "Walk"), "idle"),
        )
        // Substring match wins when no exact match exists
        assertEquals(
            1,
            selectPreferredAnimationIndex(listOf("Walk", "DeepSeek_Idle_Loop", "Run"), "idle"),
        )
        // Fallback to first clip when preferred name is absent
        assertEquals(
            0,
            selectPreferredAnimationIndex(listOf("Breathing", "Wave"), "idle"),
        )
        // Empty list returns null
        assertNull(selectPreferredAnimationIndex(emptyList(), "idle"))
    }

    @Test
    fun animationControllerCloseable_skipsInvalidAndAlwaysClosesAfterStopFailure() {
        var stopCalls = 0
        var closeCalls = 0

        val invalidHandle =
            createAnimationControllerCloseable(
                isValid = { false },
                stop = { stopCalls++ },
                close = { closeCalls++ },
            )
        invalidHandle.close()
        assertEquals(0, stopCalls)
        assertEquals(0, closeCalls)

        val failingStopHandle =
            createAnimationControllerCloseable(
                isValid = { true },
                stop = {
                    stopCalls++
                    throw IllegalStateException("stop failed")
                },
                close = { closeCalls++ },
            )
        try {
            failingStopHandle.close()
            fail("Expected stop failure to propagate")
        } catch (expected: IllegalStateException) {
            assertEquals("stop failed", expected.message)
        }
        assertEquals(1, stopCalls)
        assertEquals(1, closeCalls)
    }

    @Test
    fun disposeOwnedResourcesSafely_runsPreDestroyThenRootThenPostResourcesEvenOnFailures() {
        val order = mutableListOf<String>()
        val pre =
            Closeable {
                order.add("pre")
                throw IllegalStateException("pre failed")
            }
        val post =
            Closeable {
                order.add("post")
            }

        val failure =
            disposeOwnedResourcesSafely(
                destroyRoot = {
                    order.add("destroyRoot")
                    throw RuntimeException("destroy failed")
                },
                resources = listOf(post),
                preDestroyResources = listOf(pre),
            )

        assertEquals(listOf("pre", "destroyRoot", "post"), order)
        assertNotNull(failure)
        assertEquals("pre failed", failure!!.message)
        assertEquals(1, failure.suppressed.size)
        assertEquals("destroy failed", failure.suppressed[0].message)
    }

    @Test
    fun resolveVisualRootPose_suppressesProceduralIdleMotionWhenSkeletalIdleIsActive() {
        val whiteBoxPose =
            resolveVisualRootPose(
                state = PetState.IDLE,
                visualYawDegrees = 4.5f,
                visualScaleX = 0.99f,
                visualScaleY = 1.02f,
                visualScaleZ = 0.99f,
                usesSkeletalIdleAnimation = false,
            )
        assertEquals(4.5f, whiteBoxPose.yawDegrees, 1e-6f)
        assertEquals(1.02f, whiteBoxPose.scaleY, 1e-6f)

        val glbIdlePose =
            resolveVisualRootPose(
                state = PetState.IDLE,
                visualYawDegrees = 4.5f,
                visualScaleX = 0.99f,
                visualScaleY = 1.02f,
                visualScaleZ = 0.99f,
                usesSkeletalIdleAnimation = true,
            )
        assertEquals(0f, glbIdlePose.yawDegrees, 1e-6f)
        assertEquals(1f, glbIdlePose.scaleX, 1e-6f)
        assertEquals(1f, glbIdlePose.scaleY, 1e-6f)
        assertEquals(1f, glbIdlePose.scaleZ, 1e-6f)

        val glbHeldPose =
            resolveVisualRootPose(
                state = PetState.HELD,
                visualYawDegrees = 2f,
                visualScaleX = 0.96f,
                visualScaleY = 1.05f,
                visualScaleZ = 0.96f,
                usesSkeletalIdleAnimation = true,
            )
        assertEquals(0f, glbHeldPose.yawDegrees, 1e-6f)
        assertEquals(1.05f, glbHeldPose.scaleY, 1e-6f)

        val glbWanderPose =
            resolveVisualRootPose(
                state = PetState.WANDER,
                visualYawDegrees = 6f,
                visualScaleX = 0.99f,
                visualScaleY = 1.02f,
                visualScaleZ = 0.99f,
                usesSkeletalIdleAnimation = true,
            )
        assertEquals(3f, glbWanderPose.yawDegrees, 1e-6f)
        assertTrue(glbWanderPose.scaleY == 1f)
    }

    @Test
    fun loadAndTrackEntitySafely_tracksAndRollsBackEntityWhenCancelledAcrossDispatcherHandoff() =
        runBlocking {
            class FakeEntity {
                var destroyed: Boolean = false
            }

            val loadStarted = CompletableDeferred<Unit>()
            val allowNativeReturn = CompletableDeferred<Unit>()
            val trackedEntities = mutableListOf<FakeEntity>()
            var caughtCancellation: CancellationException? = null

            val job =
                launch(Dispatchers.Default) {
                    try {
                        loadAndTrackEntitySafely(
                            loadEntity = {
                                withContext(Dispatchers.IO) {
                                    loadStarted.complete(Unit)
                                    allowNativeReturn.await()
                                    FakeEntity()
                                }
                            },
                            trackEntity = { trackedEntities.add(it) },
                        )
                    } catch (cancelled: CancellationException) {
                        caughtCancellation = cancelled
                        trackedEntities.asReversed().forEach { it.destroyed = true }
                        throw cancelled
                    }
                }

            withTimeout(5_000L) {
                loadStarted.await()
                job.cancel()
                allowNativeReturn.complete(Unit)
                job.join()
            }

            assertTrue(job.isCancelled)
            assertNotNull("Outer CancellationException must propagate", caughtCancellation)
            assertEquals("Loaded entity must be registered before cancellation throw", 1, trackedEntities.size)
            assertTrue("Tracked entity must be explicitly destroyed on rollback", trackedEntities.single().destroyed)
        }
}
