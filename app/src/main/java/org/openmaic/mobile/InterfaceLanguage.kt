package org.openmaic.mobile

import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

private val LocalUiResources = staticCompositionLocalOf<Resources> { error("Missing application resources") }

@Composable
internal fun InterfaceLanguage(english: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val resources = remember(context, configuration, english) {
        val config = Configuration(configuration)
        config.setLocale(if (english) Locale.ENGLISH else Locale.SIMPLIFIED_CHINESE)
        context.createConfigurationContext(config).resources
    }
    CompositionLocalProvider(LocalUiResources provides resources, content = content)
}

@Composable
internal fun uiText(@StringRes id: Int, vararg args: Any): String =
    LocalUiResources.current.getString(id, *args)

@Composable
internal fun uiCount(@androidx.annotation.PluralsRes id: Int, count: Int, vararg args: Any): String =
    LocalUiResources.current.getQuantityString(id, count, *args)
