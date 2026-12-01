package com.nuvio.app.core.auth

import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthConfigurationTest {
    @Test fun signInRequiresBothServerAndClientKey() {
        val server = ServerConfiguration(
            backendUrl = "https://nuvio.example",
            publishableKey = "public-client-key",
            capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = true),
            isCustom = true,
        )
        assertTrue(server.hasAuthConfiguration)
        assertFalse(server.copy(backendUrl = "").hasAuthConfiguration)
        assertFalse(server.copy(publishableKey = " ").hasAuthConfiguration)
    }
}
