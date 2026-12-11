package com.nuvio.app.features.player

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local playback preference, independent of the app's account and catalog clients. */
internal object MediaHttpCompatibility {
    private const val PREFERENCES = "media_transport"
    private const val ALLOW_HTTP = "allow_http_media"
    private const val PERSONAL_PACKAGE = "com.nuvio.plus.performance"

    private lateinit var preferences: SharedPreferences
    private val allowed = MutableStateFlow(false)
    val allowHttp = allowed.asStateFlow()

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        allowed.value = preferences.getBoolean(ALLOW_HTTP, context.packageName == PERSONAL_PACKAGE)
    }

    fun isAllowed(): Boolean = allowed.value

    fun setAllowed(value: Boolean): Boolean {
        if (!preferences.edit().putBoolean(ALLOW_HTTP, value).commit()) return false
        allowed.value = value
        return true
    }
}
