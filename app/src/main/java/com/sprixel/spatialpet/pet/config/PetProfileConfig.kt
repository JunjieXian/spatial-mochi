package com.sprixel.spatialpet.pet.config

import android.content.res.AssetManager
import com.sprixel.spatialpet.pet.state.PetState
import org.json.JSONObject

/**
 * Declarative per-pet profile loaded from `assets/pets/<id>.json`.
 */
data class PetProfileConfig(
    val id: String,
    val name: String,
    val glbPath: String,
    val targetHeightMeters: Float = DEFAULT_TARGET_HEIGHT_METERS,
    val defaultAnimation: String,
    val animations: Map<PetState, String> = emptyMap(),
    val defaultHarnessTool: String = "",
    /** Asset path (relative to `assets/`) of the avatar PNG used to tell characters apart in UI. */
    val iconPath: String = "",
) {
    init {
        require(id.isNotBlank()) { "Pet profile 'id' must not be blank." }
        require(name.isNotBlank()) { "Pet profile 'name' must not be blank." }
        require(glbPath.isNotBlank()) { "Pet profile 'glbPath' must not be blank." }
        require(targetHeightMeters.isFinite() && targetHeightMeters > 0f) {
            "Pet profile 'targetHeightMeters' must be finite and positive: $targetHeightMeters"
        }
        require(defaultAnimation.isNotBlank()) {
            "Pet profile 'defaultAnimation' must not be blank."
        }
    }

    /**
     * Returns an `asset://` URI for [glbPath], preserving paths that already declare `asset://`.
     */
    fun glbAssetUri(): String {
        val trimmed = glbPath.trim()
        return if (trimmed.startsWith(ASSET_URI_PREFIX, ignoreCase = true)) {
            trimmed
        } else {
            "$ASSET_URI_PREFIX${trimmed.removePrefix("/")}"
        }
    }

    /**
     * Resolves the animation clip name for [state], falling back to [defaultAnimation] whenever
     * the state entry is missing or blank.
     */
    fun resolveAnimationClip(state: PetState): String {
        val clip = animations[state]?.trim()
        return if (clip.isNullOrEmpty()) defaultAnimation else clip
    }

    companion object {
        const val DEFAULT_TARGET_HEIGHT_METERS: Float = 0.10f
        private const val ASSET_URI_PREFIX: String = "asset://"
    }
}

/**
 * Lightweight parser for [PetProfileConfig] backed by standard [JSONObject].
 */
object PetProfileConfigParser {
    /**
     * Parses a [PetProfileConfig] from raw JSON text without requiring an Android [AssetManager].
     */
    fun parse(jsonText: String): PetProfileConfig {
        val root = JSONObject(jsonText)
        val id = root.requireNonBlankString("id")
        val name = root.requireNonBlankString("name")
        val glbPath = root.requireNonBlankString("glbPath")
        val targetHeightMeters =
            if (root.has("targetHeightMeters") && !root.isNull("targetHeightMeters")) {
                root.getDouble("targetHeightMeters").toFloat()
            } else {
                PetProfileConfig.DEFAULT_TARGET_HEIGHT_METERS
            }
        val defaultAnimation = root.requireNonBlankString("defaultAnimation")
        val defaultHarnessTool =
            if (root.has("defaultHarnessTool") && !root.isNull("defaultHarnessTool")) {
                root.optString("defaultHarnessTool", "").trim()
            } else {
                ""
            }

        val iconPath =
            if (root.has("icon") && !root.isNull("icon")) {
                root.optString("icon", "").trim().removePrefix("asset://").removePrefix("/")
            } else {
                ""
            }

        val animationsMap = mutableMapOf<PetState, String>()
        val animationsObj = root.optJSONObject("animations")
        if (animationsObj != null) {
            val keys = animationsObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val state = PetState.fromString(rawKey) ?: continue
                val clipName =
                    if (animationsObj.isNull(rawKey)) {
                        ""
                    } else {
                        animationsObj.optString(rawKey, "").trim()
                    }
                animationsMap[state] = clipName
            }
        }

        return PetProfileConfig(
            id = id,
            name = name,
            glbPath = glbPath,
            targetHeightMeters = targetHeightMeters,
            defaultAnimation = defaultAnimation,
            animations = animationsMap,
            defaultHarnessTool = defaultHarnessTool,
            iconPath = iconPath,
        )
    }

    /**
     * Loads and parses a [PetProfileConfig] JSON file from Android [assets].
     */
    fun loadFromAssets(assets: AssetManager, configPath: String): PetProfileConfig {
        val normalizedPath = configPath.trim().removePrefix("asset://").removePrefix("/")
        val jsonText =
            assets.open(normalizedPath).bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readText()
            }
        return parse(jsonText)
    }

    private fun JSONObject.requireNonBlankString(key: String): String {
        if (!has(key) || isNull(key)) {
            throw IllegalArgumentException("Missing required pet profile field '$key'.")
        }
        val value = getString(key).trim()
        if (value.isEmpty()) {
            throw IllegalArgumentException("Pet profile field '$key' must not be blank.")
        }
        return value
    }
}
