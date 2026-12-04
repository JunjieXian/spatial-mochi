package com.sprixel.spatialpet.pet.ecs

import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.sprixel.spatialpet.pet.state.PetState

/**
 * Resolved local visual transform for `visualRootEntity` relative to the bottom-center floor pivot.
 */
internal data class VisualRootPose(
    val yawDegrees: Float,
    val scaleX: Float,
    val scaleY: Float,
    val scaleZ: Float,
)

/**
 * Reconciles procedural locomotion breathing/sway with an active GLB skeletal `idle` animation.
 *
 * - For procedural whitebox models (`usesSkeletalIdleAnimation == false`), applies the full
 *   procedural breathing scale and sway.
 * - For rigged GLB models with an active skeletal `idle` loop (`usesSkeletalIdleAnimation == true`),
 *   suppresses redundant procedural IDLE breathing/sway to prevent double jitter and foot sliding,
 *   while preserving subtle HELD lift stretch and damped WANDER waddle.
 */
internal fun resolveVisualRootPose(
    state: PetState,
    visualYawDegrees: Float,
    visualScaleX: Float,
    visualScaleY: Float,
    visualScaleZ: Float,
    usesSkeletalIdleAnimation: Boolean,
): VisualRootPose {
    if (!usesSkeletalIdleAnimation) {
        return VisualRootPose(
            yawDegrees = visualYawDegrees,
            scaleX = visualScaleX,
            scaleY = visualScaleY,
            scaleZ = visualScaleZ,
        )
    }
    return when (state) {
        PetState.HELD ->
            VisualRootPose(
                yawDegrees = 0f,
                scaleX = visualScaleX,
                scaleY = visualScaleY,
                scaleZ = visualScaleZ,
            )

        PetState.WANDER ->
            VisualRootPose(
                yawDegrees = visualYawDegrees * 0.5f,
                scaleX = 1f,
                scaleY = 1f,
                scaleZ = 1f,
            )

        else ->
            VisualRootPose(
                yawDegrees = 0f,
                scaleX = 1f,
                scaleY = 1f,
                scaleZ = 1f,
            )
    }
}

/**
 * Per-frame ECS System executing on @MainThread inside PICO Spatial SDK's scene loop.
 *
 * Applies gravity, XZ motion, and smooth IDLE viewer-facing yaw to the root pivot, then animates
 * its visual child about that same bottom-center pivot without routing frame ticks through Compose.
 */
class PetBehaviorSystem : System() {
    private val petQueryCondition =
        EntityQueryCondition.hasComponent(PetAgentComponent::class.java)

    @MainThread
    override fun update(context: SceneUpdateContext) {
        val dt = context.deltaTime
        val petEntities = context.scene.queryEntity(petQueryCondition)
        for (entity in petEntities) {
            val agent = entity.components[PetAgentComponent::class.java] ?: continue
            val controller = agent.controller ?: continue
            val modelHandle = agent.modelHandle ?: continue

            val frame = controller.step(dt)
            val visualPose =
                resolveVisualRootPose(
                    state = frame.snapshot.state,
                    visualYawDegrees = frame.visualYawDegrees,
                    visualScaleX = frame.visualScaleX,
                    visualScaleY = frame.visualScaleY,
                    visualScaleZ = frame.visualScaleZ,
                    usesSkeletalIdleAnimation = modelHandle.usesSkeletalIdleAnimation,
                )

            entity.components[TransformComponent::class.java]?.apply {
                position =
                    Vector3(
                        frame.rootPosition.x,
                        frame.rootPosition.y,
                        frame.rootPosition.z,
                    )
                eulerAngles = EulerAngles(0f, frame.rootYawDegrees, 0f)
            }

            modelHandle.visualRootEntity.components[TransformComponent::class.java]?.apply {
                eulerAngles = EulerAngles(0f, visualPose.yawDegrees, 0f)
                scaleVector = Vector3(visualPose.scaleX, visualPose.scaleY, visualPose.scaleZ)
            }

            modelHandle.applyState(frame.snapshot.state)
            agent.publishSnapshotIfChanged(frame.snapshot)
        }
    }
}
