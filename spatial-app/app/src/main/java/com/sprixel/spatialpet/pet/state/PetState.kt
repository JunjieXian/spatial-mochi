package com.sprixel.spatialpet.pet.state

/**
 * Functional category of a [PetState] in the SpatialPet state machine.
 *
 * - [HARNESS]: Core AI harness lifecycle states driven by connected coding tools.
 * - [INTERACTION]: Local or debug physical/emotional interaction states.
 */
enum class PetStateCategory {
    HARNESS,
    INTERACTION,
}

/**
 * Data-driven state definitions used by the state machine, relay protocol, and pet profile
 * animation mappings.
 *
 * Adding a new state only requires appending an entry here with its protocol [id], [category],
 * and optional transient [defaultDurationSeconds].
 */
enum class PetState(
    val id: String,
    val category: PetStateCategory,
    val defaultDurationSeconds: Float? = null,
) {
    // Harness lifecycle states (6)
    IDLE("idle", PetStateCategory.HARNESS),
    THINKING("thinking", PetStateCategory.HARNESS),
    WORKING("working", PetStateCategory.HARNESS),
    WAITING("waiting", PetStateCategory.HARNESS),
    DONE("done", PetStateCategory.HARNESS, defaultDurationSeconds = 3.0f),
    ERROR("error", PetStateCategory.HARNESS),

    // Interaction extension states (3)
    HELD("held", PetStateCategory.INTERACTION),
    HAPPY("happy", PetStateCategory.INTERACTION, defaultDurationSeconds = 1.8f),
    SLEEPY("sleepy", PetStateCategory.INTERACTION),
    ;

    init {
        require(defaultDurationSeconds == null || (defaultDurationSeconds.isFinite() && defaultDurationSeconds > 0f)) {
            "defaultDurationSeconds must be null or finite and positive for $name: $defaultDurationSeconds"
        }
    }

    /** True when this state automatically falls back after [defaultDurationSeconds]. */
    val isTransient: Boolean
        get() = defaultDurationSeconds != null

    companion object {
        val HARNESS_STATES: Set<PetState> =
            entries.filterTo(linkedSetOf()) { it.category == PetStateCategory.HARNESS }

        val INTERACTION_STATES: Set<PetState> =
            entries.filterTo(linkedSetOf()) { it.category == PetStateCategory.INTERACTION }

        /**
         * Safely parses a [PetState] from either its protocol [id] or enum [name]
         * (trimmed, case-insensitive), returning `null` if blank or undefined.
         */
        fun fromString(raw: String?): PetState? {
            val normalized = raw?.trim() ?: return null
            if (normalized.isEmpty()) return null
            return entries.firstOrNull {
                it.id.equals(normalized, ignoreCase = true) || it.name.equals(normalized, ignoreCase = true)
            }
        }

        /**
         * Safely parses a [PetState], falling back to [default] when null, blank, or unknown.
         */
        fun fromStringOrDefault(raw: String?, default: PetState = IDLE): PetState =
            fromString(raw) ?: default
    }
}
