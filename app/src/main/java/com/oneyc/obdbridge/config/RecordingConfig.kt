package com.oneyc.obdbridge.config

/** Explicit recording mode: real hardware or a clearly labelled demo. */
enum class RecordingMode {
    REAL,
    DEMO
}

/** Config items required before a REAL recording may start. */
enum class MissingSetting {
    OBD_ADDRESS,
    BACKEND_URL,
    UPLOAD_TOKEN,
    EML
}

/** Present but malformed config. */
enum class InvalidSetting {
    OBD_ADDRESS,
    BACKEND_URL
}

/**
 * Validated view of the settings needed to record. Demo mode never requires hardware or
 * backend configuration; it is always an explicit user choice.
 */
data class RecordingConfig(
    val mode: RecordingMode,
    val obdAddress: String,
    val backendUrl: String,
    val uploadToken: String,
    val eml: String
) {
    val backendConfigured: Boolean
        get() = backendUrl.isNotBlank() && uploadToken.isNotBlank() && eml.isNotBlank()

    val missingSettings: List<MissingSetting>
        get() = if (mode == RecordingMode.DEMO) {
            emptyList()
        } else {
            buildList {
                if (obdAddress.isBlank()) add(MissingSetting.OBD_ADDRESS)
                if (backendUrl.isBlank()) add(MissingSetting.BACKEND_URL)
                if (uploadToken.isBlank()) add(MissingSetting.UPLOAD_TOKEN)
                if (eml.isBlank()) add(MissingSetting.EML)
            }
        }

    val invalidSettings: List<InvalidSetting>
        get() = if (mode == RecordingMode.DEMO) {
            emptyList()
        } else {
            buildList {
                if (obdAddress.isNotBlank() && !MAC_PATTERN.matches(obdAddress)) {
                    add(InvalidSetting.OBD_ADDRESS)
                }
                if (backendUrl.isNotBlank() && !isValidHttpUrl(backendUrl)) {
                    add(InvalidSetting.BACKEND_URL)
                }
            }
        }

    val isConfigured: Boolean
        get() = missingSettings.isEmpty() && invalidSettings.isEmpty()

    private fun isValidHttpUrl(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    private companion object {
        val MAC_PATTERN = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    }
}
