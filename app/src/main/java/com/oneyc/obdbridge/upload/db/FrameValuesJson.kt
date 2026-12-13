package com.oneyc.obdbridge.upload.db

import org.json.JSONObject

/**
 * Minimal JSON bridge for [com.oneyc.obdbridge.telemetry.TelemetryFrame.valuesJson].
 *
 * The raw OBD bag only carries strings (and occasionally numbers/booleans), so a plain
 * JSON object is enough and keeps the column human-readable.
 */
object FrameValuesJson {

    fun encode(values: Map<String, Any>): String {
        val json = JSONObject()
        values.forEach { (key, value) ->
            when (value) {
                is String, is Number, is Boolean -> json.put(key, value)
                else -> json.put(key, value.toString())
            }
        }
        return json.toString()
    }

    fun decode(raw: String): Map<String, Any> {
        if (raw.isBlank()) return emptyMap()
        val json = JSONObject(raw)
        val values = mutableMapOf<String, Any>()
        json.keys().forEach { key -> values[key] = json.get(key) }
        return values
    }
}
