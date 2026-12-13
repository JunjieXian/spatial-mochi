package com.sprixel.spatialpet.pet.config

import com.sprixel.spatialpet.pet.character.CharacterRegistry
import com.sprixel.spatialpet.pet.network.normalizeToolId
import com.sprixel.spatialpet.pet.state.PetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PetProfileCatalogTest {
    @Test
    fun characterChoices_prefersMatchingFileWithoutBreakingSavedAliases() {
        val catalog = PetProfileCatalog.loadEntries(
            fileNames = listOf("chatgpt.json", "deepseek.json", "other.json"),
            readJson = { path ->
                val id = if (path == "pets/other.json") "other" else "deepseek"
                """{"id":"$id","name":"Pet","glbPath":"models/a.glb","defaultAnimation":"Idle"}"""
            },
        )
        assertEquals(
            listOf("pets/deepseek.json", "pets/other.json"),
            PetProfileCatalog.characterChoices(catalog).map { it.configPath },
        )
        assertEquals(catalog.first(), PetProfileCatalog.findEntry(catalog, "pets/chatgpt.json"))
    }

    @Test
    fun loadEntries_discoversValidConfigsSkipsMalformedAndSortsDeterministically() {
        val files =
            mapOf(
                "pets/zeta.json" to
                    """{"id":"zeta","name":"Zeta","glbPath":"models/z.glb","defaultAnimation":"Idle","defaultHarnessTool":"codex"}""",
                "pets/alpha.json" to
                    """{"id":"alpha","name":"Alpha","glbPath":"models/a.glb","defaultAnimation":"Idle"}""",
                "pets/broken.json" to """{"id":""}""",
                "pets/readme.txt" to "ignore me",
            )
        val errors = mutableListOf<String>()

        val entries =
            PetProfileCatalog.loadEntries(
                fileNames = listOf("zeta.json", "broken.json", "readme.txt", "alpha.json", "Alpha.json"),
                readJson = { path ->
                    files[path] ?: files[path.lowercase()] ?: error("missing $path")
                },
                onError = { path, _ -> errors.add(path) },
            )

        assertEquals(listOf("pets/alpha.json", "pets/zeta.json"), entries.map { it.configPath })
        assertEquals(listOf("alpha", "zeta"), entries.map { it.profile.id })
        assertEquals(listOf("pets/broken.json"), errors)
    }

    @Test
    fun resolveSelectedConfigPath_matchesSavedIgnoringCaseOrFallsBackSafely() {
        val catalog =
            listOf(
                PetCatalogEntry(
                    configPath = "pets/alpha.json",
                    profile =
                        PetProfileConfig(
                            id = "alpha",
                            name = "Alpha",
                            glbPath = "models/a.glb",
                            defaultAnimation = "Idle",
                        ),
                ),
                PetCatalogEntry(
                    configPath = "pets/deepseek.json",
                    profile =
                        PetProfileConfig(
                            id = "deepseek",
                            name = "Deepseek",
                            glbPath = "models/d.glb",
                            defaultAnimation = "Idle",
                        ),
                ),
            )

        assertEquals(
            "pets/alpha.json",
            PetProfileCatalog.resolveSelectedConfigPath("asset:///pets/ALPHA.json", catalog),
        )
        assertEquals(catalog.first(), PetProfileCatalog.findEntry(catalog, "asset:///pets/ALPHA.json"))
        assertNull(PetProfileCatalog.findEntry(catalog, "pets/deleted.json"))
        assertEquals(
            "pets/deepseek.json",
            PetProfileCatalog.resolveSelectedConfigPath("pets/deleted.json", catalog),
        )
        assertEquals(
            "pets/alpha.json",
            PetProfileCatalog.resolveSelectedConfigPath(
                savedConfigPath = "pets/deleted.json",
                catalog = listOf(catalog.first()),
                fallbackConfigPath = "pets/deepseek.json",
            ),
        )
    }

    @Test
    fun realAssetsPetsDirectory_loadsCleanlyThroughCatalog() {
        val candidateDirs =
            listOf(
                File("src/main/assets/pets"),
                File("app/src/main/assets/pets"),
            )
        val petsDir = candidateDirs.firstOrNull { it.isDirectory }
        assertTrue("Expected assets/pets directory to exist.", petsDir != null)

        val fileNames = petsDir!!.listFiles()?.map { it.name }.orEmpty()
        val errors = mutableListOf<Pair<String, Throwable>>()
        val entries =
            PetProfileCatalog.loadEntries(
                fileNames = fileNames,
                readJson = { configPath ->
                    File(petsDir, configPath.removePrefix("pets/")).readText(Charsets.UTF_8)
                },
                onError = { path, err -> errors.add(path to err) },
            )

        assertTrue("Unexpected catalog parse errors: $errors", errors.isEmpty())
        assertTrue(entries.any { it.configPath == PetProfileCatalog.DEFAULT_PET_CONFIG_PATH })
        val profiles = listOf(
            Triple("deepseek", "deepseek", "dsh"),
            Triple("chatgpt", "codex", "codex"),
            Triple("claude", "claude-code", "claude-code"),
            Triple("gemini", "gemini", "antigravity"),
        )
        for ((asset, id, tool) in profiles) {
            val entry = entries.single { it.profile.id == id }
            val profile = entry.profile
            assertTrue(CharacterRegistry.supports(id))
            assertEquals("pets/$asset.json", entry.configPath)
            assertEquals("models/${asset}_pet_toon.glb", profile.glbPath)
            assertEquals(tool, normalizeToolId(profile.defaultHarnessTool))
            assertEquals("icons/${asset}_avatar.png", profile.iconPath)
            assertTrue(File(petsDir.parentFile, profile.iconPath).isFile)
            assertEquals(PetState.HARNESS_STATES + PetState.HELD, profile.commonAnimations.keys)
        }
    }
}
