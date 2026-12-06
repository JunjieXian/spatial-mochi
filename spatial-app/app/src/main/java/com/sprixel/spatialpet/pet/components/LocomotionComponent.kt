package com.sprixel.spatialpet.pet.components

import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.json.annotations.JsonType

/**
 * Spatial Editor-compatible ECS component declaring pet locomotion and gravity parameters.
 */
@JsonType
class LocomotionComponent(
    var moveSpeed: Float = 0.24f,
    var gravity: Float = 4.2f,
    var gravityEnabled: Boolean = true,
) : Component() {
    override fun clone(): Component =
        LocomotionComponent(
            moveSpeed = moveSpeed,
            gravity = gravity,
            gravityEnabled = gravityEnabled,
        )
}
