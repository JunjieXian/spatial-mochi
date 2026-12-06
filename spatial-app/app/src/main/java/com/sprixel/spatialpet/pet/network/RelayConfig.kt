package com.sprixel.spatialpet.pet.network

import android.content.res.AssetManager
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * Configuration for the desktop harness relay WebSocket client, loaded from
 * `assets/relay_config.json` with safe fallback to defaults on missing or invalid data.
 */
data class RelayConfig(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val enabled: Boolean = DEFAULT_ENABLED,
    val clientId: String = DEFAULT_CLIENT_ID,
    val reconnectMinMs: Long = DEFAULT_RECONNECT_MIN_MS,
    val reconnectMaxMs: Long = DEFAULT_RECONNECT_MAX_MS,
    val pingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
) {
    companion object {
        const val DEFAULT_ASSET_PATH: String = "relay_config.json"
        const val DEFAULT_SERVER_URL: String = "ws://10.0.2.2:8765/ws"
        const val DEFAULT_ENABLED: Boolean = true
        const val DEFAULT_CLIENT_ID: String = "pico-spatialpet"
        const val DEFAULT_RECONNECT_MIN_MS: Long = 1_000L
        const val DEFAULT_RECONNECT_MAX_MS: Long = 15_000L
        const val DEFAULT_PING_INTERVAL_MS: Long = 15_000L

        /**
         * Parses [RelayConfig] from raw JSON text, falling back field-by-field to defaults when
         * the JSON is malformed or any field is missing/invalid.
         */
        fun parse(jsonText: String): RelayConfig {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return RelayConfig()

            val serverUrl = root.optNonBlankString("serverUrl", DEFAULT_SERVER_URL)
                .takeIf { url ->
                    when {
                        url.startsWith("ws://", ignoreCase = true) ->
                            ("http://" + url.substring(5)).toHttpUrlOrNull() != null
                        url.startsWith("wss://", ignoreCase = true) ->
                            ("https://" + url.substring(6)).toHttpUrlOrNull() != null
                        else -> false
                    }
                } ?: DEFAULT_SERVER_URL
            val enabled =
                if (root.has("enabled") && !root.isNull("enabled")) {
                    runCatching { root.getBoolean("enabled") }.getOrDefault(DEFAULT_ENABLED)
                } else {
                    DEFAULT_ENABLED
                }
            val clientId = root.optNonBlankString("clientId", DEFAULT_CLIENT_ID)
            val reconnectMinMs =
                root.optPositiveLong("reconnectMinMs", DEFAULT_RECONNECT_MIN_MS)
            val reconnectMaxMs =
                root.optPositiveLong("reconnectMaxMs", DEFAULT_RECONNECT_MAX_MS)
                    .coerceAtLeast(reconnectMinMs)
            val pingIntervalMs =
                root.optNonNegativeLong("pingIntervalMs", DEFAULT_PING_INTERVAL_MS)

            return RelayConfig(
                serverUrl = serverUrl,
                enabled = enabled,
                clientId = clientId,
                reconnectMinMs = reconnectMinMs,
                reconnectMaxMs = reconnectMaxMs,
                pingIntervalMs = pingIntervalMs,
            )
        }

        /**
         * Loads [RelayConfig] from Android [assets], safely returning defaults if missing or invalid.
         */
        fun loadFromAssets(
            assets: AssetManager,
            path: String = DEFAULT_ASSET_PATH,
        ): RelayConfig {
            val normalizedPath = path.trim().removePrefix("asset://").removePrefix("/")
            if (normalizedPath.isEmpty()) return RelayConfig()
            return runCatching {
                assets.open(normalizedPath).bufferedReader(Charsets.UTF_8).use { reader ->
                    parse(reader.readText())
                }
            }.getOrElse { RelayConfig() }
        }

        private fun JSONObject.optNonBlankString(key: String, default: String): String {
            if (!has(key) || isNull(key)) return default
            val raw = opt(key) as? String ?: return default
            val trimmed = raw.trim()
            return trimmed.ifEmpty { default }
        }

        private fun JSONObject.optPositiveLong(key: String, default: Long): Long {
            if (!has(key) || isNull(key)) return default
            val parsed =
                when (val raw = opt(key)) {
                    is Number -> raw.toLong()
                    is String -> raw.trim().toLongOrNull()
                    else -> null
                }
            return if (parsed != null && parsed > 0L) parsed else default
        }

        private fun JSONObject.optNonNegativeLong(key: String, default: Long): Long {
            if (!has(key) || isNull(key)) return default
            val parsed =
                when (val raw = opt(key)) {
                    is Number -> raw.toLong()
                    is String -> raw.trim().toLongOrNull()
                    else -> null
                }
            return if (parsed != null && parsed >= 0L) parsed else default
        }
    }
}
