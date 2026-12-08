package com.sprixel.spatialpet.pet.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ParsedRelayEndpoint(
    val host: String,
    val port: Int,
    val wsUrl: String,
    val scheme: String = "ws",
    val path: String = RelayAddressParser.DEFAULT_WS_PATH,
)

enum class RelayAddressError {
    EMPTY_HOST,
    INVALID_HOST,
    INVALID_PORT,
    UNSUPPORTED_SCHEME,
}

sealed interface RelayAddressParseResult {
    data class Valid(val endpoint: ParsedRelayEndpoint) : RelayAddressParseResult

    data class Invalid(val error: RelayAddressError) : RelayAddressParseResult
}

/**
 * Parses and validates desktop relay endpoints from manual IP/host/port inputs or WebSocket URLs.
 */
object RelayAddressParser {
    const val DEFAULT_RELAY_PORT: Int = 8765
    const val DEFAULT_WS_PATH: String = "/ws"

    fun isValidWsUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        return toEquivalentHttpUrl(trimmed) != null
    }

    fun extractHostAndPort(wsUrl: String): Pair<String, String> {
        val parsed = toEquivalentHttpUrl(wsUrl.trim()) ?: return "" to DEFAULT_RELAY_PORT.toString()
        return parsed.host to parsed.port.toString()
    }

    fun parseManualInput(
        rawHost: String,
        rawPort: String,
    ): RelayAddressParseResult {
        val trimmedHost = rawHost.trim()
        val trimmedPort = rawPort.trim()
        if (trimmedHost.isEmpty()) {
            return RelayAddressParseResult.Invalid(RelayAddressError.EMPTY_HOST)
        }
        if (trimmedHost.any { it.isWhitespace() }) {
            return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_HOST)
        }

        if (trimmedHost.contains("://")) {
            return parseWithScheme(trimmedHost, trimmedPort)
        }

        val (hostOnly, embeddedPortText) = splitHostAndPort(trimmedHost)
        if (hostOnly.isEmpty()) {
            return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_HOST)
        }

        val port =
            when {
                embeddedPortText != null -> {
                    parsePortOrNull(embeddedPortText)
                        ?: return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_PORT)
                }
                trimmedPort.isNotEmpty() -> {
                    parsePortOrNull(trimmedPort)
                        ?: return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_PORT)
                }
                else -> DEFAULT_RELAY_PORT
            }

        val formattedHost = formatHostForUrl(hostOnly)
        val candidateUrl = "ws://$formattedHost:$port$DEFAULT_WS_PATH"
        val httpUrl = toEquivalentHttpUrl(candidateUrl)
            ?: return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_HOST)

        return RelayAddressParseResult.Valid(
            ParsedRelayEndpoint(
                host = httpUrl.host,
                port = port,
                wsUrl = candidateUrl,
                scheme = "ws",
                path = DEFAULT_WS_PATH,
            ),
        )
    }

    private fun parseWithScheme(
        rawUrl: String,
        rawPortOverride: String,
    ): RelayAddressParseResult {
        val schemeSeparator = rawUrl.indexOf("://")
        val scheme = rawUrl.substring(0, schemeSeparator).lowercase()
        if (scheme != "ws" && scheme != "wss") {
            return RelayAddressParseResult.Invalid(RelayAddressError.UNSUPPORTED_SCHEME)
        }

        val httpUrl = toEquivalentHttpUrl(rawUrl)
            ?: return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_HOST)

        val authority = rawUrl.substring(schemeSeparator + 3)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        val hasExplicitPortInUrl = hasExplicitAuthorityPort(authority)

        val port =
            if (hasExplicitPortInUrl) {
                httpUrl.port
            } else if (rawPortOverride.isNotEmpty()) {
                parsePortOrNull(rawPortOverride)
                    ?: return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_PORT)
            } else if (scheme == "wss") {
                443
            } else {
                DEFAULT_RELAY_PORT
            }

        val resolvedPath =
            when (val path = httpUrl.encodedPath) {
                "", "/" -> DEFAULT_WS_PATH
                else -> path
            }
        val querySuffix = httpUrl.encodedQuery?.let { "?$it" }.orEmpty()
        val formattedHost = formatHostForUrl(httpUrl.host)
        val normalizedUrl = "$scheme://$formattedHost:$port$resolvedPath$querySuffix"
        if (!isValidWsUrl(normalizedUrl)) {
            return RelayAddressParseResult.Invalid(RelayAddressError.INVALID_HOST)
        }

        return RelayAddressParseResult.Valid(
            ParsedRelayEndpoint(
                host = httpUrl.host,
                port = port,
                wsUrl = normalizedUrl,
                scheme = scheme,
                path = resolvedPath,
            ),
        )
    }

    private fun toEquivalentHttpUrl(wsUrl: String) =
        when {
            wsUrl.startsWith("ws://", ignoreCase = true) ->
                ("http://" + wsUrl.substring(5)).toHttpUrlOrNull()
            wsUrl.startsWith("wss://", ignoreCase = true) ->
                ("https://" + wsUrl.substring(6)).toHttpUrlOrNull()
            else -> null
        }

    private fun hasExplicitAuthorityPort(authority: String): Boolean {
        val withoutUserInfo = authority.substringAfterLast('@')
        if (withoutUserInfo.startsWith("[")) {
            val closingBracket = withoutUserInfo.indexOf(']')
            if (closingBracket < 0) return false
            return closingBracket + 1 < withoutUserInfo.length &&
                withoutUserInfo[closingBracket + 1] == ':'
        }
        return withoutUserInfo.count { it == ':' } == 1
    }

    private fun splitHostAndPort(rawAuthority: String): Pair<String, String?> {
        if (rawAuthority.startsWith("[")) {
            val closing = rawAuthority.indexOf(']')
            if (closing <= 1) return "" to null
            val host = rawAuthority.substring(1, closing)
            val rest = rawAuthority.substring(closing + 1)
            if (rest.isEmpty()) return host to null
            if (!rest.startsWith(":")) return "" to null
            return host to rest.substring(1)
        }
        val colonCount = rawAuthority.count { it == ':' }
        if (colonCount == 1) {
            val idx = rawAuthority.indexOf(':')
            return rawAuthority.substring(0, idx) to rawAuthority.substring(idx + 1)
        }
        return rawAuthority to null
    }

    private fun parsePortOrNull(rawPort: String): Int? {
        val parsed = rawPort.toIntOrNull() ?: return null
        return if (parsed in 1..65535) parsed else null
    }

    private fun formatHostForUrl(host: String): String {
        val trimmed = host.removePrefix("[").removeSuffix("]")
        return if (trimmed.contains(':')) "[$trimmed]" else trimmed
    }
}
