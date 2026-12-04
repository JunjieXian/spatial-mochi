package com.sprixel.spatialpet.pet.state

/**
 * Extensible lifecycle state of the SpatialPet companion.
 *
 * V1 actively drives [IDLE], [WANDER], and [HELD].
 * V2/V3 states ([HAPPY], [SHY], [THINKING], [SLEEPY]) are declared up front so
 * future model animations, tap reactions, and desktop harness sync can plug into
 * the same state machine without breaking V1 contracts.
 */
enum class PetState(val isV1Active: Boolean) {
    IDLE(isV1Active = true),
    WANDER(isV1Active = true),
    HELD(isV1Active = true),
    HAPPY(isV1Active = false),
    SHY(isV1Active = false),
    THINKING(isV1Active = false),
    SLEEPY(isV1Active = false),
}

/**
 * Autonomy preference for the pet's grounded behavior.
 */
enum class PetBehaviorMode {
    AUTONOMOUS_WANDER,
    STAY_IDLE,
}

/**
 * Immutable snapshot pushed to UI layers only on discrete state/mode changes.
 */
data class PetStateSnapshot(
    val state: PetState = PetState.IDLE,
    val behaviorMode: PetBehaviorMode = PetBehaviorMode.STAY_IDLE,
)
