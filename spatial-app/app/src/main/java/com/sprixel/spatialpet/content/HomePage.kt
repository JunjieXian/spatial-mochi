package com.sprixel.spatialpet.content

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.System
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.orientation
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.foundation.layout.sizeIn3D
import com.pico.spatial.ui.geometry.Offset3D
import com.pico.spatial.ui.layout.positionInWindow3D
import com.pico.spatial.ui.platform.LocalVolumeViewPointManager
import com.pico.spatial.ui.platform.ViewPoint
import com.pico.spatial.ui.platform.VolumeViewPointListener
import com.sprixel.spatialpet.pet.components.AgentStateComponent
import com.sprixel.spatialpet.pet.components.InteractionComponent
import com.sprixel.spatialpet.pet.components.LocomotionComponent
import com.sprixel.spatialpet.pet.locomotion.LocomotionSystem
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.scene.PetSceneGlue
import com.sprixel.spatialpet.pet.scene.VolumeLayoutSnapshot
import com.sprixel.spatialpet.pet.state.AgentStateSystem
import com.sprixel.spatialpet.ui.PetRetryCapsule

/**
 * Root SpatialPet Shared Space Volumetric entry.
 *
 * Hosts the transparent 3D Volumetric [SpatialView] (no 2D background box) with direct
 * pinch-drag manipulation on the pet entity and ECS-driven behavior. Normal states render
 * cleanly without any persistent 2D control bar; only [PetModelLoadState.FAILED] shows a
 * minimal SpatialUI retry capsule.
 */
@Composable
fun HomePage() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val compositionContext = rememberCompositionContext()
    val viewpointManager = LocalVolumeViewPointManager.current
    val scene = remember(context, coroutineScope, compositionContext, viewpointManager) {
        PetSceneGlue(context, coroutineScope, compositionContext)
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var windowContentLayout by remember { mutableStateOf(VolumeLayoutSnapshot.ZERO) }
    var spatialViewLayout by remember { mutableStateOf(VolumeLayoutSnapshot.ZERO) }
    DisposableEffect(scene, viewpointManager, mainHandler) {
        Component.register(LocomotionComponent::class.java)
        Component.register(AgentStateComponent::class.java)
        Component.register(InteractionComponent::class.java)
        System.register(AgentStateSystem::class.java)
        System.register(LocomotionSystem::class.java)
        scene.startRelay()
        scene.updateViewerYawDegrees(
            viewpointManager.viewpoint.value.orientation.degree,
        )
        val viewpointListener =
            object : VolumeViewPointListener {
                override fun onViewpointChanged(viewpoint: ViewPoint) {
                    val targetYawDeg = viewpoint.orientation.degree
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        scene.updateViewerYawDegrees(targetYawDeg)
                    } else {
                        mainHandler.post {
                            scene.updateViewerYawDegrees(targetYawDeg)
                        }
                    }
                }
            }
        viewpointManager.addViewPointListener(viewpointListener)
        onDispose {
            viewpointManager.removeViewPointListener(viewpointListener)
            mainHandler.removeCallbacksAndMessages(null)
            try {
                scene.dispose()
            } finally {
                System.unregister(LocomotionSystem::class.java)
                System.unregister(AgentStateSystem::class.java)
                Component.unregister(InteractionComponent::class.java)
                Component.unregister(AgentStateComponent::class.java)
                Component.unregister(LocomotionComponent::class.java)
            }
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { coordinates ->
                    windowContentLayout = coordinates.toVolumeLayoutSnapshot()
                },
    ) {
        SpatialView(
            modifier =
                Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coordinates ->
                        spatialViewLayout = coordinates.toVolumeLayoutSnapshot()
                    }
                    .pointerInput(context, scene) {
                        detectSpatialTapGesture(
                            context,
                            targetedToEntity = TargetEntity.any { scene.interaction.ownsTarget(it) },
                        ) { tap ->
                            scene.interaction.handleTouch(tap.targetEntity)
                        }
                    }
                    .pointerInput(context, scene) {
                        var grabbedEntity: Entity? = null
                        val finishGrab = {
                            val target = grabbedEntity
                            grabbedEntity = null
                            scene.interaction.handleGrabEnd(target)
                        }
                        try {
                            detectSpatialDragGesture(
                                context = context,
                                targetedToEntity = TargetEntity.any { scene.interaction.ownsTarget(it) },
                                onDragStart = { _, drag ->
                                    grabbedEntity = drag.targetEntity
                                    scene.interaction.handleGrabStart(grabbedEntity)
                                },
                                onDragEnd = { finishGrab() },
                                onDragCancel = { finishGrab() },
                                onDrag = { drag -> scene.moveGrab(grabbedEntity, drag.dragAmount) },
                            )
                        } finally {
                            finishGrab()
                        }
                    },
            initial = { content, _ -> scene.attach(content) },
            update = { content, _ -> scene.updateBounds(content, windowContentLayout, spatialViewLayout) },
        )

        if (scene.loadState == PetModelLoadState.FAILED) {
            PetRetryCapsule(onRetryLoad = scene::retryLoad)
        }
    }
}

private fun LayoutCoordinates.toVolumeLayoutSnapshot(): VolumeLayoutSnapshot {
    if (!isAttached) return VolumeLayoutSnapshot.ZERO
    val pos3D = runCatching { positionInWindow3D() }.getOrElse { Offset3D.Zero }
    val safePos =
        if (pos3D.x.isFinite() && pos3D.y.isFinite() && pos3D.z.isFinite()) {
            pos3D
        } else {
            Offset3D.Zero
        }
    return VolumeLayoutSnapshot(
        sizePx = sizeIn3D,
        positionInWindowPx = safePos,
    )
}
