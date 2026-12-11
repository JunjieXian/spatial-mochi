package com.sprixel.spatialpet.pet.config

import com.sprixel.spatialpet.pet.character.DeepseekAnimations
import com.sprixel.spatialpet.pet.state.PetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PetProfileConfigTest {
    @Test
    fun parseDeepseekAssetJson_matchesCommonAndDeepseekClips() {
        val candidatePaths =
            listOf(
                File("src/main/assets/pets/deepseek.json"),
                File("app/src/main/assets/pets/deepseek.json"),
            )
        val assetFile = candidatePaths.firstOrNull { it.isFile }
        assertTrue(
            "Expected deepseek.json asset to exist under src/main/assets/pets/",
            assetFile != null,
        )

        val config = PetProfileConfigParser.parse(assetFile!!.readText(Charsets.UTF_8))

        assertEquals("deepseek", config.id)
        assertEquals("Deepseek", config.name)
        assertEquals("models/deepseek_pet_toon.glb", config.glbPath)
        assertEquals("asset://models/deepseek_pet_toon.glb", config.glbAssetUri())
        assertEquals(0.10f, config.targetHeightMeters, 1e-6f)
        assertEquals("Idle", config.defaultAnimation)
        assertEquals("dsh", config.defaultHarnessTool)
        assertEquals("icons/deepseek_avatar.png", config.iconPath)
        assertEquals(PetState.HARNESS_STATES + PetState.HELD, config.commonAnimations.keys)
        assertEquals("Idle", config.resolveAnimationClip(PetState.IDLE))
        assertEquals("Thinking", config.resolveAnimationClip(PetState.THINKING))
        assertEquals("Working", config.resolveAnimationClip(PetState.WORKING))
        assertEquals("Waiting", config.resolveAnimationClip(PetState.WAITING))
        assertEquals("Done", config.resolveAnimationClip(PetState.DONE))
        assertEquals("Error", config.resolveAnimationClip(PetState.ERROR))
        assertEquals("Held", config.resolveAnimationClip(PetState.HELD))
        assertEquals("Idle", config.resolveAnimationClip(PetState.HAPPY))
        assertEquals("Idle", config.resolveAnimationClip(PetState.SLEEPY))
        assertEquals(DeepseekAnimations("Happy", "Sleepy"), DeepseekAnimations.from(config.customConfig))
    }

    @Test
    fun resolveAnimationClip_fallsBackToDefaultWhenEmptyBlankOrMissing() {
        val json =
            """
            {
              "id": "custom_pet",
              "name": "Custom",
              "glbPath": "models/custom.glb",
              "targetHeightMeters": 0.15,
              "defaultAnimation": "RestLoop",
              "commonAnimations": {
                "IDLE": "IdleCustom",
                "done": "",
                "error": null,
                "HAPPY": "UnsupportedInCommon",
                "sleepy": "UnsupportedInCommon",
                "THINKING": "ThinkNod",
                "invented": "UnsupportedInCommon"
              },
              "customConfig": {
                "extendAnimations": { "happy": "   ", "sleepy": 42 },
                "nested": { "keep": [true, 1, null] }
              }
            }
            """.trimIndent()

        val config = PetProfileConfigParser.parse(json)

        assertEquals("IdleCustom", config.resolveAnimationClip(PetState.IDLE))
        assertEquals("ThinkNod", config.resolveAnimationClip(PetState.THINKING))
        assertEquals("RestLoop", config.resolveAnimationClip(PetState.DONE))
        assertEquals("RestLoop", config.resolveAnimationClip(PetState.HAPPY))
        assertEquals("RestLoop", config.resolveAnimationClip(PetState.ERROR))
        assertEquals("RestLoop", config.resolveAnimationClip(PetState.SLEEPY))
        assertEquals("RestLoop", config.resolveAnimationClip(PetState.HELD))
        assertEquals("", config.defaultHarnessTool)
        assertEquals(setOf(PetState.IDLE, PetState.DONE, PetState.ERROR, PetState.THINKING), config.commonAnimations.keys)
        val raw = requireNotNull(config.customConfig).getJSONObject("nested").getJSONArray("keep")
        assertTrue(raw.getBoolean(0))
        assertEquals(1, raw.getInt(1))
        assertTrue(raw.isNull(2))
        assertEquals(DeepseekAnimations(null, null), DeepseekAnimations.from(config.customConfig))
    }

    @Test
    fun glbAssetUri_normalizesWithOrWithoutAssetPrefix() {
        val relative =
            PetProfileConfig(
                id = "a",
                name = "A",
                glbPath = "models/deepseek_pet_toon.glb",
                defaultAnimation = "Idle",
            )
        val leadingSlash =
            relative.copy(glbPath = "/models/deepseek_pet_toon.glb")
        val alreadyPrefixed =
            relative.copy(glbPath = "asset://models/deepseek_pet_toon.glb")

        assertEquals("asset://models/deepseek_pet_toon.glb", relative.glbAssetUri())
        assertEquals("asset://models/deepseek_pet_toon.glb", leadingSlash.glbAssetUri())
        assertEquals("asset://models/deepseek_pet_toon.glb", alreadyPrefixed.glbAssetUri())
    }

    @Test
    fun petStateSafeParsing_handlesCaseWhitespaceAndUnknownValues() {
        assertEquals(PetState.THINKING, PetState.fromString(" thinking "))
        assertEquals(PetState.WORKING, PetState.fromString("working"))
        assertEquals(PetState.WAITING, PetState.fromString("WAITING"))
        assertEquals(PetState.DONE, PetState.fromString("Done"))
        assertEquals(PetState.ERROR, PetState.fromString(" Error "))
        assertEquals(PetState.HELD, PetState.fromString("HELD"))
        assertNull(PetState.fromString(""))
        assertNull(PetState.fromString("UNKNOWN_STATE"))
        assertEquals(PetState.IDLE, PetState.fromStringOrDefault("bad", PetState.IDLE))
    }
}
