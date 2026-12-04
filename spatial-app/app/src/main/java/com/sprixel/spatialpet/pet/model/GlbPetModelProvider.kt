package com.sprixel.spatialpet.pet.model

import android.util.Log
import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Raw axis-aligned bounding box of an unscaled loaded GLB model in its own local space.
 */
data class GlbRawBounds(
    val min: SpatialVec3,
    val max: SpatialVec3,
) {
    val width: Float get() = max.x - min.x
    val height: Float get() = max.y - min.y
    val depth: Float get() = max.z - min.z

    fun isValid(): Boolean =
        min.isFinite() &&
            max.isFinite() &&
            height > MIN_VALID_HEIGHT_METERS &&
            width >= 0f &&
            depth >= 0f

    companion object {
        private const val MIN_VALID_HEIGHT_METERS = 1e-4f
    }
}

/**
 * Computed normalization transform and interaction collider metrics for a GLB pet model.
 *
 * [localOffsetFromFloor] is expressed in `visualRoot` space (whose origin sits on the floor at y = 0)
 * so the normalized mesh rests flush on y = 0 and is horizontally centered on X/Z.
 */
data class GlbModelNormalization(
    val uniformScale: Float,
    val localOffsetFromFloor: SpatialVec3,
    val yawOffsetDegrees: Float,
    val metrics: PetModelMetrics,
)

/**
 * Selects [runtimeBounds] when valid, falling back to verified [fallbackBounds] if the engine
 * reports empty or degenerate visual bounds prior to first-frame skinning evaluation.
 */
internal fun resolveEffectiveRawBounds(
    runtimeBounds: GlbRawBounds?,
    fallbackBounds: GlbRawBounds,
): GlbRawBounds {
    if (runtimeBounds != null && runtimeBounds.isValid()) {
        return runtimeBounds
    }
    require(fallbackBounds.isValid()) { "Fallback GLB bounds must be finite with positive height." }
    return fallbackBounds
}

/**
 * Computes uniform scaling, floor-anchored offset, and interaction metrics from raw GLB bounds.
 *
 * After applying `scale = uniformScale`, `eulerY = yawOffsetDegrees`, and
 * `position = localOffsetFromFloor` in `visualRoot` space:
 * - the lowest vertex sits at `y = 0f` (flush on the Volumetric floor),
 * - the highest vertex sits at `y = targetHeightMeters` (~0.10 m),
 * - the bounding box horizontal center sits at `(x = 0, z = 0)`.
 */
internal fun computeGlbNormalization(
    rawBounds: GlbRawBounds,
    targetHeightMeters: Float = GlbPetModelProvider.DEFAULT_TARGET_HEIGHT_METERS,
    yawOffsetDegrees: Float = GlbPetModelProvider.DEFAULT_YAW_OFFSET_DEGREES,
    colliderPaddingMeters: Float = GlbPetModelProvider.DEFAULT_COLLIDER_PADDING_METERS,
): GlbModelNormalization {
    require(rawBounds.isValid()) { "rawBounds must be finite with positive height: $rawBounds" }
    require(targetHeightMeters.isFinite() && targetHeightMeters > 0f) {
        "targetHeightMeters must be positive and finite: $targetHeightMeters"
    }
    require(yawOffsetDegrees.isFinite()) { "yawOffsetDegrees must be finite: $yawOffsetDegrees" }
    require(colliderPaddingMeters.isFinite() && colliderPaddingMeters >= 0f) {
        "colliderPaddingMeters must be non-negative and finite: $colliderPaddingMeters"
    }

    val uniformScale = targetHeightMeters / rawBounds.height
    val rawCenterX = (rawBounds.min.x + rawBounds.max.x) * 0.5f
    val rawMinY = rawBounds.min.y
    val rawCenterZ = (rawBounds.min.z + rawBounds.max.z) * 0.5f

    val yawRad = Math.toRadians(yawOffsetDegrees.toDouble())
    val cosYaw = cos(yawRad).toFloat()
    val sinYaw = sin(yawRad).toFloat()

    // Rotate scaled raw center around +Y (right-handed: x' = x*cos + z*sin, z' = -x*sin + z*cos)
    // and negate so the rotated bounding-box bottom-center lands at (0, 0, 0).
    val scaledCenterX = rawCenterX * uniformScale
    val scaledCenterZ = rawCenterZ * uniformScale
    val rotatedCenterX = scaledCenterX * cosYaw + scaledCenterZ * sinYaw
    val rotatedCenterZ = -scaledCenterX * sinYaw + scaledCenterZ * cosYaw

    val localOffsetFromFloor =
        SpatialVec3(
            x = -rotatedCenterX,
            y = -rawMinY * uniformScale,
            z = -rotatedCenterZ,
        )

    val scaledWidth = rawBounds.width * uniformScale
    val scaledDepth = rawBounds.depth * uniformScale
    val rotatedWidth = abs(scaledWidth * cosYaw) + abs(scaledDepth * sinYaw)
    val rotatedDepth = abs(scaledWidth * sinYaw) + abs(scaledDepth * cosYaw)

    val halfWidth = max(rotatedWidth * 0.5f, targetHeightMeters * 0.25f) + colliderPaddingMeters
    val halfDepth = max(rotatedDepth * 0.5f, targetHeightMeters * 0.25f) + colliderPaddingMeters

    return GlbModelNormalization(
        uniformScale = uniformScale,
        localOffsetFromFloor = localOffsetFromFloor,
        yawOffsetDegrees = yawOffsetDegrees,
        metrics =
            PetModelMetrics(
                halfWidthMeters = halfWidth,
                heightMeters = targetHeightMeters,
                halfDepthMeters = halfDepth,
            ),
    )
}

/**
 * Selects the preferred animation clip index by name:
 * 1. Exact case-insensitive match (trimmed) to [preferredName] (e.g., `"Idle"` for `"idle"`).
 * 2. Case-insensitive substring match containing [preferredName] (e.g., `"Armature|Idle_01"`).
 * 3. Fallback to index `0` if any animation exists; `null` if [animationNames] is empty.
 */
internal fun selectPreferredAnimationIndex(
    animationNames: List<String>,
    preferredName: String = GlbPetModelProvider.DEFAULT_PREFERRED_ANIMATION,
): Int? {
    if (animationNames.isEmpty()) return null
    val normalizedTarget = preferredName.trim()
    if (normalizedTarget.isNotEmpty()) {
        val exactIndex =
            animationNames.indexOfFirst { it.trim().equals(normalizedTarget, ignoreCase = true) }
        if (exactIndex >= 0) return exactIndex

        val containsIndex =
            animationNames.indexOfFirst { it.contains(normalizedTarget, ignoreCase = true) }
        if (containsIndex >= 0) return containsIndex
    }
    return 0
}

/**
 * Wraps an animation playback controller in a defensive [Closeable] that stops and closes it only
 * while valid, ensuring stop failures never prevent `close()`.
 */
internal fun createAnimationControllerCloseable(
    isValid: () -> Boolean,
    stop: () -> Unit,
    close: () -> Unit,
): Closeable =
    Closeable {
        if (!isValid()) return@Closeable
        val stopResult = runCatching(stop)
        val closeResult = runCatching(close)
        val primaryFailure = stopResult.exceptionOrNull() ?: closeResult.exceptionOrNull()
        if (stopResult.isFailure && closeResult.isFailure) {
            stopResult.exceptionOrNull()!!.addSuppressed(closeResult.exceptionOrNull()!!)
        }
        if (primaryFailure != null) {
            throw primaryFailure
        }
    }

/**
 * Executes an async entity load inside [NonCancellable] so cross-dispatcher resumption cannot
 * drop the returned entity before ownership registration, then immediately checks
 * [currentCoroutineContext].ensureActive() in the caller context to trigger rollback if cancelled.
 */
internal suspend fun <E> loadAndTrackEntitySafely(
    loadEntity: suspend () -> E,
    trackEntity: (E) -> Unit,
): E {
    val loaded =
        withContext(NonCancellable) {
            loadEntity().also(trackEntity)
        }
    currentCoroutineContext().ensureActive()
    return loaded
}

/**
 * Loads a rigged GLB pet avatar asynchronously via PICO Spatial SDK's [Entity.loadSuspend],
 * normalizes its height to ~10 cm with bottom-center floor grounding and `+Z` forward alignment,
 * attaches matching interaction colliders, and loops its embedded `idle` skeletal animation.
 *
 * Guarantees atomic rollback: if any [Throwable] (including coroutine cancellation) occurs at any
 * stage of loading or assembly, all started animation controllers, created entities, and allocated
 * physics/shape resources are independently cleaned up before rethrowing.
 */
class GlbPetModelProvider(
    private val assetUri: String = DEFAULT_ASSET_URI,
    private val targetHeightMeters: Float = DEFAULT_TARGET_HEIGHT_METERS,
    private val yawOffsetDegrees: Float = DEFAULT_YAW_OFFSET_DEGREES,
    private val preferredAnimationName: String = DEFAULT_PREFERRED_ANIMATION,
    private val fallbackRawBounds: GlbRawBounds = DEEPSEEK_FALLBACK_RAW_BOUNDS,
    private val colliderPaddingMeters: Float = DEFAULT_COLLIDER_PADDING_METERS,
) : PetModelProvider {
    override val providerId: String = "glb_deepseek_pet_v2"

    @MainThread
    override suspend fun createPetModel(): PetModelHandle {
        val preDestroyRegistry = CloseableResourceRegistry()
        val postDestroyRegistry = CloseableResourceRegistry()
        val createdEntities = mutableListOf<Entity>()

        fun createTrackedEntity(name: String): Entity =
            Entity().also { entity ->
                createdEntities.add(entity)
                entity.setName(name)
            }

        try {
            val loadedModel =
                loadAndTrackEntitySafely(
                    loadEntity = { Entity.loadSuspend(assetUri) },
                    trackEntity = { createdEntities.add(it) },
                )

            val runtimeBounds = measureRuntimeVisualBounds(loadedModel)
            val effectiveBounds = resolveEffectiveRawBounds(runtimeBounds, fallbackRawBounds)
            val normalization =
                computeGlbNormalization(
                    rawBounds = effectiveBounds,
                    targetHeightMeters = targetHeightMeters,
                    yawOffsetDegrees = yawOffsetDegrees,
                    colliderPaddingMeters = colliderPaddingMeters,
                )
            val metrics = normalization.metrics
            val centerY = metrics.heightMeters * 0.5f

            Log.i(
                TAG,
                "Loaded GLB '$assetUri' (boundsSource=${if (runtimeBounds != null && runtimeBounds.isValid()) "runtime" else "fallback"}, " +
                    "rawH=%.4fm, scale=%.4f, offset=(%.4f, %.4f, %.4f), metrics=(hw=%.4f, h=%.4f, hd=%.4f))"
                        .format(
                            effectiveBounds.height,
                            normalization.uniformScale,
                            normalization.localOffsetFromFloor.x,
                            normalization.localOffsetFromFloor.y,
                            normalization.localOffsetFromFloor.z,
                            metrics.halfWidthMeters,
                            metrics.heightMeters,
                            metrics.halfDepthMeters,
                        ),
            )

            val root = createTrackedEntity("pet_root")
            val visualRoot = createTrackedEntity("pet_visual_root")
            val hitRoot = createTrackedEntity("pet_hit_body")

            val colliderShape =
                postDestroyRegistry.track(
                    ShapeResource.createBox(
                        Vector3(
                            metrics.halfWidthMeters * 2f,
                            metrics.heightMeters,
                            metrics.halfDepthMeters * 2f,
                        ),
                    ),
                )
            val physicsMaterial = postDestroyRegistry.track(PhysicsMaterialResource())

            hitRoot.apply {
                components[TransformComponent::class.java]?.setPosition(Vector3(0f, centerY, 0f))
                components.set(
                    CollisionComponent(
                        collisionShape = listOf(colliderShape),
                        physicsMaterial = physicsMaterial,
                    ),
                )
                components.set(InteractableComponent())
                components.set(HoverEffectComponent())
            }

            loadedModel.components[TransformComponent::class.java]?.apply {
                setPosition(
                    Vector3(
                        normalization.localOffsetFromFloor.x,
                        normalization.localOffsetFromFloor.y - centerY,
                        normalization.localOffsetFromFloor.z,
                    ),
                )
                setEulerAngles(EulerAngles(0f, normalization.yawOffsetDegrees, 0f))
                setScaleVector(
                    Vector3(
                        normalization.uniformScale,
                        normalization.uniformScale,
                        normalization.uniformScale,
                    ),
                )
            }

            root.addChild(visualRoot)
            visualRoot.addChild(hitRoot)
            hitRoot.addChild(loadedModel)

            // Start embedded skeletal idle animation loop on @MainThread.
            // Per PICO Spatial SDK 6.3.4, skeletal AnimationResources from getAnimationResources()
            // loop continuously by default without calling repeat(n).
            val hasSkeletalIdleAnimation =
                startLoopingIdleAnimations(
                    loadedModel = loadedModel,
                    preferredName = preferredAnimationName,
                    controllerRegistry = preDestroyRegistry,
                )

            return PetModelHandle(
                providerId = providerId,
                rootEntity = root,
                visualRootEntity = visualRoot,
                hitRootEntity = hitRoot,
                metrics = metrics,
                usesSkeletalIdleAnimation = hasSkeletalIdleAnimation,
                preDestroyResources = preDestroyRegistry.allResources(),
                ownedResources = postDestroyRegistry.allResources(),
            )
        } catch (t: Throwable) {
            preDestroyRegistry.closeAll()
            createdEntities.asReversed().forEach { entity ->
                runCatching { entity.destroy(true) }
            }
            postDestroyRegistry.closeAll()
            throw t
        }
    }

    @MainThread
    private fun measureRuntimeVisualBounds(loadedModel: Entity): GlbRawBounds? =
        runCatching {
            val box = loadedModel.getVisualBounds(loadedModel, true, false)
            if (box.isEmpty()) {
                null
            } else {
                val min = box.min
                val max = box.max
                GlbRawBounds(
                    min = SpatialVec3(min.x, min.y, min.z),
                    max = SpatialVec3(max.x, max.y, max.z),
                )
            }
        }.getOrElse { error ->
            Log.w(TAG, "Unable to read runtime visual bounds for '$assetUri'; using verified fallback bounds", error)
            null
        }

    @MainThread
    private fun startLoopingIdleAnimations(
        loadedModel: Entity,
        preferredName: String,
        controllerRegistry: CloseableResourceRegistry,
    ): Boolean {
        val skinnedEntities = loadedModel.findSkinnedMeshEntity(true)
        val targets = if (skinnedEntities.isNotEmpty()) skinnedEntities.toList() else listOf(loadedModel)
        var startedCount = 0

        for (target in targets) {
            val animations = target.getAnimationResources()
            val selectedIndex = selectPreferredAnimationIndex(animations.map { it.getName() }, preferredName)
            if (selectedIndex == null) {
                continue
            }
            val selectedClip = animations[selectedIndex]
            val controller = target.playAnimation(selectedClip)
            controllerRegistry.track(
                createAnimationControllerCloseable(
                    isValid = { controller.valid },
                    stop = { controller.stop() },
                    close = { controller.close() },
                ),
            )
            startedCount++
            Log.i(
                TAG,
                "Started looping skeletal animation '${selectedClip.getName()}' (index=$selectedIndex/${animations.size}, " +
                    "duration=%.3fs, playing=${controller.isPlaying()}, valid=${controller.valid}) on entity '${target.getName()}'"
                        .format(controller.getDuration()),
            )
        }

        if (startedCount == 0) {
            Log.w(TAG, "No playable animation resources found in '$assetUri'")
        }
        return startedCount > 0
    }

    companion object {
        private const val TAG = "SpatialPetGlbModel"
        const val DEFAULT_ASSET_URI = "asset://models/deepseek_pet_toon.glb"
        const val FALLBACK_UNLIT_ASSET_URI = "asset://models/deepseek_pet_unlit.glb"
        const val DEFAULT_TARGET_HEIGHT_METERS = 0.10f
        const val DEFAULT_YAW_OFFSET_DEGREES = 0f
        const val DEFAULT_PREFERRED_ANIMATION = "idle"
        const val DEFAULT_COLLIDER_PADDING_METERS = 0.006f

        /**
         * Verified source POSITION bounds of `models/deepseek_pet_toon.glb` (including inverted-hull outline):
         * X=[-0.3930, +0.3930], Y=[-0.0052, +1.0031], Z=[-0.5065, +0.2095], front facing +Z.
         */
        val DEEPSEEK_FALLBACK_RAW_BOUNDS =
            GlbRawBounds(
                min = SpatialVec3(x = -0.39296335f, y = -0.005183406f, z = -0.5064518f),
                max = SpatialVec3(x = 0.39296347f, y = 1.0030522f, z = 0.20949534f),
            )
    }
}
