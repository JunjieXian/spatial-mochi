package com.sprixel.spatialpet.pet.scene

import android.util.Log
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.content
import com.sprixel.spatialpet.pet.character.CharacterManager
import com.sprixel.spatialpet.pet.character.CharacterScene
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.ui.WorkerScreen
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow

// Nested panels inherit the monitor transform, including its scale.
internal fun screenScale(officeScale: Float): Float = 0.5f * officeScale

/** Panels belong to the scene, so moving, replacing or removing a pet never moves its monitor. */
internal fun attachWorkerScreens(
    scene: CharacterScene,
    manager: CharacterManager,
    connection: StateFlow<RelayConnectionState>,
    states: StateFlow<Map<String, PetState>>,
) {
    val density = scene.context.resources.displayMetrics.density
    val scale = screenScale(scene.officeScale)
    for ((index, parent) in scene.screens) {
        val panel = Entity()
        try {
            panel.setName("WorkerStatus_0$index")
            panel.components.set(TransformComponent().apply {
                setPosition(Vector3.ZERO)
                setScaleVector(Vector3(scale, scale, scale))
            })
            val attachment = AttachmentPanelComponent(
                context = scene.context,
                width = (192 * density).roundToInt(),
                height = (108 * density).roundToInt(),
                alignment = AttachmentPanelComponent.Alignment.CENTER,
            ).content(scene.compositionContext) {
                val worker = manager.workerAt(index) ?: return@content
                val link by connection.collectAsState()
                val current by states.collectAsState()
                WorkerScreen(worker.harnessTool, link, current[worker.instanceId])
            }
            panel.components.set(attachment)
            check(parent.addChild(panel)) { "Cannot attach screen to ${parent.getName()}" }
        } catch (error: Exception) {
            runCatching { panel.destroy(true) }
            Log.w("SpatialPetScene", "Could not attach monitor $index", error)
        }
    }
}
