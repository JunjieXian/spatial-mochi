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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.System
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.orientation
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.layout.sizeIn3D
import com.pico.spatial.ui.geometry.Offset3D
import com.pico.spatial.ui.layout.positionInWindow3D
import com.pico.spatial.ui.platform.LocalVolumeViewPointManager
import com.pico.spatial.ui.platform.ViewPoint
import com.pico.spatial.ui.platform.VolumeViewPointListener
import com.sprixel.spatialpet.pet.ecs.PetAgentComponent
import com.sprixel.spatialpet.pet.ecs.PetBehaviorSystem
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.scene.PetSceneController
import com.sprixel.spatialpet.pet.scene.VolumeLayoutSnapshot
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
    val sceneController = remember { PetSceneController() }
    val viewpointManager = LocalVolumeViewPointManager.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var windowContentLayout by remember { mutableStateOf(VolumeLayoutSnapshot.ZERO) }
    var spatialViewLayout by remember { mutableStateOf(VolumeLayoutSnapshot.ZERO) }
    var petLoadState by remember { mutableStateOf(sceneController.loadState) }

    DisposableEffect(sceneController, viewpointManager, mainHandler) {
        Component.register(PetAgentComponent::class.java)
        System.register(PetBehaviorSystem::class.java)
        sceneController.updateViewerYawDirectionDegrees(
            viewpointManager.viewpoint.value.orientation.degree,
        )
        val viewpointListener =
            object : VolumeViewPointListener {
                override fun onViewpointChanged(viewpoint: ViewPoint) {
                    val targetYawDeg = viewpoint.orientation.degree
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        sceneController.updateViewerYawDirectionDegrees(targetYawDeg)
                    } else {
                        mainHandler.post {
                            sceneController.updateViewerYawDirectionDegrees(targetYawDeg)
                        }
                    }
                }
            }
        viewpointManager.addViewPointListener(viewpointListener)
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            viewpointManager.removeViewPointListener(viewpointListener)
            sceneController.clearViewerPose()
            System.unregister(PetBehaviorSystem::class.java)
            sceneController.dispose()
            Component.unregister(PetAgentComponent::class.java)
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
                    .pointerInput(context, sceneController) {
                        detectSpatialDragGesture(
                            context = context,
                            targetedToEntity = TargetEntity.any { sceneController.ownsHitEntity(it) },
                            onDragStart = { _, dragValue ->
                                sceneController.onDragStart(dragValue.targetEntity)
                            },
                            onDragEnd = {
                                sceneController.onDragEnd()
                            },
                            onDragCancel = {
                                sceneController.onDragEnd()
                            },
                            onDrag = { dragValue ->
                                sceneController.onDragDelta(
                                    hitEntity = dragValue.targetEntity,
                                    dragAmountPixels = dragValue.dragAmount,
                                )
                            },
                        )
                    },
            initial = { content, _ ->
                sceneController.attach(
                    content = content,
                    scope = coroutineScope,
                    onSnapshotChanged = { _ -> },
                    onLoadStateChanged = { updatedState: PetModelLoadState, _ ->
                        petLoadState = updatedState
                    },
                )
            },
            update = { content, _ ->
                sceneController.updateBoundsIfNeeded(
                    content = content,
                    windowLayout = windowContentLayout,
                    spatialViewLayout = spatialViewLayout,
                )
            },
        )

        if (petLoadState == PetModelLoadState.FAILED) {
            PetRetryCapsule(
                onRetryLoad = { sceneController.retryLoad() },
            )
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
