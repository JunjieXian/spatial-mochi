package com.sprixel.spatialpet.pet.components

import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.json.annotations.JsonType

/**
 * Spatial Editor-compatible ECS component declaring pet profile config path and initial state.
 */
@JsonType
class AgentStateComponent(
    var configPath: String = "pets/deepseek.json",
    var initialState: String = "IDLE",
    var harnessTool: String = "",
) : Component() {
    override fun clone(): Component =
        AgentStateComponent(
            configPath = configPath,
            initialState = initialState,
            harnessTool = harnessTool,
        )
}
