package com.nuvio.app.features.home

import com.nuvio.app.features.addons.installedAddonTraffic
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal actual fun catalogWindow(manifestUrl: String): CatalogWindow =
    manifestUrl.toHttpUrlOrNull()?.let(installedAddonTraffic::catalogWindow) ?: CatalogWindow()
