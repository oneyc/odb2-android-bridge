package com.oneyc.obdbridge.telemetry

import java.util.UUID

/**
 * Canonical telemetry frame uploaded to the backend.
 */
data class TelemetryFrame(
    val frameId: UUID,              // unique per frame for dedup
    val sessionId: UUID,            // stable session grouping
    val timestampUtcMs: Long,       // UTC, not local
    val rpm: Double?,
    val speedKph: Double?,
    val coolantTempC: Double?,
    val throttlePosPct: Double?,
    val latitude: Double?,          // from phone GPS, independent source
    val longitude: Double?,
    val gpsAccuracyM: Float?,
    val gpsTimestampUtcMs: Long?,
    val valuesJson: Map<String, Any> // raw OBD payload bag
)
