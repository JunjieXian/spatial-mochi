package com.sprixel.spatialpet.pet.components

import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.json.annotations.JsonType

/**
 * Spatial Editor-compatible ECS component declaring touch and grab interaction toggles.
 */
@JsonType
class InteractionComponent(
    var touchEnabled: Boolean = true,
    var grabEnabled: Boolean = true,
) : Component() {
    override fun clone(): Component =
        InteractionComponent(
            touchEnabled = touchEnabled,
            grabEnabled = grabEnabled,
        )
}
