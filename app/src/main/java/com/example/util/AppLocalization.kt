package com.example.util

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.data.prefs.AppLanguage
import java.util.Locale

private class LocalizedContextWrapper(
    base: Context,
    private val localizedRes: Resources
) : ContextWrapper(base) {
    override fun getResources(): Resources = localizedRes
}

@Composable
fun ProvideAppLocale(
    appLanguage: AppLanguage,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val currentConfig = LocalConfiguration.current

    val (wrappedContext, newConfig, layoutDir) = remember(baseContext, currentConfig, appLanguage) {
        if (appLanguage == AppLanguage.SYSTEM) {
            val sysDir = if (currentConfig.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }
            Triple(baseContext, currentConfig, sysDir)
        } else {
            val locale = Locale.forLanguageTag(appLanguage.tag)
            val updatedConfig = Configuration(currentConfig).apply {
                setLocale(locale)
                setLayoutDirection(locale)
            }
            val configContext = baseContext.createConfigurationContext(updatedConfig)
            val wrapper = LocalizedContextWrapper(baseContext, configContext.resources)
            val dir = if (appLanguage == AppLanguage.AR || appLanguage == AppLanguage.UR) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }
            Triple(wrapper, updatedConfig, dir)
        }
    }

    CompositionLocalProvider(
        LocalContext provides wrappedContext,
        LocalConfiguration provides newConfig,
        LocalLayoutDirection provides layoutDir,
        content = content
    )
}
