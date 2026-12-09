package com.sprixel.spatialpet.settings

import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

val LocalAppLanguage = compositionLocalOf { AppLanguage.EN_US }

val LocalLocalizedResources =
    compositionLocalOf<Resources> {
        error("LocalLocalizedResources must be provided via ProvideAppLocale.")
    }

/**
 * Provides locale-scoped [Resources] via [LocalLocalizedResources] without replacing [LocalContext],
 * preserving Activity unwrapping required by SpatialUI `SpatialView`, `Augment`, and `Sheet`.
 */
@Composable
fun ProvideAppLocale(
    language: AppLanguage,
    content: @Composable () -> Unit,
) {
    val baseContext = LocalContext.current
    val localizedResources =
        remember(baseContext, language) {
            val config = Configuration(baseContext.resources.configuration)
            config.setLocales(LocaleList(language.locale))
            baseContext.createConfigurationContext(config).resources
        }
    CompositionLocalProvider(
        LocalAppLanguage provides language,
        LocalLocalizedResources provides localizedResources,
        content = content,
    )
}

@Composable
@ReadOnlyComposable
fun appString(@StringRes id: Int): String =
    LocalLocalizedResources.current.getString(id)

@Composable
@ReadOnlyComposable
fun appString(@StringRes id: Int, vararg formatArgs: Any): String =
    LocalLocalizedResources.current.getString(id, *formatArgs)
