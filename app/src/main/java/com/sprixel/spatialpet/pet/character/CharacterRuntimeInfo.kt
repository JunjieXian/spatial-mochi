package com.sprixel.spatialpet.pet.character

import com.sprixel.spatialpet.pet.scene.PetModelLoadState
import com.sprixel.spatialpet.pet.state.PetState

/**
 * Shared multi-character contract (runtime side).
 *
 * Immutable UI snapshot of one live character, published by the scene in display order.
 */
internal data class CharacterRuntimeInfo(
    val instanceId: String,
    val profileId: String,
    val displayName: String,
    /** Asset path of the avatar PNG (may be blank). */
    val iconPath: String,
    /** 1-based display index (position in the persisted character list). */
    val index: Int,
    val harnessTool: String,
    val state: PetState,
    val loadState: PetModelLoadState,
)
