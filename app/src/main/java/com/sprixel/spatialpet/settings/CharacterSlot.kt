package com.sprixel.spatialpet.settings

/**
 * Shared multi-character contract (settings side).
 *
 * One persisted character instance in the container. The list order in [AppSettings] is the
 * display order: UI badges use the 1-based position in that list.
 */
data class CharacterSlot(
    /** Unique, stable instance id, formatted as `<profileId>-<8 lowercase hex chars>`. Also the relay wire `petId`. */
    val instanceId: String,
    /** Normalized character profile path, e.g. `pets/deepseek.json`. */
    val configPath: String,
    /** Normalized harness tool id this instance subscribes to, e.g. `dsh`. */
    val harnessTool: String,
    /** Last settled local pose (parent-local meters of the Editor scene root); `null` = never placed. */
    val pose: CharacterPose? = null,
)

/** Persisted local pose of a character entity in its parent space. */
data class CharacterPose(
    val x: Float,
    val y: Float,
    val z: Float,
    val yawDegrees: Float,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite() && yawDegrees.isFinite()
}

/** Maximum number of characters that may coexist in the container. */
const val MAX_CHARACTERS: Int = 5
