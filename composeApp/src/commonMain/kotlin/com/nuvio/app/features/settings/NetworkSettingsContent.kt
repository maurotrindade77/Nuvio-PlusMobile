package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalNetworkSettingsContent = staticCompositionLocalOf<(@Composable (Boolean) -> Unit)?> { null }

internal fun LazyListScope.networkSettingsContent(isTablet: Boolean) {
    item(key = "network-settings") {
        LocalNetworkSettingsContent.current?.invoke(isTablet)
    }
}
