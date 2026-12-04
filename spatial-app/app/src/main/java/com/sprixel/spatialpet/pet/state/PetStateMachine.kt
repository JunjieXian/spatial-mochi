package com.sprixel.spatialpet.pet.state

/**
 * Pure deterministic state machine for SpatialPet.
 *
 * Keeps [PetBehaviorMode] orthogonal to transient interaction states such as [PetState.HELD],
 * so picking up and releasing the pet preserves the user's wander/idle preference.
 */
class PetStateMachine(
    initialMode: PetBehaviorMode = PetBehaviorMode.STAY_IDLE,
    initialState: PetState = PetState.IDLE,
) {
    private var _snapshot: PetStateSnapshot =
        PetStateSnapshot(
            state = initialState,
            behaviorMode = initialMode,
        )

    val snapshot: PetStateSnapshot
        get() = _snapshot

    val currentState: PetState
        get() = _snapshot.state

    val behaviorMode: PetBehaviorMode
        get() = _snapshot.behaviorMode

    fun onEvent(event: PetStateEvent): PetStateTransition {
        val previous = _snapshot
        var accepted = true

        val next =
            when (event) {
                is PetStateEvent.SetBehaviorMode -> applyBehaviorMode(previous, event.mode)
                PetStateEvent.ToggleBehaviorMode -> {
                    val toggled =
                        if (previous.behaviorMode == PetBehaviorMode.AUTONOMOUS_WANDER) {
                            PetBehaviorMode.STAY_IDLE
                        } else {
                            PetBehaviorMode.AUTONOMOUS_WANDER
                        }
                    applyBehaviorMode(previous, toggled)
                }
                PetStateEvent.StartWander -> {
                    if (
                        previous.state == PetState.IDLE &&
                            previous.behaviorMode == PetBehaviorMode.AUTONOMOUS_WANDER
                    ) {
                        previous.copy(state = PetState.WANDER)
                    } else {
                        accepted = false
                        previous
                    }
                }
                PetStateEvent.ArriveAtWanderTarget -> {
                    if (previous.state == PetState.WANDER) {
                        previous.copy(state = PetState.IDLE)
                    } else {
                        accepted = false
                        previous
                    }
                }
                PetStateEvent.BeginDrag -> {
                    if (previous.state == PetState.HELD) {
                        accepted = false
                        previous
                    } else {
                        previous.copy(state = PetState.HELD)
                    }
                }
                PetStateEvent.EndDrag -> {
                    if (previous.state == PetState.HELD) {
                        previous.copy(state = PetState.IDLE)
                    } else {
                        accepted = false
                        previous
                    }
                }
                PetStateEvent.ResetToCenter -> {
                    if (previous.state == PetState.HELD) {
                        accepted = false
                        previous
                    } else {
                        previous.copy(state = PetState.IDLE)
                    }
                }
                is PetStateEvent.ExternalStateRequested -> {
                    // Reject spoofing gesture-owned HELD or locomotion-owned WANDER states,
                    // and never override an active user physical grip.
                    if (
                        previous.state == PetState.HELD ||
                            event.requestedState !in EXTERNAL_REQUEST_ALLOWLIST
                    ) {
                        accepted = false
                        previous
                    } else {
                        previous.copy(state = event.requestedState)
                    }
                }
            }

        _snapshot = next
        return PetStateTransition(
            previous = previous,
            current = next,
            accepted = accepted,
        )
    }

    private fun applyBehaviorMode(
        previous: PetStateSnapshot,
        targetMode: PetBehaviorMode,
    ): PetStateSnapshot {
        val nextState =
            when {
                previous.state == PetState.HELD -> PetState.HELD
                targetMode == PetBehaviorMode.STAY_IDLE && previous.state == PetState.WANDER ->
                    PetState.IDLE
                else -> previous.state
            }
        return previous.copy(
            state = nextState,
            behaviorMode = targetMode,
        )
    }

    companion object {
        /**
         * Explicit allowlist for V2/V3 external state requests (tap reactions, AI / harness sync).
         * Gesture-owned [PetState.HELD] and locomotion-owned [PetState.WANDER] are excluded.
         */
        val EXTERNAL_REQUEST_ALLOWLIST: Set<PetState> =
            setOf(
                PetState.IDLE,
                PetState.HAPPY,
                PetState.SHY,
                PetState.THINKING,
                PetState.SLEEPY,
            )
    }
}
