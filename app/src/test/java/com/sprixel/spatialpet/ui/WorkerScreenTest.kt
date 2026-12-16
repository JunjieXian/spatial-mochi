package com.sprixel.spatialpet.ui

import com.sprixel.spatialpet.R
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import com.sprixel.spatialpet.pet.state.PetState
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkerScreenTest {
    @Test fun offlineDoesNotShowStaleWork() {
        assertEquals(R.string.toolbar_conn_offline, workerLabel(RelayConnectionState.DISCONNECTED, PetState.WORKING))
        assertEquals(R.string.toolbar_conn_connecting, workerLabel(RelayConnectionState.CONNECTING, PetState.ERROR))
    }

    @Test fun onlyHarnessStatesAppearOnMonitors() {
        val online = RelayConnectionState.CONNECTED
        for (state in PetState.HARNESS_STATES) {
            assertEquals(petStateLabelRes(state), workerLabel(online, state))
        }
        for (state in PetState.INTERACTION_STATES) {
            assertEquals(R.string.toolbar_conn_online, workerLabel(online, state))
        }
        assertEquals(R.string.toolbar_conn_online, workerLabel(online, null))
    }
}
