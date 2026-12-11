package com.sprixel.spatialpet.ui

import com.sprixel.spatialpet.pet.character.CharacterRuntimeInfo
import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.state.PetState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetControlBarTest {
    private val ready = CharacterRuntimeInfo(
        instanceId = "deepseek-00000001",
        profileId = "deepseek",
        displayName = "Deepseek",
        iconPath = "",
        index = 1,
        harnessTool = "dsh",
        state = PetState.IDLE,
        loadState = PetModelLoadState.READY,
    )

    @Test
    fun failedSceneOffersRetryWithoutCharacters() {
        assertTrue(shouldShowLoadRetry(PetModelLoadState.FAILED, emptyList()))
    }

    @Test
    fun readySceneOffersRetryWhenOneCharacterFailedToLoad() {
        val failed = ready.copy(instanceId = "deepseek-00000002", index = 2, loadState = PetModelLoadState.FAILED)
        assertTrue(shouldShowLoadRetry(PetModelLoadState.READY, listOf(ready, failed)))
    }

    @Test
    fun loadingAndReadyCharactersDoNotOfferRetry() {
        val loading = ready.copy(instanceId = "deepseek-00000002", index = 2, loadState = PetModelLoadState.LOADING)
        assertFalse(shouldShowLoadRetry(PetModelLoadState.LOADING, emptyList()))
        assertFalse(shouldShowLoadRetry(PetModelLoadState.READY, listOf(ready, loading)))
        assertFalse(shouldShowLoadRetry(PetModelLoadState.READY, listOf(ready.copy(state = PetState.ERROR))))
    }
}
