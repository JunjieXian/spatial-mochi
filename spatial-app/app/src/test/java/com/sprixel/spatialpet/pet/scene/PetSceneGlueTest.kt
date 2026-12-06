package com.sprixel.spatialpet.pet.scene

import com.pico.spatial.ui.foundation.layout.IntSize3D
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
import com.sprixel.spatialpet.pet.state.PetState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetSceneGlueTest {
    @Test
    fun routesTapsAndGrabPhasesInOrderToTheSameEntity() {
        val calls = mutableListOf<Pair<String, Any>>()
        val routes = PetGestureRoutes<String>(
            requestState = { entity, state -> calls.add(entity to state) },
            begin = { calls.add(it to "begin") },
            move = { entity, delta -> calls.add(entity to delta) },
            end = { calls.add(it to "end") },
        )
        val delta = SpatialVec3(0.01f, -0.02f, 0.03f)
        routes.touch("pet", 1)
        routes.touch("pet", 2)
        routes.touch("pet", 3)
        routes.grabStart("pet")
        routes.grabMove("pet", delta)
        routes.grabEnd("pet")

        assertEquals(
            listOf(PetState.HAPPY, PetState.HAPPY, PetState.HAPPY, "begin", PetState.HELD, delta, "end", PetState.IDLE)
                .map { "pet" to it },
            calls,
        )
    }

    @Test
    fun routesGrabStartAndEndToCustomHoldHandlers() {
        val calls = mutableListOf<String>()
        val routes = PetGestureRoutes<String>(
            requestState = { entity, state -> calls.add("state:$entity:$state") },
            begin = { calls.add("begin:$it") },
            move = { _, _ -> },
            end = { calls.add("end:$it") },
            beginHold = { calls.add("beginHold:$it") },
            releaseHold = { calls.add("releaseHold:$it") },
        )
        routes.grabStart("pet")
        routes.grabEnd("pet")

        assertEquals(
            listOf("begin:pet", "beginHold:pet", "end:pet", "releaseHold:pet"),
            calls,
        )
    }

    @Test
    fun liveWindowCancellationPublishesFailedAndCanRetry() = runBlocking {
        val states = mutableListOf<PetModelLoadState>()
        val errors = mutableListOf<Throwable>()
        val loader = PetLoadCoordinator(this) { states.add(it) }
        loader.start({ errors.add(it) }) { throw CancellationException("load cancelled") }
        yield()
        loader.start({ errors.add(it) }) { }
        yield()

        assertEquals(1, errors.size)
        assertTrue(errors.single() is CancellationException)
        assertEquals(
            listOf(PetModelLoadState.LOADING, PetModelLoadState.FAILED, PetModelLoadState.LOADING, PetModelLoadState.READY),
            states,
        )
    }

    @Test
    fun closingWindowCancelsLoadAndBlocksRetryWithoutPublishingFailure() = runBlocking {
        val states = mutableListOf<PetModelLoadState>()
        val loader = PetLoadCoordinator(this) { states.add(it) }
        loader.start({ error("Closing a window must not publish failure") }) { awaitCancellation() }
        yield()
        loader.close()
        loader.start({ error("Retry must not start") }) { error("Retry must not start") }
        yield()
        assertEquals(listOf(PetModelLoadState.LOADING), states)
    }

    @Test
    fun layoutCacheInvalidatesForDepthAndZPositionChanges() {
        val tracker = VolumeBoundsCacheTracker()
        val layout = VolumeLayoutSnapshot(IntSize3D(960, 720, 960), Offset3D.Zero)
        tracker.updateLayouts(layout, layout)
        val initial = requireNotNull(tracker.pendingKeyIfDirty())
        tracker.markApplied(initial)
        assertNull(tracker.pendingKeyIfDirty())

        val resizedWindow = layout.copy(sizePx = IntSize3D(960, 720, 640))
        tracker.updateLayouts(resizedWindow, layout)
        val resized = requireNotNull(tracker.pendingKeyIfDirty())
        assertNotEquals(initial, resized)
        tracker.markApplied(resized)

        tracker.updateLayouts(resizedWindow, layout.copy(positionInWindowPx = Offset3D(0f, 0f, 36f)))
        assertNotEquals(resized, requireNotNull(tracker.pendingKeyIfDirty()))
    }

    @Test
    fun measuredWindowDepthTightensSafeTravelBounds() {
        val viewExtent = SpatialVec3(0.45f, 0.35f, 0.45f)
        val halfExtents = SpatialVec3(0.10f, 0.1225f, 0.115f)
        val windowBack = SpatialVec3(-0.45f, 0.35f, -0.24f)
        val windowFront = SpatialVec3(0.45f, -0.35f, 0.26f)
        val measured = requireNotNull(
            computeSafePetVolumeBoundsFromCorners(viewExtent, windowBack, windowFront, true, halfExtents),
        )
        val fallback = requireNotNull(
            computeSafePetVolumeBoundsFromCorners(viewExtent, windowBack, windowFront, false, halfExtents),
        )
        assertTrue(measured.halfSpanZ < fallback.halfSpanZ)
    }

    private data class FakeSceneNode(
        val name: String,
        val components: Set<String> = emptySet(),
        val children: List<FakeSceneNode> = emptyList(),
    )

    @Test
    fun selectsOneAuthoredPetAndLeavesOtherEntitiesAndMissingComponentsAlone() {
        val agent = "AgentStateComponent"
        val interaction = "InteractionComponent"
        val collision = "CollisionComponent"
        val proxy = FakeSceneNode("Anchor_PetProxy", setOf(agent, interaction))
        val cube = FakeSceneNode("Cube", setOf(collision))
        val cylinder = FakeSceneNode("Cylinder", setOf(collision))
        val plane = FakeSceneNode("SM_Plane", setOf(collision), listOf(cube, cylinder))
        val duplicateName = FakeSceneNode("Anchor_PetProxy", setOf(interaction))
        val root = FakeSceneNode("Default", children = listOf(
            FakeSceneNode("Root", children = listOf(plane, proxy, duplicateName)),
        ))

        val authored = walkEditorScene(root) { it.children }.toList()
        val proxies = findEditorPetProxies(authored) { agent in it.components }

        assertEquals(listOf(proxy), proxies)
        assertEquals(setOf(agent, interaction), proxies.single().components)
        assertEquals(listOf(plane, cube, cylinder), authored.filter { collision in it.components })
        assertTrue(findEditorPetProxies(listOf(duplicateName, cube)) { agent in it.components }.isEmpty())
    }
}
