package com.sprixel.spatialpet.pet.locomotion

import org.junit.Assert.*
import org.junit.Test

class ReminderTripTest {
    private val bounds = PetVolumeBounds.DEFAULT
    private val home = bounds.centerOnFloor
    private val settled = CharacterMotion(home, 37f, true, false, true)
    private val trip = ReminderTrip()

    @Test fun waitsForLandingAndNeverSavesTheFrontPosition() {
        trip.request()
        assertNull(trip.advance(settled.copy(isSettled = false), bounds, 0.04f) { emptyList() })
        val front = checkNotNull(trip.advance(settled, bounds, 0.04f) { emptyList() })
        assertTrue(front.z > home.z && front.z <= bounds.maxZ)
        assertTrue(trip.temporary)
        assertNull(trip.advance(settled.copy(position = front), bounds, 0.04f) { emptyList() })
        assertEquals(home, trip.end())
        assertEquals(37f, trip.returningYaw)
        assertTrue(trip.temporary)
        trip.advance(settled, bounds, 0.04f) { emptyList() }
        assertFalse(trip.active)
    }

    @Test fun manualPlacementCancelsTheReturnAndPendingRemindersCanExpire() {
        trip.request()
        assertNull(trip.end())
        assertFalse(trip.active)
        trip.request()
        trip.advance(settled, bounds, 0.04f) { emptyList() }
        trip.cancel()
        assertNull(trip.end())
        assertFalse(trip.temporary)
    }

    @Test fun newEpisodeDuringReturnStartsAtOriginalPosition() {
        trip.request()
        val first = trip.advance(settled, bounds, 0.04f) { emptyList() }
        trip.end()
        trip.request()
        assertFalse(trip.atFront)
        assertEquals(first, trip.advance(settled, bounds, 0.04f) { emptyList() })
        assertEquals(home, trip.end())
    }

    @Test fun simultaneousArrivalsReserveDistinctTargets() {
        trip.request()
        val front = checkNotNull(trip.advance(settled, bounds, 0.04f) { emptyList() })
        val other = ReminderTrip().apply { request() }
        val next = checkNotNull(other.advance(settled, bounds, 0.04f) {
            listOf(CharacterFootprint(front, 0.04f))
        })
        assertTrue(next.distanceXZ(front) >= 0.08f)
    }
}
