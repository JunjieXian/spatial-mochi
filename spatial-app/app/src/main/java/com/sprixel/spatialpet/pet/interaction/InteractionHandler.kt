package com.sprixel.spatialpet.pet.interaction

import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.components.InteractionComponent
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import java.io.Closeable

interface InteractionListener {
    fun onTouch(entity: Entity, rapidTapCount: Int) {}
    fun onGrabStart(entity: Entity) {}
    fun onGrabMove(entity: Entity, deltaMeters: SpatialVec3) {}
    fun onGrabEnd(entity: Entity) {}
}

/** Routes one tap recognizer and one drag recognizer from separate pointerInput blocks. */
@MainThread
class InteractionHandler(private val listener: InteractionListener) {
    private val targets = mutableMapOf<Entity, InteractionController>()

    /**
     * Registers the hit entity itself. Its InteractionComponent controls app callbacks.
     * Existing SDK hit components are reused. Close the returned handle before destroying the entity.
     */
    fun attachInteractable(
        entity: Entity,
        boxHalfExtents: SpatialVec3,
        boxCenterMeters: SpatialVec3 = SpatialVec3.ZERO,
    ): InteractionTargetHandle {
        check(entity !in targets) { "Entity is already attached to this handler" }
        val components = entity.components
        check(components[InteractionComponent::class.java] != null) { "Entity has no InteractionComponent" }

        val controller = InteractionController()
        val cleanup = mutableListOf<() -> Unit>()
        val handle = InteractionTargetHandle {
            targets.remove(entity)
            for (release in cleanup.asReversed()) runCatching(release)
            if (controller.handleGrabEnd()) runCatching { listener.onGrabEnd(entity) }
        }
        targets[entity] = controller
        try {
            installMissingHitBox(components[CollisionComponent::class.java]) {
                val (x, y, z) = boxHalfExtents
                val size = SpatialVec3(x * 2f, y * 2f, z * 2f)
                require(size.isFinite() && size.x > 0f && size.y > 0f && size.z > 0f) {
                    "Box extents must be finite and positive"
                }
                require(boxCenterMeters.isFinite()) { "Box center must be finite" }
                val shape = ShapeResource.createBox(Vector3(size.x, size.y, size.z))
                cleanup.add { shape.close() }
                val collider = if (boxCenterMeters == SpatialVec3.ZERO) {
                    shape
                } else {
                    val (cx, cy, cz) = boxCenterMeters
                    shape.offsetByTranslation(Vector3(cx, cy, cz)).also { offsetShape ->
                        if (offsetShape !== shape) cleanup.add { offsetShape.close() }
                    }
                }
                val material = PhysicsMaterialResource()
                cleanup.add { material.close() }
                cleanup.add { components.remove(CollisionComponent::class.java) }
                components.set(CollisionComponent(listOf(collider), material))
                Log.i(
                    "SpatialPetInteraction",
                    "${entity.getName()} 在 Editor 中未配置 CollisionComponent，已为动态加载模型补充最小交互命中盒。" +
                        "如在 Editor 中为该实体挂载 CollisionComponent，将自动优先复用。",
                )
            }
            if (components[InteractableComponent::class.java] == null) {
                cleanup.add { components.remove(InteractableComponent::class.java) }
                components.set(InteractableComponent())
            }
            if (components[HoverEffectComponent::class.java] == null) {
                cleanup.add { components.remove(HoverEffectComponent::class.java) }
                components.set(HoverEffectComponent())
            }
        } catch (failure: Throwable) {
            handle.close()
            throw failure
        }
        return handle
    }

    fun ownsTarget(entity: Entity?): Boolean = entity != null && entity in targets

    fun handleTouch(entity: Entity?, nowMillis: Long = SystemClock.uptimeMillis()) {
        if (entity == null) return
        val controller = targets[entity] ?: return
        val enabled = entity.components[InteractionComponent::class.java]?.touchEnabled == true
        val count = controller.handleTouch(enabled, nowMillis) ?: return
        listener.onTouch(entity, count)
    }

    fun handleGrabStart(entity: Entity?) {
        if (entity == null) return
        val controller = targets[entity] ?: return
        val enabled = entity.components[InteractionComponent::class.java]?.grabEnabled == true
        if (controller.handleGrabStart(enabled)) listener.onGrabStart(entity)
    }

    fun handleGrabMove(entity: Entity?, deltaPixels: Offset3D, content: SpatialViewContent) {
        if (entity == null) return
        val controller = targets[entity] ?: return
        val enabled = entity.components[InteractionComponent::class.java]?.grabEnabled == true
        val x = deltaPixels.x
        val y = deltaPixels.y
        val z = deltaPixels.z
        if (!controller.handleGrabMove(enabled, x, y, z)) return

        // Map the view-local pixel displacement into right-handed SpatialView meters.
        val space = content.localSpatialCoordinateSpace
        val origin = content.convertPosition(Vector3.ZERO, ViewCoordinateSpace.Local, space)
        val end = content.convertPosition(Vector3(x, y, z), ViewCoordinateSpace.Local, space)
        val delta = SpatialVec3(end.x - origin.x, end.y - origin.y, end.z - origin.z)
        if (delta.isFinite()) listener.onGrabMove(entity, delta)
    }

    fun handleGrabEnd(entity: Entity?) {
        if (entity == null) return
        if (targets[entity]?.handleGrabEnd() == true) listener.onGrabEnd(entity)
    }
}

/** Executes the allocation and ownership registration only if the SDK lookup found no collider. */
internal inline fun installMissingHitBox(existingCollision: Any?, install: () -> Unit) {
    if (existingCollision == null) install()
}

class InteractionTargetHandle internal constructor(private var detach: (() -> Unit)?) : Closeable {
    @MainThread
    override fun close() {
        val release = detach ?: return
        detach = null
        release()
    }
}

internal class InteractionController {
    private var lastTouchMillis: Long? = null
    private var rapidTapCount = 0
    private var grabbed = false

    fun handleTouch(touchEnabled: Boolean, nowMillis: Long): Int? {
        if (!touchEnabled || grabbed) return null
        val lastTouch = lastTouchMillis
        val isRapid = lastTouch != null && nowMillis >= lastTouch && nowMillis - lastTouch in 0L..1500L
        rapidTapCount = if (isRapid) rapidTapCount.coerceAtMost(Int.MAX_VALUE - 1) + 1 else 1
        lastTouchMillis = nowMillis
        return rapidTapCount
    }

    fun handleGrabStart(grabEnabled: Boolean): Boolean {
        if (!grabEnabled || grabbed) return false
        grabbed = true
        return true
    }

    fun handleGrabMove(grabEnabled: Boolean, rawDeltaX: Float, rawDeltaY: Float, rawDeltaZ: Float): Boolean =
        grabbed && grabEnabled && rawDeltaX.isFinite() && rawDeltaY.isFinite() && rawDeltaZ.isFinite()

    fun handleGrabEnd(): Boolean {
        if (!grabbed) return false
        grabbed = false
        return true
    }
}
