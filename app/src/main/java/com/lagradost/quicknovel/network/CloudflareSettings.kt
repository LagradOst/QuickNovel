package com.lagradost.quicknovel.network

data class CloudflareSettings(
    val enabled: Boolean = DEFAULT_ENABLED,
    val url: String = DEFAULT_URL,
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    val sessionName: String = DEFAULT_SESSION_NAME,
    val sessionTtlMinutes: Int = DEFAULT_SESSION_TTL_MINUTES,
    val responseFallback: Boolean = DEFAULT_RESPONSE_FALLBACK,
) {
    companion object {
        const val KEY_ENABLED = "flare_solverr_enabled"
        const val KEY_URL = "flare_solverr_url"
        const val KEY_TIMEOUT = "flare_solverr_timeout"
        const val KEY_SESSION_NAME = "flare_solverr_session_name"
        const val KEY_SESSION_TTL = "flare_solverr_session_ttl"
        const val KEY_RESPONSE_FALLBACK = "flare_solverr_response_fallback"

        const val DEFAULT_ENABLED = false
        const val DEFAULT_URL = "http://localhost:8191"
        const val DEFAULT_TIMEOUT_SECONDS = 60
        const val DEFAULT_SESSION_NAME = "quicknovel"
        const val DEFAULT_SESSION_TTL_MINUTES = 15
        const val DEFAULT_RESPONSE_FALLBACK = false
        const val MAX_TIMEOUT_SECONDS = 300
        const val MAX_SESSION_TTL_MINUTES = 120

        fun fromValues(values: Map<String, Any?>): CloudflareSettings {
            val defaults = CloudflareSettings()
            return CloudflareSettings(
                enabled = parseBoolean(values[KEY_ENABLED], defaults.enabled),
                url = parseString(values[KEY_URL], defaults.url),
                timeoutSeconds = parseNonNegativeInt(values[KEY_TIMEOUT], defaults.timeoutSeconds)
                    .coerceAtMost(MAX_TIMEOUT_SECONDS),
                sessionName = parseString(values[KEY_SESSION_NAME], defaults.sessionName),
                sessionTtlMinutes = parseNonNegativeInt(values[KEY_SESSION_TTL], defaults.sessionTtlMinutes)
                    .coerceAtMost(MAX_SESSION_TTL_MINUTES),
                responseFallback = parseBoolean(values[KEY_RESPONSE_FALLBACK], defaults.responseFallback),
            )
        }

        private fun parseBoolean(raw: Any?, default: Boolean): Boolean = when (raw) {
            is Boolean -> raw
            is String -> when (raw.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> default
            }
            else -> default
        }

        private fun parseString(raw: Any?, default: String): String =
            (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: default

        private fun parseNonNegativeInt(raw: Any?, default: Int): Int {
            val parsed = when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull()
                else -> null
            } ?: return default
            return if (parsed < 0) 0 else parsed
        }
    }
}
