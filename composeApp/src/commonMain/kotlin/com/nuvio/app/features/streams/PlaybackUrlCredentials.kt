package com.nuvio.app.features.streams

private val credentialQueryKeys = setOf(
    "accesskey",
    "accesssignature",
    "accesssig",
    "access_token",
    "accesstoken",
    "auth",
    "authkey",
    "authsig",
    "authsignature",
    "auth_token",
    "authtoken",
    "e",
    "exp",
    "expiration",
    "expire",
    "expires",
    "expiresat",
    "expiresin",
    "expires_in",
    "expiry",
    "hmac",
    "jwt",
    "keypairid",
    "policy",
    "sig",
    "signature",
    "signed",
    "st",
    "t",
    "token",
)

private val credentialKeyFragments = listOf(
    "token",
    "signature",
    "expires",
    "expiry",
)

internal fun String.hasLikelyExpiringPlaybackCredentials(): Boolean {
    val query = substringAfter('?', missingDelimiterValue = "")
        .substringBefore('#')
        .takeIf { it.isNotBlank() }
        ?: return false

    return query
        .split('&', ';')
        .any { rawParameter ->
            val rawKey = rawParameter
                .substringBefore('=', missingDelimiterValue = "")
                .trim()
                .lowercase()
            if (rawKey.isBlank()) return@any false

            val compactKey = rawKey
                .replace("-", "")
                .replace("_", "")
                .replace(".", "")

            rawKey in credentialQueryKeys ||
                compactKey in credentialQueryKeys ||
                credentialKeyFragments.any { fragment ->
                    rawKey.contains(fragment) || compactKey.contains(fragment)
                }
        }
}

internal fun String.redactedForLogs(): String = substringBefore('?').substringBefore('#')

/** Only an unambiguous absolute Unix expiry can corroborate a missing primary URL. */
internal fun String.hasExpiredPlaybackTimestamp(nowEpochMs: Long): Boolean {
    val expirations = substringBefore('#').substringAfter('?', "").split('&').mapNotNull { parameter ->
        val key = parameter.substringBefore('=').lowercase()
        if (key in setOf("exp", "expires", "expiry", "expiration", "expiresat", "expires_at")) {
            parameter.substringAfter('=', "")
        } else null
    }
    val value = expirations.singleOrNull()?.takeIf { it.length == 10 || it.length == 13 } ?: return false
    if (!value.all { it in '0'..'9' }) return false
    val unix = value.toLong()
    val epochMs = if (value.length == 10) unix * 1000 else unix
    return epochMs in 946_684_800_000L..nowEpochMs
}
