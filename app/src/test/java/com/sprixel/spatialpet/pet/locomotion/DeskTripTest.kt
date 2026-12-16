package com.sprixel.spatialpet.pet.locomotion

import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.CharacterPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskTripTest {
    private val trip = DeskTrip()
    private val desk = CharacterPose(-0.223f, -0.1984f, 0f, 0f)
    private val target = SpatialVec3(desk.x, desk.y, desk.z)

    @Test fun onlyEnteringWorkStartsATrip() {
        trip.update(PetState.THINKING)
        assertNull(trip.destination(desk, false))
        trip.update(PetState.WORKING)
        assertEquals(target, trip.destination(desk, false))
        trip.update(PetState.WORKING)
        assertNull(trip.destination(desk, false))
        trip.grab()
        trip.update(PetState.WORKING)
        assertNull(trip.destination(desk, false))
        trip.update(PetState.WAITING)
        trip.update(PetState.WORKING)
        assertEquals(target, trip.destination(desk, false))
    }

    @Test fun defersUntilDeskAndPetAreAvailableAndFollowsReassignment() {
        trip.update(PetState.WORKING)
        assertNull(trip.destination(null, false))
        assertNull(trip.destination(desk, true))
        assertEquals(target, trip.destination(desk, false))
        assertEquals(target.copy(x = 0.22f), trip.destination(desk.copy(x = 0.22f), false))
    }

    @Test fun expiredWorkDoesNotMovePetOnRelease() {
        trip.update(PetState.WORKING)
        assertNull(trip.destination(desk, true))
        trip.update(PetState.IDLE)
        assertNull(trip.destination(desk, false))
    }

    @Test fun waitingOnlyChangesFacingAndKeepsDeskReserved() {
        trip.update(PetState.WORKING)
        trip.destination(desk, false)
        trip.update(PetState.WAITING)
        assertEquals(true, trip.facingViewer)
        assertEquals(target, trip.reserved)
        assertNull(trip.destination(desk, false))
        trip.update(PetState.WORKING)
        assertEquals(false, trip.facingViewer)
        assertEquals(desk, trip.assigned)
        assertNull(trip.destination(desk, false))
    }

    @Test fun doneWaitsForVisualIdleAndConsumesOneBreakAcrossRepeatedSnapshots() {
        val spot = desk.copy(x = .18f, yawDegrees = 118f)
        trip.update(PetState.WORKING)
        trip.destination(desk, false)
        trip.update(PetState.DONE)
        assertNull(trip.startBreak(PetState.DONE) { error("too early") })
        trip.update(PetState.DONE)
        assertEquals(target.copy(x = .18f), trip.startBreak(PetState.IDLE) { spot })
        trip.update(PetState.IDLE)
        trip.update(PetState.DONE)
        assertNull(trip.startBreak(PetState.IDLE) { error("duplicate") })
        assertEquals(spot, trip.resting)
        trip.update(PetState.WORKING)
        assertNull(trip.resting)
        assertEquals(target, trip.destination(desk, false))
    }

    @Test fun initialIdleDisconnectedAndInterruptedTasksDoNotStartABreak() {
        for (state in listOf(PetState.IDLE, PetState.DONE, PetState.WORKING, PetState.IDLE,
            PetState.WORKING, PetState.ERROR, PetState.IDLE)) {
            trip.update(state)
            assertNull(trip.startBreak(PetState.IDLE) { error("no completion") })
        }
        trip.update(PetState.WORKING)
        trip.update(PetState.DONE)
        trip.update(PetState.WORKING)
        assertNull(trip.startBreak(PetState.IDLE) { error("new work") })
    }

    @Test fun concurrentBreaksAvoidReservedSpots() {
        val occupied = listOf(CharacterFootprint(target, .04f))
        val free = desk.copy(x = .21f)
        assertEquals(free, chooseRelaxSpot(listOf(desk, free), .04f, occupied))
        assertNull(chooseRelaxSpot(listOf(desk), .04f, occupied))
    }
}
