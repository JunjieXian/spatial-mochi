package com.sprixel.spatialpet.pet.config

import android.content.res.AssetManager
import android.util.Log

/**
 * A discovered pet profile entry backed by a config file under `assets/pets/`.
 */
data class PetCatalogEntry(
    val configPath: String,
    val profile: PetProfileConfig,
    val modelAvailable: Boolean = true,
)

/**
 * Discovers and resolves pet profiles declared under `assets/pets/` (`*.json`).
 */
object PetProfileCatalog {
    const val PETS_ASSET_DIR: String = "pets"
    const val DEFAULT_PET_CONFIG_PATH: String = "pets/deepseek.json"
    private const val TAG: String = "PetProfileCatalog"

    // Keep aliases resolvable for saved slots, but offer each character only once for new slots.
    internal fun characterChoices(entries: List<PetCatalogEntry>): List<PetCatalogEntry> =
        entries.groupBy { it.profile.id }.map { (id, profiles) ->
            profiles.firstOrNull { it.configPath.substringAfterLast('/').equals("$id.json", ignoreCase = true) }
                ?: profiles.first()
        }

    /**
     * Finds a profile by its canonical asset path, without substituting another profile on a miss.
     */
    internal fun findEntry(catalog: List<PetCatalogEntry>, configPath: String): PetCatalogEntry? {
        val normalized = normalizeConfigPath(configPath)
        return catalog.firstOrNull { it.configPath.equals(normalized, ignoreCase = true) }
    }

    /**
     * Normalizes an asset config path by trimming whitespace and stripping `asset://` and `/`.
     */
    fun normalizeConfigPath(raw: String): String =
        raw.trim()
            .removePrefix("asset://")
            .removePrefix("/")

    /**
     * Parses a deterministic, deduplicated list of [PetCatalogEntry] items from [fileNames]
     * inside [directory]. Malformed JSON files are skipped via [onError] without failing valid entries.
     */
    fun loadEntries(
        fileNames: List<String>,
        directory: String = PETS_ASSET_DIR,
        readJson: (configPath: String) -> String,
        onError: (configPath: String, error: Throwable) -> Unit = { _, _ -> },
    ): List<PetCatalogEntry> {
        val normalizedDir = normalizeConfigPath(directory).trimEnd('/')
        val seenPaths = HashSet<String>()
        val sortedFiles =
            fileNames
                .asSequence()
                .map { it.trim() }
                .filter { it.endsWith(".json", ignoreCase = true) }
                .sortedBy { it.lowercase() }
                .toList()

        val entries = mutableListOf<PetCatalogEntry>()
        for (fileName in sortedFiles) {
            val rawPath = if (normalizedDir.isEmpty()) fileName else "$normalizedDir/$fileName"
            val configPath = normalizeConfigPath(rawPath)
            val dedupKey = configPath.lowercase()
            if (!seenPaths.add(dedupKey)) continue

            try {
                val jsonText = readJson(configPath)
                val profile = PetProfileConfigParser.parse(jsonText)
                entries.add(PetCatalogEntry(configPath = configPath, profile = profile))
            } catch (error: Throwable) {
                onError(configPath, error)
            }
        }
        return entries
    }

    /**
     * Enumerates and parses all `.json` pet profiles under [assets]`/[directory]`.
     */
    fun loadFromAssets(
        assets: AssetManager,
        directory: String = PETS_ASSET_DIR,
    ): List<PetCatalogEntry> {
        val normalizedDir = normalizeConfigPath(directory).trimEnd('/')
        val fileNames =
            runCatching { assets.list(normalizedDir)?.toList().orEmpty() }
                .getOrElse { error ->
                    Log.w(TAG, "Failed listing pet profiles in '$normalizedDir'.", error)
                    emptyList()
                }
        return loadEntries(
            fileNames = fileNames,
            directory = normalizedDir,
            readJson = { configPath ->
                assets.open(configPath).bufferedReader(Charsets.UTF_8).use { reader ->
                    reader.readText()
                }
            },
            onError = { configPath, error ->
                Log.w(TAG, "Skipping malformed pet profile '$configPath'.", error)
            },
        ).map { entry ->
            val path = entry.profile.glbAssetUri().substringAfter("://").trimStart('/')
            val available = try {
                assets.open(path).use { it.read() != -1 }
            } catch (_: java.io.IOException) {
                false
            }
            entry.copy(modelAvailable = available)
        }
    }

    /**
     * Resolves the effective canonical config path from [catalog], falling back to
     * [fallbackConfigPath], the first entry in [catalog], or normalized [fallbackConfigPath].
     */
    fun resolveSelectedConfigPath(
        savedConfigPath: String?,
        catalog: List<PetCatalogEntry>,
        fallbackConfigPath: String = DEFAULT_PET_CONFIG_PATH,
    ): String {
        val normalizedFallback = normalizeConfigPath(fallbackConfigPath).ifEmpty { DEFAULT_PET_CONFIG_PATH }
        if (catalog.isEmpty()) {
            return normalizeConfigPath(savedConfigPath.orEmpty()).ifEmpty { normalizedFallback }
        }

        val normalizedSaved = normalizeConfigPath(savedConfigPath.orEmpty())
        if (normalizedSaved.isNotEmpty()) {
            findEntry(catalog, normalizedSaved)?.let { return it.configPath }
        }

        findEntry(catalog, normalizedFallback)?.let { return it.configPath }

        return catalog.first().configPath
    }
}
