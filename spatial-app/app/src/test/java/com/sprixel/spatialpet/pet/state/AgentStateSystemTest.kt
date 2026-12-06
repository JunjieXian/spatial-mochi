package com.sprixel.spatialpet.pet.state

import com.sprixel.spatialpet.pet.config.PetProfileConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentStateSystemTest {
    @Test
    fun petStateMetadata_definesNineStandardStatesWithCategoriesAndCaseInsensitiveParsing() {
        assertEquals(9, PetState.entries.size)
        assertEquals(
            setOf(
                PetState.IDLE,
                PetState.THINKING,
                PetState.WORKING,
                PetState.WAITING,
                PetState.DONE,
                PetState.ERROR,
            ),
            PetState.HARNESS_STATES,
        )
        assertEquals(
            setOf(PetState.HELD, PetState.HAPPY, PetState.SLEEPY),
            PetState.INTERACTION_STATES,
        )

        assertTrue(PetState.DONE.isTransient)
        assertEquals(3.0f, PetState.DONE.defaultDurationSeconds ?: 0f, 1e-6f)
        assertTrue(PetState.HAPPY.isTransient)
        assertEquals(1.8f, PetState.HAPPY.defaultDurationSeconds ?: 0f, 1e-6f)
        for (sustained in PetState.entries.filter { it != PetState.DONE && it != PetState.HAPPY }) {
            assertFalse("Expected $sustained to be sustained", sustained.isTransient)
            assertNull(sustained.defaultDurationSeconds)
        }

        for (state in PetState.entries) {
            assertEquals(state, PetState.fromString(state.id))
            assertEquals(state, PetState.fromString("  ${state.name}  "))
            assertEquals(state, PetState.fromString(state.id.replaceFirstChar { it.uppercase() }))
        }
        assertNull(PetState.fromString(""))
        assertNull(PetState.fromString("   "))
        assertNull(PetState.fromString(null))
        assertNull(PetState.fromString("custom_unknown"))
        assertEquals(PetState.IDLE, PetState.fromStringOrDefault("custom_unknown"))
    }

    @Test
    fun remoteUpdatesDuringLocalReactionsRestoreTheLatestBaseOnExpiry() {
        val machine = PetAnimationStateMachine()
        machine.transitionTo(PetState.HAPPY)
        assertEquals(PetState.HAPPY, machine.tick(1f))
        machine.applyRemoteState(PetState.HAPPY)
        machine.applyRemoteState(PetState.HELD)
        assertEquals(PetState.HELD, machine.remoteBaseState)
        machine.applyRemoteState(PetState.WORKING)
        assertEquals(PetState.HAPPY, machine.currentState)
        assertEquals(PetState.WORKING, machine.remoteBaseState)
        assertEquals(PetState.WORKING, machine.tick(0.8f))

        // Local HAPPY defers remote DONE, which resets remoteBaseState to IDLE on expiry
        machine.transitionTo(PetState.HAPPY)
        machine.applyRemoteState(PetState.DONE)
        assertEquals(PetState.HAPPY, machine.currentState)
        assertEquals(PetState.IDLE, machine.remoteBaseState)
        assertEquals(PetState.IDLE, machine.tick(2.0f))

        // Remote DONE is preempted immediately when a new sustained remote state arrives
        machine.applyRemoteState(PetState.DONE)
        assertEquals(PetState.DONE, machine.currentState)
        machine.applyRemoteState(PetState.THINKING)
        assertEquals(PetState.THINKING, machine.currentState)
        assertEquals(PetState.THINKING, machine.remoteBaseState)
        assertFalse(machine.hasActiveTimer)
    }

    @Test
    fun remoteHappyPreservesItsTimerAndReturnsToTheLatestRemoteBase() {
        val machine = PetAnimationStateMachine(initialState = PetState.WORKING)
        machine.applyRemoteState(PetState.HAPPY)
        assertEquals(PetState.WORKING, machine.remoteBaseState)
        assertEquals(PetState.HAPPY, machine.tick(1f))

        machine.applyRemoteState(PetState.WAITING)
        machine.applyRemoteState(PetState.SLEEPY)
        assertEquals(PetState.SLEEPY, machine.remoteBaseState)
        assertEquals(PetState.HAPPY, machine.currentState)
        assertEquals(PetState.SLEEPY, machine.tick(0.8f))

        machine.applyRemoteState(PetState.HAPPY)
        machine.applyRemoteState(PetState.DONE)
        assertEquals(PetState.DONE, machine.currentState)
        assertEquals(PetState.IDLE, machine.remoteBaseState)
        assertEquals(PetState.IDLE, machine.tick(3f))
    }

    private val sampleConfig =
        PetProfileConfig(
            id = "deepseek",
            name = "Deepseek",
            glbPath = "models/deepseek_pet_toon.glb",
            targetHeightMeters = 0.10f,
            defaultAnimation = "Idle",
            animations =
                mapOf(
                    PetState.IDLE to "Idle",
                    PetState.DONE to "",
                    PetState.HAPPY to "happy_bounce",
                    PetState.ERROR to "   ",
                    PetState.THINKING to "MissingThinkClip",
                ),
        )

    @Test
    fun resolveTargetClip_selectsConfiguredStateClipCaseInsensitively() {
        val stateMachine = PetAnimationStateMachine()
        val availableClips = linkedSetOf("Idle", "Happy_Bounce", "Walk")

        assertEquals(
            "Happy_Bounce",
            stateMachine.resolveTargetClip(sampleConfig, availableClips, PetState.HAPPY),
        )
        assertEquals(
            "Idle",
            stateMachine.resolveTargetClip(sampleConfig, availableClips, PetState.IDLE),
        )
    }

    @Test
    fun resolveTargetClip_fallsBackToDefaultWhenStateClipIsEmptyOrMissing() {
        val stateMachine = PetAnimationStateMachine()
        val availableClips = linkedSetOf("Walk", "idle", "Happy_Bounce")

        // Empty string in config ("DONE": "") -> defaultAnimation ("Idle") -> "idle" in GLB
        assertEquals(
            "idle",
            stateMachine.resolveTargetClip(sampleConfig, availableClips, PetState.DONE),
        )
        // Blank string in config ("ERROR": "   ") -> defaultAnimation -> "idle"
        assertEquals(
            "idle",
            stateMachine.resolveTargetClip(sampleConfig, availableClips, PetState.ERROR),
        )
        // Omitted state in config ("HELD", "SLEEPY") -> defaultAnimation -> "idle"
        assertEquals(
            "idle",
            stateMachine.resolveTargetClip(sampleConfig, availableClips, PetState.HELD),
        )
        assertEquals(
            "idle",
            stateMachine.resolveTargetClip(sampleConfig, availableClips, PetState.SLEEPY),
        )
    }

    @Test
    fun resolveTargetClip_fallsBackToDefaultOrFirstAvailableWhenConfiguredClipNotInGlb() {
        val stateMachine = PetAnimationStateMachine()

        // Configured clip "MissingThinkClip" absent -> falls back to defaultAnimation ("Idle")
        val clipsWithDefault = linkedSetOf("Walk", "Idle")
        assertEquals(
            "Idle",
            stateMachine.resolveTargetClip(sampleConfig, clipsWithDefault, PetState.THINKING),
        )

        // Both configured clip and defaultAnimation absent -> falls back to first available clip
        val clipsWithoutDefault = linkedSetOf("Breathing", "Wave")
        assertEquals(
            "Breathing",
            stateMachine.resolveTargetClip(sampleConfig, clipsWithoutDefault, PetState.THINKING),
        )

        // Empty GLB clip list -> returns null safely
        assertNull(
            stateMachine.resolveTargetClip(sampleConfig, emptySet(), PetState.IDLE),
        )
    }

    @Test
    fun clipPlaybackTracker_doesNotRestartWhenResolvedClipIsUnchanged() {
        data class FakeController(
            val clipName: String,
            var closed: Boolean = false,
        )

        val stateMachine = PetAnimationStateMachine(initialState = PetState.IDLE)
        val availableClips = linkedSetOf("Idle", "Happy_Bounce")
        val startedClips = mutableListOf<String>()
        val closedControllers = mutableListOf<FakeController>()

        val tracker =
            ClipPlaybackTracker<FakeController>(
                stopAndClose = { controller ->
                    controller.closed = true
                    closedControllers.add(controller)
                },
                startPlayback = { clipName ->
                    startedClips.add(clipName)
                    listOf(FakeController(clipName))
                },
            )

        // Initial IDLE playback
        val initialTarget = stateMachine.resolveTargetClip(sampleConfig, availableClips)
        assertTrue(tracker.syncToClip(initialTarget))
        assertEquals(listOf("Idle"), startedClips)
        assertTrue(closedControllers.isEmpty())

        // Transition IDLE -> HELD (also resolves to "Idle"): must NOT stop or restart playback
        stateMachine.beginHold()
        val heldTarget = stateMachine.resolveTargetClip(sampleConfig, availableClips)
        assertEquals("Idle", heldTarget)
        assertFalse(tracker.syncToClip(heldTarget))
        assertEquals(listOf("Idle"), startedClips)
        assertTrue(closedControllers.isEmpty())

        // Release HELD and transition -> HAPPY (resolves to "Happy_Bounce"): MUST close old and play new clip
        stateMachine.releaseHold()
        stateMachine.transitionTo(PetState.HAPPY)
        val happyTarget = stateMachine.resolveTargetClip(sampleConfig, availableClips)
        assertEquals("Happy_Bounce", happyTarget)
        assertTrue(tracker.syncToClip(happyTarget))
        assertEquals(listOf("Idle", "Happy_Bounce"), startedClips)
        assertEquals(1, closedControllers.size)
        assertEquals("Idle", closedControllers.single().clipName)
        assertTrue(closedControllers.single().closed)
    }

    @Test
    fun clipPlaybackTracker_stopAllClosesEveryControllerEvenIfOneThrows() {
        val closedIds = mutableListOf<Int>()
        val tracker =
            ClipPlaybackTracker<Int>(
                stopAndClose = { id ->
                    closedIds.add(id)
                    if (id == 1) throw IllegalStateException("simulated stop failure")
                },
                startPlayback = { listOf(1, 2, 3) },
            )

        assertTrue(tracker.syncToClip("Idle"))
        tracker.stopAll()

        assertEquals(listOf(1, 2, 3), closedIds)
        assertNull(tracker.activeClipName)
    }

    @Test
    fun stateMachine_autoReturnsTimedHappyAndDoneUsingStateMetadataAndGuardsInvalidDt() {
        val stateMachine = PetAnimationStateMachine(initialState = PetState.IDLE)

        // HAPPY defaults to 1.8s
        stateMachine.transitionTo(PetState.HAPPY)
        assertEquals(PetState.HAPPY, stateMachine.currentState)
        assertTrue(stateMachine.hasActiveTimer)

        // Non-finite / non-positive dt must not alter timer or state
        assertEquals(PetState.HAPPY, stateMachine.tick(Float.NaN))
        assertEquals(PetState.HAPPY, stateMachine.tick(Float.POSITIVE_INFINITY))
        assertEquals(PetState.HAPPY, stateMachine.tick(Float.NEGATIVE_INFINITY))
        assertEquals(PetState.HAPPY, stateMachine.tick(-0.5f))
        assertEquals(PetState.HAPPY, stateMachine.tick(0f))
        assertEquals(
            PetState.HAPPY.defaultDurationSeconds ?: 0f,
            stateMachine.remainingTimerSeconds ?: 0f,
            1e-6f,
        )

        // Advance part-way, then past timeout -> returns to IDLE
        assertEquals(PetState.HAPPY, stateMachine.tick(1.0f))
        assertEquals(PetState.IDLE, stateMachine.tick(0.85f))
        assertFalse(stateMachine.hasActiveTimer)

        // DONE defaults to 3.0s
        stateMachine.applyRemoteState(PetState.WORKING)
        stateMachine.applyRemoteState(PetState.DONE)
        assertEquals(PetState.DONE, stateMachine.currentState)
        assertEquals(PetState.IDLE, stateMachine.remoteBaseState)
        assertEquals(PetState.DONE, stateMachine.tick(2.75f))
        assertEquals(PetState.IDLE, stateMachine.tick(0.25f))
        assertFalse(stateMachine.hasActiveTimer)

        // Sustained states never auto-expire
        for (sustained in PetState.entries.filter { !it.isTransient }) {
            val fresh = PetAnimationStateMachine(initialState = sustained)
            assertFalse("Expected $sustained to have no default timer", fresh.hasActiveTimer)
            assertEquals(sustained, fresh.tick(100f))
        }
    }

    @Test
    fun stateMachine_localHoldAndRemoteHeldHappySleepyDoNotConflict() {
        val stateMachine = PetAnimationStateMachine(initialState = PetState.IDLE)
        assertEquals(PetState.IDLE, stateMachine.remoteBaseState)

        // Remote sustained WORKING updates remoteBaseState
        stateMachine.applyRemoteState(PetState.WORKING)
        assertEquals(PetState.WORKING, stateMachine.currentState)
        assertEquals(PetState.WORKING, stateMachine.remoteBaseState)

        // Remote HAPPY plays 1.8s without overwriting remoteBaseState (WORKING)
        stateMachine.applyRemoteState(PetState.HAPPY)
        assertEquals(PetState.HAPPY, stateMachine.currentState)
        assertEquals(PetState.WORKING, stateMachine.remoteBaseState)
        assertEquals(PetState.HAPPY, stateMachine.tick(1.7f))
        assertEquals(PetState.WORKING, stateMachine.tick(0.2f))

        // Remote HELD and SLEEPY update remoteBaseState and switch immediately without locking locallyHeld
        stateMachine.applyRemoteState(PetState.HELD)
        assertEquals(PetState.HELD, stateMachine.currentState)
        assertEquals(PetState.HELD, stateMachine.remoteBaseState)
        assertFalse(stateMachine.locallyHeld)

        // releaseHold() is a no-op when only remote HELD was active
        stateMachine.releaseHold()
        assertEquals(PetState.HELD, stateMachine.currentState)

        // Remote SLEEPY switches immediately from remote HELD
        stateMachine.applyRemoteState(PetState.SLEEPY)
        assertEquals(PetState.SLEEPY, stateMachine.currentState)
        assertEquals(PetState.SLEEPY, stateMachine.remoteBaseState)

        // Local beginHold() takes highest priority over local HAPPY and remote updates until releaseHold()
        stateMachine.beginHold()
        assertTrue(stateMachine.locallyHeld)
        assertEquals(PetState.HELD, stateMachine.currentState)

        stateMachine.transitionTo(PetState.HAPPY)
        assertEquals(PetState.HELD, stateMachine.currentState)

        stateMachine.applyRemoteState(PetState.HAPPY)
        assertEquals(PetState.HELD, stateMachine.currentState)
        assertEquals(PetState.SLEEPY, stateMachine.remoteBaseState)

        stateMachine.applyRemoteState(PetState.WAITING)
        assertEquals(PetState.HELD, stateMachine.currentState)
        assertEquals(PetState.WAITING, stateMachine.remoteBaseState)

        stateMachine.releaseHold()
        assertFalse(stateMachine.locallyHeld)
        assertEquals(PetState.WAITING, stateMachine.currentState)

        stateMachine.beginHold()
        stateMachine.applyRemoteState(PetState.HELD)
        stateMachine.releaseHold()
        assertFalse(stateMachine.locallyHeld)
        assertEquals(PetState.HELD, stateMachine.currentState)
        stateMachine.applyRemoteState(PetState.WORKING)
        assertEquals(PetState.WORKING, stateMachine.currentState)

        // Remote DONE while locally held resets remoteBaseState to IDLE and restores IDLE on release
        stateMachine.transitionTo(PetState.HELD)
        assertTrue(stateMachine.locallyHeld)
        stateMachine.applyRemoteState(PetState.DONE)
        assertEquals(PetState.HELD, stateMachine.currentState)
        assertEquals(PetState.IDLE, stateMachine.remoteBaseState)
        stateMachine.releaseHold()
        assertEquals(PetState.IDLE, stateMachine.currentState)
    }

    @Test
    fun computeModelNormalization_scalesToTargetHeightAndGroundsFloorAtZero() {
        val raw =
            RawModelBounds(
                minX = -0.2f,
                minY = -0.1f,
                minZ = -0.5f,
                maxX = 0.6f,
                maxY = 1.9f,
                maxZ = 0.3f,
            )

        val norm = computeModelNormalization(rawBounds = raw, targetHeightMeters = 0.10f)

        assertEquals(0.05f, norm.uniformScale, 1e-6f)
        // Lowest point lands at y = 0, highest at y = 0.10
        assertEquals(0f, raw.minY * norm.uniformScale + norm.offsetY, 1e-6f)
        assertEquals(0.10f, raw.maxY * norm.uniformScale + norm.offsetY, 1e-6f)
        // Horizontal center lands at (0, 0)
        assertEquals(0f, ((raw.minX + raw.maxX) * 0.5f) * norm.uniformScale + norm.offsetX, 1e-6f)
        assertEquals(0f, ((raw.minZ + raw.maxZ) * 0.5f) * norm.uniformScale + norm.offsetZ, 1e-6f)
        // Half-extents reflect normalized dimensions
        assertEquals(0.05f, norm.halfHeight, 1e-6f)
        assertEquals(0.025f, norm.halfWidth, 1e-6f)
        assertEquals(0.025f, norm.halfDepth, 1e-6f)
    }

    @Test
    fun loadEntityWithRollbackSafety_tracksAndDestroysEntityWhenCancelled() =
        runBlocking {
            class FakeEntity {
                var destroyed: Boolean = false
            }

            val loadStarted = CompletableDeferred<Unit>()
            val allowNativeReturn = CompletableDeferred<Unit>()
            val trackedEntities = mutableListOf<FakeEntity>()
            var caughtCancellation: CancellationException? = null

            val job =
                launch(Dispatchers.Default) {
                    try {
                        loadEntityWithRollbackSafety(
                            loadEntity = {
                                withContext(Dispatchers.IO) {
                                    loadStarted.complete(Unit)
                                    allowNativeReturn.await()
                                    FakeEntity()
                                }
                            },
                            trackEntity = { trackedEntities.add(it) },
                        )
                    } catch (cancelled: CancellationException) {
                        caughtCancellation = cancelled
                        trackedEntities.asReversed().forEach { it.destroyed = true }
                        throw cancelled
                    }
                }

            withTimeout(5_000L) {
                loadStarted.await()
                job.cancel()
                allowNativeReturn.complete(Unit)
                job.join()
            }

            assertTrue(job.isCancelled)
            assertNotNull(caughtCancellation)
            assertEquals(1, trackedEntities.size)
            assertTrue(trackedEntities.single().destroyed)
        }
}
