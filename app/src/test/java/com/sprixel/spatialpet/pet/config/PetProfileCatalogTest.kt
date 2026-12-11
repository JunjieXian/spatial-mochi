package com.sprixel.spatialpet.pet.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PetProfileCatalogTest {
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
    }
}
