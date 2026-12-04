package com.sprixel.spatialpet.pet.state

/**
 * Domain events processed by [PetStateMachine].
 */
sealed interface PetStateEvent {
    data class SetBehaviorMode(val mode: PetBehaviorMode) : PetStateEvent

    data object ToggleBehaviorMode : PetStateEvent

    data object StartWander : PetStateEvent

    data object ArriveAtWanderTarget : PetStateEvent

    data object BeginDrag : PetStateEvent

    data object EndDrag : PetStateEvent

    data object ResetToCenter : PetStateEvent

    /**
     * Reserved hook for V2 tap/interact emotions and V3 desktop harness status sync.
     */
    data class ExternalStateRequested(
        val requestedState: PetState,
        val source: String = "external",
    ) : PetStateEvent
}

data class PetStateTransition(
    val previous: PetStateSnapshot,
    val current: PetStateSnapshot,
    val accepted: Boolean,
) {
    val changed: Boolean
        get() = previous != current
}
