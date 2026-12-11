package com.sprixel.spatialpet.pet.scene

import com.pico.spatial.ui.foundation.layout.IntSize3D
import com.pico.spatial.ui.geometry.Offset3D
import com.sprixel.spatialpet.pet.locomotion.SpatialVec3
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
        val routes = PetGestureRoutes<Int, String>(
            resolve = { if (it == 1) "pet" else null },
            onTouch = { character, count -> calls.add(character to count) },
            start = { calls.add(it to "begin") },
            move = { entity, delta -> calls.add(entity to delta) },
            end = { calls.add(it to "end") },
        )
        val delta = SpatialVec3(0.01f, -0.02f, 0.03f)
        routes.touch(1, 1)
        routes.touch(1, 2)
        routes.touch(1, 3)
        routes.grabStart(1)
        routes.grabMove(1, delta)
        routes.grabEnd(1)

        assertEquals(
            listOf(1, 2, 3, "begin", delta, "end").map { "pet" to it },
            calls,
        )
    }

    @Test
    fun routesGrabOnlyToTheCurrentCharacterForTheHitEntity() {
        val calls = mutableListOf<String>()
        val active = mutableMapOf(1 to "first", 2 to "second")
        val routes = PetGestureRoutes(
            resolve = active::get,
            onTouch = { character, _ -> calls.add("touch:$character") },
            start = { calls.add("beginHold:$it") },
            move = { character, _ -> calls.add("move:$character") },
            end = { calls.add("releaseHold:$it") },
        )
        routes.grabStart(1)
        routes.grabStart(2)
        active.remove(1)
        routes.touch(1, 1)
        routes.grabMove(1, SpatialVec3.ZERO)
        routes.grabEnd(1)
        routes.grabEnd(2)

        assertEquals(
            listOf("beginHold:first", "beginHold:second", "releaseHold:second"),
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
    fun selectsOnlyTheUniqueAuthoredAnchorWithAllThreeComponents() {
        val templates = setOf("AgentStateComponent", "InteractionComponent", "LocomotionComponent")
        val collision = "CollisionComponent"
        val proxy = FakeSceneNode("Anchor_PetProxy", templates)
        val cube = FakeSceneNode("Cube", setOf(collision))
        val cylinder = FakeSceneNode("Cylinder", setOf(collision))
        val plane = FakeSceneNode("SM_Plane", setOf(collision), listOf(cube, cylinder))
        val unrelated = FakeSceneNode("Other", templates)
        val root = FakeSceneNode("Default", children = listOf(
            FakeSceneNode("Root", children = listOf(plane, proxy, unrelated)),
        ))

        val authored = walkEditorScene(root) { it.children }.toList()
        val hasTemplates = { entity: FakeSceneNode -> entity.components.containsAll(templates) }
        val anchor = findCharacterAnchor(authored, FakeSceneNode::name, hasTemplates)

        assertEquals(proxy, anchor)
        assertEquals(templates, anchor?.components)
        assertEquals(listOf(plane, cube, cylinder), authored.filter { collision in it.components })
        val incomplete = proxy.copy(components = setOf("AgentStateComponent"))
        assertNull(findCharacterAnchor(listOf(incomplete, unrelated), FakeSceneNode::name, hasTemplates))
        assertNull(findCharacterAnchor(listOf(proxy, incomplete), FakeSceneNode::name, hasTemplates))
    }
}
