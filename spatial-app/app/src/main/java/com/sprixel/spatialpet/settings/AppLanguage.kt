package com.sprixel.spatialpet.settings

import java.util.Locale

/**
 * Supported in-app display languages.
 *
 * Adding a new language only requires appending an entry here together with its corresponding
 * `res/values-<lang>/strings.xml` resource file.
 */
enum class AppLanguage(
    val tag: String,
    val locale: Locale,
    val nativeLabel: String,
) {
    ZH_CN(
        tag = "zh-CN",
        locale = Locale.SIMPLIFIED_CHINESE,
        nativeLabel = "简体中文",
    ),
    EN_US(
        tag = "en",
        locale = Locale.ENGLISH,
        nativeLabel = "English",
    ),
    ;

    companion object {
        /**
         * Parses a persisted language [rawTag], returning `null` if blank or unrecognized.
         */
        fun fromTagOrNull(rawTag: String?): AppLanguage? {
            val normalized = rawTag?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-') ?: return null
            if (normalized.isEmpty()) return null
            return when {
                normalized == "zh" || normalized.startsWith("zh-cn") || normalized.startsWith("zh-hans") -> ZH_CN
                normalized == "en" || normalized.startsWith("en-") -> EN_US
                else -> entries.firstOrNull { it.tag.equals(normalized, ignoreCase = true) }
            }
        }

        /**
         * Chooses the default [AppLanguage] matching [systemLocale].
         */
        fun resolveDefault(systemLocale: Locale = Locale.getDefault()): AppLanguage =
            if (systemLocale.language.equals("zh", ignoreCase = true)) ZH_CN else EN_US
    }
}
